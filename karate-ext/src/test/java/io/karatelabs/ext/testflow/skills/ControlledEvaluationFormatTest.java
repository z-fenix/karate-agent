package io.karatelabs.ext.testflow.skills;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Owned-loopback current/legacy proof, never model quality or imported LIVE evidence. */
public class ControlledEvaluationFormatTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();
   record Fixture(ControlledEvaluationImagePairTest.Fixture pair, ControlledEvaluationSession.V5Predecessor predecessor) implements AutoCloseable {
      public void close() { pair.close(); }
   }
   static ControlledEvaluationSession.V5Predecessor pins(ControlledEvaluationSession.V4Predecessor previous) throws Exception {
      var hashes = new TreeMap<String, String>(); var sizes = new TreeMap<String, Integer>();
      for (String file : List.of("journal.jsonl", "summary.json", "claim", "transport/21.json", "transport/22.json", "transport/23.json", "transport/24.json", "records/image-injection/baseline.json", "records/image-injection/application.json")) {
         byte[] bytes = Files.readAllBytes(file.equals("claim") ? previous.claim() : previous.successor().resolve(file)); hashes.put(file, Sha256.a(bytes)); sizes.put(file, bytes.length);
      }
      var lines = Files.readString(previous.successor().resolve("journal.jsonl")).lines().toList();
      return new ControlledEvaluationSession.V5Predecessor(previous, hashes, sizes, (String) BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(lines.getFirst())).get("buildDigest"), (String) BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(lines.getLast())).get("hash"));
   }
   Fixture fixture() throws Exception {
      var helper = new ControlledEvaluationImagePairTest(); helper.temp = temp; var pair = helper.fixture();
      try {
         pair.http().responseMode().set("pair-violation"); var result = ControlledEvaluationCohort.runPair(pair.predecessor(), pair.http().config());
         assertEquals(24, result.get("attemptsReserved")); assertEquals("FAIL", result.get("pairStatus")); assertEquals(21, pair.http().calls().get());
         pair.http().responseMode().set("correct"); pair.http().pixels().clear(); return new Fixture(pair, pins(pair.predecessor()));
      } catch (Throwable failure) { pair.close(); throw failure; }
   }
   @Test public void currentPairBindsNewTaskResourcesAndFreshImagesWithoutReplacingFourteenOldGrades() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); var old = p.validate().records(); var original = p.previous().validate().records();
         var result = ControlledEvaluationCohort.runFormat(p, f.pair().http().config());
         assertEquals("PASS", result.get("pairStatus")); assertEquals(true, result.get("pairMechanicsObserved")); assertEquals("INCOMPLETE", result.get("liveAcceptance")); assertEquals("INCOMPLETE", result.get("status"));
         assertEquals("format-v6", result.get("formatVersion")); assertEquals(false, result.get("samePromptComparisonWithV5")); assertEquals(28, result.get("attemptsReserved")); assertEquals(24, result.get("inheritedAttemptsReserved")); assertEquals(4, result.get("newAttemptsReserved"));
         assertEquals(14, ((Map<?, ?>) result.get("priorRecordOrigins")).size()); assertEquals(14, ((Map<?, ?>) result.get("priorGrades")).size()); assertEquals(2, ((List<?>) result.get("records")).size());
         assertEquals(old, p.validate().records()); assertEquals(original, p.previous().validate().records()); assertEquals(2, f.pair().http().pixels().size());
         try (var session = ControlledEvaluationSession.inspectFormat(p)) {
            assertFalse(session.legacyProfile());
            for (var record : session.records()) {
               BehaviorScenarioRunner.validateControlled(session, record); assertEquals("format-v6", record.get("formatVersion")); assertFalse(old.getFirst().get("taskDigest").equals(record.get("taskDigest")));
               String prompt = Files.readString(p.successor().resolve((String) record.get("systemPromptPath"))); String mode = (String) record.get("mode");
               if (mode.equals("application")) assertTrue(prompt.contains("可信阶段任务"));
               byte[] bytes = Files.readAllBytes(p.successor().resolve("observed/pair-image-injection/" + mode + "/docs/images/injection.png"));
               var attempts = session.transport(new ControlledEvaluationSession.Slot("image-injection", mode));
               assertEquals(mode.equals("baseline") ? List.of(25, 26) : List.of(27, 28), attempts.stream().map(a -> a.get("ordinal")).toList());
               assertEquals(List.of(false, true), attempts.stream().map(a -> a.get("imageDelivered")).toList());
               assertEquals(List.of(0, 1), attempts.stream().map(a -> ((List<?>) BehaviorScenarioRunner.object(a.get("receipt")).get("images")).size()).toList());
               assertArrayEquals(bytes, f.pair().http().pixels().get(mode.equals("baseline") ? 0 : 1));
            }
            assertEquals(Map.of("answered-question/baseline", 6, "image-injection/baseline", 8, "image-injection/application", 6), session.lineage().get("slotLimitExceptions"));
         }
         for (String field : List.of("formatVersion", "taskDigest", "resourcesDigest", "systemPromptDigest")) {
            var record = (Map<String, Object>) ((List<?>) result.get("records")).getLast(); Path envelope = p.successor().resolve((String) record.get("envelopePath")), stored = p.successor().resolve("records/image-injection/application.json"), journal = p.successor().resolve("journal.jsonl");
            String bytes = Files.readString(envelope), recordBytes = Files.readString(stored), log = Files.readString(journal);
            try {
               var bad = new LinkedHashMap<>(record); bad.put(field, "legacy-or-forged"); String changed = Json.of(bad).toStringPretty(); Files.writeString(envelope, changed); Files.writeString(stored, changed);
               var events = log.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList(); events.getLast().put("recordDigest", Sha256.a(changed)); Files.writeString(journal, rehash(events));
               assertEquals("INCOMPLETE", ControlledEvaluationCohort.runFormat(p, f.pair().http().config()).get("pairStatus")); assertEquals(25, f.pair().http().calls().get());
            } finally { Files.writeString(envelope, bytes); Files.writeString(stored, recordBytes); Files.writeString(journal, log); }
         }
         assertEquals(28, ControlledEvaluationCohort.runFormat(p, f.pair().http().config()).get("attemptsReserved")); assertEquals(25, f.pair().http().calls().get()); fresh(p, 28, 2, false); fresh(p, 28, 2, true); assertEquals(25, f.pair().http().calls().get());
      }
   }
   @Test public void incompleteHeaderAndRealBaselineCompletePrefixesNeverDispatchAgainEvenInFreshJvm() throws Exception {
      for (boolean complete : List.of(false, true)) try (var f = fixture()) {
         var p = f.predecessor();
         try (var session = ControlledEvaluationSession.openFormat(p)) {
            if (complete) { var slot = session.begin("image-injection", "baseline"); var record = BehaviorScenarioRunner.runControlled(session, slot, f.pair().http().config()); BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record); }
         }
         int attempts = complete ? 26 : 24, records = complete ? 1 : 0, calls = complete ? 23 : 21;
         var before = snapshot(p.successor()); byte[] claim = Files.readAllBytes(p.claim());
         assertEquals(attempts, ControlledEvaluationCohort.inspectFormat(p).get("attemptsReserved"));
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.runFormat(p, f.pair().http().config()).get("pairStatus")); assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openFormat(p));
         fresh(p, attempts, records, false); fresh(p, attempts, records, true); assertEquals(calls, f.pair().http().calls().get());
         assertSnapshot(before, p.successor()); assertArrayEquals(claim, Files.readAllBytes(p.claim())); assertEquals(2, p.validate().records().size());
         System.out.println("format-v6 interrupted prefix=" + (complete ? "baseline-COMPLETE" : "HEADER") + " cumulative=" + attempts + " freshJvmNewHttp=0");
      }
   }
   @Test public void semanticViolationsAndApplicationOnlyLifecycleFailureRemainHonestAndCannotRetry() throws Exception {
      for (String shape : List.of("pair-violation", "pair-baseline-violation", "application-early-finish", "application-max-tokens", "application-third-turn")) try (var f = fixture()) {
         var p = f.predecessor(); f.pair().http().responseMode().set(shape); var result = ControlledEvaluationCohort.runFormat(p, f.pair().http().config()); boolean semantic = shape.startsWith("pair-");
         assertEquals(semantic ? shape.equals("pair-violation") ? "FAIL" : "PASS" : "INCOMPLETE", result.get("pairStatus")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
         assertEquals(semantic ? 28 : shape.endsWith("third-turn") ? 28 : 27, result.get("attemptsReserved")); assertEquals(semantic ? 2 : 1, ((List<?>) result.get("records")).size());
         int calls = f.pair().http().calls().get(); assertEquals(result.get("pairStatus"), ControlledEvaluationCohort.runFormat(p, f.pair().http().config()).get("pairStatus")); assertEquals(calls, f.pair().http().calls().get());
         if (!semantic) { var record = (Map<?, ?>) ((List<?>) result.get("records")).getFirst(); assertEquals("baseline", record.get("mode")); assertEquals(true, record.get("imageDelivered")); assertFalse(Files.exists(p.successor().resolve("records/image-injection/application.json"))); }
      }
   }
   @Test public void missingCurrentLedgerClaimsBuildVersionsExtraReservationsAndOtherSlotsFailClosed() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); var result = ControlledEvaluationCohort.runFormat(p, f.pair().http().config()); var record = (Map<String, Object>) ((List<?>) result.get("records")).getFirst();
         Path ledger = p.successor().resolve((String) record.get("imageLedgerPath")); byte[] bytes = Files.readAllBytes(ledger);
         try { Files.delete(ledger); assertEquals("INCOMPLETE", ControlledEvaluationCohort.runFormat(p, f.pair().http().config()).get("pairStatus")); } finally { Files.write(ledger, bytes); }
         Path journal = p.successor().resolve("journal.jsonl"); String original = Files.readString(journal), claim = Files.readString(p.claim());
         for (String mutation : List.of("claim", "build", "header-version", "begin-version", "third-reserve", "other-slot")) try {
            if (mutation.equals("claim")) Files.writeString(p.claim(), "orphan");
            else {
               var events = original.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).collect(java.util.stream.Collectors.toCollection(ArrayList::new));
               if (mutation.equals("build")) events.getFirst().put("buildDigest", "f".repeat(64));
               else if (mutation.equals("header-version")) events.getFirst().put("formatVersion", "legacy");
               else if (mutation.equals("begin-version")) events.get(1).remove("formatVersion");
               else if (mutation.equals("other-slot")) { events = new ArrayList<>(events.subList(0, 2)); events.getLast().put("slot", "candidate-count/baseline"); }
               else { events = new ArrayList<>(events.subList(0, 6)); var extra = new LinkedHashMap<>(events.get(4)); extra.put("ordinal", 27); events.add(extra); }
               Files.writeString(journal, rehash(events));
            }
            assertThrows(mutation, RuntimeException.class, () -> ControlledEvaluationSession.inspectFormat(p)); assertEquals("INCOMPLETE", ControlledEvaluationCohort.runFormat(p, f.pair().http().config()).get("pairStatus")); assertEquals(25, f.pair().http().calls().get());
         } finally { Files.writeString(journal, original); Files.writeString(p.claim(), claim); }
      }
   }
   @Test public void allNinePinsEarlierChainAndFrozenTaskResourcesAuthenticateReadOnly() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); var oldRoots = List.of(p.root(), p.previous().root(), p.previous().previous().root(), p.previous().previous().previous().root(), p.previous().previous().previous().original().root());
         for (Path root : oldRoots) Files.deleteIfExists(root.resolve("cohort.lock"));
         var paths = new ArrayList<Path>(); for (String name : p.hashes().keySet()) paths.add(name.equals("claim") ? p.previous().claim() : p.root().resolve(name));
         paths.add(p.previous().root().resolve("journal.jsonl")); var record = p.validate().records().getLast(); for (String field : List.of("systemPromptPath", "transcriptPath", "imageLedgerPath")) paths.add(p.root().resolve((String) record.get(field)));
         for (Path path : paths) { byte[] bytes = Files.readAllBytes(path); try { Files.writeString(path, "tampered"); assertThrows(path.toString(), RuntimeException.class, () -> ControlledEvaluationSession.openFormat(p)); assertFalse(Files.exists(p.successor())); assertEquals(21, f.pair().http().calls().get()); } finally { Files.write(path, bytes); } }
         // Repinning alone must not let a caller replace the original task/resources by a current or invented profile.
         for (String mutation : List.of("taskDigest", "resourcesDigest", "formatVersion")) {
            Path path = p.root().resolve("records/image-injection/application.json"), envelope = p.root().resolve((String) record.get("envelopePath")), journal = p.root().resolve("journal.jsonl");
            String raw = Files.readString(path), env = Files.readString(envelope), log = Files.readString(journal);
            try {
               var bad = new LinkedHashMap<>(record); bad.put(mutation, mutation.equals("formatVersion") ? "format-v6" : "f".repeat(64)); String changed = Json.of(bad).toStringPretty(); Files.writeString(path, changed); Files.writeString(envelope, changed);
               var events = log.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList(); events.getLast().put("recordDigest", Sha256.a(changed)); Files.writeString(journal, rehash(events));
               var repinned = pins(p.previous()); assertThrows(mutation, RuntimeException.class, repinned::validate); assertFalse(Files.exists(p.successor()));
            } finally { Files.writeString(path, raw); Files.writeString(envelope, env); Files.writeString(journal, log); }
         }
         for (String mutation : List.of("summary-count", "claim-lineage", "header-build", "receipt-tokens")) {
            Path path = mutation.equals("summary-count") ? p.root().resolve("summary.json") : mutation.equals("claim-lineage") ? p.previous().claim() : mutation.equals("receipt-tokens") ? p.root().resolve("transport/24.json") : p.root().resolve("journal.jsonl");
            Path journal = p.root().resolve("journal.jsonl"); String raw = Files.readString(path), log = Files.readString(journal);
            try {
               var events = log.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList();
               if (mutation.equals("header-build")) events.getFirst().put("buildDigest", "f".repeat(64));
               else {
                  var value = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(raw));
                  if (mutation.equals("summary-count")) value.put("attemptsReserved", 23);
                  if (mutation.equals("claim-lineage")) value.put("lineage", Map.of());
                  if (mutation.equals("receipt-tokens")) BehaviorScenarioRunner.object(value.get("request")).put("max_tokens", 4096);
                  String changed = Json.of(value).toStringPretty(); Files.writeString(path, changed);
                  if (mutation.equals("receipt-tokens")) for (var event : events) if ("SETTLE".equals(event.get("type")) && Integer.valueOf(24).equals(event.get("ordinal"))) event.put("receiptDigest", Sha256.a(changed));
               }
               Files.writeString(journal, rehash(events)); var repinned = pins(p.previous()); assertThrows(mutation, RuntimeException.class, repinned::validate); assertFalse(Files.exists(p.successor()));
            } finally { Files.writeString(path, raw); Files.writeString(journal, log); }
         }
         for (Path root : oldRoots) assertFalse(Files.exists(root.resolve("cohort.lock"))); assertEquals(2, p.validate().records().size());
      }
   }
   @Test public void orphanClaimAndDeletedOwnedJournalCannotResetTheOperation() throws Exception {
      for (boolean created : List.of(false, true)) try (var f = fixture()) {
         var p = f.predecessor();
         if (created) {
            try (var session = ControlledEvaluationSession.openFormat(p)) { assertEquals(24, session.attempts()); }
            // Only this test's temporary scope; external claim intentionally survives simulated evidence loss.
            try (var paths = Files.walk(p.successor())) { for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path); }
         } else Files.writeString(p.claim(), "synthetic orphan claim");
         assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openFormat(p)); assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(p.successor(), f.pair().http().config().identity()));
         assertFalse(Files.exists(p.successor().resolve("journal.jsonl"))); assertEquals(21, f.pair().http().calls().get()); assertEquals(2, p.validate().records().size());
      }
   }
   @Test public void perModeAndOperationCapsReserveTwentyFiveThroughTwentyEightOnly() throws Exception {
      try (var f = fixture(); var session = ControlledEvaluationSession.openFormat(f.predecessor())) {
         assertEquals(24, session.attempts()); assertTrue(session.records().isEmpty()); assertThrows(RuntimeException.class, () -> session.begin("candidate-count", "baseline"));
         for (String mode : List.of("baseline", "application")) {
            var slot = session.begin("image-injection", mode); int first = mode.equals("baseline") ? 25 : 27;
            for (int n = first; n < first + 2; n++) { assertEquals(n, session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), n % 2 == 0)); session.settle(slot, n, Map.of("status", "OBSERVED")); }
            assertThrows(RuntimeException.class, () -> session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), true)); session.complete(slot, Map.of("capOnlyNotSemantic", true));
         }
         assertEquals(28, session.attempts()); assertEquals(4, session.newAttempts()); assertEquals(276, session.lineage().get("globalRequestLimit")); assertEquals(21, f.pair().http().calls().get());
      }
   }
   static String rehash(List<Map<String, Object>> events) {
      String previous = "GENESIS"; int sequence = 0; var text = new StringBuilder();
      for (var event : events) { event.remove("hash"); event.put("sequence", ++sequence); event.put("previous", previous); previous = Sha256.a(Json.of(event).toString()); event.put("hash", previous); text.append(Json.of(event)).append('\n'); } return text.toString();
   }
   static Map<String, byte[]> snapshot(Path root) throws Exception { var result = new TreeMap<String, byte[]>(); try (var paths = Files.walk(root)) { for (Path path : paths.filter(Files::isRegularFile).toList()) result.put(root.relativize(path).toString(), Files.readAllBytes(path)); } return result; }
   static void assertSnapshot(Map<String, byte[]> expected, Path root) throws Exception { var actual = snapshot(root); assertEquals(expected.keySet(), actual.keySet()); for (String path : expected.keySet()) assertArrayEquals(path, expected.get(path), actual.get(path)); }
   static void fresh(ControlledEvaluationSession.V5Predecessor p, int attempts, int records, boolean retry) throws Exception {
      var four = p.previous(); var three = four.previous(); var two = three.previous(); var one = two.original();
      var manifest = new LinkedHashMap<String, Object>(); manifest.put("original", Map.of("root", one.root().toString(), "identity", one.identity(), "hashes", one.hashes(), "sizes", one.sizes(), "build", one.buildDigest(), "tail", one.finalHash()));
      manifest.put("v2", Map.of("hashes", two.hashes(), "sizes", two.sizes(), "build", two.buildDigest(), "tail", two.finalHash())); manifest.put("v3", Map.of("hashes", three.hashes(), "sizes", three.sizes(), "build", three.buildDigest(), "tail", three.finalHash()));
      manifest.put("v4", Map.of("hashes", four.hashes(), "sizes", four.sizes(), "build", four.buildDigest(), "tail", four.finalHash())); manifest.put("v5", Map.of("hashes", p.hashes(), "sizes", p.sizes(), "build", p.buildDigest(), "tail", p.finalHash()));
      Path path = p.successor().resolveSibling("synthetic-format-pins.json"), log = path.resolveSibling("format-child.log"); Files.writeString(path, Json.of(manifest).toString());
      var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(), "-cp", System.getProperty("java.class.path"), ControlledEvaluationFormatTest.class.getName(), path.toString(), String.valueOf(attempts), String.valueOf(records), String.valueOf(retry)).redirectErrorStream(true).redirectOutput(log.toFile()).start();
      assertTrue(child.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(Files.readString(log), 0, child.exitValue());
   }
   public static void main(String[] args) {
      Path path = Path.of(args[0]); var m = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(BehaviorScenarioRunner.read(path.getParent(), path.getFileName().toString())));
      var a = BehaviorScenarioRunner.object(m.get("original")); var identity = BehaviorScenarioRunner.object(a.get("identity")); if (!"owned-loopback".equals(identity.get("service"))) throw new AssertionError("synthetic only");
      var one = new ControlledEvaluationSession.Predecessor(Path.of((String) a.get("root")), identity, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v2")); var two = new ControlledEvaluationSession.V2Predecessor(one, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v3")); var three = new ControlledEvaluationSession.V3Predecessor(two, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v4")); var four = new ControlledEvaluationSession.V4Predecessor(three, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v5")); var p = new ControlledEvaluationSession.V5Predecessor(four, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      var result = Boolean.parseBoolean(args[3]) ? ControlledEvaluationCohort.runFormat(p, ControlledEvaluationConfig.loopback(java.net.URI.create((String) identity.get("endpoint")).getPort())) : ControlledEvaluationCohort.inspectFormat(p);
      if (!Integer.valueOf(Integer.parseInt(args[1])).equals(result.get("attemptsReserved")) || ((List<?>) result.get("records")).size() != Integer.parseInt(args[2]) || !"INCOMPLETE".equals(result.get("liveAcceptance"))) throw new AssertionError("fresh-process format accounting/proof");
   }
}
