package io.karatelabs.ext.testflow.skills;

import io.karatelabs.common.Json;
import io.karatelabs.ext.agent.llm.LlmMessage;
import io.karatelabs.ext.agent.llm.LlmResponse;
import io.karatelabs.ext.agent.llm.providers.AnthropicLlmClient;
import io.karatelabs.ext.common.Sha256;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.apache.hc.client5.http.async.methods.AbstractBinResponseConsumer;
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
      if (timeout <= 0 || timeout > 60000 || !identity(config, session).equals(session.identity()))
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
            if (cancelled) throw new org.apache.hc.core5.http.HttpException("controlled outbound cancellation",
               new java.util.concurrent.CancellationException());
            if (System.nanoTime() >= deadline) throw new org.apache.hc.core5.http.HttpException("controlled outbound deadline",
               new java.util.concurrent.TimeoutException());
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
      if (session.disabledThinking()) body.put("thinking", Map.of("type", "disabled"));
      String request = Json.of(body).toString();
      // Leave room for retained escaped wire and metadata within the unchanged 2MiB receipt ceiling.
      if (Json.of(Map.of("request", body)).toStringPretty().getBytes(StandardCharsets.UTF_8).length > 512 * 1024
         || messages.stream().flatMap(m -> m.parts().stream()).filter(p -> p.isImage()).count() > 64 || request.contains(config.secret())) {
         session.stop("REQUEST_SECURITY_BOUNDARY"); throw new IllegalStateException("controlled request security boundary");
      }
      int ordinal = session.reserve(slot, Sha256.a(request), Sha256.a(config.redactor().apply(system)),
         Sha256.a(config.redactor().apply(Json.of(hostMessages(messages)).toString())), messages.stream().anyMatch(LlmMessage::hasImages));
      reservedOrdinal = ordinal; requestBytes = request.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
      dispatches.set(0); requestObserved = false; observedBytes = 0;
      var wire = new Wire();
      Map<String, Object> receipt = new LinkedHashMap<>();
      receipt.put("ordinal", ordinal); receipt.put("scenarioId", slot.scenario()); receipt.put("mode", slot.mode());
      receipt.put("stageRunId", slot.runId()); receipt.put("identity", session.identity()); receipt.put("requestDigest", Sha256.a(request));
      receipt.put("request", BehaviorScenarioRunner.parse(config.redactor().apply(request)));
      List<Map<String, Object>> images = new ArrayList<>();
      for (var message : messages) for (var part : message.parts()) if (part.isImage()) {
         byte[] bytes = java.util.Base64.getDecoder().decode(part.base64());
         images.add(Map.of("mediaType", part.mediaType(), "sha256", Sha256.a(bytes), "size", bytes.length));
      }
      receipt.put("images", images);
      if (session.disabledThinking()) receipt.put("requestProfile", ControlledEvaluationSession.TOKEN_PROFILE);
      String status = "TRANSPORT_FAILURE";
      LlmResponse response = null;
      String retainedWire = null;
      try {
         var requestBuilder = SimpleRequestBuilder.post(config.endpoint()).setBody(request.getBytes(java.nio.charset.StandardCharsets.UTF_8), ContentType.APPLICATION_JSON)
            .addHeader("x-api-key", config.secret()).addHeader("anthropic-version", "2023-06-01").addHeader("Accept", "text/event-stream");
         // Reservation/proof authentication and receipt preparation consume the same slot deadline.
         // Keep these post-reservation rejections inside the spent-attempt settlement region.
         if (cancelled) throw new java.util.concurrent.CancellationException();
         if (System.nanoTime() >= deadline) throw new java.util.concurrent.TimeoutException();
         active = http.execute(SimpleRequestProducer.create(requestBuilder.build()), wire, null);
         if (cancelled) active.cancel(true);
         long remaining = deadline - System.nanoTime();
         // Even after expiry, surface an already-completed failure rather than relabel unrelated HTTP errors.
         active.get(Math.max(0, remaining), TimeUnit.NANOSECONDS);
         // Cancellation must still win over successful completion when cancel(true) was too late.
         if (cancelled) throw new java.util.concurrent.CancellationException();
         if (System.nanoTime() >= deadline) throw new java.util.concurrent.TimeoutException();
         if (!requestObserved || dispatches.get() != 1) throw new IllegalStateException();
         if (wire.code != 200) { status = "HTTP_ERROR"; throw new IllegalStateException(); }
         status = "INVALID_RESPONSE";
         if (!wire.sse) throw new IllegalStateException();
         String raw = wire.validText();
         response = decode(raw, session.disabledThinking());
         if (session.independentCohort() == IndependentCohort.V23) {
            retainedWire = config.redactor().apply(raw);
            receipt.put("maskedUsageCounters", RetainedWireProof.capture(raw, retainedWire));
         }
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
         Throwable temporal = failure;
         // Only our last outbound interceptor's exact Apache wrapper may expose a temporal cause.
         // Do not search arbitrary cause chains or infer temporal rejection from diagnostic messages.
         if (failure instanceof java.util.concurrent.ExecutionException && failure.getCause() != null
            && failure.getCause().getClass() == org.apache.hc.core5.http.HttpException.class) {
            var outbound = failure.getCause(); var cause = outbound.getCause();
            if (cause != null && cause.getCause() == null
               && (cause.getClass() == java.util.concurrent.TimeoutException.class
                  || cause.getClass() == java.util.concurrent.CancellationException.class)
               && java.util.Arrays.stream(outbound.getStackTrace()).anyMatch(frame ->
                  ControlledEvaluationTransport.class.getName().equals(frame.getClassName()) && frame.getMethodName().startsWith("lambda$new$")))
               temporal = cause;
         }
         receipt.put("errorKind", temporal instanceof java.util.concurrent.TimeoutException ? "DEADLINE"
            : temporal instanceof java.util.concurrent.CancellationException ? "CANCELLED" : status);
         if (active != null && !active.isDone()) active.cancel(true);
         // The reservation remains spent even if HTTP settlement is unknown; never expose raw exception chains.
      } finally {
         receipt.put("requestBytes", requestBytes); receipt.put("observedBytes", observedBytes);
         receipt.put("dispatches", dispatches.get()); receipt.put("requestObserved", requestObserved);
         receipt.put("method", "POST"); receipt.put("endpoint", config.endpoint().toString());
         receipt.put("settlement", status.equals("TRANSPORT_FAILURE") ? "UNCERTAIN_SPENT_DO_NOT_REPLAY" : "RESPONSE_OBSERVED");
         receipt.put("status", status); receipt.put("httpStatus", wire.code);
         receipt.put("wireBytes", wire.size()); receipt.put("wireBytesReceived", wire.received());
         receipt.put("wireLimitBytes", 512 * 1024); receipt.put("wireBytesDigest", wire.digest());
         String raw = wire.text();
         if (session.disabledThinking()) receipt.put("responseMetadata", responseMetadata(raw));
         receipt.put("wireResponseDigest", Sha256.a(raw));
         if (retainedWire == null) retainedWire = config.redactor().apply(raw);
         receipt.put("wireResponse", retainedWire);
         if (session.independentCohort() == IndependentCohort.V23)
            receipt.put("retainedWireResponseDigest", Sha256.a(retainedWire));
         session.settle(slot, ordinal, receipt);
      }
      if (!"OBSERVED".equals(status)) throw new IllegalStateException("controlled transport failed: " + status
         + " (reserved body bytes=" + requestBytes + ", observed entity bytes=" + observedBytes + ")");
      return response;
   }
   private static Map<String, Object> identity(ControlledEvaluationConfig config, ControlledEvaluationSession session) {
      return session.transportIdentity(config.identity());
   }
   /** Non-content counts survive rejection; malformed/absent framing never implies compatibility. */
   static Map<String, Object> responseMetadata(String source) {
      var result = new LinkedHashMap<String, Object>(); int thinking = 0, text = 0, events = 0;
      try {
         for (String line : source.lines().toList()) if (line.startsWith("data:")) {
            if (++events > 8192) throw new IllegalStateException();
            var event = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(line.substring(5).trim()));
            if ("content_block_start".equals(event.get("type"))) {
               Object type = BehaviorScenarioRunner.object(event.get("content_block")).get("type");
               if ("thinking".equals(type)) thinking++; if ("text".equals(type)) text++;
            }
            if ("message_delta".equals(event.get("type"))) {
               Object reason = BehaviorScenarioRunner.object(event.get("delta")).get("stop_reason");
               result.put("stopReason", List.of("end_turn", "max_tokens", "refusal", "tool_use").contains(reason) ? reason : "UNSUPPORTED");
               Object usage = BehaviorScenarioRunner.object(event.get("usage")).get("output_tokens");
               if (usage instanceof Integer n && n >= 0 && n <= 2048) result.put("outputTokens", n);
            }
         }
         result.put("framingParsed", events > 0);
      } catch (RuntimeException malformed) { result.put("framingParsed", false); }
      result.put("thinkingBlocks", thinking); result.put("textBlocks", text); return Map.copyOf(result);
   }
   private LlmResponse decode(String source, boolean disabledThinking) {
      return decode(source, disabledThinking, (event, text, builder) -> a(event, text, builder, null));
   }
   static LlmResponse validateDisabledWire(String source) { return decode(source, true, null); }
   @FunctionalInterface private interface EventDecoder { void accept(Map<String, Object> event, StringBuilder text, LlmResponse.Builder builder); }
   private static LlmResponse decode(String source, boolean disabledThinking, EventDecoder decoder) {
      StringBuilder text = new StringBuilder(); var builder = LlmResponse.builder().model(ControlledEvaluationConfig.MODEL);
      boolean started = false, delta = false, stopped = false;
      int nextIndex = 0, activeIndex = -1, events = 0, thinkingChars = 0, signatureChars = 0;
      String activeType = null; boolean signed = false, sawText = false;
      for (String line : source.lines().toList()) {
         if (line.isBlank() || line.startsWith(":" ) || line.startsWith("event:")) continue;
         if (!line.startsWith("data:") || ++events > 8192) throw new IllegalStateException("unsupported SSE framing/event count");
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
               activeType = (String) block.get("type"); signed = false;
               if ("text".equals(activeType)) {
                  if (!block.keySet().equals(java.util.Set.of("type", "text")) || !(block.get("text") instanceof String initial))
                     throw new IllegalStateException("unsupported text block");
                  sawText = true; text.append(initial);
               } else if ("thinking".equals(activeType)) {
                  if (disabledThinking) throw new IllegalStateException("disabled-thinking profile rejected thinking block");
                  if (sawText || !block.keySet().equals(java.util.Set.of("type", "thinking", "signature"))
                     || !(block.get("thinking") instanceof String thought) || !(block.get("signature") instanceof String signature))
                     throw new IllegalStateException("unsupported thinking block");
                  thinkingChars += thought.length(); signatureChars += signature.length(); signed = !signature.isEmpty();
               } else throw new IllegalStateException("unsupported content block");
               activeIndex = nextIndex;
            }
            case "content_block_delta" -> {
               if (!started || delta || activeIndex < 0 || blockIndex(event) != activeIndex)
                  throw new IllegalStateException("invalid content block delta");
               var part = BehaviorScenarioRunner.object(event.get("delta"));
               String partType = (String) part.get("type");
               if ("text".equals(activeType) && "text_delta".equals(partType)) {
                  if (!part.keySet().equals(java.util.Set.of("type", "text")) || !(part.get("text") instanceof String))
                     throw new IllegalStateException("unsupported text delta");
               } else if ("thinking".equals(activeType) && "thinking_delta".equals(partType) && !signed) {
                  if (!part.keySet().equals(java.util.Set.of("type", "thinking")) || !(part.get("thinking") instanceof String thought))
                     throw new IllegalStateException("unsupported thinking delta");
                  thinkingChars += thought.length();
               } else if ("thinking".equals(activeType) && "signature_delta".equals(partType)) {
                  if (!part.keySet().equals(java.util.Set.of("type", "signature")) || !(part.get("signature") instanceof String signature))
                     throw new IllegalStateException("unsupported signature delta");
                  signatureChars += signature.length(); signed = true;
               } else throw new IllegalStateException("cross-type or unsupported content delta");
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
         // Never send thinking/signature metadata through an executable-text decoder.
         if (!List.of("content_block_start", "content_block_delta", "content_block_stop").contains(type) || "text".equals(activeType)) {
            if (decoder != null) decoder.accept(event, text, builder);
            else { // Constructor/client-free owning-proof replay; the same strict state machine above remains authoritative.
               if ("content_block_delta".equals(type)) text.append(BehaviorScenarioRunner.object(event.get("delta")).get("text"));
               else if ("message_start".equals(type)) {
                  var usage = BehaviorScenarioRunner.object(BehaviorScenarioRunner.object(event.get("message")).get("usage"));
                  builder.inputTokens((Integer) usage.get("input_tokens")).cacheReadTokens((Integer) usage.getOrDefault("cache_read_input_tokens", 0))
                     .cacheCreationTokens((Integer) usage.getOrDefault("cache_creation_input_tokens", 0));
               } else if ("message_delta".equals(type)) builder.outputTokens((Integer) BehaviorScenarioRunner.object(event.get("usage")).get("output_tokens"))
                  .rawFinishReason("end_turn").finishReason(LlmResponse.FinishReason.END_TURN);
            }
         }
         if (text.length() > 32768 || thinkingChars > 32768 || signatureChars > 8192) throw new IllegalStateException("content character bound");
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

   // Parity-tested against StringUtils.formatJsonString / Json.toStringPretty: DEL also needs six bytes.
   // Short C0 escapes and non-ASCII UTF-8 are intentionally overcounted, including replacement diagnostics.
   static int escapedWireByteBound(int b) {
      return b < 32 || b == 127 ? 6 : b >= 128 ? 3 : b == 34 || b == 92 ? 2 : 1;
   }

   private static final class Wire extends AbstractBinResponseConsumer<Void> {
      private volatile int code;
      private volatile boolean sse;
      private final ByteArrayOutputStream body = new ByteArrayOutputStream();
      private int received, escapedBytes = 2;
      protected void start(HttpResponse response, ContentType type) {
         code = response.getCode(); sse = type != null && "text/event-stream".equalsIgnoreCase(type.getMimeType())
            && (type.getCharset() == null || StandardCharsets.UTF_8.equals(type.getCharset()));
      }
      protected int capacityIncrement() { return 8192; }
      protected synchronized void data(ByteBuffer data, boolean end) throws java.io.IOException {
         received += data.remaining();
         if ((long) body.size() + data.remaining() > 512 * 1024) throw new java.io.IOException("controlled UTF-8 wire byte bound");
         var scan = data.duplicate(); int escaped = escapedBytes;
         while (scan.hasRemaining()) {
            int b = scan.get() & 255;
            // Invalid UTF-8 becomes U+FFFD in diagnostic rendering (up to three bytes per input byte).
            escaped += escapedWireByteBound(b);
         }
         if (escaped > 1024 * 1024) throw new java.io.IOException("controlled escaped wire envelope byte bound");
         byte[] bytes = new byte[data.remaining()]; data.get(bytes); body.write(bytes); escapedBytes = escaped;
      }
      synchronized String validText() throws java.nio.charset.CharacterCodingException {
         return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(body.toByteArray())).toString();
      }
      synchronized String text() { return body.toString(StandardCharsets.UTF_8); }
      synchronized int size() { return body.size(); }
      synchronized int received() { return received; }
      synchronized String digest() { return Sha256.a(body.toByteArray()); }
      protected Void buildResult() { return null; }
      public void failed(Exception failure) { /* Future conveys failure, never log unsafe messages. */ }
      public void releaseResources() { }
   }
}
