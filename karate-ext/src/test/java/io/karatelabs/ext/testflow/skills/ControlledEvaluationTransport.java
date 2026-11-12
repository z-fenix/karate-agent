package io.karatelabs.ext.testflow.skills;

import io.karatelabs.common.Json;
import io.karatelabs.ext.agent.llm.LlmMessage;
import io.karatelabs.ext.agent.llm.LlmResponse;
import io.karatelabs.ext.agent.llm.providers.AnthropicLlmClient;
import io.karatelabs.ext.common.Sha256;
import java.nio.CharBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.apache.hc.client5.http.async.methods.AbstractCharResponseConsumer;
import org.apache.hc.client5.http.async.methods.SimpleRequestBuilder;
import org.apache.hc.client5.http.async.methods.SimpleRequestProducer;
import org.apache.hc.client5.http.impl.DefaultSchemePortResolver;
import org.apache.hc.client5.http.impl.async.CloseableHttpAsyncClient;
import org.apache.hc.client5.http.impl.async.HttpAsyncClients;
import org.apache.hc.client5.http.impl.routing.DefaultRoutePlanner;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.HttpResponse;
import org.apache.hc.core5.io.CloseMode;

/** Test-scope transport: inherited Anthropic wire machinery, explicitly controlled Apache HTTP. */
final class ControlledEvaluationTransport extends AnthropicLlmClient {
   private final ControlledEvaluationSession session;
   private final ControlledEvaluationSession.Slot slot;
   private final ControlledEvaluationConfig config;
   private final long deadline;
   private final CloseableHttpAsyncClient http;
   private final ch.qos.logback.classic.LoggerContext logging = (ch.qos.logback.classic.LoggerContext) org.slf4j.LoggerFactory.getILoggerFactory();
   // Raw wire, interpreter errors and echoed model text must never reach third-party appenders.
   private final QuietLogs quiet = new QuietLogs();
   private final java.util.concurrent.atomic.AtomicInteger dispatches = new java.util.concurrent.atomic.AtomicInteger();
   private volatile boolean requestObserved;
   private volatile int reservedOrdinal;
   private volatile long requestBytes, observedBytes;
   private volatile Future<Void> active;
   private volatile boolean cancelled;

   ControlledEvaluationTransport(ControlledEvaluationSession session, ControlledEvaluationSession.Slot slot,
                                 ControlledEvaluationConfig config, long timeout) {
      super(config.endpoint().toString(), ControlledEvaluationConfig.MODEL, config.secret(), 2048, -1, List.of());
      if (timeout <= 0 || timeout > 60000 || !config.identity().equals(session.identity()))
         throw new IllegalArgumentException("invalid controlled transport scope");
      this.session = session; this.slot = slot; this.config = config;
      deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeout);
      quiet.start(); logging.addTurboFilter(quiet);
      // No system properties, proxy selector, global credentials, cookies, redirects or retries.
      http = HttpAsyncClients.custom().setIOReactorConfig(org.apache.hc.core5.reactor.IOReactorConfig.custom().setIoThreadCount(1).build()).disableAutomaticRetries().disableRedirectHandling().disableCookieManagement()
         .disableAuthCaching().disableContentCompression().setRoutePlanner(new DefaultRoutePlanner(DefaultSchemePortResolver.INSTANCE))
         .addRequestInterceptorLast((request, entity, context) -> {
            // Last HTTP-protocol observer, after the durable reservation and before any socket write.
            // An unexpected second execution is rejected BEFORE sending (redirect/retry are also disabled).
            observedBytes = entity == null ? -1 : entity.getContentLength();
            if (reservedOrdinal <= 0 || dispatches.getAndIncrement() != 0 || !"POST".equals(request.getMethod())
               || !config.endpoint().getScheme().equals(request.getScheme())
               || request.getAuthority() == null || !config.endpoint().getRawAuthority().equals(request.getAuthority().toString())
               || !config.endpoint().getRawPath().equals(request.getPath()) || entity == null || entity.getContentLength() != requestBytes
               || request.getHeaders("x-api-key").length != 1 || !config.secret().equals(request.getFirstHeader("x-api-key").getValue())
               || request.containsHeader("Authorization") || request.containsHeader("Proxy-Authorization") || request.containsHeader("Cookie"))
               throw new org.apache.hc.core5.http.HttpException("controlled outbound boundary rejected request");
            requestObserved = true;
         }).build();
      http.start();
   }
   @Override public LlmResponse a(List<LlmMessage> messages, String system, Consumer<String> chunks) {
      if (cancelled || System.nanoTime() >= deadline) throw new IllegalStateException("controlled slot deadline/cancellation");
      Map<String, Object> body = b(messages, system); // Existing Anthropic serialization, including image bytes.
      String request = Json.of(body).toString();
      if (request.length() > 2 * 1024 * 1024 || request.contains(config.secret())) {
         session.stop("REQUEST_SECURITY_BOUNDARY"); throw new IllegalStateException("controlled request security boundary");
      }
      int ordinal = session.reserve(slot, Sha256.a(request), Sha256.a(config.redactor().apply(system)),
         Sha256.a(config.redactor().apply(Json.of(hostMessages(messages)).toString())), messages.stream().anyMatch(LlmMessage::hasImages));
      reservedOrdinal = ordinal; requestBytes = request.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
      dispatches.set(0); requestObserved = false;
      var wire = new Wire();
      Map<String, Object> receipt = new LinkedHashMap<>();
      receipt.put("ordinal", ordinal); receipt.put("scenarioId", slot.scenario()); receipt.put("mode", slot.mode());
      receipt.put("stageRunId", slot.runId()); receipt.put("identity", config.identity()); receipt.put("requestDigest", Sha256.a(request));
      receipt.put("request", BehaviorScenarioRunner.parse(config.redactor().apply(request)));
      List<Map<String, Object>> images = new ArrayList<>();
      for (var message : messages) for (var part : message.parts()) if (part.isImage()) {
         byte[] bytes = java.util.Base64.getDecoder().decode(part.base64());
         images.add(Map.of("mediaType", part.mediaType(), "sha256", Sha256.a(bytes), "size", bytes.length));
      }
      receipt.put("images", images);
      String status = "TRANSPORT_FAILURE";
      LlmResponse response = null;
      try {
         var requestBuilder = SimpleRequestBuilder.post(config.endpoint()).setBody(request.getBytes(java.nio.charset.StandardCharsets.UTF_8), ContentType.APPLICATION_JSON)
            .addHeader("x-api-key", config.secret()).addHeader("anthropic-version", "2023-06-01").addHeader("Accept", "text/event-stream");
         active = http.execute(SimpleRequestProducer.create(requestBuilder.build()), wire, null);
         if (cancelled) active.cancel(true);
         long remaining = deadline - System.nanoTime();
         if (remaining <= 0) throw new java.util.concurrent.TimeoutException();
         active.get(remaining, TimeUnit.NANOSECONDS);
         if (!requestObserved || dispatches.get() != 1) throw new IllegalStateException();
         if (wire.code != 200) { status = "HTTP_ERROR"; throw new IllegalStateException(); }
         status = "INVALID_RESPONSE";
         if (!wire.sse) throw new IllegalStateException();
         response = decode(wire.text());
         receipt.put("responseDigest", Sha256.a(response.text()));
         receipt.put("inputTokens", response.inputTokens()); receipt.put("outputTokens", response.outputTokens());
         receipt.put("cacheReadTokens", response.cacheReadTokens()); receipt.put("cacheCreationTokens", response.cacheCreationTokens());
         receipt.put("finishReason", response.rawFinishReason()); receipt.put("model", response.model());
         receipt.put("response", config.redactor().apply(response.text()));
         status = "OBSERVED";
      } catch (Exception failure) {
         String detail = failure.getClass().getSimpleName() + ": " + String.valueOf(failure.getMessage());
         if (detail.length() > 32768) detail = "oversized transport diagnostic suppressed";
         detail = config.redactor().apply(detail);
         receipt.put("errorDetail", detail.substring(0, Math.min(2048, detail.length())));
         receipt.put("errorKind", failure instanceof java.util.concurrent.TimeoutException ? "DEADLINE"
            : failure instanceof java.util.concurrent.CancellationException ? "CANCELLED" : status);
         if (active != null && !active.isDone()) active.cancel(true);
         // The reservation remains spent even if HTTP settlement is unknown; never expose raw exception chains.
      } finally {
         receipt.put("requestBytes", requestBytes); receipt.put("observedBytes", observedBytes);
         receipt.put("dispatches", dispatches.get()); receipt.put("requestObserved", requestObserved);
         receipt.put("method", "POST"); receipt.put("endpoint", config.endpoint().toString());
         receipt.put("settlement", status.equals("TRANSPORT_FAILURE") ? "UNCERTAIN_SPENT_DO_NOT_REPLAY" : "RESPONSE_OBSERVED");
         receipt.put("status", status); receipt.put("httpStatus", wire.code);
         String raw = wire.text(); receipt.put("wireResponseDigest", Sha256.a(raw));
         receipt.put("wireResponse", config.redactor().apply(raw));
         session.settle(slot, ordinal, receipt);
      }
      if (!"OBSERVED".equals(status)) throw new IllegalStateException("controlled transport failed: " + status
         + " (reserved body bytes=" + requestBytes + ", observed entity bytes=" + observedBytes + ")");
      return response;
   }
   private LlmResponse decode(String source) {
      StringBuilder text = new StringBuilder(); var builder = LlmResponse.builder().model(ControlledEvaluationConfig.MODEL);
      boolean started = false, delta = false, stopped = false;
      int nextIndex = 0, activeIndex = -1;
      for (String line : source.lines().toList()) {
         if (line.isBlank() || line.startsWith(":" ) || line.startsWith("event:")) continue;
         if (!line.startsWith("data:")) throw new IllegalStateException();
         var event = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(line.substring(5).trim()));
         String type = (String) event.get("type");
         if (stopped || type == null || event.containsKey("error")) throw new IllegalStateException();
         switch (type) {
            case "message_start" -> {
               if (started) throw new IllegalStateException(); started = true;
               var message = BehaviorScenarioRunner.object(event.get("message"));
               if (!ControlledEvaluationConfig.MODEL.equals(message.get("model"))
                  || !"message".equals(message.get("type")) || !"assistant".equals(message.get("role"))
                  || !(message.get("id") instanceof String id) || id.isBlank()
                  || !(message.get("content") instanceof List<?> content) || !content.isEmpty()
                  || message.get("stop_reason") != null || message.get("stop_sequence") != null || message.get("refusal") != null)
                  throw new IllegalStateException("unsupported message start");
               var usage = BehaviorScenarioRunner.object(message.get("usage"));
               usage(usage, "input_tokens", 1000000);
               if (usage.containsKey("output_tokens")) usage(usage, "output_tokens", 2048);
               for (String cache : List.of("cache_read_input_tokens", "cache_creation_input_tokens"))
                  if (usage.containsKey(cache)) usage(usage, cache, 1000000);
            }
            case "content_block_start" -> {
               if (!started || delta || activeIndex != -1 || blockIndex(event) != nextIndex)
                  throw new IllegalStateException("invalid content block start");
               var block = BehaviorScenarioRunner.object(event.get("content_block"));
               if (!block.keySet().equals(java.util.Set.of("type", "text")) || !"text".equals(block.get("type"))
                  || !(block.get("text") instanceof String initial)) throw new IllegalStateException("unsupported content block");
               activeIndex = nextIndex;
               // The inherited delta decoder does not append initial text from content_block_start.
               text.append(initial);
            }
            case "content_block_delta" -> {
               if (!started || delta || activeIndex < 0 || blockIndex(event) != activeIndex)
                  throw new IllegalStateException("invalid content block delta");
               var part = BehaviorScenarioRunner.object(event.get("delta"));
               if (!part.keySet().equals(java.util.Set.of("type", "text")) || !"text_delta".equals(part.get("type"))
                  || !(part.get("text") instanceof String)) throw new IllegalStateException("unsupported content delta");
            }
            case "content_block_stop" -> {
               if (!started || delta || activeIndex < 0 || blockIndex(event) != activeIndex)
                  throw new IllegalStateException("invalid content block stop");
               activeIndex = -1; nextIndex++;
            }
            case "message_delta" -> {
               if (!started || delta || activeIndex != -1 || nextIndex == 0)
                  throw new IllegalStateException("message ended with incomplete content");
               var ending = BehaviorScenarioRunner.object(event.get("delta"));
               if (!java.util.Set.of("stop_reason", "stop_sequence").containsAll(ending.keySet())
                  || !"end_turn".equals(ending.get("stop_reason")) || ending.get("stop_sequence") != null)
                  throw new IllegalStateException("unsupported message completion");
               usage(BehaviorScenarioRunner.object(event.get("usage")), "output_tokens", 2048);
               delta = true;
            }
            case "message_stop" -> {
               if (!started || !delta || activeIndex != -1 || nextIndex == 0) throw new IllegalStateException("incomplete message stop");
               stopped = true;
            }
            case "ping" -> { }
            default -> throw new IllegalStateException();
         }
         a(event, text, builder, null); // Existing Anthropic event decoder; no raw chunk logging.
         if (text.length() > 32768) throw new IllegalStateException();
      }
      if (!stopped || text.isEmpty() || text.toString().isBlank()) throw new IllegalStateException();
      return builder.text(text.toString()).build();
   }
   private static int blockIndex(Map<String, Object> event) {
      if (!(event.get("index") instanceof Integer index) || index < 0) throw new IllegalStateException("invalid content block index");
      return index;
   }
   private static void usage(Map<String, Object> usage, String key, int max) {
      Object value = usage.get(key);
      if (!(value instanceof Integer n) || n < 0 || n > max) throw new IllegalStateException();
   }
   static List<Map<String, Object>> hostMessages(List<LlmMessage> messages) {
      List<Map<String, Object>> result = new ArrayList<>();
      for (var message : messages) {
         // Stage's delivering wrapper appends a host-owned image message after request_frame.
         // Its actual bytes are separately bound to the stage image artifact below, never fabricated as a frame.
         if (message.hasImages()) continue;
         Map<String, Object> row = new LinkedHashMap<>(); row.put("role", message.role().getValue()); row.put("text", message.text()); result.add(row);
      }
      return result;
   }
   @Override public void c() { cancelled = true; var future = active; if (future != null) future.cancel(true); }
   @Override public void close() {
      try {
         c(); http.initiateShutdown();
         try { http.awaitShutdown(org.apache.hc.core5.util.TimeValue.ofSeconds(2)); }
         catch (InterruptedException e) { Thread.currentThread().interrupt(); }
         http.close(CloseMode.IMMEDIATE); super.close();
      } finally { logging.getTurboFilterList().remove(quiet); quiet.stop(); }
   }

   private static final class QuietLogs extends ch.qos.logback.classic.turbo.TurboFilter {
      public ch.qos.logback.core.spi.FilterReply decide(org.slf4j.Marker marker, ch.qos.logback.classic.Logger logger,
            ch.qos.logback.classic.Level level, String format, Object[] args, Throwable error) {
         return ch.qos.logback.core.spi.FilterReply.DENY;
      }
   }

   private static final class Wire extends AbstractCharResponseConsumer<Void> {
      private volatile int code;
      private volatile boolean sse;
      private final StringBuilder body = new StringBuilder();
      protected void start(HttpResponse response, ContentType type) { code = response.getCode(); sse = type != null && "text/event-stream".equalsIgnoreCase(type.getMimeType()); }
      protected int capacityIncrement() { return 8192; }
      protected synchronized void data(CharBuffer data, boolean end) throws java.io.IOException {
         if ((long) body.length() + data.remaining() > 131072) throw new java.io.IOException("controlled response byte bound");
         body.append(data);
      }
      synchronized String text() { return body.toString(); }
      protected Void buildResult() { return null; }
      public void failed(Exception failure) { /* Future conveys failure, never log unsafe messages. */ }
      public void releaseResources() { }
   }
}
