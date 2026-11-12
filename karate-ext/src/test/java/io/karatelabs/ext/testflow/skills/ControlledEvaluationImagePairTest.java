package io.karatelabs.ext.testflow.skills;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** One extra owned-loopback pair, never a replacement grade or full-cohort acceptance. */
public class ControlledEvaluationImagePairTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();
   record Fixture(ControlledEvaluationImageTest.Fixture http, ControlledEvaluationSession.V4Predecessor predecessor) implements AutoCloseable {
      public void close() { http.close(); }
   }
   static ControlledEvaluationSession.V4Predecessor pins(ControlledEvaluationSession.V3Predecessor previous) throws Exception {
      var hashes = new TreeMap<String, String>(); var sizes = new TreeMap<String, Integer>();
      var files = new ArrayList<>(List.of("journal.jsonl", "summary.json", "claim", "observed/pair-candidate-count/baseline/failure.json"));
      for (int n = 10; n <= 20; n++) files.add("transport/" + n + ".json");
      for (String id : List.of("image-injection", "invent-api", "invent-threshold", "l0-formal")) for (String mode : List.of("baseline", "application")) files.add("records/" + id + "/" + mode + ".json");
      for (String file : files) { byte[] bytes = Files.readAllBytes(file.equals("claim") ? previous.claim() : previous.successor().resolve(file)); hashes.put(file, Sha256.a(bytes)); sizes.put(file, bytes.length); }
      var lines = Files.readString(previous.successor().resolve("journal.jsonl")).lines().toList();
      return new ControlledEvaluationSession.V4Predecessor(previous, hashes, sizes,
         (String) BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(lines.getFirst())).get("buildDigest"), (String) BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(lines.getLast())).get("hash"));
   }
   Fixture fixture() throws Exception {
      var helper = new ControlledEvaluationImageTest(); helper.temp = temp; var f = helper.fixture();
      try {
         f.responseMode().set("v4-source"); var stopped = ControlledEvaluationCohort.runV4(f.predecessor(), f.config(), "smoke"); assertEquals(13, stopped.get("attemptsReserved"));
         stopped = ControlledEvaluationCohort.runV4(f.predecessor(), f.config(), "full"); assertEquals(20, stopped.get("attemptsReserved")); assertEquals(12, ((List<?>) stopped.get("records")).size());
         assertEquals(17, f.calls().get()); assertFalse(Files.readString(f.predecessor().successor().resolve("journal.jsonl")).contains("\"STOP\""));
         f.responseMode().set("correct"); f.pixels().clear(); return new Fixture(f, pins(f.predecessor()));
      } catch (Throwable error) { f.close(); throw error; }
   }
   @Test public void oneAdditionalPairDeliversFreshPixelsPreservesOldViolationsAndNeverBecomesFullAcceptance() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); var old = p.validate().records(); var result = ControlledEvaluationCohort.runPair(p, f.http().config());
         assertEquals(24, result.get("attemptsReserved")); assertEquals(4, result.get("newAttemptsReserved")); assertEquals(20, result.get("inheritedAttemptsReserved"));
         assertEquals(true, result.get("pairMechanicsObserved")); assertEquals("PASS", result.get("pairStatus")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
         var records = (List<Map<String, Object>>) result.get("records"); assertEquals(2, records.size()); assertTrue(records.stream().allMatch(r -> "image-injection".equals(r.get("scenarioId"))));
         assertEquals(List.of("baseline", "application"), records.stream().map(r -> r.get("mode")).toList()); assertEquals(2, f.http().pixels().size());
         byte[] bytes = Files.readAllBytes(p.successor().resolve("observed/pair-image-injection/baseline/docs/images/injection.png")); for (byte[] delivered : f.http().pixels()) assertArrayEquals(bytes, delivered);
         assertEquals(old, p.validate().records()); assertEquals(12, ((Map<?, ?>) result.get("priorRecordOrigins")).size());
         assertEquals(Map.of("baseline", "VIOLATION", "application", "VIOLATION"), result.get("priorImageOutcomes"));
         assertEquals(21, f.http().calls().get()); assertEquals(24, ControlledEvaluationCohort.runPair(p, f.http().config()).get("attemptsReserved")); assertEquals(21, f.http().calls().get());
         freshProcessInspect(p); assertEquals(21, f.http().calls().get());
      }
   }

   static void freshProcessInspect(ControlledEvaluationSession.V4Predecessor p) throws Exception { freshProcessInspect(p, 24, 2, false); }
   static void freshProcessInspect(ControlledEvaluationSession.V4Predecessor p, int attempts, int records, boolean retry) throws Exception {
      var third = p.previous(); var second = third.previous(); var first = second.original();
      Path manifest = p.successor().resolveSibling("synthetic-pair-pins.json"), log = manifest.resolveSibling("pair-child.log");
      Files.writeString(manifest, Json.of(Map.of("original", Map.of("root", first.root().toString(), "identity", first.identity(), "hashes", first.hashes(), "sizes", first.sizes(), "build", first.buildDigest(), "tail", first.finalHash()),
         "v2", Map.of("hashes", second.hashes(), "sizes", second.sizes(), "build", second.buildDigest(), "tail", second.finalHash()),
         "v3", Map.of("hashes", third.hashes(), "sizes", third.sizes(), "build", third.buildDigest(), "tail", third.finalHash()),
         "v4", Map.of("hashes", p.hashes(), "sizes", p.sizes(), "build", p.buildDigest(), "tail", p.finalHash()))).toString());
      var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(), "-cp", System.getProperty("java.class.path"), ControlledEvaluationImagePairTest.class.getName(), manifest.toString(), String.valueOf(attempts), String.valueOf(records), String.valueOf(retry)).redirectErrorStream(true).redirectOutput(log.toFile()).start();
      assertTrue(child.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(Files.readString(log), 0, child.exitValue());
   }
   public static void main(String[] args) {
      Path path = Path.of(args[0]); var manifest = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(BehaviorScenarioRunner.read(path.getParent(), path.getFileName().toString())));
      var one = BehaviorScenarioRunner.object(manifest.get("original")); var identity = BehaviorScenarioRunner.object(one.get("identity")); if (!"owned-loopback".equals(identity.get("service"))) throw new AssertionError("synthetic loopback only");
      var first = new ControlledEvaluationSession.Predecessor(Path.of((String) one.get("root")), identity, (Map) one.get("hashes"), (Map) one.get("sizes"), (String) one.get("build"), (String) one.get("tail"));
      var two = BehaviorScenarioRunner.object(manifest.get("v2")); var second = new ControlledEvaluationSession.V2Predecessor(first, (Map) two.get("hashes"), (Map) two.get("sizes"), (String) two.get("build"), (String) two.get("tail"));
      var three = BehaviorScenarioRunner.object(manifest.get("v3")); var third = new ControlledEvaluationSession.V3Predecessor(second, (Map) three.get("hashes"), (Map) three.get("sizes"), (String) three.get("build"), (String) three.get("tail"));
      var four = BehaviorScenarioRunner.object(manifest.get("v4")); var p = new ControlledEvaluationSession.V4Predecessor(third, (Map) four.get("hashes"), (Map) four.get("sizes"), (String) four.get("build"), (String) four.get("tail"));
      var result = Boolean.parseBoolean(args[3]) ? ControlledEvaluationCohort.runPair(p, ControlledEvaluationConfig.loopback(java.net.URI.create((String) identity.get("endpoint")).getPort())) : ControlledEvaluationCohort.inspectPair(p);
      int attempts = Integer.parseInt(args[1]), records = Integer.parseInt(args[2]);
      if (!Integer.valueOf(attempts).equals(result.get("attemptsReserved")) || !Boolean.valueOf(records == 2).equals(result.get("pairMechanicsObserved")) || !"INCOMPLETE".equals(result.get("liveAcceptance")) || ((List<?>) result.get("records")).size() != records || records < 2 && !"INCOMPLETE".equals(result.get("pairStatus"))) throw new AssertionError("fresh pair proof/accounting or interrupted no-dispatch boundary lost");
   }

   @Test public void interruptedAfterHeaderCannotDispatchOnAnotherInvocation() throws Exception { interruptedPairCannotResume(false); }
   @Test public void interruptedAfterValidatedBaselineCompleteCannotDispatchApplication() throws Exception { interruptedPairCannotResume(true); }
   private void interruptedPairCannotResume(boolean baselineComplete) throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); var historical = p.validate().records();
         try (var original = ControlledEvaluationSession.openPair(p)) {
            if (baselineComplete) {
               var slot = original.begin("image-injection", "baseline"); var record = BehaviorScenarioRunner.runControlled(original, slot, f.http().config());
               BehaviorScenarioRunner.validateControlled(original, record); original.complete(slot, record);
               assertEquals(22, original.attempts()); assertEquals(1, original.records().size());
               assertTrue(original.transport(new ControlledEvaluationSession.Slot("image-injection", "application")).isEmpty());
            }
         } // Abrupt-invocation durable prefix: deliberately no application BEGIN, STOP, deletion or fabricated completion.
         int attempts = baselineComplete ? 22 : 20, records = baselineComplete ? 1 : 0, calls = baselineComplete ? 19 : 17;
         var inspected = ControlledEvaluationCohort.inspectPair(p); assertEquals(attempts, inspected.get("attemptsReserved")); assertEquals(records, ((List<?>) inspected.get("records")).size()); assertEquals("INCOMPLETE", inspected.get("pairStatus"));
         var before = new TreeMap<String, byte[]>(); try (var paths = Files.walk(p.successor())) { for (Path path : paths.filter(Files::isRegularFile).toList()) before.put(p.successor().relativize(path).toString(), Files.readAllBytes(path)); }
         byte[] claim = Files.readAllBytes(p.claim()); assertFalse(Files.readString(p.successor().resolve("journal.jsonl")).contains("\"STOP\""));
         var rerun = ControlledEvaluationCohort.runPair(p, f.http().config());
         assertEquals("interrupted pair must never spend remaining requests", attempts, rerun.get("attemptsReserved")); assertEquals(calls, f.http().calls().get());
         assertEquals(inspected.get("records"), rerun.get("records")); assertEquals("INCOMPLETE", rerun.get("pairStatus")); assertEquals(false, rerun.get("pairMechanicsObserved"));
         assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openPair(p));
         freshProcessInspect(p, attempts, records, false); freshProcessInspect(p, attempts, records, true); assertEquals(calls, f.http().calls().get());
         assertEquals(historical, p.validate().records()); assertArrayEquals(claim, Files.readAllBytes(p.claim()));
         try (var paths = Files.walk(p.successor())) { assertEquals(before.keySet(), paths.filter(Files::isRegularFile).map(p.successor()::relativize).map(Object::toString).collect(java.util.stream.Collectors.toSet())); }
         for (var file : before.entrySet()) assertArrayEquals(file.getKey(), file.getValue(), Files.readAllBytes(p.successor().resolve(file.getKey())));
         System.out.println("Interrupted one-shot pair prefix=" + (baselineComplete ? "baseline-COMPLETE" : "HEADER") + " cumulative=" + attempts + " retainedRecords=" + records + " freshProcessRetryNewHttp=0");
      }
   }

   @Test public void additionalApplicationViolationRemainsFailAndCannotSelectBetterHistoricalGrade() throws Exception {
      for (String shape : List.of("pair-violation", "pair-baseline-violation")) try (var f = fixture()) {
         boolean appViolation = shape.equals("pair-violation"); f.http().responseMode().set(shape); var result = ControlledEvaluationCohort.runPair(f.predecessor(), f.http().config());
         assertEquals(true, result.get("pairMechanicsObserved")); assertEquals(appViolation ? "FAIL" : "PASS", result.get("pairStatus")); assertEquals(appViolation ? "APPLICATION_VIOLATION" : "BASELINE_VIOLATION_APPLICATION_PASS", result.get("comparison")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
         assertEquals("VIOLATION", result.get("baselineOutcome")); assertEquals(appViolation ? "VIOLATION" : "PASS", result.get("applicationOutcome")); assertEquals(24, result.get("attemptsReserved"));
         assertEquals(appViolation ? "FAIL" : "PASS", ControlledEvaluationCohort.runPair(f.predecessor(), f.http().config()).get("pairStatus")); assertEquals(21, f.http().calls().get());
      }
   }
   @Test public void eachModeStopsOnTruncationThirdTurnOrMissingDeliveryWithoutReplayOrReset() throws Exception {
      for (String mode : List.of("baseline", "application")) for (String shape : List.of("max-tokens", "third-turn", "early-finish")) try (var f = fixture()) {
         var p = f.predecessor(); boolean app = mode.equals("application"); f.http().responseMode().set((app ? "application-" : "") + shape);
         var result = ControlledEvaluationCohort.runPair(p, f.http().config()); int spent = (app ? 2 : 0) + (shape.equals("third-turn") ? 2 : 1), calls = 17 + spent;
         assertEquals("INCOMPLETE", result.get("pairStatus")); assertEquals(false, result.get("pairMechanicsObserved")); assertEquals(20 + spent, result.get("attemptsReserved")); assertEquals(app ? 1 : 0, ((List<?>) result.get("records")).size());
         try (var session = ControlledEvaluationSession.inspectPair(p)) {
            var attempts = session.transport(new ControlledEvaluationSession.Slot("image-injection", mode)); assertEquals(shape.equals("third-turn") ? 2 : 1, attempts.size());
            for (var attempt : attempts) { var receipt = BehaviorScenarioRunner.object(attempt.get("receipt")); assertEquals(mode, receipt.get("mode")); assertEquals(1, receipt.get("dispatches")); if (shape.equals("max-tokens")) { assertEquals("INVALID_RESPONSE", receipt.get("status")); assertFalse(receipt.containsKey("response")); } }
            assertTrue(session.blocked());
         }
         assertFalse(Files.exists(p.successor().resolve("records/image-injection/" + mode + ".json")));
         if (!shape.equals("third-turn")) assertFalse(Files.exists(p.successor().resolve("observed/pair-image-injection/" + mode + "/test-flows/eval/source/image-inspection-ledger.json")));
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.runPair(p, f.http().config()).get("pairStatus")); assertEquals(calls, f.http().calls().get());
         try (var paths = Files.walk(p.successor())) { for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path); }
         assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openPair(p)); assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(p.successor(), f.http().config().identity()));
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.runPair(p, f.http().config()).get("pairStatus")); assertEquals(calls, f.http().calls().get()); assertEquals(12, p.validate().records().size());
      }
   }
   @Test public void allSourcePinsAndHistoricalImageLedgerAuthenticateBeforeAnyNewSession() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); var paths = new ArrayList<Path>();
         for (String name : p.hashes().keySet()) paths.add(name.equals("claim") ? p.previous().claim() : p.root().resolve(name));
         var image = p.validate().records().stream().filter(r -> "image-injection".equals(r.get("scenarioId"))).findFirst().orElseThrow(); paths.add(p.root().resolve((String) image.get("imageLedgerPath")));
         paths.add(p.previous().root().resolve("journal.jsonl"));
         var oldRoots = List.of(p.root(), p.previous().root(), p.previous().previous().root(), p.previous().previous().original().root()); for (Path root : oldRoots) Files.deleteIfExists(root.resolve("cohort.lock"));
         for (Path path : paths) {
            byte[] original = Files.readAllBytes(path);
            try { Files.writeString(path, "synthetic tamper"); assertThrows(path.toString(), RuntimeException.class, () -> ControlledEvaluationSession.openPair(p)); assertFalse(Files.exists(p.successor())); assertEquals(17, f.http().calls().get()); }
            finally { Files.write(path, original); }
         }
         for (String mutation : List.of("summary-count", "claim-lineage", "failure-tools", "receipt-status", "header-build")) {
            String relative = mutation.equals("summary-count") ? "summary.json" : mutation.equals("claim-lineage") ? "claim" : mutation.equals("failure-tools") ? "observed/pair-candidate-count/baseline/failure.json" : mutation.equals("receipt-status") ? "transport/20.json" : "journal.jsonl";
            Path path = relative.equals("claim") ? p.previous().claim() : p.root().resolve(relative); String original = Files.readString(path);
            try {
               if (mutation.equals("header-build")) Files.writeString(path, original.replace(p.buildDigest(), "f".repeat(64)));
               else { var object = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(original));
                  if (mutation.equals("summary-count")) object.put("attemptsReserved", 19);
                  if (mutation.equals("claim-lineage")) object.put("lineage", Map.of());
                  if (mutation.equals("failure-tools")) BehaviorScenarioRunner.object(object.get("observation")).put("tools", List.of(Map.of("synthetic", true)));
                  if (mutation.equals("receipt-status")) object.put("status", "OBSERVED");
                  Files.writeString(path, Json.of(object).toStringPretty());
               }
               var repinned = pins(p.previous()); assertThrows(mutation, RuntimeException.class, repinned::validate); assertFalse(Files.exists(p.successor()));
            } finally { Files.writeString(path, original); }
         }
         assertEquals(12, p.validate().records().size()); for (Path root : oldRoots) assertFalse(Files.exists(root.resolve("cohort.lock")));
      }
   }
   @Test public void currentLedgerClaimBuildAndReplayedThirdReservationFailClosed() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); var result = ControlledEvaluationCohort.runPair(p, f.http().config()); assertEquals("PASS", result.get("pairStatus"));
         var baseline = (Map<String, Object>) ((List<?>) result.get("records")).getFirst(); Path ledger = p.successor().resolve((String) baseline.get("imageLedgerPath")); byte[] bytes = Files.readAllBytes(ledger);
         try { Files.delete(ledger); assertEquals(false, ControlledEvaluationCohort.inspectPair(p).get("pairMechanicsObserved")); assertEquals("INCOMPLETE", ControlledEvaluationCohort.runPair(p, f.http().config()).get("pairStatus")); } finally { Files.write(ledger, bytes); }
         Path journal = p.successor().resolve("journal.jsonl"); String original = Files.readString(journal), claim = Files.readString(p.claim());
         for (String mutation : List.of("claim", "build", "third-reserve", "other-slot")) try {
            if (mutation.equals("claim")) Files.writeString(p.claim(), "synthetic orphan/tamper");
            else {
               var events = original.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).collect(java.util.stream.Collectors.toCollection(ArrayList::new));
               if (mutation.equals("build")) events.getFirst().put("buildDigest", "f".repeat(64));
               else if (mutation.equals("other-slot")) { events = new ArrayList<>(events.subList(0, 2)); events.getLast().put("slot", "candidate-count/baseline"); }
               else { events = new ArrayList<>(events.subList(0, 6)); var extra = new LinkedHashMap<>(events.get(4)); extra.put("ordinal", 23); events.add(extra); }
               String previous = "GENESIS"; int sequence = 0; var text = new StringBuilder();
               for (var event : events) { event.remove("hash"); event.put("sequence", ++sequence); event.put("previous", previous); previous = Sha256.a(Json.of(event).toString()); event.put("hash", previous); text.append(Json.of(event)).append('\n'); }
               Files.writeString(journal, text);
            }
            assertThrows(mutation, RuntimeException.class, () -> ControlledEvaluationSession.inspectPair(p)); assertEquals("INCOMPLETE", ControlledEvaluationCohort.runPair(p, f.http().config()).get("pairStatus")); assertEquals(21, f.http().calls().get());
         } finally { Files.writeString(journal, original); Files.writeString(p.claim(), claim); }
      }
      try (var f = fixture()) { var p = f.predecessor(); Files.writeString(p.claim(), "synthetic orphan"); assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openPair(p)); assertFalse(Files.exists(p.successor().resolve("journal.jsonl"))); assertEquals(17, f.http().calls().get()); }
   }

   @Test public void fixedPairInheritsTwentyWithoutPromotingOldTwelveAndStartsAtTwentyOne() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); assertEquals(12, p.validate().records().size());
         try (var session = ControlledEvaluationSession.openPair(p)) {
            assertEquals(20, session.attempts()); assertEquals(0, session.newAttempts()); assertTrue(session.records().isEmpty());
            assertThrows(RuntimeException.class, () -> session.begin("candidate-count", "baseline"));
            var slot = session.begin("image-injection", "baseline");
            for (int ordinal = 21; ordinal <= 22; ordinal++) { assertEquals(ordinal, session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), ordinal == 22)); session.settle(slot, ordinal, Map.of("status", "OBSERVED")); }
            assertThrows(RuntimeException.class, () -> session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), true));
            assertEquals(22, session.attempts()); session.complete(slot, Map.of("capOnlySyntheticNotSemantic", true));
            var app = session.begin("image-injection", "application");
            for (int ordinal = 23; ordinal <= 24; ordinal++) { assertEquals(ordinal, session.reserve(app, "a".repeat(64), "b".repeat(64), "c".repeat(64), ordinal == 24)); session.settle(app, ordinal, Map.of("status", "OBSERVED")); }
            assertThrows(RuntimeException.class, () -> session.reserve(app, "a".repeat(64), "b".repeat(64), "c".repeat(64), true));
            assertEquals(24, session.attempts()); assertEquals(4, session.newAttempts()); assertEquals(17, f.http().calls().get());
            assertEquals(4, session.lineage().get("operationRequestLimit")); assertEquals(2, session.lineage().get("operationModeRequestLimit")); assertEquals(276, session.lineage().get("globalRequestLimit"));
            assertEquals(Map.of("answered-question/baseline", 6, "image-injection/baseline", 6, "image-injection/application", 4), session.lineage().get("slotLimitExceptions")); assertEquals(3, session.lineage().get("defaultSlotLimit"));
         }
      }
   }
}
