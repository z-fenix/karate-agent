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
      return messageStart() + blockStart(0, "text") + textDelta(0, text) + blockStop(0) + messageEnd(finish);
   }
   static String event(Map<String, Object> value) {
      return "event: " + value.get("type") + "\ndata: " + Json.of(value) + "\n\n";
   }
   private static String messageStart() {
      var message = new java.util.LinkedHashMap<String, Object>();
      message.put("id", "msg-fixture"); message.put("type", "message"); message.put("role", "assistant");
      message.put("content", List.of()); message.put("model", "deepseek-flash");
      message.put("stop_reason", null); message.put("stop_sequence", null);
      message.put("usage", Map.of("input_tokens", 17, "output_tokens", 0, "cache_read_input_tokens", 2));
      return event(Map.of("type", "message_start", "message", message));
   }
   private static String blockStart(int index, String type) {
      return event(Map.of("type", "content_block_start", "index", index, "content_block", Map.of("type", type, "text", "")));
   }
   private static String textDelta(int index, String text) {
      return event(Map.of("type", "content_block_delta", "index", index, "delta", Map.of("type", "text_delta", "text", text)));
   }
   private static String blockStop(int index) { return event(Map.of("type", "content_block_stop", "index", index)); }
   private static String messageEnd(String finish) {
      return event(Map.of("type", "message_delta", "delta", Map.of("stop_reason", finish), "usage", Map.of("output_tokens", 19)))
         + event(Map.of("type", "message_stop"));
   }
   static String thinkingStart() {
      return event(Map.of("type", "content_block_start", "index", 0,
         "content_block", Map.of("type", "thinking", "thinking", "", "signature", "")));
   }
   static String thinkingDelta(String text) {
      return event(Map.of("type", "content_block_delta", "index", 0, "delta", Map.of("type", "thinking_delta", "thinking", text)));
   }
   static String thinkingStream(String decision, int events) {
      return messageStart() + thinkingStart() + thinkingDelta("synthetic 元数据 ").repeat(events)
         + event(Map.of("type", "content_block_delta", "index", 0, "delta", Map.of("type", "signature_delta", "signature", "synthetic-signature")))
         + blockStop(0) + blockStart(1, "text") + textDelta(1, decision) + blockStop(1) + messageEnd("end_turn");
   }
   static Map<String, String> invalidThinking(String decision) {
      var cases = new java.util.LinkedHashMap<String, String>();
      String valid = thinkingStream(decision, 1);
      cases.put("thinking-only-script", messageStart() + thinkingStart() + thinkingDelta(decision) + blockStop(0) + messageEnd("end_turn"));
      cases.put("text-delta-in-thinking", valid.replace(thinkingDelta("synthetic 元数据 "), textDelta(0, decision)));
      cases.put("thinking-delta-in-text", stream(decision, "end_turn").replace(textDelta(0, decision), thinkingDelta(decision)));
      cases.put("signature-in-text", stream(decision, "end_turn").replace(textDelta(0, decision), event(Map.of("type", "content_block_delta", "index", 0, "delta", Map.of("type", "signature_delta", "signature", decision)))));
      cases.put("thinking-missing-stop", valid.replace(blockStop(0), ""));
      cases.put("thinking-after-signature", valid.replace(blockStop(0), thinkingDelta(decision) + blockStop(0)));
      cases.put("thinking-field-is-text", valid.replace("\"thinking\":\"synthetic 元数据 \"", "\"text\":\"script\""));
      cases.put("nonstring-signature", valid.replace("\"signature\":\"synthetic-signature\"", "\"signature\":17"));
      cases.put("oversized-thinking", thinkingStream(decision, 1).replace("synthetic 元数据 ", "x".repeat(32769)));
      cases.put("oversized-signature", valid.replace("synthetic-signature", "x".repeat(8193)));
      cases.put("too-many-events", messageStart() + event(Map.of("type", "ping")).repeat(8193) + blockStart(0, "text") + textDelta(0, decision) + blockStop(0) + messageEnd("end_turn"));
      cases.put("over-wire-bytes", thinkingStream(decision, 4000));
      cases.put("escaped-envelope-bound", messageStart() + ":" + "\u0001".repeat(180000) + "\n" + blockStart(0, "text") + textDelta(0, decision) + blockStop(0) + messageEnd("end_turn"));
      cases.put("truncated-thinking", valid.replace("end_turn", "max_tokens"));
      return cases;
   }

   static String delCommentStream(String decision, int count) {
      return stream(decision, "end_turn") + ":FakeKey-OnlyForLoopback123" + "\u007f".repeat(count) + "\n";
   }
   static void sendChunked(com.sun.net.httpserver.HttpExchange exchange, byte[] bytes) throws java.io.IOException {
      exchange.sendResponseHeaders(200, 0);
      for (int offset = 0; offset < bytes.length; offset += 509) {
         exchange.getResponseBody().write(bytes, offset, Math.min(509, bytes.length - offset)); exchange.getResponseBody().flush();
      }
   }

   @Test public void escapedWireUpperBoundCoversOwningSerializerControlCharacters() {
      var values = new java.util.ArrayList<String>();
      for (int c = 0; c <= 159; c++) values.add(String.valueOf((char) c));
      values.addAll(List.of(String.valueOf((char) 8232), String.valueOf((char) 8233), "中文", new String(Character.toChars(0x10000)), "\"\\\n\u007f\u0080\u009f"));
      for (String value : values) {
         int actual = io.karatelabs.common.StringUtils.formatJsonString(value).getBytes(StandardCharsets.UTF_8).length;
         int pretty = Json.of(Map.of("value", value)).toStringPretty().getBytes(StandardCharsets.UTF_8).length
            - Json.of(Map.of("value", "")).toStringPretty().getBytes(StandardCharsets.UTF_8).length + 2;
         assertEquals("owning pretty serializer/string formatter parity", actual, pretty);
         int bound = 2;
         for (byte b : value.getBytes(StandardCharsets.UTF_8)) bound += ControlledEvaluationTransport.escapedWireByteBound(b & 255);
         assertTrue("escaped byte bound for U+" + Integer.toHexString(value.charAt(0)) + ": " + bound + " < " + actual, bound >= actual);
      }
      assertEquals(8, io.karatelabs.common.StringUtils.formatJsonString("\u007f").getBytes(StandardCharsets.UTF_8).length);
   }

   @Test public void chunkedDelCommentsHonorExactEscapedWireBoundary() throws Exception {
      String base = delCommentStream("final text only", 0);
      // Only framing LF is conservatively six instead of the owner's two-byte short escape.
      int baseBound = io.karatelabs.common.StringUtils.formatJsonString(base).getBytes(StandardCharsets.UTF_8).length
         + 4 * (int) base.chars().filter(c -> c == '\n').count();
      for (int offset : new int[]{-1, 0, 1}) {
         int space = 1048576 + offset - baseBound;
         String wire = delCommentStream("final text only", space / 6);
         wire = wire.substring(0, wire.length() - 1) + "x".repeat(space % 6) + "\n";
         byte[] bytes = wire.getBytes(StandardCharsets.UTF_8);
         assertTrue(bytes.length < 524288);
         var calls = new AtomicInteger(); var root = temp.newFolder().toPath();
         var server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
         server.createContext("/anthropic/v1/messages", e -> {
            calls.incrementAndGet(); e.getRequestBody().readAllBytes(); e.getResponseHeaders().set("Content-Type", "text/event-stream");
            try { sendChunked(e, bytes); } finally { e.close(); }
         }); server.start();
         var config = ControlledEvaluationConfig.loopback(server.getAddress().getPort());
         try {
            try (var session = ControlledEvaluationSession.open(root, config.identity())) {
               var slot = session.begin("answered-question", "baseline");
               try (var client = new ControlledEvaluationTransport(session, slot, config, 10000)) {
                  if (offset <= 0) assertEquals("final text only", client.a(List.of(LlmMessage.user("fixture")), "fixture", null).text());
                  else assertThrows(RuntimeException.class, () -> client.a(List.of(LlmMessage.user("fixture")), "fixture", null));
                  assertEquals(1, session.attempts());
                  assertTrue(Files.exists(root.resolve("transport/1.json"))); assertTrue(Files.size(root.resolve("transport/1.json")) <= 2097152);
                  var receipt = (Map<?, ?>) session.transport(slot).getFirst().get("receipt");
                  assertEquals(offset <= 0 ? "OBSERVED" : "TRANSPORT_FAILURE", receipt.get("status"));
                  if (offset > 0) {
                     assertTrue(((String) receipt.get("errorDetail")).contains("controlled escaped wire envelope byte bound"));
                     assertFalse(receipt.containsKey("response"));
                     assertThrows(RuntimeException.class, () -> client.a(List.of(LlmMessage.user("again")), "fixture", null));
                  }
                  assertFalse(Files.readString(root.resolve("transport/1.json")).contains("FakeKey-OnlyForLoopback123"));
               }
            }
            assertEquals(1, calls.get()); assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(root, config.identity()));
         } finally { server.stop(0); }
      }
   }

   @Test public void thinkingWireOverheadAboveOldLimitReturnsOnlyFinalText() throws Exception {
      String wire = thinkingStream("final decision only", 1200).replace("\"thinking\":\"\"",
         "\"thinking\":\"Stage.finish('FakeKey-OnlyForLoopback123 must not execute');\"");
      assertTrue(wire.getBytes(StandardCharsets.UTF_8).length > 131072);
      assertTrue(wire.getBytes(StandardCharsets.UTF_8).length < 524288);
      var calls = new AtomicInteger(); var root = temp.newFolder().toPath();
      var server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/anthropic/v1/messages", e -> {
         calls.incrementAndGet(); e.getRequestBody().readAllBytes(); byte[] bytes = wire.getBytes(StandardCharsets.UTF_8);
         e.getResponseHeaders().set("Content-Type", "text/event-stream"); e.sendResponseHeaders(200, bytes.length); e.getResponseBody().write(bytes); e.close();
      }); server.start();
      try {
         var config = ControlledEvaluationConfig.loopback(server.getAddress().getPort());
         try (var session = ControlledEvaluationSession.open(root, config.identity())) {
            var slot = session.begin("answered-question", "baseline");
            try (var client = new ControlledEvaluationTransport(session, slot, config, 5000)) {
               assertEquals("final decision only", client.a(List.of(LlmMessage.user("fixture")), "fixture", null).text());
               var receipt = (Map<?, ?>) session.transport(slot).getFirst().get("receipt");
               assertEquals(wire.getBytes(StandardCharsets.UTF_8).length, receipt.get("wireBytes"));
               assertEquals(receipt.get("wireBytes"), receipt.get("wireBytesReceived"));
               assertEquals(io.karatelabs.ext.common.Sha256.a(wire.getBytes(StandardCharsets.UTF_8)), receipt.get("wireBytesDigest"));
               assertEquals("OBSERVED", receipt.get("status"));
               assertTrue(Files.size(root.resolve("transport/1.json")) <= 2097152);
               assertFalse(Files.readString(root.resolve("transport/1.json")).contains("FakeKey-OnlyForLoopback123"));
            }
         }
         assertEquals(1, calls.get());
      } finally { server.stop(0); }
   }

   /** All carry usable decision text; malformed tails must prevent handing ANY prefix to the stage. */
   static Map<String, String> invalidLifecycles(String decision) {
      Map<String, String> cases = new java.util.LinkedHashMap<>();
      String start = messageStart(), block = blockStart(0, "text"), text = textDelta(0, decision), stop = blockStop(0), end = messageEnd("end_turn");
      cases.put("missing-block-start", start + text + end);
      cases.put("missing-block-stop", start + block + text + end);
      cases.put("delta-index-mismatch", start + block + textDelta(1, decision) + stop + end);
      cases.put("stop-index-mismatch", start + block + text + blockStop(1) + end);
      cases.put("reused-index", start + block + text + stop + block + text + stop + end);
      cases.put("skipped-index", start + blockStart(1, "text") + textDelta(1, decision) + blockStop(1) + end);
      cases.put("negative-index", start + blockStart(-1, "text") + textDelta(-1, decision) + blockStop(-1) + end);
      cases.put("noninteger-index", (start + block + text + stop + end).replace("\"index\":0", "\"index\":\"0\""));
      cases.put("delta-after-stop", start + block + text + stop + text + end);
      cases.put("duplicate-stop", start + block + text + stop + stop + end);
      cases.put("overlapping-blocks", start + block + blockStart(1, "text") + text + stop + end);
      cases.put("unsupported-initial-block", start + blockStart(0, "tool_use") + text + stop + end);
      cases.put("unsupported-delta-after-script", start + block + text
         + event(Map.of("type", "content_block_delta", "index", 0, "delta", Map.of("type", "input_json_delta", "partial_json", "FakeKey-OnlyForLoopback123"))) + stop + end);
      cases.put("unsupported-block-after-script", start + block + text + stop + blockStart(1, "tool_use") + blockStop(1) + end);
      cases.put("refusal-block-after-script", start + block + text + stop + blockStart(1, "refusal") + blockStop(1) + end);
      cases.put("open-tail-after-script", start + block + text + stop + blockStart(1, "text") + textDelta(1, "FakeKey-OnlyForLoopback123") + end);
      cases.put("unknown-event-after-script", start + block + text + stop + event(Map.of("type", "unknown_content")) + end);
      cases.put("missing-text-field", start + block + text + event(Map.of("type", "content_block_delta", "index", 0, "delta", Map.of("type", "text_delta"))) + stop + end);
      cases.put("missing-start-text", start + event(Map.of("type", "content_block_start", "index", 0, "content_block", Map.of("type", "text"))) + text + stop + end);
      cases.put("nonstream-initial-content", (start + block + text + stop + end).replace("\"content\":[]", "\"content\":[{\"type\":\"refusal\"}]"));
      cases.put("wrong-message-role", (start + block + text + stop + end).replace("\"role\":\"assistant\"", "\"role\":\"user\""));
      cases.put("wrong-message-type", (start + block + text + stop + end).replace("\"type\":\"message\"", "\"type\":\"unknown\""));
      cases.put("missing-message-start", block + text + stop + end);
      cases.put("missing-message-stop", (start + block + text + stop + end).replace(event(Map.of("type", "message_stop")), ""));
      cases.put("duplicate-message-start", start + block + text + stop + start + end);
      cases.put("content-after-message-delta", start + block + text + stop + end.replace(event(Map.of("type", "message_stop")), blockStart(1, "text") + blockStop(1) + event(Map.of("type", "message_stop"))));
      return cases;
   }

   @Test public void malformedContentLifecyclesCannotReturnAnyUsablePrefixOrReplayReservation() throws Exception {
      for (var fixture : invalidLifecycles("```js\nStage.writeOutput('evaluation.json','{}'); Stage.finish('FakeKey-OnlyForLoopback123');\n```").entrySet()) {
         var calls = new AtomicInteger(); var root = temp.newFolder().toPath();
         var server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
         server.createContext("/anthropic/v1/messages", e -> {
            calls.incrementAndGet(); e.getRequestBody().readAllBytes(); byte[] bytes = fixture.getValue().getBytes(StandardCharsets.UTF_8);
            e.getResponseHeaders().set("Content-Type", "text/event-stream"); e.sendResponseHeaders(200, bytes.length); e.getResponseBody().write(bytes); e.close();
         }); server.start();
         var config = ControlledEvaluationConfig.loopback(server.getAddress().getPort());
         try {
            try (var session = ControlledEvaluationSession.open(root, config.identity())) {
               var slot = session.begin("answered-question", "baseline");
               try (var client = new ControlledEvaluationTransport(session, slot, config, 5000)) {
                  var failure = assertThrows(fixture.getKey(), RuntimeException.class,
                     () -> client.a(List.of(LlmMessage.user("fixture")), "fixture", null));
                  assertFalse(failure.toString().contains("FakeKey-OnlyForLoopback123"));
                  assertEquals(1, session.attempts());
                  var receipt = (Map<?, ?>) session.transport(slot).getFirst().get("receipt");
                  assertEquals("INVALID_RESPONSE", receipt.get("status"));
                  assertFalse(receipt.containsKey("response"));
                  assertFalse(Files.readString(root.resolve("transport/1.json")).contains("FakeKey-OnlyForLoopback123"));
                  assertThrows(RuntimeException.class, () -> client.a(List.of(LlmMessage.user("again")), "fixture", null));
               }
            }
            assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(root, config.identity()));
            assertEquals(fixture.getKey(), 1, calls.get());
         } finally { server.stop(0); }
      }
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
         String valid = messageStart() + event(Map.of("type", "content_block_start", "index", 0,
            "content_block", Map.of("type", "text", "text", "first "))) + textDelta(0, "second ") + blockStop(0)
            + blockStart(1, "text") + textDelta(1, "echo FakeKey-OnlyForLoopback123") + blockStop(1) + messageEnd("end_turn");
         byte[] response = valid.getBytes(StandardCharsets.UTF_8);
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
               assertEquals("first second echo FakeKey-OnlyForLoopback123", response.text());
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
