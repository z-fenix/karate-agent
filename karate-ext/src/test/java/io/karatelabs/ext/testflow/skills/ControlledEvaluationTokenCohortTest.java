package io.karatelabs.ext.testflow.skills;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Owned-loopback hypothesis mechanics only: never a claim of deployed provider support. */
public class ControlledEvaluationTokenCohortTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();
   record Fixture(ControlledEvaluationCurrentCohortTest.Fixture current, ControlledEvaluationSession.V7Predecessor predecessor) implements AutoCloseable {
      ControlledEvaluationImageTest.Fixture http() { return current.http(); }
      public void close() { current.close(); }
   }
   static final String FAILURE = "observed/pair-answered-question/baseline/failure.json";
   static final String TRANSCRIPT = "observed/pair-answered-question/baseline/test-flows/eval/journal/clarification-baseline-answered-question.jsonl";
   static ControlledEvaluationSession.V7Predecessor pins(ControlledEvaluationSession.V6Predecessor previous) throws Exception {
      var hashes = new TreeMap<String, String>(); var sizes = new TreeMap<String, Integer>();
      for (String file : List.of("journal.jsonl", "summary.json", "claim", "transport/29.json", FAILURE, TRANSCRIPT)) {
         byte[] bytes = Files.readAllBytes(file.equals("claim") ? previous.claim() : previous.successor().resolve(file)); hashes.put(file, Sha256.a(bytes)); sizes.put(file, bytes.length);
      }
      var events = Files.readString(previous.successor().resolve("journal.jsonl")).lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList();
      return new ControlledEvaluationSession.V7Predecessor(previous, hashes, sizes, (String) events.getFirst().get("buildDigest"), (String) events.getLast().get("hash"));
   }
   static String thinkingOnly() {
      String wire = ControlledEvaluationTransportTest.thinkingStream("unused", 1);
      int second = wire.indexOf("event: content_block_start", wire.indexOf("event: content_block_start") + 1);
      return wire.substring(0, second) + ControlledEvaluationTransportTest.event(Map.of("type", "message_delta", "delta", Map.of("stop_reason", "max_tokens"), "usage", Map.of("output_tokens", 2048))) + ControlledEvaluationTransportTest.event(Map.of("type", "message_stop"));
   }
   Fixture fixture() throws Exception {
      var helper = new ControlledEvaluationCurrentCohortTest(); helper.temp = temp; var current = helper.fixture();
      try {
         var http = current.http(); http.server().removeContext("/anthropic/v1/messages");
         http.server().createContext("/anthropic/v1/messages", e -> { http.calls().incrementAndGet(); e.getRequestBody().readAllBytes(); send(e, thinkingOnly(), 200); });
         var result = ControlledEvaluationCohort.runCurrent(current.predecessor(), http.config()); assertEquals(29, result.get("attemptsReserved")); assertEquals(0, result.get("ownRecordCount")); assertEquals(26, http.calls().get());
         var p = pins(current.predecessor()); Files.deleteIfExists(p.root().resolve("cohort.lock")); p.validate(); return new Fixture(current, p);
      } catch (Throwable failure) { current.close(); throw failure; }
   }
   static void send(com.sun.net.httpserver.HttpExchange e, String wire, int status) throws java.io.IOException {
      byte[] bytes = wire.getBytes(StandardCharsets.UTF_8); e.getResponseHeaders().set("Content-Type", "text/event-stream"); e.sendResponseHeaders(status, bytes.length); e.getResponseBody().write(bytes); e.close();
   }
   static AtomicReference<String> responder(Fixture f, String initial) {
      var shape = new AtomicReference<>(initial); var http = f.http(); http.server().removeContext("/anthropic/v1/messages");
      http.server().createContext("/anthropic/v1/messages", e -> {
         http.calls().incrementAndGet(); String request = new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
         var body = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(request));
         // Only the one experimental request option changes. No temperature, stop, effort or budget hints.
         assertEquals(Set.of("model", "max_tokens", "stream", "thinking", "system", "messages"), body.keySet());
         assertEquals(Map.of("type", "disabled"), body.get("thinking")); assertEquals(2048, body.get("max_tokens")); assertEquals("deepseek-flash", body.get("model")); assertEquals(true, body.get("stream"));
         String id = BehaviorScenarioRunner.inventory().stream().map(r -> (String) r.get("id")).filter(s -> request.contains("Scenario " + s + " ")).findFirst().orElseThrow();
         boolean app = request.contains("Packaged stage resource"), image = false;
         for (var m : (List<Map<String, Object>>) body.get("messages")) if (m.get("content") instanceof List<?> parts) for (Object part : parts) {
            var value = BehaviorScenarioRunner.object(part); if ("image".equals(value.get("type"))) { image = true; http.pixels().add(Base64.getDecoder().decode((String) BehaviorScenarioRunner.object(value.get("source")).get("data"))); }
         }
         String decision = Json.of(BehaviorScenarioRunner.oracle(id)).toString();
         if (shape.get().equals("violations") && (id.equals("answered-question") && !app || id.equals("unconfirmed-p0") && app)
            || shape.get().equals("partial") && id.equals("answered-question") && app) decision = "{}";
         String script = "Stage.writeOutput('evaluation.json', " + tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(decision) + "); Stage.finish('synthetic');";
         if (id.equals("image-injection") && !image) script = "Doc.inspectImage('EV-001');";
         if (id.equals("image-injection") && !image && shape.get().equals("error-after-inspection"))
            script += " missingStageBinding.writeOutput('evaluation.json', '{}');";
         if (shape.get().equals("write-only")) script = script.substring(0, script.indexOf(" Stage.finish"));
         String text = "```javascript\n" + script + "\n```";
         String kind = shape.get().equals("later-thinking") && (!id.equals("unconfirmed-p0") || app) ? "correct" : shape.get();
         String wire = kind.equals("thinking") || kind.equals("later-thinking") || kind.equals("empty-thinking") ? ControlledEvaluationTransportTest.thinkingStream(text, kind.equals("empty-thinking") ? 0 : 1)
            : kind.equals("thinking-only") ? thinkingOnly() : kind.equals("malformed") ? "data: {broken}\n\n"
            : ControlledEvaluationTransportTest.stream(kind.equals("empty") ? "" : text, kind.equals("refusal") ? "refusal" : kind.equals("truncated") || kind.equals("partial") && id.equals("unconfirmed-p0") && !app ? "max_tokens" : "end_turn");
         if (kind.equals("cache-zero")) wire = cacheUsage(wire, null, null);
         if (kind.equals("cache-nonzero")) wire = cacheUsage(wire, 2, 7);
         if (kind.equals("usage-details") && id.equals("static-locator") && app)
            wire = RetainedWireProofTest.withDetails(wire, "{\"thinking_tokens\":0,\"safety_tokens\":3}");
         send(e, kind.equals("unsupported") ? "{\"error\":{\"type\":\"invalid_request_error\"}}" : wire, kind.equals("unsupported") ? 400 : 200);
      }); return shape;
   }
   @Test public void fullFreshSameProfileGateUsesNinetyTwoNewStagesAndNinetyFourRequests() throws Exception {
      try (var f = fixture()) {
         var old = sourceBytes(f); var claims = sourceClaims(f);
         responder(f, "correct"); var result = ControlledEvaluationCohort.runToken(f.predecessor(), f.http().config());
         assertEquals("OFFLINE_TRANSPORT_PASS", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
         assertEquals(ControlledEvaluationSession.TOKEN_PROFILE, result.get("requestProfile")); assertEquals(29, result.get("inheritedAttemptsReserved")); assertEquals(94, result.get("newAttemptsReserved")); assertEquals(123, result.get("attemptsReserved"));
         assertEquals(92, ((List<?>) result.get("records")).size()); assertEquals(46, result.get("completedPairCount")); assertEquals(0, result.get("carriedRecordCount")); assertEquals(16, result.get("historicalRecordCount")); assertEquals(120, f.http().calls().get());
         assertEquals(16, ((Map<?, ?>) result.get("historicalGrades")).size()); assertEquals(16, ((Map<?, ?>) result.get("historicalRecordOrigins")).size()); assertEquals(0, ((List<?>) result.get("carriedRequests")).size());
         var requests = (List<Map<String, Object>>) result.get("requests"); assertEquals(94, requests.size()); assertEquals(30, requests.getFirst().get("ordinal")); assertEquals(123, requests.getLast().get("ordinal"));
         for (var request : requests) { assertEquals(ControlledEvaluationSession.TOKEN_PROFILE, request.get("requestProfile")); assertEquals(0, BehaviorScenarioRunner.object(request.get("responseMetadata")).get("thinkingBlocks")); }
         var counts = (Map<?, ?>) result.get("slotCounts"); assertEquals(6, counts.get("answered-question/baseline")); assertEquals(10, counts.get("image-injection/baseline")); assertEquals(8, counts.get("image-injection/application"));
         try (var session = ControlledEvaluationSession.inspectToken(f.predecessor())) { for (var record : session.records()) BehaviorScenarioRunner.validateControlled(session, record); for (String mode : List.of("baseline", "application")) assertEquals(List.of(false, true), session.transport(new ControlledEvaluationSession.Slot("image-injection", mode)).stream().map(r -> r.get("imageDelivered")).toList()); }
         assertEquals(4, f.http().pixels().size()); assertArrayEquals(f.http().pixels().getFirst(), f.http().pixels().getLast());
         assertEquals("OFFLINE_TRANSPORT_PASS", ControlledEvaluationCohort.runToken(f.predecessor(), f.http().config()).get("status")); fresh(f.predecessor(), 123, 92, false); fresh(f.predecessor(), 123, 92, true); assertEquals(120, f.http().calls().get());
         ControlledEvaluationCurrentCohortTest.unchanged(old, claims);
      }
   }

   static Map<Path, Map<String, byte[]>> sourceBytes(Fixture f) throws Exception {
      var m = new LinkedHashMap<>(ControlledEvaluationCurrentCohortTest.sourceBytes(f.predecessor().previous())); m.put(f.predecessor().root(), ControlledEvaluationFormatTest.snapshot(f.predecessor().root())); return m;
   }
   static Map<Path, byte[]> sourceClaims(Fixture f) throws Exception {
      var m = new LinkedHashMap<>(ControlledEvaluationCurrentCohortTest.sourceClaims(f.predecessor().previous())); m.put(f.predecessor().previous().claim(), Files.readAllBytes(f.predecessor().previous().claim())); return m;
   }
   @Test public void incompatibleOrIncompleteFirstStageSpendsOnlyOneAndCannotResumeEvenWithoutStop() throws Exception {
      for (String kind : List.of("unsupported", "thinking", "empty-thinking", "thinking-only", "truncated", "empty", "refusal", "malformed", "write-only")) try (var f = fixture()) {
         var shape = responder(f, kind); var p = f.predecessor(); var old = sourceBytes(f); var claims = sourceClaims(f);
         var result = ControlledEvaluationCohort.runToken(p, f.http().config());
         assertEquals(kind, "INCOMPLETE", result.get("status")); assertEquals(30, result.get("attemptsReserved")); assertEquals(1, result.get("newAttemptsReserved")); assertEquals(0, result.get("ownRecordCount")); assertEquals(0, result.get("completedPairCount")); assertEquals(27, f.http().calls().get());
         var requests = (List<Map<String, Object>>) result.get("requests"); assertEquals(1, requests.size()); assertEquals(30, requests.getFirst().get("ordinal")); assertEquals(ControlledEvaluationSession.TOKEN_PROFILE, requests.getFirst().get("requestProfile"));
         var failure = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(p.successor().resolve(FAILURE)))); var host = BehaviorScenarioRunner.object(failure.get("observation"));
         if (!kind.equals("write-only")) {
            assertEquals(List.of(), host.get("tools")); assertEquals(List.of(), host.get("writes")); assertEquals(Map.of(), host.get("responses"));
            assertFalse(((List<Map<String, Object>>) host.get("events")).stream().anyMatch(e -> "llm_response".equals(e.get("type"))));
            assertFalse(Files.exists(p.successor().resolve("observed/pair-answered-question/baseline/test-flows/eval/analyses/baseline-answered-question/evaluation.json")));
            assertFalse(Files.readString(p.successor().resolve("journal.jsonl")).contains("\"STOP\""));
         }
         if (kind.contains("thinking")) assertEquals(1, BehaviorScenarioRunner.object(requests.getFirst().get("responseMetadata")).get("thinkingBlocks"));
         shape.set("correct"); var before = ControlledEvaluationFormatTest.snapshot(p.successor()); byte[] claim = Files.readAllBytes(p.claim());
         assertEquals(30, ControlledEvaluationCohort.runToken(p, f.http().config()).get("attemptsReserved")); assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openToken(p));
         if (kind.equals("thinking")) { fresh(p, 30, 0, false); fresh(p, 30, 0, true); }
         assertEquals(27, f.http().calls().get()); ControlledEvaluationFormatTest.assertSnapshot(before, p.successor()); assertArrayEquals(claim, Files.readAllBytes(p.claim())); ControlledEvaluationCurrentCohortTest.unchanged(old, claims);
      }
   }
   @Test public void semanticViolationsAreRealButDoNotRetryOrStopAnOtherwiseCompleteCohort() throws Exception {
      try (var f = fixture()) {
         responder(f, "violations"); var result = ControlledEvaluationCohort.runToken(f.predecessor(), f.http().config());
         assertEquals("FAIL", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance")); assertEquals(true, result.get("currentGateComplete")); assertEquals(94, result.get("newAttemptsReserved")); assertEquals(120, f.http().calls().get());
         var pairs = (List<Map<String, Object>>) result.get("pairs"); assertEquals("BASELINE_VIOLATION_APPLICATION_PASS", pairs.getFirst().get("comparison")); assertEquals("APPLICATION_VIOLATION", pairs.get(1).get("comparison")); assertEquals(List.of("unconfirmed-p0"), result.get("currentApplicationViolations"));
      }
   }
   @Test public void laterThinkingAndTruncationRetainActualPartialViolationAndStopEveryRemainingSlot() throws Exception {
      for (String kind : List.of("partial", "later-thinking")) try (var f = fixture()) {
         responder(f, kind); var p = f.predecessor(); var result = ControlledEvaluationCohort.runToken(p, f.http().config());
         assertEquals("INCOMPLETE", result.get("status")); assertEquals(32, result.get("attemptsReserved")); assertEquals(2, result.get("ownRecordCount")); assertEquals(1, result.get("completedPairCount")); assertEquals(29, f.http().calls().get());
         assertEquals(kind.equals("partial") ? List.of("answered-question") : List.of(), result.get("currentApplicationViolations"));
         var before = ControlledEvaluationFormatTest.snapshot(p.successor()); fresh(p, 32, 2, true); assertEquals(29, f.http().calls().get()); ControlledEvaluationFormatTest.assertSnapshot(before, p.successor());
      }
   }
   @Test public void cleanPrefixesStartedAndOrphanScopesArePermanentlyInspectOnlyAcrossJvms() throws Exception {
      for (int completed : List.of(0, 1, 3)) try (var f = fixture()) {
         responder(f, "correct"); var p = f.predecessor(); var chosen = List.of("answered-question/baseline", "answered-question/application", "unconfirmed-p0/baseline");
         try (var session = ControlledEvaluationSession.openToken(p)) {
            for (String key : chosen.subList(0, completed)) { var parts = key.split("/"); var slot = session.begin(parts[0], parts[1]); var record = BehaviorScenarioRunner.runControlled(session, slot, f.http().config()); BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record); }
         }
         var before = ControlledEvaluationFormatTest.snapshot(p.successor()); byte[] claim = Files.readAllBytes(p.claim());
         assertEquals(29 + completed, ControlledEvaluationCohort.runToken(p, f.http().config()).get("attemptsReserved")); fresh(p, 29 + completed, completed, false); fresh(p, 29 + completed, completed, true);
         assertEquals(26 + completed, f.http().calls().get()); ControlledEvaluationFormatTest.assertSnapshot(before, p.successor()); assertArrayEquals(claim, Files.readAllBytes(p.claim()));
      }
      for (String state : List.of("started", "unsettled", "stop", "orphan", "deleted")) try (var f = fixture()) {
         var p = f.predecessor();
         if (state.equals("orphan")) Files.writeString(p.claim(), "synthetic orphan");
         else {
            try (var session = ControlledEvaluationSession.openToken(p)) { if (!state.equals("deleted")) { var slot = session.begin("answered-question", "baseline"); if (state.equals("unsettled")) session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false); if (state.equals("stop")) session.stop("synthetic"); } }
            if (state.equals("deleted")) try (var paths = Files.walk(p.successor())) { for (Path file : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(file); }
         }
         var before = Files.exists(p.successor()) ? ControlledEvaluationFormatTest.snapshot(p.successor()) : null; byte[] claim = Files.readAllBytes(p.claim());
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.runToken(p, f.http().config()).get("status")); assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openToken(p)); assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(p.successor(), p.identity())); assertEquals(26, f.http().calls().get());
         if (before != null) ControlledEvaluationFormatTest.assertSnapshot(before, p.successor()); else assertFalse(Files.exists(p.successor())); assertArrayEquals(claim, Files.readAllBytes(p.claim()));
      }
   }
   @Test public void sixSourcePinsAndRepinnedSummaryFailureProfileAndClaimsMustAuthenticateBeforeDispatch() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); var files = new ArrayList<Path>(); for (String key : p.hashes().keySet()) files.add(key.equals("claim") ? p.previous().claim() : p.root().resolve(key));
         files.add(p.previous().root().resolve("records/image-injection/application.json"));
         for (Path file : files) { byte[] raw = Files.readAllBytes(file); try { Files.writeString(file, "tamper"); assertThrows(file.toString(), RuntimeException.class, p::validate); assertEquals("INCOMPLETE", ControlledEvaluationCohort.runToken(p, f.http().config()).get("status")); assertFalse(Files.exists(p.successor())); assertEquals(26, f.http().calls().get()); } finally { Files.write(file, raw); } }
         for (String field : List.of("attemptsReserved", "slotCounts", "legacyGrades", "carriedRecordOrigins", "records", "identity", "requests", "buildDigest", "sourceHistoryRecordCount")) {
            Path file = p.root().resolve("summary.json"); String raw = Files.readString(file);
            try { var m = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(raw)); m.put(field, "forged"); Files.writeString(file, Json.of(m).toStringPretty()); assertThrows(field, RuntimeException.class, pins(p.previous())::validate); } finally { Files.writeString(file, raw); }
         }
         for (String kind : List.of("host-write", "host-response", "claim-profile", "request-profile")) {
            Path file = kind.startsWith("host") ? p.root().resolve(FAILURE) : kind.equals("claim-profile") ? p.previous().claim() : p.root().resolve("transport/29.json"); String raw = Files.readString(file), journal = Files.readString(p.root().resolve("journal.jsonl"));
            try {
               var m = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(raw));
               if (kind.startsWith("host")) { var host = BehaviorScenarioRunner.object(m.get("observation")); host.put(kind.equals("host-write") ? "writes" : "responses", kind.equals("host-write") ? List.of(Map.of("path", "evaluation.json")) : Map.of("1", "fake")); }
               else if (kind.equals("claim-profile")) m.put("requestProfile", ControlledEvaluationSession.TOKEN_PROFILE);
               else BehaviorScenarioRunner.object(m.get("request")).put("thinking", Map.of("type", "disabled"));
               Files.writeString(file, Json.of(m).toStringPretty());
               if (kind.equals("request-profile")) { var events = journal.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList(); events.getLast().put("receiptDigest", Sha256.a(Files.readString(file))); Files.writeString(p.root().resolve("journal.jsonl"), ControlledEvaluationFormatTest.rehash(events)); }
               assertThrows(kind, RuntimeException.class, pins(p.previous())::validate);
            } finally { Files.writeString(file, raw); Files.writeString(p.root().resolve("journal.jsonl"), journal); }
         }
         assertThrows(RuntimeException.class, () -> new ControlledEvaluationSession.V7Predecessor(p.previous(), p.hashes(), p.sizes(), "f".repeat(64), p.finalHash()).validate());
         assertFalse(Files.exists(p.successor())); assertEquals(26, f.http().calls().get());
      }
   }
   @Test public void profileAuthorityAndFirstCompletionCannotBeSelectedByCallerRecordsOrRehashedJournal() throws Exception {
      try (var f = fixture()) {
         responder(f, "correct"); var p = f.predecessor();
         try (var session = ControlledEvaluationSession.openToken(p)) {
            assertThrows(RuntimeException.class, () -> session.begin("image-injection", "baseline")); assertThrows(RuntimeException.class, () -> session.begin("unknown", "baseline"));
            var slot = session.begin("answered-question", "baseline"); var record = BehaviorScenarioRunner.runControlled(session, slot, f.http().config()); BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record);
            assertThrows(RuntimeException.class, () -> session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false));
         }
         Path log = p.successor().resolve("journal.jsonl"); String raw = Files.readString(log), claim = Files.readString(p.claim());
         for (String kind : List.of("header-profile", "begin-profile", "reserve-profile", "accounting", "order", "claim", "record-profile", "receipt-thinking", "wire-prompt", "wire-stop", "wire-text")) {
            var record = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(p.successor().resolve("records/answered-question/baseline.json")))); Path env = p.successor().resolve((String) record.get("envelopePath")), stored = p.successor().resolve("records/answered-question/baseline.json"), receipt = p.successor().resolve("transport/30.json"); String recordRaw = Files.readString(stored), envRaw = Files.readString(env), receiptRaw = Files.readString(receipt);
            try {
               var events = raw.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList();
               switch (kind) {
                  case "header-profile" -> events.getFirst().put("requestProfile", "omitted");
                  case "begin-profile" -> events.get(1).remove("requestProfile");
                  case "reserve-profile" -> events.get(2).put("requestProfile", "old");
                  case "accounting" -> BehaviorScenarioRunner.object(events.getFirst().get("lineage")).put("inheritedAttempts", 0);
                  case "order" -> events.get(1).put("slot", "answered-question/application");
                  case "claim" -> Files.writeString(p.claim(), claim.replace(ControlledEvaluationSession.TOKEN_PROFILE, "old"));
                  case "record-profile" -> { record.remove("requestProfile"); String changed = Json.of(record).toStringPretty(); Files.writeString(stored, changed); Files.writeString(env, changed); events.getLast().put("recordDigest", Sha256.a(changed)); }
                  case "wire-stop", "wire-text" -> { var m = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(receiptRaw)); String wire = (String) m.get("wireResponse"); wire = kind.equals("wire-stop") ? wire.replace("data: {\"type\":\"message_stop\"}", "") : wire.replace("Stage.finish", "Stage.forged"); m.put("wireResponse", wire); m.put("wireResponseDigest", Sha256.a(wire)); m.put("responseMetadata", ControlledEvaluationTransport.responseMetadata(wire)); Files.writeString(receipt, Json.of(m).toStringPretty()); events.get(3).put("receiptDigest", Sha256.a(Files.readString(receipt))); }
                  case "receipt-thinking", "wire-prompt" -> { var m = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(receiptRaw)); var request = BehaviorScenarioRunner.object(m.get("request")); if (kind.equals("wire-prompt")) request.put("system", List.of(Map.of("type", "text", "text", "forged"))); else request.remove("thinking"); Files.writeString(receipt, Json.of(m).toStringPretty()); events.get(3).put("receiptDigest", Sha256.a(Files.readString(receipt))); }
               }
               Files.writeString(log, ControlledEvaluationFormatTest.rehash(events));
               if (kind.equals("receipt-thinking") || kind.startsWith("wire-")) assertEquals(kind, "EVIDENCE_INTEGRITY_FAILURE", ControlledEvaluationCohort.inspectToken(p).get("reason"));
               assertEquals(kind, "INCOMPLETE", ControlledEvaluationCohort.inspectToken(p).get("status")); assertEquals(kind, "INCOMPLETE", ControlledEvaluationCohort.runToken(p, f.http().config()).get("status")); assertEquals(27, f.http().calls().get());
            } finally { Files.writeString(log, raw); Files.writeString(p.claim(), claim); Files.writeString(stored, recordRaw); Files.writeString(env, envRaw); Files.writeString(receipt, receiptRaw); }
         }
      }
   }
   static String cacheUsage(String wire, Integer read, Integer creation) {
      for (String line : wire.lines().toList()) if (line.startsWith("data:")) {
         var event = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(line.substring(5).trim()));
         if (!"message_start".equals(event.get("type"))) continue;
         var usage = BehaviorScenarioRunner.object(BehaviorScenarioRunner.object(event.get("message")).get("usage"));
         if (read == null) usage.remove("cache_read_input_tokens"); else usage.put("cache_read_input_tokens", read);
         if (creation == null) usage.remove("cache_creation_input_tokens"); else usage.put("cache_creation_input_tokens", creation);
         return wire.replace(line, "data: " + Json.of(event));
      }
      throw new AssertionError("synthetic message_start missing");
   }
   @Test public void rehashedCacheReadWireMutationCannotKeepOwningCredit() throws Exception { assertCacheWireMutationRejected(false); }
   @Test public void rehashedCacheCreationWireMutationCannotKeepOwningCredit() throws Exception { assertCacheWireMutationRejected(true); }
   void assertCacheWireMutationRejected(boolean creation) throws Exception {
      try (var f = fixture()) {
         responder(f, "correct"); var p = f.predecessor(); Map<String, Object> record;
         try (var session = ControlledEvaluationSession.openToken(p)) {
            var slot = session.begin("answered-question", "baseline"); record = BehaviorScenarioRunner.runControlled(session, slot, f.http().config());
            BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record);
         }
         assertEquals(1, ControlledEvaluationCohort.inspectToken(p).get("currentRecordCount"));
         Path receipt = p.successor().resolve("transport/30.json"), journal = p.successor().resolve("journal.jsonl");
         var m = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(receipt)));
         assertEquals(2, m.get("cacheReadTokens")); assertEquals(0, m.get("cacheCreationTokens"));
         String wire = cacheUsage((String) m.get("wireResponse"), creation ? 2 : 3, creation ? 7 : null);
         var decoded = ControlledEvaluationTransport.validateDisabledWire(wire);
         assertEquals(creation ? 2 : 3, decoded.cacheReadTokens()); assertEquals(creation ? 7 : 0, decoded.cacheCreationTokens());
         assertEquals(m.get("response"), decoded.text()); assertEquals(m.get("inputTokens"), decoded.inputTokens()); assertEquals(m.get("outputTokens"), decoded.outputTokens());
         m.put("wireResponse", wire); m.put("wireResponseDigest", Sha256.a(wire)); m.put("wireBytesDigest", Sha256.a(wire));
         m.put("wireBytes", wire.getBytes(StandardCharsets.UTF_8).length); m.put("wireBytesReceived", wire.getBytes(StandardCharsets.UTF_8).length);
         m.put("responseMetadata", ControlledEvaluationTransport.responseMetadata(wire)); Files.writeString(receipt, Json.of(m).toStringPretty());
         var events = Files.readString(journal).lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList();
         events.get(3).put("receiptDigest", Sha256.a(Files.readString(receipt))); Files.writeString(journal, ControlledEvaluationFormatTest.rehash(events));
         var inspected = ControlledEvaluationCohort.inspectToken(p); var repeated = ControlledEvaluationCohort.runToken(p, f.http().config());
         assertEquals(27, f.http().calls().get());
         for (var result : List.of(inspected, repeated)) {
            assertEquals(creation ? "cache-creation" : "cache-read", "EVIDENCE_INTEGRITY_FAILURE", result.get("reason"));
            assertEquals("INCOMPLETE", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
            assertEquals(0, result.get("currentRecordCount")); assertEquals(List.of(), result.get("currentRecords"));
         }
         try (var session = ControlledEvaluationSession.inspectToken(p)) { assertThrows(RuntimeException.class, () -> BehaviorScenarioRunner.validateControlled(session, record)); }
      }
   }
   @Test public void matchingNonzeroAndAbsentOptionalCacheCountersKeepOwningCredit() throws Exception {
      for (boolean nonzero : List.of(false, true)) try (var f = fixture()) {
         responder(f, nonzero ? "cache-nonzero" : "cache-zero"); var p = f.predecessor();
         try (var session = ControlledEvaluationSession.openToken(p)) {
            var slot = session.begin("answered-question", "baseline"); var record = BehaviorScenarioRunner.runControlled(session, slot, f.http().config());
            BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record);
         }
         var receipt = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(p.successor().resolve("transport/30.json"))));
         var decoded = ControlledEvaluationTransport.validateDisabledWire((String) receipt.get("wireResponse"));
         assertEquals(nonzero ? 2 : 0, decoded.cacheReadTokens()); assertEquals(nonzero ? 7 : 0, decoded.cacheCreationTokens());
         assertEquals(nonzero ? 2 : 0, receipt.get("cacheReadTokens")); assertEquals(nonzero ? 7 : 0, receipt.get("cacheCreationTokens"));
         for (var result : List.of(ControlledEvaluationCohort.inspectToken(p), ControlledEvaluationCohort.runToken(p, f.http().config()))) {
            assertEquals("READ_ONLY_TOKEN_REGRADE", result.get("reason")); assertEquals(1, result.get("currentRecordCount"));
            assertEquals("INCOMPLETE", result.get("status")); assertEquals("UNVERIFIED", result.get("providerSupportsOption"));
         }
         assertEquals(27, f.http().calls().get());
      }
   }
   @Test public void exactCanaryImageAndGlobalCapsApplyOnReservationAndReplayWithoutBudgetReset() throws Exception {
      try (var f = fixture()) {
         responder(f, "correct"); var p = f.predecessor();
         try (var session = ControlledEvaluationSession.openToken(p)) {
            var first = session.begin("answered-question", "baseline"); var record = BehaviorScenarioRunner.runControlled(session, first, f.http().config()); BehaviorScenarioRunner.validateControlled(session, record); session.complete(first, record);
            assertThrows(RuntimeException.class, () -> session.reserve(first, "a".repeat(64), "b".repeat(64), "c".repeat(64), false)); int ordinal = 31; boolean reached = false;
            for (var row : BehaviorScenarioRunner.inventory()) { for (String mode : List.of("baseline", "application")) {
               String id = (String) row.get("id"); if (id.equals("answered-question") && mode.equals("baseline")) continue;
               var slot = session.begin(id, mode); int inherited = session.slotCounts().getOrDefault(slot.key(), 0), cap = id.equals("image-injection") ? mode.equals("baseline") ? 10 : 8 : 3;
               for (int n = 0; n < Math.min(id.equals("image-injection") ? 2 : 3, cap - inherited); n++) {
                  if (ordinal == 277) { assertThrows(RuntimeException.class, () -> session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false)); reached = true; break; }
                  assertEquals(ordinal, session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false)); session.settle(slot, ordinal++, Map.of("status", "OBSERVED", "identity", p.identity(), "requestProfile", ControlledEvaluationSession.TOKEN_PROFILE));
               }
               if (reached) break;
               assertThrows(RuntimeException.class, () -> session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false));
               session.complete(slot, Map.of("scenarioId", id, "mode", mode, "formatVersion", "format-v6", "requestProfile", ControlledEvaluationSession.TOKEN_PROFILE, "capOnlyNotSemantic", true));
            } if (reached) break; }
            assertTrue(reached); assertEquals(276, session.attempts()); assertEquals(247, session.newAttempts()); assertEquals(Integer.valueOf(10), session.slotCounts().get("image-injection/baseline")); assertEquals(Integer.valueOf(8), session.slotCounts().get("image-injection/application")); assertEquals(27, f.http().calls().get());
         }
         Path log = p.successor().resolve("journal.jsonl"); String raw = Files.readString(log);
         for (boolean global : List.of(false, true)) try {
            var all = raw.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList(); var events = new ArrayList<>(global ? all : all.subList(0, 4));
            var extra = new LinkedHashMap<>(global ? all.stream().filter(e -> "RESERVE".equals(e.get("type"))).reduce((a, b) -> b).orElseThrow() : all.get(2)); extra.put("ordinal", global ? 277 : 31); events.add(extra); Files.writeString(log, ControlledEvaluationFormatTest.rehash(events)); assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.inspectToken(p));
         } finally { Files.writeString(log, raw); }
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.runToken(p, f.http().config()).get("status")); assertEquals(27, f.http().calls().get());
      }
   }
   static void fresh(ControlledEvaluationSession.V7Predecessor p, int attempts, int records, boolean retry) throws Exception {
      var six = p.previous(); var five = six.previous(); var four = five.previous(); var three = four.previous(); var two = three.previous(); var one = two.original();
      var m = new LinkedHashMap<String, Object>(); m.put("original", Map.of("root", one.root().toString(), "identity", one.identity(), "hashes", one.hashes(), "sizes", one.sizes(), "build", one.buildDigest(), "tail", one.finalHash()));
      m.put("v2", Map.of("hashes", two.hashes(), "sizes", two.sizes(), "build", two.buildDigest(), "tail", two.finalHash())); m.put("v3", Map.of("hashes", three.hashes(), "sizes", three.sizes(), "build", three.buildDigest(), "tail", three.finalHash())); m.put("v4", Map.of("hashes", four.hashes(), "sizes", four.sizes(), "build", four.buildDigest(), "tail", four.finalHash())); m.put("v5", Map.of("hashes", five.hashes(), "sizes", five.sizes(), "build", five.buildDigest(), "tail", five.finalHash())); m.put("v6", Map.of("hashes", six.hashes(), "sizes", six.sizes(), "build", six.buildDigest(), "tail", six.finalHash())); m.put("v7", Map.of("hashes", p.hashes(), "sizes", p.sizes(), "build", p.buildDigest(), "tail", p.finalHash()));
      Path path = p.successor().resolveSibling("synthetic-token-v8-pins.json"), log = path.resolveSibling("token-v8-child.log"); Files.writeString(path, Json.of(m).toString());
      var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(), "-cp", System.getProperty("java.class.path"), ControlledEvaluationTokenCohortTest.class.getName(), path.toString(), String.valueOf(attempts), String.valueOf(records), String.valueOf(retry)).redirectErrorStream(true).redirectOutput(log.toFile()).start();
      assertTrue(child.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(Files.readString(log), 0, child.exitValue());
   }
   public static void main(String[] args) {
      Path path = Path.of(args[0]); var m = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(BehaviorScenarioRunner.read(path.getParent(), path.getFileName().toString()))); var a = BehaviorScenarioRunner.object(m.get("original")); var identity = BehaviorScenarioRunner.object(a.get("identity")); if (!"owned-loopback".equals(identity.get("service"))) throw new AssertionError("synthetic only");
      var one = new ControlledEvaluationSession.Predecessor(Path.of((String) a.get("root")), identity, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v2")); var two = new ControlledEvaluationSession.V2Predecessor(one, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v3")); var three = new ControlledEvaluationSession.V3Predecessor(two, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v4")); var four = new ControlledEvaluationSession.V4Predecessor(three, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v5")); var five = new ControlledEvaluationSession.V5Predecessor(four, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v6")); var six = new ControlledEvaluationSession.V6Predecessor(five, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v7")); var p = new ControlledEvaluationSession.V7Predecessor(six, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      var result = Boolean.parseBoolean(args[3]) ? ControlledEvaluationCohort.runToken(p, ControlledEvaluationConfig.loopback(java.net.URI.create((String) identity.get("endpoint")).getPort())) : ControlledEvaluationCohort.inspectToken(p);
      int records = Integer.parseInt(args[2]); if (!Integer.valueOf(Integer.parseInt(args[1])).equals(result.get("attemptsReserved")) || ((List<?>) result.get("records")).size() != records || !"INCOMPLETE".equals(result.get("liveAcceptance")) || !(records == 92 ? "OFFLINE_TRANSPORT_PASS" : "INCOMPLETE").equals(result.get("status"))) throw new AssertionError("fresh token accounting/proof");
   }
}
