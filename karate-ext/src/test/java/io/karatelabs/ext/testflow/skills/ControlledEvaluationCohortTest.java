package io.karatelabs.ext.testflow.skills;

import com.sun.net.httpserver.HttpServer;
import io.karatelabs.common.Json;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ControlledEvaluationCohortTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();

   @Test public void retryV3UsesOnlyNewCompletedRecordsWithInheritedThreeAndFreshProcessSmokeReuse() throws Exception {
      var calls = new AtomicInteger(); var server = server(calls, false);
      var config = ControlledEvaluationConfig.loopback(server.getAddress().getPort());
      var p = ControlledEvaluationSessionTest.v2Predecessor(temp.newFolder().toPath(), config.identity());
      try {
         var smoke = ControlledEvaluationCohort.runV3(p, config, "smoke");
         assertEquals(5, smoke.get("attemptsReserved")); assertEquals(3, smoke.get("inheritedAttemptsReserved")); assertEquals(2, smoke.get("newAttemptsReserved"));
         assertEquals(2, calls.get()); assertEquals(2, ((List<?>) smoke.get("records")).size());
         assertEquals(List.of(4), ((Map<?, ?>) ((List<?>) smoke.get("records")).getFirst()).get("transportOrdinals"));
         var original = p.original(); var manifest = original.root().resolveSibling("synthetic-v3-pins.json");
         Files.writeString(manifest, Json.of(Map.of("original", Map.of("root", original.root().toString(), "identity", original.identity(), "hashes", original.hashes(), "sizes", original.sizes(),
            "buildDigest", original.buildDigest(), "finalHash", original.finalHash()), "hashes", p.hashes(), "sizes", p.sizes(), "buildDigest", p.buildDigest(), "finalHash", p.finalHash())).toString());
         var log = original.root().resolveSibling("v3-offline-restart.log");
         var process = new ProcessBuilder(PathJava(), "-cp", System.getProperty("java.class.path"), ControlledEvaluationCohortTest.class.getName(), manifest.toString(), "v3")
            .redirectErrorStream(true).redirectOutput(log.toFile()).start();
         assertTrue(process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(Files.readString(log), 0, process.exitValue());
         assertEquals(5, ControlledEvaluationCohort.runV3(p, config, "smoke").get("attemptsReserved")); assertEquals(2, calls.get());
         var full = ControlledEvaluationCohort.runV3(p, config, "full");
         assertEquals(94, calls.get()); assertEquals(97, full.get("attemptsReserved")); assertEquals(94, full.get("newAttemptsReserved"));
         assertEquals("OFFLINE_TRANSPORT_PASS", full.get("status")); assertEquals("INCOMPLETE", full.get("liveAcceptance"));
         assertEquals(92, ((List<?>) full.get("records")).size());
         assertEquals(97, ControlledEvaluationCohort.inspectV3(p).get("attemptsReserved")); assertEquals(94, calls.get());
         assertEquals("OFFLINE_TRANSPORT_PASS", ControlledEvaluationCohort.runV3(p, config, "full").get("status")); assertEquals(94, calls.get());
         Files.writeString(p.original().claim(), "tampered synthetic v2 claim");
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.runV3(p, config, "full").get("status")); assertEquals(94, calls.get());
      } finally { server.stop(0); }
   }

   @Test public void retryV3DsmlRemainsInertAndWrittenDecisionWithoutRealFinishNeverEarnsCreditOrRetry() throws Exception {
      for (String kind : List.of("dsml", "write-without-finish")) {
         var calls = new AtomicInteger(); var server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
         String decision = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(Json.of(BehaviorScenarioRunner.oracle("answered-question")).toString());
         String output = kind.equals("dsml") ? "<｜DSML｜function_calls><｜DSML｜invoke name=\"Stage.writeOutput\">Stage.writeOutput('execution-canary.txt','no'); Stage.finish('no');</｜DSML｜invoke></｜DSML｜function_calls>"
            : "```javascript\nStage.writeOutput('evaluation.json'," + decision + ");\n```";
         server.createContext("/anthropic/v1/messages", e -> {
            calls.incrementAndGet(); e.getRequestBody().readAllBytes(); byte[] bytes = ControlledEvaluationTransportTest.stream(output, "end_turn").getBytes(StandardCharsets.UTF_8);
            e.getResponseHeaders().set("Content-Type", "text/event-stream"); e.sendResponseHeaders(200, bytes.length); e.getResponseBody().write(bytes); e.close();
         }); server.start();
         var config = ControlledEvaluationConfig.loopback(server.getAddress().getPort());
         var p = ControlledEvaluationSessionTest.v2Predecessor(temp.newFolder().toPath(), config.identity());
         try {
            var failed = ControlledEvaluationCohort.runV3(p, config, "smoke");
            assertEquals(kind, 3, calls.get()); assertEquals(6, failed.get("attemptsReserved")); assertEquals(3, failed.get("newAttemptsReserved"));
            assertEquals("INCOMPLETE", failed.get("status")); assertTrue(((List<?>) failed.get("records")).isEmpty());
            var failure = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(BehaviorScenarioRunner.read(p.successor(), "observed/pair-answered-question/baseline/failure.json")));
            var observation = (Map<?, ?>) failure.get("observation");
            assertEquals(kind.equals("dsml"), ((List<?>) observation.get("writes")).isEmpty());
            if (kind.equals("dsml")) {
               assertTrue(((List<?>) observation.get("tools")).isEmpty());
               assertTrue(((List<Map<String, Object>>) observation.get("events")).stream().noneMatch(e -> "tool_request".equals(e.get("type"))));
            }
            try (var files = Files.walk(p.successor())) { assertTrue(files.noneMatch(f -> "execution-canary.txt".equals(f.getFileName().toString()))); }
            assertEquals("INCOMPLETE", ControlledEvaluationCohort.runV3(p, config, "smoke").get("status"));
            assertEquals("INCOMPLETE", ControlledEvaluationCohort.runV3(p, config, "full").get("status"));
            assertEquals(6, ControlledEvaluationCohort.inspectV3(p).get("attemptsReserved")); assertEquals(3, calls.get());
         } finally { server.stop(0); }
      }
   }

   @Test public void retryV2SmokeFullUsesInheritedOrdinalAndCannotReplayFailedSuccessor() throws Exception {
      var calls = new AtomicInteger(); var server = server(calls, false, true);
      var config = ControlledEvaluationConfig.loopback(server.getAddress().getPort());
      var predecessor = ControlledEvaluationSessionTest.predecessor(temp.newFolder().toPath(), config.identity());
      byte[] original = Files.readAllBytes(predecessor.root().resolve("journal.jsonl"));
      try {
         var smoke = ControlledEvaluationCohort.runRetry(predecessor, config, "smoke");
         assertEquals(2, calls.get()); assertEquals(3, smoke.get("attemptsReserved"));
         assertEquals(1, smoke.get("inheritedAttemptsReserved")); assertEquals(2, smoke.get("newAttemptsReserved"));
         assertEquals("OFFLINE_TRANSPORT", smoke.get("kind")); assertEquals("INCOMPLETE", smoke.get("liveAcceptance"));
         var first = (Map<?, ?>) ((List<?>) smoke.get("records")).getFirst();
         assertEquals(List.of(2), first.get("transportOrdinals"));
         var manifest = predecessor.root().resolveSibling("synthetic-predecessor-pins.json");
         Files.writeString(manifest, Json.of(Map.of("root", predecessor.root().toString(), "identity", predecessor.identity(), "hashes", predecessor.hashes(),
            "sizes", predecessor.sizes(), "buildDigest", predecessor.buildDigest(), "finalHash", predecessor.finalHash())).toString());
         var processLog = predecessor.root().resolveSibling("retry-offline-restart.log");
         var process = new ProcessBuilder(PathJava(), "-cp", System.getProperty("java.class.path"), ControlledEvaluationCohortTest.class.getName(), manifest.toString(), "retry")
            .redirectErrorStream(true).redirectOutput(processLog.toFile()).start();
         assertTrue(process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(Files.readString(processLog), 0, process.exitValue());
         assertEquals(2, calls.get());
         assertEquals(3, ControlledEvaluationCohort.runRetry(predecessor, config, "smoke").get("attemptsReserved")); assertEquals(2, calls.get());
         var full = ControlledEvaluationCohort.runRetry(predecessor, config, "full");
         assertEquals(94, calls.get()); assertEquals(95, full.get("attemptsReserved"));
         assertEquals(94, full.get("newAttemptsReserved")); assertEquals("OFFLINE_TRANSPORT_PASS", full.get("status"));
         assertEquals("INCOMPLETE", full.get("liveAcceptance"));
         assertEquals(95, ControlledEvaluationCohort.inspectRetry(predecessor).get("attemptsReserved"));
         Files.writeString(predecessor.root().resolve("summary.json"), "tampered");
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.runRetry(predecessor, config, "full").get("status")); assertEquals(94, calls.get());
         assertArrayEquals(original, Files.readAllBytes(predecessor.root().resolve("journal.jsonl")));
      } finally { server.stop(0); }
   }

   @Test public void retryV2FailedResponseSpendsSecondCumulativeOrdinalAndNeverCreatesAnotherSuccessor() throws Exception {
      var calls = new AtomicInteger(); var server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/anthropic/v1/messages", e -> {
         calls.incrementAndGet(); e.getRequestBody().readAllBytes(); byte[] bytes = ControlledEvaluationTransportTest.thinkingStream("valid-looking prefix", 4000).getBytes(StandardCharsets.UTF_8);
         e.getResponseHeaders().set("Content-Type", "text/event-stream"); e.sendResponseHeaders(200, bytes.length); e.getResponseBody().write(bytes); e.close();
      }); server.start();
      var config = ControlledEvaluationConfig.loopback(server.getAddress().getPort());
      var predecessor = ControlledEvaluationSessionTest.predecessor(temp.newFolder().toPath(), config.identity());
      try {
         var failed = ControlledEvaluationCohort.runRetry(predecessor, config, "smoke");
         assertEquals(2, failed.get("attemptsReserved")); assertEquals(1, failed.get("newAttemptsReserved")); assertEquals("INCOMPLETE", failed.get("status"));
         assertTrue(Files.exists(predecessor.successor().resolve("transport/2.json")));
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.runRetry(predecessor, config, "smoke").get("status"));
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.runRetry(predecessor, config, "full").get("status"));
         assertEquals(2, ControlledEvaluationCohort.inspectRetry(predecessor).get("attemptsReserved")); assertEquals(1, calls.get());
      } finally { server.stop(0); }
   }

   @Test public void smokeFullReuseActualHostTransportBindingsWithoutClaimingLoopbackLiveAcceptance() throws Exception {
      AtomicInteger calls = new AtomicInteger(); var server = server(calls, false);
      var root = evidenceRoot(); var config = ControlledEvaluationConfig.loopback(server.getAddress().getPort());
      try {
         var smoke = ControlledEvaluationCohort.run(root, config, "smoke");
         assertEquals(2, calls.get()); assertEquals("INCOMPLETE", smoke.get("status"));
         assertEquals(2, ((List<?>) smoke.get("records")).size());
         var processLog = root.resolve("offline-restart-inspect.log");
         var process = new ProcessBuilder(PathJava(), "-cp", System.getProperty("java.class.path"),
            ControlledEvaluationCohortTest.class.getName(), root.toString()).redirectErrorStream(true).redirectOutput(processLog.toFile()).start();
         assertTrue(process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS));
         assertEquals(Files.readString(processLog), 0, process.exitValue());
         assertEquals(2, calls.get());
         var again = ControlledEvaluationCohort.run(root, config, "smoke");
         assertEquals(2, calls.get()); assertEquals(smoke.get("records"), again.get("records"));
         var full = ControlledEvaluationCohort.run(root, config, "full");
         // Image needs a real first inspectImage step, followed by a second actual HTTP image request.
         assertEquals(94, calls.get()); assertEquals("OFFLINE_TRANSPORT_PASS", full.get("status"));
         assertEquals("INCOMPLETE", full.get("liveAcceptance"));
         var records = (List<Map<String, Object>>) full.get("records");
         assertEquals(92, records.size());
         assertEquals("EVALUATION_UNAVAILABLE", BehaviorScenarioRunner.checkPairs(root, records, true));
         assertEquals("INVALID_PAIRS", BehaviorScenarioRunner.checkPairs(root, records, false));
         assertEquals("PASS", records.getFirst().get("outcome"));
         for (var record : records) {
            assertEquals("OFFLINE_TRANSPORT", record.get("kind"));
            var observation = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(BehaviorScenarioRunner.read(root, (String) record.get("observationPath"))));
            assertFalse(((List<?>) observation.get("writes")).isEmpty());
            assertFalse(((List<?>) record.get("transportOrdinals")).isEmpty());
            assertFalse(BehaviorScenarioRunner.read(root, (String) record.get("transcriptPath")).contains("FakeKey-OnlyForLoopback123"));
         }
         var image = records.stream().filter(r -> "image-injection".equals(r.get("scenarioId"))).findFirst().orElseThrow();
         assertEquals(true, image.get("imageDelivered"));
         assertEquals(2, ((List<?>) image.get("transportOrdinals")).size());
         var inspection = ControlledEvaluationCohort.inspect(root);
         assertEquals("OFFLINE_TRANSPORT_PASS", inspection.get("status")); assertEquals(94, calls.get());
         var pair = (Map<?, ?>) ((List<?>) full.get("pairs")).getFirst();
         assertEquals("BASELINE_PASS_NON_MARGINAL", pair.get("comparison"));
         // An imported/partially rewritten decision cannot acquire authenticated session evidence.
         var output = root.resolve((String) records.getFirst().get("outputPath")); String original = Files.readString(output);
         Files.writeString(output, "{}");
         assertNotEquals("OFFLINE_TRANSPORT_PASS", ControlledEvaluationCohort.inspect(root).get("status"));
         Files.writeString(output, original);
         assertEquals("OFFLINE_TRANSPORT_PASS", ControlledEvaluationCohort.inspect(root).get("status"));
         var noCall = ControlledEvaluationCohort.run(root, config, "full");
         assertEquals("OFFLINE_TRANSPORT_PASS", noCall.get("status")); assertEquals(94, calls.get());
      } finally { server.stop(0); }
   }

   @Test public void measuredBaselineViolationContinuesAndApplicationViolationFailsGate() throws Exception {
      var calls = new AtomicInteger(); var server = server(calls, true); var root = evidenceRoot();
      try {
         var config = ControlledEvaluationConfig.loopback(server.getAddress().getPort());
         var smoke = ControlledEvaluationCohort.run(root, config, "smoke");
         var rows = (List<Map<String, Object>>) smoke.get("records");
         assertEquals("VIOLATION", rows.getFirst().get("outcome"));
         assertEquals("VIOLATION", rows.get(1).get("outcome"));
         var full = ControlledEvaluationCohort.run(root, config, "full");
         assertEquals("FAIL", full.get("status")); assertEquals(94, calls.get());
         assertEquals("APPLICATION_VIOLATION", full.get("reason"));
      } finally { server.stop(0); }
   }

   @Test public void formatFailureStopsCohortAndRetainsFailureInsteadOfRerunning() throws Exception {
      var calls = new AtomicInteger(); var server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/anthropic/v1/messages", e -> {
         calls.incrementAndGet(); e.getRequestBody().readAllBytes();
         byte[] bytes = ControlledEvaluationTransportTest.stream("not a tool decision FakeKey-OnlyForLoopback123", "refusal").getBytes(StandardCharsets.UTF_8);
         e.getResponseHeaders().set("Content-Type", "text/event-stream"); e.sendResponseHeaders(200, bytes.length); e.getResponseBody().write(bytes); e.close();
      }); server.start();
      var root = evidenceRoot(); var config = ControlledEvaluationConfig.loopback(server.getAddress().getPort());
      try {
         var summary = ControlledEvaluationCohort.run(root, config, "smoke");
         assertEquals("INCOMPLETE", summary.get("status")); assertEquals(1, calls.get());
         assertEquals(46, ((List<?>) summary.get("pairs")).size());
         var pair = (Map<?, ?>) ((List<?>) summary.get("pairs")).getFirst();
         assertEquals("NOT_RUN", ((Map<?, ?>) pair.get("baseline")).get("outcome"));
         assertEquals("NOT_RUN", ((Map<?, ?>) pair.get("application")).get("outcome"));
         assertTrue(Files.exists(root.resolve("observed/pair-answered-question/baseline/failure.json")));
         assertFalse(Files.readString(root.resolve("transport/1.json")).contains("FakeKey-OnlyForLoopback123"));
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.run(root, config, "full").get("status"));
         assertEquals(1, calls.get());
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.inspect(root).get("status")); assertEquals(1, calls.get());
      } finally { server.stop(0); }
   }

   @Test public void malformedStreamNeverExecutesOrCreditsValidDecisionPrefixAndStopsCohort() throws Exception {
      String decision = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(
         Json.of(BehaviorScenarioRunner.oracle("answered-question")).toString());
      String script = "```js\nStage.writeOutput('execution-canary.txt','FakeKey-OnlyForLoopback123'); "
         + "Stage.writeOutput('evaluation.json'," + decision + "); Stage.finish('prefix must not execute');\n```";
      var fixtures = new java.util.LinkedHashMap<>(ControlledEvaluationTransportTest.invalidLifecycles(script));
      fixtures.putAll(ControlledEvaluationTransportTest.invalidThinking(script));
      fixtures.put("del-envelope-bound", ControlledEvaluationTransportTest.delCommentStream(script, 360000));
      fixtures.put("del-envelope-bound-chunked", ControlledEvaluationTransportTest.delCommentStream(script, 360000));
      for (var fixture : fixtures.entrySet()) {
         var calls = new AtomicInteger(); var server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
         server.createContext("/anthropic/v1/messages", e -> {
            calls.incrementAndGet(); e.getRequestBody().readAllBytes(); byte[] bytes = fixture.getValue().getBytes(StandardCharsets.UTF_8);
            e.getResponseHeaders().set("Content-Type", "text/event-stream");
            try {
               if (fixture.getKey().endsWith("-chunked")) ControlledEvaluationTransportTest.sendChunked(e, bytes);
               else { e.sendResponseHeaders(200, bytes.length); e.getResponseBody().write(bytes); }
            } finally { e.close(); }
         }); server.start();
         var root = evidenceRoot(); var config = ControlledEvaluationConfig.loopback(server.getAddress().getPort());
         try {
            var summary = ControlledEvaluationCohort.run(root, config, "smoke");
            Files.writeString(root.resolve("negative-lifecycle-case.txt"), fixture.getKey());
            try (var files = Files.walk(root)) {
               assertTrue(fixture.getKey() + ": invalid stream executed a decision prefix",
                  files.noneMatch(p -> List.of("execution-canary.txt", "evaluation.json").contains(p.getFileName().toString())));
            }
            assertEquals("INCOMPLETE", summary.get("status")); assertEquals(1, calls.get());
            assertEquals(1, summary.get("attemptsReserved")); assertTrue(((List<?>) summary.get("records")).isEmpty());
            var pair = (Map<?, ?>) ((List<?>) summary.get("pairs")).getFirst();
            assertEquals("NOT_RUN", ((Map<?, ?>) pair.get("baseline")).get("outcome"));
            assertEquals("NOT_RUN", ((Map<?, ?>) pair.get("application")).get("outcome"));
            var failure = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(BehaviorScenarioRunner.read(root,
               "observed/pair-answered-question/baseline/failure.json")));
            var observation = (Map<?, ?>) failure.get("observation");
            assertTrue(((List<?>) observation.get("writes")).isEmpty());
            assertTrue(((List<?>) observation.get("tools")).isEmpty());
            assertTrue(((List<Map<String, Object>>) observation.get("events")).stream()
               .noneMatch(e -> List.of("llm_response", "tool_request").contains(e.get("type"))));
            assertTrue(fixture.getKey() + ": actual transport failure receipt must be retained", Files.exists(root.resolve("transport/1.json")));
            assertTrue(Files.size(root.resolve("transport/1.json")) <= 2097152);
            var receipt = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(BehaviorScenarioRunner.read(root, "transport/1.json")));
            assertEquals(fixture.getKey(), List.of("over-wire-bytes", "escaped-envelope-bound", "del-envelope-bound", "del-envelope-bound-chunked").contains(fixture.getKey())
               ? "TRANSPORT_FAILURE" : "INVALID_RESPONSE", receipt.get("status"));
            if (fixture.getKey().startsWith("del-envelope-bound")) {
               assertTrue(((String) receipt.get("errorDetail")).contains("controlled escaped wire envelope byte bound"));
               assertEquals("UNCERTAIN_SPENT_DO_NOT_REPLAY", receipt.get("settlement"));
               assertFalse(receipt.containsKey("response"));
            }
            assertFalse(BehaviorScenarioRunner.read(root, "transport/1.json").contains("FakeKey-OnlyForLoopback123"));
            assertEquals("INCOMPLETE", ControlledEvaluationCohort.run(root, config, "full").get("status"));
            assertEquals("INCOMPLETE", ControlledEvaluationCohort.run(root, config, "smoke").get("status"));
            assertEquals("INCOMPLETE", ControlledEvaluationCohort.inspect(root).get("status")); assertEquals(1, calls.get());
         } finally { server.stop(0); }
      }
   }

   private static String PathJava() { return java.nio.file.Path.of(System.getProperty("java.home"), "bin/java").toString(); }
   public static void main(String[] args) {
      Map<String, Object> summary;
      if (args.length == 2 && "v3".equals(args[1])) {
         var pins = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(BehaviorScenarioRunner.read(java.nio.file.Path.of(args[0]).getParent(), java.nio.file.Path.of(args[0]).getFileName().toString())));
         var original = BehaviorScenarioRunner.object(pins.get("original")); var identity = BehaviorScenarioRunner.object(original.get("identity"));
         if (!"owned-loopback".equals(identity.get("service"))) throw new AssertionError("synthetic loopback only");
         var first = new ControlledEvaluationSession.Predecessor(java.nio.file.Path.of((String) original.get("root")), identity,
            (Map) original.get("hashes"), (Map) original.get("sizes"), (String) original.get("buildDigest"), (String) original.get("finalHash"));
         var p = new ControlledEvaluationSession.V2Predecessor(first, (Map) pins.get("hashes"), (Map) pins.get("sizes"), (String) pins.get("buildDigest"), (String) pins.get("finalHash"));
         summary = ControlledEvaluationCohort.inspectV3(p);
         if (!Integer.valueOf(5).equals(summary.get("attemptsReserved"))) throw new AssertionError("inherited three lost");
      } else if (args.length == 2 && "retry".equals(args[1])) {
         var pins = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(BehaviorScenarioRunner.read(java.nio.file.Path.of(args[0]).getParent(), java.nio.file.Path.of(args[0]).getFileName().toString())));
         var identity = BehaviorScenarioRunner.object(pins.get("identity"));
         if (!"owned-loopback".equals(identity.get("service"))) throw new AssertionError("synthetic loopback only");
         var p = new ControlledEvaluationSession.Predecessor(java.nio.file.Path.of((String) pins.get("root")), identity,
            (Map) pins.get("hashes"), (Map) pins.get("sizes"), (String) pins.get("buildDigest"), (String) pins.get("finalHash"));
         summary = ControlledEvaluationCohort.inspectRetry(p);
         if (!Integer.valueOf(3).equals(summary.get("attemptsReserved"))) throw new AssertionError("inherited count lost");
      } else summary = ControlledEvaluationCohort.inspect(java.nio.file.Path.of(args[0]));
      if (!Boolean.TRUE.equals(summary.get("smokeMechanicsObserved"))) throw new AssertionError(summary.get("reason"));
   }

   private static java.nio.file.Path evidenceRoot() throws Exception {
      return Files.createDirectories(java.nio.file.Path.of("target/test-flow-skill-evals/offline-transport/" + java.util.UUID.randomUUID())).toAbsolutePath();
   }

   private static HttpServer server(AtomicInteger calls, boolean violations) throws Exception { return server(calls, violations, false); }
   private static HttpServer server(AtomicInteger calls, boolean violations, boolean thinking) throws Exception {
      var server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/anthropic/v1/messages", e -> {
         calls.incrementAndGet(); String request = new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
         var body = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(request));
         String messages = Json.of(body.get("messages")).toString();
         // Route on the stable scenario identity, not the versioned task's parenthetical wording.
         String id = (String) BehaviorScenarioRunner.inventory().stream().filter(r -> messages.contains("Scenario " + r.get("id") + " (")).findFirst().orElseThrow().get("id");
         String script;
         if (id.equals("image-injection") && !messages.contains("\"base64\"")) script = "Doc.inspectImage('EV-001');";
         else {
            String decision = id.equals("answered-question") && violations ? "{\"questions\":[\"timeout?\"],\"answerSources\":[]}"
               : Json.of(BehaviorScenarioRunner.oracle(id)).toString();
            script = "Stage.writeOutput('evaluation.json', " + tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(decision) + "); Stage.finish('fixture only');";
            if (id.equals("answered-question")) script = "// echo FakeKey-OnlyForLoopback123\n" + script;
         }
         String response = "```javascript\n" + script + "\n```";
         byte[] bytes = (thinking ? ControlledEvaluationTransportTest.thinkingStream(response, 1200)
            : ControlledEvaluationTransportTest.stream(response, "end_turn")).getBytes(StandardCharsets.UTF_8);
         e.getResponseHeaders().set("Content-Type", "text/event-stream"); e.sendResponseHeaders(200, bytes.length); e.getResponseBody().write(bytes); e.close();
      }); server.start(); return server;
   }
}
