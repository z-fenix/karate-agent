package io.karatelabs.ext.testflow.skills;

import com.sun.net.httpserver.HttpServer;
import io.karatelabs.common.Json;
import io.karatelabs.ext.agent.llm.LlmMessage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Actual HTTP/SSE on an owned server, not live model-quality evidence. */
public class ControlledEvaluationTransportTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();
   static String stream(String text, String finish) {
      return "event: message_start\ndata: " + Json.of(Map.of("type", "message_start", "message", Map.of("id", "msg-fixture",
         "model", "deepseek-flash", "usage", Map.of("input_tokens", 17, "cache_read_input_tokens", 2)))) + "\n\n"
         + "event: content_block_delta\ndata: " + Json.of(Map.of("type", "content_block_delta", "delta", Map.of("type", "text_delta", "text", text))) + "\n\n"
         + "event: message_delta\ndata: " + Json.of(Map.of("type", "message_delta", "delta", Map.of("stop_reason", finish), "usage", Map.of("output_tokens", 19))) + "\n\n"
         + "event: message_stop\ndata: {\"type\":\"message_stop\"}\n\n";
   }
   @Test public void actualSseRequestIsReservedObservedAndBoundedWithSelectedSecretRedacted() throws Exception {
      var logger = (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME);
      var logs = new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
      logs.start(); logger.addAppender(logs);
      var root = temp.newFolder().toPath(); AtomicInteger calls = new AtomicInteger();
      var server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/anthropic/v1/messages", exchange -> {
         calls.incrementAndGet();
         assertTrue(Files.readString(root.resolve("journal.jsonl")).contains("RESERVE"));
         assertEquals("POST", exchange.getRequestMethod());
         assertEquals("FakeKey-OnlyForLoopback123", exchange.getRequestHeaders().getFirst("x-api-key"));
         assertEquals("2023-06-01", exchange.getRequestHeaders().getFirst("anthropic-version"));
         var body = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
         assertEquals(2048, body.get("max_tokens")); assertEquals("deepseek-flash", body.get("model")); assertEquals(true, body.get("stream"));
         byte[] response = stream("echo FakeKey-OnlyForLoopback123", "end_turn").getBytes(StandardCharsets.UTF_8);
         exchange.getResponseHeaders().set("Content-Type", "text/event-stream"); exchange.sendResponseHeaders(200, response.length);
         // Split across arbitrary SSE and UTF-8 boundaries.
         for (byte b : response) exchange.getResponseBody().write(b);
         exchange.close();
      });
      server.start();
      try {
         var config = ControlledEvaluationConfig.loopback(server.getAddress().getPort());
         try (var session = ControlledEvaluationSession.open(root, config.identity())) {
            var slot = session.begin("answered-question", "baseline");
            try (var client = new ControlledEvaluationTransport(session, slot, config, 5000)) {
               var response = client.a(List.of(LlmMessage.user("synthetic input 中文")), "synthetic system ‹masked› " + "guidance ".repeat(1024), null);
               assertEquals(17, response.inputTokens()); assertEquals(19, response.outputTokens()); assertEquals(2, response.cacheReadTokens());
               assertEquals("echo FakeKey-OnlyForLoopback123", response.text());
               assertEquals(1, session.attempts());
               var receipt = (Map<?, ?>) session.transport(slot).getFirst().get("receipt");
               assertEquals("OBSERVED", receipt.get("status")); assertEquals("end_turn", receipt.get("finishReason"));
               assertEquals(1, receipt.get("dispatches")); assertEquals(true, receipt.get("requestObserved"));
               assertEquals("POST", receipt.get("method")); assertEquals(config.endpoint().toString(), receipt.get("endpoint"));
               assertEquals(17, receipt.get("inputTokens"));
               assertFalse(Json.of(receipt).toString().contains("FakeKey-OnlyForLoopback123"));
               assertFalse(Files.readString(root.resolve("transport/1.json")).contains("FakeKey-OnlyForLoopback123"));
            }
         }
         assertEquals(1, calls.get());
         assertTrue("third-party HTTP wire/header logging must be suppressed before dispatch",
            logs.list.stream().noneMatch(e -> e.getLoggerName().startsWith("org.apache.hc") || e.getFormattedMessage().contains("FakeKey-OnlyForLoopback123")));
      } finally { server.stop(0); logger.detachAppender(logs); logs.stop(); }
   }

   @Test public void redirectErrorsDisconnectAndInvalidDecisionsNeverRetryOrSettleSuccessful() throws Exception {
      for (String kind : List.of("redirect", "http-error", "disconnect", "empty", "refusal", "truncated", "missing-stop", "unknown", "bad-json", "wrong-model", "missing-usage", "negative-cache", "huge-usage", "oversized", "sse-error")) {
         AtomicInteger calls = new AtomicInteger(), redirected = new AtomicInteger(); var root = temp.newFolder().toPath();
         var server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
         server.createContext("/elsewhere", e -> { redirected.incrementAndGet(); e.sendResponseHeaders(500, -1); e.close(); });
         server.createContext("/anthropic/v1/messages", e -> {
            calls.incrementAndGet(); e.getRequestBody().readAllBytes();
            if (kind.equals("disconnect")) { e.close(); return; }
            if (kind.equals("redirect")) { e.getResponseHeaders().set("Location", "/elsewhere"); e.sendResponseHeaders(307, -1); e.close(); return; }
            String body = switch (kind) {
               case "http-error" -> "{\"error\":\"echo FakeKey-OnlyForLoopback123\"}";
               case "empty" -> stream("", "end_turn");
               case "refusal" -> stream("refused", "refusal");
               case "truncated" -> stream("partial", "max_tokens");
               case "missing-stop" -> stream("partial", "end_turn").replace("data: {\"type\":\"message_stop\"}", "");
               case "unknown" -> stream("answer", "unknown");
               case "bad-json" -> "data: {broken}\n\n";
               case "wrong-model" -> stream("answer", "end_turn").replace("deepseek-flash", "other-model");
               case "missing-usage" -> stream("answer", "end_turn").replace("output_tokens", "missing_tokens");
               case "negative-cache" -> stream("answer", "end_turn").replace("cache_read_input_tokens\":2", "cache_read_input_tokens\":-2");
               case "huge-usage" -> stream("answer", "end_turn").replace("input_tokens\":17", "input_tokens\":2147483647");
               case "oversized" -> stream("x".repeat(140000), "end_turn");
               case "sse-error" -> "data: {\"type\":\"error\",\"error\":{\"message\":\"FakeKey-OnlyForLoopback123\"}}\n\n";
               default -> throw new AssertionError(kind);
            };
            e.getResponseHeaders().set("Content-Type", kind.equals("http-error") ? "application/json" : "text/event-stream");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8); e.sendResponseHeaders(kind.equals("http-error") ? 401 : 200, bytes.length);
            e.getResponseBody().write(bytes); e.close();
         });
         server.start();
         try {
            var config = ControlledEvaluationConfig.loopback(server.getAddress().getPort());
            try (var session = ControlledEvaluationSession.open(root, config.identity())) {
               var slot = session.begin("answered-question", "baseline");
               try (var client = new ControlledEvaluationTransport(session, slot, config, 5000)) {
                  var error = assertThrows(kind, RuntimeException.class, () -> client.a(List.of(LlmMessage.user("fixture")), "fixture", null));
                  assertFalse(error.toString().contains("FakeKey-OnlyForLoopback123"));
                  assertEquals(kind, 1, session.attempts());
                  assertNotEquals("OBSERVED", ((Map<?, ?>) session.transport(slot).getFirst().get("receipt")).get("status"));
                  assertThrows(RuntimeException.class, () -> client.a(List.of(LlmMessage.user("again")), "fixture", null));
               }
            }
            assertEquals(kind, 1, calls.get()); assertEquals(kind, 0, redirected.get());
            assertFalse(Files.readString(root.resolve("transport/1.json")).contains("FakeKey-OnlyForLoopback123"));
         } finally { server.stop(0); }
      }
   }

   @Test public void deadlineRetainsReservationAndFailureWithoutRetry() throws Exception {
      AtomicInteger calls = new AtomicInteger(); var wait = new java.util.concurrent.CountDownLatch(1);
      var server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/anthropic/v1/messages", e -> { calls.incrementAndGet(); try { wait.await(2, java.util.concurrent.TimeUnit.SECONDS); } catch (InterruptedException x) { Thread.currentThread().interrupt(); } finally { e.close(); } });
      server.start();
      var root = temp.newFolder().toPath(); var config = ControlledEvaluationConfig.loopback(server.getAddress().getPort());
      try (var session = ControlledEvaluationSession.open(root, config.identity())) {
         var slot = session.begin("answered-question", "baseline");
         try (var client = new ControlledEvaluationTransport(session, slot, config, 300)) {
            assertThrows(RuntimeException.class, () -> client.a(List.of(LlmMessage.user("fixture")), "fixture", null));
            assertEquals(1, session.attempts());
         }
      } finally { wait.countDown(); server.stop(0); }
      assertTrue(calls.get() <= 1);
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(root, config.identity()));
   }
}
