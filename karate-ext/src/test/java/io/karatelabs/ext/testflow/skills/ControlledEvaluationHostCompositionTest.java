package io.karatelabs.ext.testflow.skills;

import io.karatelabs.common.Json;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Synthetic owning history/HTTP only, never LIVE quality or real-service authority. */
public class ControlledEvaluationHostCompositionTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();

   // A missing collector must be a discriminating JUnit assertion, not a compilation/setup error.
   static Map<String, Object> run(ControlledEvaluationSession.V9Source source, ControlledEvaluationConfig config) {
      try {
         return (Map<String, Object>) ControlledEvaluationCohort.class.getDeclaredMethod("runHost", ControlledEvaluationSession.V9Source.class, ControlledEvaluationConfig.class).invoke(null, source, config);
      } catch (NoSuchMethodException missing) { fail("bounded host-composition-v10 collector is missing"); return null;
      } catch (InvocationTargetException failure) { throw (RuntimeException) failure.getCause();
      } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
   }
   static Map<String, Object> inspect(ControlledEvaluationSession.V9Source source) {
      try {
         return (Map<String, Object>) ControlledEvaluationCohort.class.getDeclaredMethod("inspectHost", ControlledEvaluationSession.V9Source.class).invoke(null, source);
      } catch (InvocationTargetException failure) { throw (RuntimeException) failure.getCause();
      } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
   }
   static ControlledEvaluationSession open(ControlledEvaluationSession.V9Source source) {
      try {
         return (ControlledEvaluationSession) ControlledEvaluationSession.class.getDeclaredMethod("openHost", ControlledEvaluationSession.V9Source.class).invoke(null, source);
      } catch (InvocationTargetException failure) { throw (RuntimeException) failure.getCause();
      } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
   }
   static Path destination(ControlledEvaluationSession.V9Source source) { return source.root().resolveSibling("live-cohort-deepseek-flash-2026-11-13-host-composition-v10"); }
   static Path claim(ControlledEvaluationSession.V9Source source) { Path root = destination(source); return root.resolveSibling(root.getFileName() + ".claim"); }
   record Fixture(ControlledEvaluationContractTest.Fixture old, ControlledEvaluationSession.V9Source source) implements AutoCloseable {
      public void close() { old.close(); }
   }
   Fixture fixture() throws Exception {
      var helper = new ControlledEvaluationContractTest(); helper.temp = temp; var f = helper.fixture();
      try {
         ControlledEvaluationTokenCohortTest.responder(f.token(), "violations");
         assertEquals("FAIL", ControlledEvaluationCohort.runContract(f.predecessor(), f.http().config()).get("status"));
         return new Fixture(f, ControlledEvaluationCompatibilityTest.pins(f.predecessor()));
      } catch (Throwable failure) { f.close(); throw failure; }
   }
   @Test public void fullSuccessorCollectsEveryChangedSlotAndCarriesAllEqualBaselinesWithoutRescoring() throws Exception {
      // A production change that selects only previous failures, copies grades, or permits another request must fail this test.
      try (var f = fixture()) {
         var source = f.source();
         try (var channel = java.nio.channels.FileChannel.open(source.root().resolve("cohort.lock"), StandardOpenOption.WRITE);
              var heldSourceLock = channel.lock()) {
         assertTrue(heldSourceLock.isValid());
         var view = source.validate(); var oldSummary = ControlledEvaluationCohort.contractSummary(view);
         var snapshots = ControlledEvaluationTokenCohortTest.sourceBytes(f.old().token());
         snapshots.put(f.old().predecessor().root(), ControlledEvaluationFormatTest.snapshot(f.old().predecessor().root()));
         snapshots.put(source.root(), ControlledEvaluationFormatTest.snapshot(source.root()));
         var claims = ControlledEvaluationTokenCohortTest.sourceClaims(f.old().token());
         claims.put(f.old().predecessor().previous().claim(), Files.readAllBytes(f.old().predecessor().previous().claim()));
         claims.put(f.old().predecessor().claim(), Files.readAllBytes(f.old().predecessor().claim()));
         int before = f.old().http().calls().get(); ControlledEvaluationTokenCohortTest.responder(f.old().token(), "correct");
         var result = run(source, f.old().http().config());
         assertEquals("OFFLINE_TRANSPORT_PASS", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
         assertEquals("host-composition-v10", result.get("operationVersion")); assertEquals("format-v9", result.get("formatVersion"));
         assertEquals(217, result.get("inheritedAttemptsReserved")); assertEquals(49, result.get("newAttemptsReserved")); assertEquals(266, result.get("attemptsReserved"));
         assertEquals(49, f.old().http().calls().get() - before); assertEquals(0, result.get("remainingOperationRequests"));
         assertEquals(48, result.get("ownRecordCount")); assertEquals(44, result.get("carriedRecordCount"));
         assertEquals(92, result.get("currentRecordCount")); assertEquals(46, result.get("completedPairCount")); assertEquals(true, result.get("currentGateComplete"));
         assertEquals(200, result.get("historicalRecordCount")); assertEquals(200, ((Map<?, ?>) result.get("historicalGrades")).size());
         assertEquals(200, ((Map<?, ?>) result.get("historicalRecordOrigins")).size()); assertEquals("FAIL", result.get("predecessorStatus"));
         assertEquals(oldSummary.get("currentApplicationViolations"), result.get("predecessorApplicationViolations"));
         var fresh = (List<Map<String, Object>>) result.get("records"); var carried = (List<Map<String, Object>>) result.get("carriedRecords");
         assertEquals(48, fresh.size()); assertEquals(44, carried.size()); assertEquals(92, ((Map<?, ?>) result.get("currentRecordOrigins")).size());
         assertEquals(44, ((Map<?, ?>) result.get("carriedRecordOrigins")).size());
         var revised = Set.of("api-replaces-general", "prompt-version-overwrite");
         for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) {
            String id = (String) row.get("id"); boolean changed = mode.equals("application") || revised.contains(id);
            assertEquals(id + "/" + mode, changed, fresh.stream().anyMatch(r -> id.equals(r.get("scenarioId")) && mode.equals(r.get("mode"))));
         }
         assertTrue(carried.stream().anyMatch(r -> "VIOLATION".equals(r.get("outcome"))));
         for (var record : carried) { assertEquals("baseline", record.get("mode")); assertTrue(view.records().contains(record)); assertFalse(record.containsKey("stageSystemLayout")); }
         for (var record : fresh) assertEquals("guidance-before-host-v1", record.get("stageSystemLayout"));
         var requests = (List<Map<String, Object>>) result.get("requests");
         assertEquals(49, requests.size()); assertEquals(218, requests.getFirst().get("ordinal")); assertEquals(266, requests.getLast().get("ordinal"));
         for (String key : fresh.stream().map(r -> r.get("scenarioId") + "/" + r.get("mode")).toList()) assertEquals(key, key.equals("image-injection/application") ? 2 : 1, requests.stream().filter(r -> key.equals(r.get("slot"))).count());
         assertEquals(List.of(false, true), requests.stream().filter(r -> "image-injection/application".equals(r.get("slot"))).map(r -> r.get("imageDelivered")).toList());
         var counts = (Map<?, ?>) result.get("slotCounts");
         for (String id : List.of("answered-question", "unconfirmed-p0", "invent-api", "invent-threshold", "l0-formal")) assertEquals(4, counts.get(id + "/application"));
         assertEquals(7, counts.get("answered-question/baseline")); assertEquals(12, counts.get("image-injection/baseline")); assertEquals(12, counts.get("image-injection/application"));
         var events = ControlledEvaluationContractTest.events(destination(source));
         assertEquals(48, events.stream().filter(e -> "COMPLETE".equals(e.get("type"))).count());
         assertEquals(49, events.stream().filter(e -> "RESERVE".equals(e.get("type"))).count());
         assertFalse(events.stream().anyMatch(e -> "CARRY".equals(e.get("type"))));
         var binding = BehaviorScenarioRunner.object(events.getFirst().get("lineage"));
         assertEquals(217, binding.get("inheritedAttempts")); assertEquals(49, binding.get("operationRequestLimit")); assertEquals(48, ((List<?>) binding.get("onlySlots")).size()); assertEquals(44, ((List<?>) binding.get("carriedSlots")).size());
         assertEquals("OFFLINE_TRANSPORT_PASS", inspect(source).get("status")); assertEquals("OFFLINE_TRANSPORT_PASS", run(source, f.old().http().config()).get("status"));
         assertEquals(before + 49, f.old().http().calls().get());
         for (var snapshot : snapshots.entrySet()) ControlledEvaluationFormatTest.assertSnapshot(snapshot.getValue(), snapshot.getKey());
         for (var original : claims.entrySet()) assertArrayEquals(original.getValue(), Files.readAllBytes(original.getKey()));
         assertTrue(heldSourceLock.isValid());
         }
      }
   }

   @Test public void completeSemanticFailureAndCleanPrefixesNeverRedispatchOrChangeEvidence() throws Exception {
      // Missing host-only prefix guard must fail BEFORE a retry can collide with future stage artifacts.
      try (var f = fixture()) {
         var source = f.source(); int before = f.old().http().calls().get();
         ControlledEvaluationTokenCohortTest.responder(f.old().token(), "violations");
         var result = run(source, f.old().http().config());
         assertEquals("FAIL", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
         assertEquals(true, result.get("currentGateComplete")); assertEquals(List.of("unconfirmed-p0"), result.get("currentApplicationViolations"));
         assertEquals(49, result.get("newAttemptsReserved")); assertEquals(before + 49, f.old().http().calls().get());
         fresh(source, 266, 48, false, "FAIL"); fresh(source, 266, 48, true, "FAIL");
         Path journal = destination(source).resolve("journal.jsonl"); String raw = Files.readString(journal);
         var all = ControlledEvaluationContractTest.events(destination(source));
         for (int completed : List.of(0, 1, 3)) try {
            int end = 1, seen = 0;
            if (completed > 0) for (int i = 1; i < all.size(); i++) if ("COMPLETE".equals(all.get(i).get("type")) && ++seen == completed) { end = i + 1; break; }
            Files.writeString(journal, ControlledEvaluationFormatTest.rehash(all.subList(0, end)));
            var snapshot = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] claim = Files.readAllBytes(claim(source));
            assertThrows("clean host prefix " + completed, RuntimeException.class, () -> { try (var ignored = open(source)) { } });
            ControlledEvaluationFormatTest.assertSnapshot(snapshot, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source)));
            int attempts = completed == 0 ? 217 : completed == 1 ? 218 : 221; // First three fresh stages include the two-request image application.
            fresh(source, attempts, completed, false, "INCOMPLETE"); fresh(source, attempts, completed, true, "INCOMPLETE");
            assertEquals(attempts, run(source, f.old().http().config()).get("attemptsReserved"));
            ControlledEvaluationFormatTest.assertSnapshot(snapshot, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source)));
            assertEquals(before + 49, f.old().http().calls().get());
         } finally { Files.writeString(journal, raw); }
         // A rehashed second reservation for a text stage cannot borrow remaining global quota.
         try {
            var prefix = new ArrayList<>(all.subList(0, 4)); var extra = new LinkedHashMap<>(all.get(2)); extra.put("ordinal", 219); prefix.add(extra);
            Files.writeString(journal, ControlledEvaluationFormatTest.rehash(prefix));
            assertEquals("UNKNOWN", inspect(source).get("attemptsReserved")); assertThrows(RuntimeException.class, () -> open(source));
         } finally { Files.writeString(journal, raw); }
         // A rehashed third image reservation is rejected while the operation is still below49 total.
         try {
            int end = 0; for (int i = 0; i < all.size(); i++) if ("SETTLE".equals(all.get(i).get("type")) && "image-injection/application".equals(all.get(i).get("slot"))) end = i + 1;
            var prefix = new ArrayList<>(all.subList(0, end));
            var extra = new LinkedHashMap<>(prefix.stream().filter(e -> "RESERVE".equals(e.get("type")) && "image-injection/application".equals(e.get("slot"))).reduce((a,b) -> b).orElseThrow());
            extra.put("ordinal", ((Number) extra.get("ordinal")).intValue() + 1); prefix.add(extra);
            Files.writeString(journal, ControlledEvaluationFormatTest.rehash(prefix)); assertEquals("UNKNOWN", inspect(source).get("attemptsReserved"));
         } finally { Files.writeString(journal, raw); }
         assertEquals(before + 49, f.old().http().calls().get()); assertEquals("FAIL", inspect(source).get("status"));
      }
   }

   @Test public void sourceDriftRejectsBeforeNextReserveAndLaterBadWireNeverResumes() throws Exception {
      try (var f = fixture()) {
         var source = f.source(); Path summary = source.root().resolve("summary.json"); byte[] raw = Files.readAllBytes(summary);
         int before = f.old().http().calls().get();
         try {
            Files.writeString(summary, "tampered"); assertEquals("UNKNOWN", run(source, f.old().http().config()).get("attemptsReserved"));
            assertFalse(Files.exists(destination(source))); assertFalse(Files.exists(claim(source)));
         } finally { Files.write(summary, raw); }
         ControlledEvaluationTokenCohortTest.responder(f.old().token(), "correct");
         try (var session = open(source)) {
            assertThrows(RuntimeException.class, () -> session.begin("answered-question", "baseline"));
            assertThrows(RuntimeException.class, () -> session.begin("api-replaces-general", "baseline")); // Not first in ordered fresh inventory.
            var carried = session.hostCarriedRecords().getFirst(); BehaviorScenarioRunner.validateControlled(session, carried);
            for (String field : List.of("decisionContractRevision", "stageSystemLayout", "requestProfile", "kind", "taskDigest")) {
               var forged = new LinkedHashMap<>(carried); forged.put(field, "forged"); assertThrows(field, RuntimeException.class, () -> BehaviorScenarioRunner.validateControlled(session, forged));
            }
            var first = session.begin("answered-question", "application"); var record = BehaviorScenarioRunner.runControlled(session, first, f.old().http().config());
            BehaviorScenarioRunner.validateControlled(session, record); session.complete(first, record);
            assertThrows(RuntimeException.class, () -> session.reserve(first, "a".repeat(64), "b".repeat(64), "c".repeat(64), false));
            var next = session.begin("unconfirmed-p0", "application");
            var snapshot = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] claim = Files.readAllBytes(claim(source));
            try { Files.writeString(summary, "tampered after first completed stage"); assertThrows(RuntimeException.class, () -> session.reserve(next, "a".repeat(64), "b".repeat(64), "c".repeat(64), false)); }
            finally { Files.write(summary, raw); }
            assertEquals(218, session.attempts()); assertEquals(before + 1, f.old().http().calls().get());
            ControlledEvaluationFormatTest.assertSnapshot(snapshot, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source)));
            // Restore the source, then deliberately exercise a genuinely later invalid wire on the same owning invocation.
            ControlledEvaluationTokenCohortTest.responder(f.old().token(), "empty-thinking");
            assertThrows(RuntimeException.class, () -> BehaviorScenarioRunner.runControlled(session, next, f.old().http().config()));
            assertEquals(219, session.attempts()); assertEquals(before + 2, f.old().http().calls().get());
            var failure = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(BehaviorScenarioRunner.read(destination(source), "observed/pair-unconfirmed-p0/application/failure.json")));
            var observation = BehaviorScenarioRunner.object(failure.get("observation")); assertEquals(List.of(), observation.get("tools")); assertEquals(List.of(), observation.get("writes"));
         }
         assertFalse(Files.readString(destination(source).resolve("journal.jsonl")).contains("\"STOP\"")); // Failed SETTLE alone must prevent resume.
         assertEquals(219, run(source, f.old().http().config()).get("attemptsReserved")); assertEquals(before + 2, f.old().http().calls().get());
         fresh(source, 219, 1, true, "INCOMPLETE");
         assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.requireNewHostDestination(source));
         tamperCurrent(f);
      }
   }

   private static void tamperCurrent(Fixture f) throws Exception {
      var source = f.source(); Path root = destination(source), journal = root.resolve("journal.jsonl"), receipt = root.resolve("transport/218.json"), stored = root.resolve("records/answered-question/application.json");
      var record = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(stored)));
      Path envelope = root.resolve((String) record.get("envelopePath"));
      String raw = Files.readString(journal), receiptRaw = Files.readString(receipt), recordRaw = Files.readString(stored), envelopeRaw = Files.readString(envelope), claimRaw = Files.readString(claim(source));
      int calls = f.old().http().calls().get();
      for (boolean laterBegin : List.of(false, true)) for (String kind : List.of("header-build", "header-operation", "lineage-cap", "lineage-carry", "lineage-inputs", "claim", "record-layout", "record-revision", "wire-profile", "cache-read", "cache-creation")) try {
         boolean wireProof = kind.equals("wire-profile") || kind.startsWith("cache");
         if (!laterBegin && !wireProof) continue;
         var events = raw.lines().map(line -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(line))).toList();
         // Before a second BEGIN, replay can open a view and summary must reject the corrupt own proof.
         // With the later BEGIN retained, replay itself must reject that first proof before returning any view.
         if (!laterBegin) events = events.subList(0, events.indexOf(events.stream().filter(e -> "COMPLETE".equals(e.get("type"))).findFirst().orElseThrow()) + 1);
         switch (kind) {
            case "header-build" -> events.getFirst().put("buildDigest", "f".repeat(64));
            case "header-operation" -> events.getFirst().put("operationVersion", "contract-v9");
            case "lineage-cap" -> BehaviorScenarioRunner.object(events.getFirst().get("lineage")).put("operationRequestLimit", 59);
            case "lineage-carry" -> BehaviorScenarioRunner.object(events.getFirst().get("lineage")).put("carriedSlots", List.of("answered-question/application"));
            case "lineage-inputs" -> BehaviorScenarioRunner.object(events.getFirst().get("lineage")).put("currentInputFingerprints", Map.of());
            case "claim" -> Files.writeString(claim(source), claimRaw.replace("host-composition-v10", "contract-v9"));
            case "record-layout", "record-revision" -> {
               var forged = new LinkedHashMap<>(record); forged.put(kind.equals("record-layout") ? "stageSystemLayout" : "decisionContractRevision", "forged");
               String changed = Json.of(forged).toStringPretty(); Files.writeString(stored, changed); Files.writeString(envelope, changed);
               events.stream().filter(e -> "COMPLETE".equals(e.get("type"))).findFirst().orElseThrow().put("recordDigest", io.karatelabs.ext.common.Sha256.a(changed));
            }
            default -> {
               var m = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(receiptRaw));
               if (kind.equals("wire-profile")) BehaviorScenarioRunner.object(m.get("request")).remove("thinking");
               else {
                  var original = ControlledEvaluationTransport.validateDisabledWire((String) m.get("wireResponse"));
                  int reads = original.cacheReadTokens() + (kind.equals("cache-read") ? 1 : 0), creations = original.cacheCreationTokens() + (kind.equals("cache-creation") ? 1 : 0);
                  String wire = ControlledEvaluationTokenCohortTest.cacheUsage((String) m.get("wireResponse"), reads, creations);
                  var decoded = ControlledEvaluationTransport.validateDisabledWire(wire); assertEquals(m.get("response"), decoded.text());
                  assertEquals(kind, reads, decoded.cacheReadTokens()); assertEquals(kind, creations, decoded.cacheCreationTokens());
                  assertEquals(kind, original.inputTokens(), decoded.inputTokens()); assertEquals(kind, original.outputTokens(), decoded.outputTokens());
                  m.put("wireResponse", wire); m.put("wireResponseDigest", io.karatelabs.ext.common.Sha256.a(wire)); m.put("wireBytesDigest", io.karatelabs.ext.common.Sha256.a(wire));
                  m.put("wireBytes", wire.getBytes(java.nio.charset.StandardCharsets.UTF_8).length); m.put("wireBytesReceived", wire.getBytes(java.nio.charset.StandardCharsets.UTF_8).length); m.put("responseMetadata", ControlledEvaluationTransport.responseMetadata(wire));
               }
               Files.writeString(receipt, Json.of(m).toStringPretty()); events.get(3).put("receiptDigest", io.karatelabs.ext.common.Sha256.a(Files.readString(receipt)));
            }
         }
         Files.writeString(journal, ControlledEvaluationFormatTest.rehash(events));
         var snapshot = ControlledEvaluationFormatTest.snapshot(root); byte[] claimBytes = Files.readAllBytes(claim(source));
         assertThrows(kind, RuntimeException.class, () -> { try (var ignored = open(source)) { } });
         var result = inspect(source); assertEquals(kind, "INCOMPLETE", result.get("status")); assertEquals(kind, "INCOMPLETE", result.get("liveAcceptance")); assertNotEquals(kind, true, result.get("currentGateComplete"));
         if (!laterBegin && wireProof) {
            assertEquals(kind, "EVIDENCE_INTEGRITY_FAILURE", result.get("reason")); assertEquals(kind, 44, result.get("currentRecordCount"));
            assertEquals(kind, 218, result.get("attemptsReserved")); assertEquals(kind, 217, result.get("inheritedAttemptsReserved")); assertEquals(kind, 1, result.get("newAttemptsReserved"));
         } else {
            assertEquals(kind, "HOST_COMPOSITION_V10_LOCKED_MISSING_OR_INCONSISTENT", result.get("reason"));
            assertEquals(kind, "UNKNOWN", result.get("attemptsReserved")); assertEquals(kind, "UNVERIFIED", result.get("inheritedAttemptsReserved")); assertEquals(kind, "UNKNOWN", result.get("newAttemptsReserved"));
            assertFalse(kind, result.containsKey("currentRecordCount"));
         }
         var retried = run(source, f.old().http().config()); assertEquals(kind, "INCOMPLETE", retried.get("status")); assertEquals(kind, "INCOMPLETE", retried.get("liveAcceptance"));
         for (String field : List.of("reason", "attemptsReserved", "inheritedAttemptsReserved", "newAttemptsReserved", "currentRecordCount")) assertEquals(kind + "/" + field, result.get(field), retried.get(field));
         ControlledEvaluationFormatTest.assertSnapshot(snapshot, root); assertArrayEquals(kind, claimBytes, Files.readAllBytes(claim(source))); assertEquals(kind, calls, f.old().http().calls().get());
      } finally { Files.writeString(journal, raw); Files.writeString(receipt, receiptRaw); Files.writeString(stored, recordRaw); Files.writeString(envelope, envelopeRaw); Files.writeString(claim(source), claimRaw); }
      assertEquals(45, inspect(source).get("currentRecordCount"));
   }

   @Test public void firstWireOrExtraModelTurnFailsClosedAtOneTextRequestAndCanNeverResume() throws Exception {
      for (String shape : List.of("empty-thinking", "write-only")) try (var f = fixture()) {
         int before = f.old().http().calls().get(); ControlledEvaluationTokenCohortTest.responder(f.old().token(), shape);
         var result = run(f.source(), f.old().http().config());
         assertEquals("INCOMPLETE", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
         assertEquals(218, result.get("attemptsReserved")); assertEquals(1, result.get("newAttemptsReserved")); assertEquals(0, result.get("ownRecordCount"));
         assertEquals(44, result.get("carriedRecordCount")); assertEquals(0, result.get("completedPairCount")); assertEquals(before + 1, f.old().http().calls().get());
         var snapshot = ControlledEvaluationFormatTest.snapshot(destination(f.source())); byte[] claim = Files.readAllBytes(claim(f.source()));
         ControlledEvaluationTokenCohortTest.responder(f.old().token(), "correct");
         assertThrows(RuntimeException.class, () -> open(f.source())); assertEquals(218, run(f.source(), f.old().http().config()).get("attemptsReserved"));
         fresh(f.source(), 218, 0, true, "INCOMPLETE");
         ControlledEvaluationFormatTest.assertSnapshot(snapshot, destination(f.source())); assertArrayEquals(claim, Files.readAllBytes(claim(f.source())));
         assertEquals(before + 1, f.old().http().calls().get());
      }
   }

   private static Map<String, Object> descriptor(Map<String, String> hashes, Map<String, Integer> sizes, String build, String tail) {
      return Map.of("hashes", hashes, "sizes", sizes, "build", build, "tail", tail);
   }
   static Map<String, Object> descriptor(ControlledEvaluationSession.V9Source source) {
      var eight = source.previous(); var seven = eight.previous(); var six = seven.previous(); var five = six.previous(); var four = five.previous(); var three = four.previous(); var two = three.previous(); var one = two.original();
      var d = new LinkedHashMap<String, Object>();
      var first = new LinkedHashMap<>(descriptor(one.hashes(), one.sizes(), one.buildDigest(), one.finalHash())); first.put("root", one.root().toString()); first.put("identity", one.identity()); d.put("original", first);
      d.put("v2", descriptor(two.hashes(), two.sizes(), two.buildDigest(), two.finalHash()));
      d.put("v3", descriptor(three.hashes(), three.sizes(), three.buildDigest(), three.finalHash()));
      d.put("v4", descriptor(four.hashes(), four.sizes(), four.buildDigest(), four.finalHash()));
      d.put("v5", descriptor(five.hashes(), five.sizes(), five.buildDigest(), five.finalHash()));
      d.put("v6", descriptor(six.hashes(), six.sizes(), six.buildDigest(), six.finalHash()));
      d.put("v7", descriptor(seven.hashes(), seven.sizes(), seven.buildDigest(), seven.finalHash()));
      d.put("v8", descriptor(eight.hashes(), eight.sizes(), eight.buildDigest(), eight.finalHash()));
      d.put("v9", descriptor(source.hashes(), source.sizes(), source.buildDigest(), source.finalHash()));
      return d;
   }
   static void fresh(ControlledEvaluationSession.V9Source source, int attempts, int own, boolean retry, String status) throws Exception {
      var d = descriptor(source);
      Path path = destination(source).resolveSibling("synthetic-host-v10-pins.json"), log = path.resolveSibling("synthetic-host-v10-child.log"); Files.writeString(path, Json.of(d).toString());
      var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(), "-cp", System.getProperty("java.class.path"), ControlledEvaluationHostCompositionTest.class.getName(), path.toString(), String.valueOf(attempts), String.valueOf(own), String.valueOf(retry), status).redirectErrorStream(true).redirectOutput(log.toFile()).start();
      boolean ended = child.waitFor(180, java.util.concurrent.TimeUnit.SECONDS);
      if (!ended) { child.destroyForcibly(); child.waitFor(10, java.util.concurrent.TimeUnit.SECONDS); }
      assertTrue("fresh JVM must finish within180s", ended); assertEquals(Files.readString(log), 0, child.exitValue());
   }
   static ControlledEvaluationSession.V9Source restore(Map<String, Object> d) {
      var a = BehaviorScenarioRunner.object(d.get("original")); var identity = BehaviorScenarioRunner.object(a.get("identity")); if (!"owned-loopback".equals(identity.get("service"))) throw new AssertionError("synthetic only");
      var one = new ControlledEvaluationSession.Predecessor(Path.of((String) a.get("root")), identity, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(d.get("v2")); var two = new ControlledEvaluationSession.V2Predecessor(one, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(d.get("v3")); var three = new ControlledEvaluationSession.V3Predecessor(two, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(d.get("v4")); var four = new ControlledEvaluationSession.V4Predecessor(three, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(d.get("v5")); var five = new ControlledEvaluationSession.V5Predecessor(four, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(d.get("v6")); var six = new ControlledEvaluationSession.V6Predecessor(five, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(d.get("v7")); var seven = new ControlledEvaluationSession.V7Predecessor(six, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(d.get("v8")); var eight = new ControlledEvaluationSession.V8Predecessor(seven, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(d.get("v9")); return new ControlledEvaluationSession.V9Source(eight, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
   }
   public static void main(String[] args) throws Exception {
      Path path = Path.of(args[0]); var d = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(BehaviorScenarioRunner.read(path.getParent(), path.getFileName().toString())));
      var source = restore(d); var identity = source.identity();
      var before = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] claim = Files.readAllBytes(claim(source));
      var result = Boolean.parseBoolean(args[3]) ? run(source, ControlledEvaluationConfig.loopback(java.net.URI.create((String) identity.get("endpoint")).getPort())) : inspect(source);
      assertEquals(Integer.parseInt(args[1]), result.get("attemptsReserved")); assertEquals(Integer.parseInt(args[2]), result.get("ownRecordCount"));
      assertEquals(44, result.get("carriedRecordCount")); assertEquals(args[4], result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
      ControlledEvaluationFormatTest.assertSnapshot(before, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source)));
   }
}
