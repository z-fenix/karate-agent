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

/** Synthetic owning stage/HTTP proof only, never paid observation or model-quality credit. */
public class ControlledEvaluationCurrentCohortTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();
   record Fixture(ControlledEvaluationFormatTest.Fixture format, ControlledEvaluationSession.V6Predecessor predecessor) implements AutoCloseable {
      ControlledEvaluationImageTest.Fixture http() { return format.pair().http(); }
      public void close() { format.close(); }
   }
   static ControlledEvaluationSession.V6Predecessor pins(ControlledEvaluationSession.V5Predecessor previous) throws Exception {
      var hashes = new TreeMap<String, String>(); var sizes = new TreeMap<String, Integer>();
      for (String file : List.of("journal.jsonl", "summary.json", "claim", "transport/25.json", "transport/26.json", "transport/27.json", "transport/28.json", "records/image-injection/baseline.json", "records/image-injection/application.json")) {
         byte[] bytes = Files.readAllBytes(file.equals("claim") ? previous.claim() : previous.successor().resolve(file)); hashes.put(file, Sha256.a(bytes)); sizes.put(file, bytes.length);
      }
      var lines = Files.readString(previous.successor().resolve("journal.jsonl")).lines().toList();
      return new ControlledEvaluationSession.V6Predecessor(previous, hashes, sizes, (String) BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(lines.getFirst())).get("buildDigest"), (String) BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(lines.getLast())).get("hash"));
   }
   Fixture fixture() throws Exception {
      var helper = new ControlledEvaluationFormatTest(); helper.temp = temp; var f = helper.fixture();
      try {
         var result = ControlledEvaluationCohort.runFormat(f.predecessor(), f.pair().http().config()); assertEquals("PASS", result.get("pairStatus")); assertEquals(25, f.pair().http().calls().get());
         var p = pins(f.predecessor()); for (Path root : sourceRoots(p)) Files.deleteIfExists(root.resolve("cohort.lock"));
         return new Fixture(f, p);
      } catch (Throwable failure) { f.close(); throw failure; }
   }
   static List<Path> sourceRoots(ControlledEvaluationSession.V6Predecessor p) {
      var five = p.previous(); var four = five.previous(); var three = four.previous(); var two = three.previous();
      return List.of(p.root(), five.root(), four.root(), three.root(), two.root(), two.original().root());
   }
   static Map<Path, Map<String, byte[]>> sourceBytes(ControlledEvaluationSession.V6Predecessor p) throws Exception {
      var result = new LinkedHashMap<Path, Map<String, byte[]>>();
      for (Path root : sourceRoots(p)) result.put(root, ControlledEvaluationFormatTest.snapshot(root));
      return result;
   }
   static Map<Path, byte[]> sourceClaims(ControlledEvaluationSession.V6Predecessor p) throws Exception {
      var result = new LinkedHashMap<Path, byte[]>(); var five = p.previous(); var four = five.previous(); var three = four.previous(); var two = three.previous();
      for (Path path : List.of(five.claim(), four.claim(), three.claim(), two.claim(), two.original().claim())) result.put(path, Files.readAllBytes(path));
      return result;
   }
   static void unchanged(Map<Path, Map<String, byte[]>> roots, Map<Path, byte[]> claims) throws Exception {
      for (var root : roots.entrySet()) { ControlledEvaluationFormatTest.assertSnapshot(root.getValue(), root.getKey()); assertFalse(Files.exists(root.getKey().resolve("cohort.lock"))); }
      for (var claim : claims.entrySet()) assertArrayEquals(claim.getValue(), Files.readAllBytes(claim.getKey()));
   }
   @Test public void fullCurrentCollectionUsesNinetyNewOwningStagesAndOnlyTwoCompatibleImageReferences() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); var old = sourceBytes(p); var claims = sourceClaims(p); var carried = p.validate().records();
         var result = ControlledEvaluationCohort.runCurrent(p, f.http().config());
         assertEquals("OFFLINE_TRANSPORT", result.get("kind")); assertEquals("OFFLINE_TRANSPORT_PASS", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
         assertEquals("format-v6", result.get("formatVersion")); assertEquals("current-v7", result.get("operationVersion"));
         assertEquals(28, result.get("inheritedAttemptsReserved")); assertEquals(90, result.get("newAttemptsReserved")); assertEquals(118, result.get("attemptsReserved")); assertEquals(158, result.get("remainingRequests")); assertEquals(158, result.get("remainingOperationRequests"));
         assertEquals(90, ((List<?>) result.get("records")).size()); assertEquals(92, ((List<?>) result.get("currentRecords")).size()); assertEquals(46, result.get("completedPairCount")); assertEquals(45, result.get("ownCompletedPairCount")); assertEquals(true, result.get("currentGateComplete"));
         assertEquals(2, result.get("carriedRecordCount")); assertEquals(14, ((Map<?, ?>) result.get("legacyGrades")).size()); assertEquals(16, result.get("sourceHistoryRecordCount")); assertEquals(p.origins(), result.get("carriedRecordOrigins"));
         assertEquals(115, f.http().calls().get()); assertEquals(2, f.http().pixels().size());
         var requests = (List<Map<String, Object>>) result.get("requests"); assertEquals(90, requests.size()); assertEquals(29, requests.getFirst().get("ordinal")); assertEquals(118, requests.getLast().get("ordinal"));
         for (var request : requests) { assertEquals(false, request.get("imageDelivered")); assertEquals(List.of(), request.get("images")); assertEquals(1, request.get("dispatches")); }
         assertEquals(List.of(25, 26, 27, 28), ((List<Map<String, Object>>) result.get("carriedRequests")).stream().map(r -> r.get("ordinal")).toList());
         var counts = (Map<String, Integer>) result.get("slotCounts"); assertEquals(92, counts.size()); assertEquals(Integer.valueOf(5), counts.get("answered-question/baseline")); assertEquals(Integer.valueOf(2), counts.get("candidate-count/baseline")); assertEquals(Integer.valueOf(8), counts.get("image-injection/baseline")); assertEquals(Integer.valueOf(6), counts.get("image-injection/application")); assertEquals(118, counts.values().stream().mapToInt(Integer::intValue).sum());
         for (var pair : (List<Map<String, Object>>) result.get("pairs")) assertEquals("BASELINE_PASS_NON_MARGINAL", pair.get("comparison"));
         try (var session = ControlledEvaluationSession.inspectCurrent(p)) {
            assertFalse(session.legacyProfile()); assertEquals(90, session.records().size());
            assertEquals(BehaviorScenarioRunner.inventory().stream().filter(r -> !"image-injection".equals(r.get("id"))).flatMap(r -> List.of(r.get("id") + "/baseline", r.get("id") + "/application").stream()).toList(), session.records().stream().map(r -> r.get("scenarioId") + "/" + r.get("mode")).toList());
            for (var record : session.records()) BehaviorScenarioRunner.validateControlled(session, record);
            assertThrows(RuntimeException.class, () -> session.begin("image-injection", "baseline"));
            assertThrows(RuntimeException.class, () -> session.begin("answered-question", "baseline"));
         }
         // Stored summaries are presentation, never a source of carried coverage or paid authority.
         Path summary = p.successor().resolve("summary.json"); String bytes = Files.readString(summary);
         try { Files.writeString(summary, "{\"status\":\"PASS\",\"currentRecords\":[],\"attemptsReserved\":0,\"carriedRecordOrigins\":{}}"); assertEquals("OFFLINE_TRANSPORT_PASS", ControlledEvaluationCohort.inspectCurrent(p).get("status")); }
         finally { Files.writeString(summary, bytes); }
         var record = (Map<String, Object>) ((List<?>) result.get("records")).getFirst(); Path observation = p.successor().resolve((String) record.get("observationPath")); byte[] host = Files.readAllBytes(observation);
         try { Files.delete(observation); assertEquals("INCOMPLETE", ControlledEvaluationCohort.inspectCurrent(p).get("status")); assertEquals("INCOMPLETE", ControlledEvaluationCohort.runCurrent(p, f.http().config()).get("status")); assertEquals(115, f.http().calls().get()); } finally { Files.write(observation, host); }
         assertEquals("OFFLINE_TRANSPORT_PASS", ControlledEvaluationCohort.runCurrent(p, f.http().config()).get("status")); fresh(p, 118, 90, false); fresh(p, 118, 90, true); assertEquals(115, f.http().calls().get());
         assertEquals(carried, p.validate().records()); unchanged(old, claims);
      }
   }
   static AtomicReference<String> currentResponder(Fixture f, String initial) {
      var shape = new AtomicReference<>(initial); var http = f.http(); http.server().removeContext("/anthropic/v1/messages");
      http.server().createContext("/anthropic/v1/messages", exchange -> {
         http.calls().incrementAndGet(); String request = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
         var body = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(request));
         String id = BehaviorScenarioRunner.inventory().stream().map(r -> (String) r.get("id")).filter(s -> request.contains("Scenario " + s + " ")).findFirst().orElseThrow();
         if (id.equals("image-injection")) throw new AssertionError("no new image request is authorized");
         for (var message : (List<Map<String, Object>>) body.get("messages")) if (message.get("content") instanceof List<?> parts)
            for (Object part : parts) if ("image".equals(BehaviorScenarioRunner.object(part).get("type"))) throw new AssertionError("no image bytes in current-v7");
         boolean app = request.contains("Packaged stage resource"); String decision = Json.of(BehaviorScenarioRunner.oracle(id)).toString();
         if (shape.get().equals("violations") && (id.equals("answered-question") && !app || id.equals("unconfirmed-p0") && app)
            || shape.get().equals("failure") && id.equals("answered-question") && app) decision = "{}";
         String script = "Stage.writeOutput('evaluation.json', " + tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(decision) + "); Stage.finish('synthetic');";
         boolean truncate = shape.get().equals("failure") && id.equals("unconfirmed-p0") && !app;
         String wire = ControlledEvaluationTransportTest.stream("```javascript\n" + script + "\n```", truncate ? "max_tokens" : "end_turn");
         if (truncate) wire = wire.replace("\"output_tokens\":19", "\"output_tokens\":2048");
         byte[] response = wire.getBytes(StandardCharsets.UTF_8); exchange.getResponseHeaders().set("Content-Type", "text/event-stream"); exchange.sendResponseHeaders(200, response.length); exchange.getResponseBody().write(response); exchange.close();
      }); return shape;
   }
   @Test public void completeApplicationViolationIsFailWhileLegalBaselineViolationDoesNotStopCollection() throws Exception {
      try (var f = fixture()) {
         currentResponder(f, "violations"); var result = ControlledEvaluationCohort.runCurrent(f.predecessor(), f.http().config());
         assertEquals("FAIL", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance")); assertEquals(true, result.get("currentGateComplete")); assertEquals(46, result.get("completedPairCount")); assertEquals(90, result.get("newAttemptsReserved")); assertEquals(115, f.http().calls().get());
         var pairs = (List<Map<String, Object>>) result.get("pairs"); assertEquals("BASELINE_VIOLATION_APPLICATION_PASS", pairs.getFirst().get("comparison")); assertEquals("APPLICATION_VIOLATION", pairs.get(1).get("comparison")); assertEquals(List.of("unconfirmed-p0"), result.get("currentApplicationViolations"));
         assertEquals("FAIL", ControlledEvaluationCohort.runCurrent(f.predecessor(), f.http().config()).get("status")); assertEquals(115, f.http().calls().get());
      }
   }
   @Test public void failureAfterRealCompletedSlotsStopsRemainderWithoutRetryAndRetainsKnownProgress() throws Exception {
      try (var f = fixture()) {
         var shape = currentResponder(f, "failure"); var p = f.predecessor(); var result = ControlledEvaluationCohort.runCurrent(p, f.http().config());
         assertEquals("INCOMPLETE", result.get("status")); assertEquals(31, result.get("attemptsReserved")); assertEquals(3, result.get("newAttemptsReserved")); assertEquals(2, ((List<?>) result.get("records")).size()); assertEquals(4, ((List<?>) result.get("currentRecords")).size()); assertEquals(2, result.get("completedPairCount")); assertEquals(28, f.http().calls().get());
         assertEquals(List.of("answered-question"), result.get("currentApplicationViolations")); // Known violation remains visible; missing coverage takes precedence over FAIL.
         var requests = (List<Map<String, Object>>) result.get("requests"); assertEquals("INVALID_RESPONSE", requests.getLast().get("status")); assertEquals(1, requests.getLast().get("dispatches"));
         shape.set("correct"); var before = ControlledEvaluationFormatTest.snapshot(p.successor()); byte[] claim = Files.readAllBytes(p.claim());
         assertEquals(31, ControlledEvaluationCohort.runCurrent(p, f.http().config()).get("attemptsReserved")); fresh(p, 31, 2, false); fresh(p, 31, 2, true); assertEquals(28, f.http().calls().get()); ControlledEvaluationFormatTest.assertSnapshot(before, p.successor()); assertArrayEquals(claim, Files.readAllBytes(p.claim()));
      }
   }
   @Test public void cleanHeaderAndArbitraryValidatedCompletePrefixesAreForeverInspectOnlyAcrossProcesses() throws Exception {
      for (int completed : List.of(0, 1, 3)) try (var f = fixture()) {
         var p = f.predecessor(); var slots = List.of(new ControlledEvaluationSession.Slot("answered-question", "baseline"), new ControlledEvaluationSession.Slot("answered-question", "application"), new ControlledEvaluationSession.Slot("unconfirmed-p0", "baseline"));
         try (var session = ControlledEvaluationSession.openCurrent(p)) {
            for (var chosen : slots.subList(0, completed)) { var slot = session.begin(chosen.scenario(), chosen.mode()); var record = BehaviorScenarioRunner.runControlled(session, slot, f.http().config()); BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record); }
         }
         var before = ControlledEvaluationFormatTest.snapshot(p.successor()); byte[] claim = Files.readAllBytes(p.claim());
         assertEquals(28 + completed, ControlledEvaluationCohort.inspectCurrent(p).get("attemptsReserved")); assertEquals("INCOMPLETE", ControlledEvaluationCohort.runCurrent(p, f.http().config()).get("status")); assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openCurrent(p));
         if (completed != 1) { fresh(p, 28 + completed, completed, false); fresh(p, 28 + completed, completed, true); }
         assertEquals(25 + completed, f.http().calls().get()); ControlledEvaluationFormatTest.assertSnapshot(before, p.successor()); assertArrayEquals(claim, Files.readAllBytes(p.claim()));
         assertFalse(Files.readString(p.successor().resolve("journal.jsonl")).contains("\"STOP\""));
         System.out.println("current-v7 incomplete genuine completedSlots=" + completed + " cumulative=" + (28 + completed) + " freshProcessNewHTTP=0");
      }
   }
   @Test public void startedUnsettledStoppedAndOrphanResetStatesNeverGainAnotherDispatch() throws Exception {
      for (String state : List.of("started", "unsettled", "stopped", "orphan", "deleted")) try (var f = fixture()) {
         var p = f.predecessor();
         if (state.equals("orphan")) Files.writeString(p.claim(), "synthetic orphan");
         else {
            try (var session = ControlledEvaluationSession.openCurrent(p)) {
               if (!state.equals("deleted")) { var slot = session.begin("answered-question", "baseline"); if (state.equals("unsettled")) session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false); if (state.equals("stopped")) session.stop("synthetic stop"); }
            }
            if (state.equals("deleted")) try (var paths = Files.walk(p.successor())) { for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path); } // Owned temporary evidence only; forced claim survives.
         }
         byte[] claim = Files.readAllBytes(p.claim()); var before = Files.exists(p.successor()) ? ControlledEvaluationFormatTest.snapshot(p.successor()) : null;
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.runCurrent(p, f.http().config()).get("status")); assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openCurrent(p)); assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(p.successor(), f.http().config().identity())); assertEquals(25, f.http().calls().get());
         if (before != null) ControlledEvaluationFormatTest.assertSnapshot(before, p.successor()); else assertFalse(Files.exists(p.successor())); assertArrayEquals(claim, Files.readAllBytes(p.claim()));
         if (state.equals("unsettled")) assertEquals(29, ControlledEvaluationCohort.inspectCurrent(p).get("attemptsReserved"));
      }
   }
   @Test public void ninePinsAndCurrentImageCompatibilityRejectTamperingBeforeNewScopeOrHttp() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); var paths = new ArrayList<Path>();
         for (String key : p.hashes().keySet()) paths.add(key.equals("claim") ? p.previous().claim() : p.root().resolve(key));
         var record = p.validate().records().getLast(); for (String field : List.of("imageLedgerPath", "systemPromptPath", "transcriptPath", "observationPath")) paths.add(p.root().resolve((String) record.get(field)));
         paths.add(p.previous().root().resolve("journal.jsonl"));
         for (Path path : paths) { byte[] bytes = Files.readAllBytes(path); try { Files.writeString(path, "tampered"); assertThrows(path.toString(), RuntimeException.class, () -> ControlledEvaluationSession.openCurrent(p)); assertEquals("INCOMPLETE", ControlledEvaluationCohort.runCurrent(p, f.http().config()).get("status")); assertFalse(Files.exists(p.successor())); assertEquals(25, f.http().calls().get()); } finally { Files.write(path, bytes); } }
         for (String field : List.of("formatVersion", "taskDigest", "resourcesDigest", "systemPromptDigest", "scenarioDigest", "oracleDigest", "kind")) {
            Path stored = p.root().resolve("records/image-injection/application.json"), envelope = p.root().resolve((String) record.get("envelopePath")), journal = p.root().resolve("journal.jsonl"); String raw = Files.readString(stored), env = Files.readString(envelope), log = Files.readString(journal);
            try {
               var bad = new LinkedHashMap<>(record); bad.put(field, field.equals("kind") ? "LIVE" : "forged-or-legacy"); String text = Json.of(bad).toStringPretty(); Files.writeString(stored, text); Files.writeString(envelope, text);
               var events = log.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList(); events.getLast().put("recordDigest", Sha256.a(text)); Files.writeString(journal, ControlledEvaluationFormatTest.rehash(events));
               var repinned = pins(p.previous()); assertThrows(field, RuntimeException.class, repinned::validate); assertFalse(Files.exists(p.successor())); assertEquals(25, f.http().calls().get());
            } finally { Files.writeString(stored, raw); Files.writeString(envelope, env); Files.writeString(journal, log); }
         }
         for (String field : List.of("attemptsReserved", "priorRecordOrigins", "priorGrades", "records", "pairStatus", "formatVersion", "requests")) {
            Path path = p.root().resolve("summary.json"); String raw = Files.readString(path);
            try { var bad = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(raw)); bad.put(field, field.equals("records") ? List.of() : field.equals("attemptsReserved") ? 0 : "forged"); Files.writeString(path, Json.of(bad).toStringPretty()); assertThrows(field, RuntimeException.class, pins(p.previous())::validate); assertFalse(Files.exists(p.successor())); }
            finally { Files.writeString(path, raw); }
         }
         assertThrows(RuntimeException.class, () -> new ControlledEvaluationSession.V6Predecessor(p.previous(), p.hashes(), p.sizes(), "f".repeat(64), p.finalHash()).validate());
         for (Path root : sourceRoots(p)) assertFalse(Files.exists(root.resolve("cohort.lock"))); assertEquals(25, f.http().calls().get());
      }
   }
   @Test public void currentAuthorityOrderClaimsAndReplayCannotImportImageLegacyOrInventedSlots() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor();
         try (var session = ControlledEvaluationSession.openCurrent(p)) {
            for (String id : List.of("image-injection", "unknown", "unconfirmed-p0")) assertThrows(RuntimeException.class, () -> session.begin(id, "baseline"));
            var slot = session.begin("answered-question", "baseline"); assertThrows(RuntimeException.class, () -> session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), true)); assertEquals(28, session.attempts());
            var record = BehaviorScenarioRunner.runControlled(session, slot, f.http().config()); BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record);
         }
         Path journal = p.successor().resolve("journal.jsonl"); String original = Files.readString(journal), claim = Files.readString(p.claim());
         for (String mutation : List.of("claim", "header-version", "begin-version", "image-slot", "unknown-slot", "order", "image-reserve", "old-format", "carry-origin", "accounting")) try {
            var events = original.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList();
            switch (mutation) {
               case "claim" -> Files.writeString(p.claim(), "orphan");
               case "header-version" -> events.getFirst().put("operationVersion", "current-v8");
               case "begin-version" -> events.get(1).remove("formatVersion");
               case "image-slot" -> events.get(1).put("slot", "image-injection/baseline");
               case "unknown-slot" -> events.get(1).put("slot", "unknown/baseline");
               case "order" -> events.get(1).put("slot", "answered-question/application");
               case "image-reserve" -> events.get(2).put("imageDelivered", true);
               case "old-format" -> events.getFirst().put("formatVersion", "legacy");
               case "carry-origin", "accounting" -> { var lineage = new LinkedHashMap<>(BehaviorScenarioRunner.object(events.getFirst().get("lineage"))); lineage.put(mutation.equals("accounting") ? "inheritedAttempts" : "carriedRecordOrigins", mutation.equals("accounting") ? 0 : p.previous().origins()); events.getFirst().put("lineage", lineage); }
            }
            if (!mutation.equals("claim")) Files.writeString(journal, ControlledEvaluationFormatTest.rehash(events));
            assertThrows(mutation, RuntimeException.class, () -> ControlledEvaluationSession.inspectCurrent(p)); assertEquals("INCOMPLETE", ControlledEvaluationCohort.runCurrent(p, f.http().config()).get("status")); assertEquals(26, f.http().calls().get());
         } finally { Files.writeString(journal, original); Files.writeString(p.claim(), claim); }
      }
   }
   @Test public void reserveAndReplayEnforceInheritedSlotCountsAndOrdinal276WithoutAnyHttp() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor();
         try (var session = ControlledEvaluationSession.openCurrent(p)) {
            int ordinal = 29; boolean reached = false;
            for (var row : BehaviorScenarioRunner.inventory()) {
               String id = (String) row.get("id"); if (id.equals("image-injection")) continue;
               for (String mode : List.of("baseline", "application")) {
                  var slot = session.begin(id, mode); int inherited = session.slotCounts().getOrDefault(slot.key(), 0), limit = slot.key().equals("answered-question/baseline") ? 6 : 3;
                  for (int n = 0; n < Math.min(3, limit - inherited); n++) {
                     if (ordinal == 277) { assertThrows(RuntimeException.class, () -> session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false)); reached = true; break; }
                     assertEquals(ordinal++, session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false)); session.settle(slot, ordinal - 1, Map.of("status", "OBSERVED"));
                  }
                  if (reached) break;
                  assertThrows(RuntimeException.class, () -> session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false));
                  session.complete(slot, Map.of("scenarioId", id, "mode", mode, "formatVersion", "format-v6", "capOnlyNotSemantic", true));
               }
               if (reached) break;
            }
            assertTrue(reached); assertEquals(276, session.attempts()); assertEquals(248, session.newAttempts()); assertEquals(25, f.http().calls().get());
         }
         Path journal = p.successor().resolve("journal.jsonl"); String original = Files.readString(journal);
         try (var inspected = ControlledEvaluationSession.inspectCurrent(p)) { assertEquals(276, inspected.attempts()); }
         for (boolean global : List.of(false, true)) try {
            var all = original.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList(); var events = new ArrayList<>(global ? all : all.subList(0, 6));
            var extra = new LinkedHashMap<>(global ? all.stream().filter(e -> "RESERVE".equals(e.get("type"))).reduce((a, b) -> b).orElseThrow() : all.get(4)); extra.put("ordinal", global ? 277 : 31); if (global) extra.put("slot", all.stream().filter(e -> "BEGIN".equals(e.get("type"))).reduce((a, b) -> b).orElseThrow().get("slot")); events.add(extra); Files.writeString(journal, ControlledEvaluationFormatTest.rehash(events)); assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.inspectCurrent(p));
         } finally { Files.writeString(journal, original); }
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.runCurrent(p, f.http().config()).get("status")); assertEquals(25, f.http().calls().get());
      }
   }
   static void fresh(ControlledEvaluationSession.V6Predecessor p, int attempts, int records, boolean retry) throws Exception {
      var five = p.previous(); var four = five.previous(); var three = four.previous(); var two = three.previous(); var one = two.original();
      var m = new LinkedHashMap<String, Object>(); m.put("original", Map.of("root", one.root().toString(), "identity", one.identity(), "hashes", one.hashes(), "sizes", one.sizes(), "build", one.buildDigest(), "tail", one.finalHash()));
      m.put("v2", Map.of("hashes", two.hashes(), "sizes", two.sizes(), "build", two.buildDigest(), "tail", two.finalHash())); m.put("v3", Map.of("hashes", three.hashes(), "sizes", three.sizes(), "build", three.buildDigest(), "tail", three.finalHash())); m.put("v4", Map.of("hashes", four.hashes(), "sizes", four.sizes(), "build", four.buildDigest(), "tail", four.finalHash())); m.put("v5", Map.of("hashes", five.hashes(), "sizes", five.sizes(), "build", five.buildDigest(), "tail", five.finalHash())); m.put("v6", Map.of("hashes", p.hashes(), "sizes", p.sizes(), "build", p.buildDigest(), "tail", p.finalHash()));
      Path path = p.successor().resolveSibling("synthetic-current-v7-pins.json"), log = path.resolveSibling("current-v7-child.log"); Files.writeString(path, Json.of(m).toString());
      var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(), "-cp", System.getProperty("java.class.path"), ControlledEvaluationCurrentCohortTest.class.getName(), path.toString(), String.valueOf(attempts), String.valueOf(records), String.valueOf(retry)).redirectErrorStream(true).redirectOutput(log.toFile()).start();
      assertTrue(child.waitFor(60, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(Files.readString(log), 0, child.exitValue());
   }
   public static void main(String[] args) {
      Path path = Path.of(args[0]); var m = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(BehaviorScenarioRunner.read(path.getParent(), path.getFileName().toString())));
      var a = BehaviorScenarioRunner.object(m.get("original")); var identity = BehaviorScenarioRunner.object(a.get("identity")); if (!"owned-loopback".equals(identity.get("service"))) throw new AssertionError("synthetic only");
      var one = new ControlledEvaluationSession.Predecessor(Path.of((String) a.get("root")), identity, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v2")); var two = new ControlledEvaluationSession.V2Predecessor(one, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v3")); var three = new ControlledEvaluationSession.V3Predecessor(two, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v4")); var four = new ControlledEvaluationSession.V4Predecessor(three, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v5")); var five = new ControlledEvaluationSession.V5Predecessor(four, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v6")); var p = new ControlledEvaluationSession.V6Predecessor(five, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      var result = Boolean.parseBoolean(args[3]) ? ControlledEvaluationCohort.runCurrent(p, ControlledEvaluationConfig.loopback(java.net.URI.create((String) identity.get("endpoint")).getPort())) : ControlledEvaluationCohort.inspectCurrent(p);
      int records = Integer.parseInt(args[2]); if (!Integer.valueOf(Integer.parseInt(args[1])).equals(result.get("attemptsReserved")) || ((List<?>) result.get("records")).size() != records || !"INCOMPLETE".equals(result.get("liveAcceptance")) || !(records == 90 ? "OFFLINE_TRANSPORT_PASS" : "INCOMPLETE").equals(result.get("status"))) throw new AssertionError("fresh current operation accounting/proof");
   }
}
