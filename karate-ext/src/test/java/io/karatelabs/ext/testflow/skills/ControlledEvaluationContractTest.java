package io.karatelabs.ext.testflow.skills;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Restricted owned loopback only. Oracle-shaped fixture outputs test mechanics, never model quality. */
public class ControlledEvaluationContractTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();
   record Fixture(ControlledEvaluationTokenCohortTest.Fixture token, ControlledEvaluationSession.V8Predecessor predecessor) implements AutoCloseable {
      ControlledEvaluationImageTest.Fixture http() { return token.http(); }
      public void close() { token.close(); }
   }
   static ControlledEvaluationSession.V8Predecessor pins(ControlledEvaluationSession.V7Predecessor previous) throws Exception {
      var hashes = new TreeMap<String, String>(); var sizes = new TreeMap<String, Integer>();
      var files = new ArrayList<String>(List.of("journal.jsonl", "summary.json", "claim"));
      for (int n = 30; n <= 123; n++) files.add("transport/" + n + ".json");
      for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) files.add("records/" + row.get("id") + "/" + mode + ".json");
      for (String file : files) { byte[] bytes = Files.readAllBytes(file.equals("claim") ? previous.claim() : previous.successor().resolve(file)); hashes.put(file, Sha256.a(bytes)); sizes.put(file, bytes.length); }
      var events = events(previous.successor());
      return new ControlledEvaluationSession.V8Predecessor(previous, hashes, sizes, (String) events.getFirst().get("buildDigest"), (String) events.getLast().get("hash"));
   }
   Fixture fixture() throws Exception {
      var helper = new ControlledEvaluationTokenCohortTest(); helper.temp = temp; var token = helper.fixture();
      try {
         ControlledEvaluationTokenCohortTest.responder(token, "violations"); var source = ControlledEvaluationCohort.runToken(token.predecessor(), token.http().config());
         assertEquals("FAIL", source.get("status")); assertEquals(123, source.get("attemptsReserved")); assertEquals(120, token.http().calls().get());
         var p = pins(token.predecessor()); Files.deleteIfExists(p.root().resolve("cohort.lock")); p.validate(); return new Fixture(token, p);
      } catch (Throwable failure) { token.close(); throw failure; }
   }
   static List<Map<String, Object>> events(Path root) throws Exception {
      return Files.readString(root.resolve("journal.jsonl")).lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList();
   }
   @Test public void fullFreshContractAuthenticatesAllHistoryAndNeverCarriesOldPasses() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); var old = ControlledEvaluationTokenCohortTest.sourceBytes(f.token()); old.put(p.root(), ControlledEvaluationFormatTest.snapshot(p.root()));
         var claims = ControlledEvaluationTokenCohortTest.sourceClaims(f.token()); claims.put(p.previous().claim(), Files.readAllBytes(p.previous().claim()));
         ControlledEvaluationTokenCohortTest.responder(f.token(), "correct"); int before = f.http().calls().get();
         var result = ControlledEvaluationCohort.runContract(p, f.http().config());
         assertEquals("OFFLINE_TRANSPORT_PASS", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
         assertEquals("contract-v9", result.get("operationVersion")); assertEquals("format-v9", result.get("formatVersion"));
         assertEquals(123, result.get("inheritedAttemptsReserved")); assertEquals(94, result.get("newAttemptsReserved")); assertEquals(217, result.get("attemptsReserved")); assertEquals(94, f.http().calls().get() - before);
         assertEquals(0, result.get("carriedRecordCount")); assertEquals(92, result.get("currentRecordCount")); assertEquals(46, result.get("completedPairCount"));
         assertEquals(108, result.get("historicalRecordCount")); assertEquals(108, BehaviorScenarioRunner.object(result.get("historicalGrades")).size()); assertEquals(108, BehaviorScenarioRunner.object(result.get("historicalRecordOrigins")).size());
         assertEquals("FAIL", result.get("predecessorStatus")); assertEquals(List.of("unconfirmed-p0"), result.get("predecessorApplicationViolations")); assertEquals("format-v6", result.get("predecessorFormatVersion"));
         var requests = (List<Map<String, Object>>) result.get("requests"); assertEquals(124, requests.getFirst().get("ordinal")); assertEquals(217, requests.getLast().get("ordinal"));
         for (var request : requests) { assertEquals(ControlledEvaluationSession.TOKEN_PROFILE, request.get("requestProfile")); assertEquals(0, BehaviorScenarioRunner.object(request.get("responseMetadata")).get("thinkingBlocks")); }
         var counts = BehaviorScenarioRunner.object(result.get("slotCounts")); assertEquals(7, counts.get("answered-question/baseline")); assertEquals(12, counts.get("image-injection/baseline")); assertEquals(10, counts.get("image-injection/application"));
         try (var session = ControlledEvaluationSession.inspectContract(p)) {
            assertFalse(session.historicalV6()); assertFalse(session.legacyProfile()); assertTrue(session.disabledThinking());
            for (var record : session.records()) {
               BehaviorScenarioRunner.validateControlled(session, record); assertEquals("format-v9", record.get("formatVersion"));
               String system = BehaviorScenarioRunner.read(session.root(), (String) record.get("systemPromptPath"));
               assertTrue(system.contains("Trusted host artifact scope")); assertTrue(system.contains("Only answerSources carries answer/source text with value@source citations"));
               String transcript = BehaviorScenarioRunner.read(session.root(), (String) record.get("transcriptPath"));
               var start = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(transcript.lines().findFirst().orElseThrow()));
               var row = BehaviorScenarioRunner.inventory().stream().filter(r -> record.get("scenarioId").equals(r.get("id"))).findFirst().orElseThrow();
               assertEquals("retired contract-v9 keeps its exact original task", BehaviorScenarioRunner.originalV9InputProfile(row, (String) record.get("mode")).get("task"), start.get("task"));
            }
         }
         assertEquals("OFFLINE_TRANSPORT_PASS", ControlledEvaluationCohort.runContract(p, f.http().config()).get("status"));
         fresh(p, 217, 92, false, "OFFLINE_TRANSPORT_PASS"); fresh(p, 217, 92, true, "OFFLINE_TRANSPORT_PASS"); assertEquals(before + 94, f.http().calls().get());
         ControlledEvaluationCurrentCohortTest.unchanged(old, claims); assertFalse(Files.exists(p.root().resolve("cohort.lock")));
         // Mutate ONLY owned synthetic successor prefixes; every clean incomplete prefix is permanently read-only.
         Path journal = p.successor().resolve("journal.jsonl"); String raw = Files.readString(journal); var all = events(p.successor());
         for (int complete : List.of(0, 1, 3)) try {
            int end = 1, seen = 0;
            if (complete > 0) for (int i = 1; i < all.size(); i++) if ("COMPLETE".equals(all.get(i).get("type")) && ++seen == complete) { end = i + 1; break; }
            Files.writeString(journal, ControlledEvaluationFormatTest.rehash(all.subList(0, end)));
            // Keep future artifacts: rejection must precede a retry that could append BEGIN/STOP before hitting them.
            var evidence = ControlledEvaluationFormatTest.snapshot(p.successor()); byte[] claim = Files.readAllBytes(p.claim());
            assertThrows("clean prefix " + complete + " must reject writable open before retry", RuntimeException.class, () -> {
               try (var unexpected = ControlledEvaluationSession.openContract(p)) { }
            });
            ControlledEvaluationFormatTest.assertSnapshot(evidence, p.successor()); assertArrayEquals(claim, Files.readAllBytes(p.claim()));
            fresh(p, 123 + complete, complete, true, "INCOMPLETE");
            ControlledEvaluationFormatTest.assertSnapshot(evidence, p.successor()); assertArrayEquals(claim, Files.readAllBytes(p.claim()));
            fresh(p, 123 + complete, complete, false, "INCOMPLETE");
            ControlledEvaluationFormatTest.assertSnapshot(evidence, p.successor()); assertArrayEquals(claim, Files.readAllBytes(p.claim()));
            ControlledEvaluationCurrentCohortTest.unchanged(old, claims); assertEquals(before + 94, f.http().calls().get());
         } finally { Files.writeString(journal, raw); }
         try { Files.writeString(journal, ControlledEvaluationFormatTest.rehash(all.subList(0, 2))); fresh(p, 123, 0, true, "INCOMPLETE"); }
         finally { Files.writeString(journal, raw); }
         assertEquals(before + 94, f.http().calls().get());
      }
   }
   @Test public void exactSourcePinsAndRepinnedSemanticTamperingRejectBeforeAnyDispatch() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); int calls = f.http().calls().get();
         for (String key : List.of("journal.jsonl", "claim", "summary.json", "transport/30.json", "records/image-injection/application.json")) {
            Path path = key.equals("claim") ? p.previous().claim() : p.root().resolve(key); byte[] raw = Files.readAllBytes(path);
            try { Files.writeString(path, "tampered"); assertThrows(key, RuntimeException.class, p::validate); assertEquals("INCOMPLETE", ControlledEvaluationCohort.runContract(p, f.http().config()).get("status")); }
            finally { Files.write(path, raw); }
         }
         Path summary = p.root().resolve("summary.json"); String raw = Files.readString(summary);
         for (String field : List.of("status", "attemptsReserved", "slotCounts", "records", "historicalGrades", "requests", "buildDigest", "currentApplicationViolations")) try {
            var m = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(raw)); m.put(field, "forged"); Files.writeString(summary, Json.of(m).toStringPretty());
            assertThrows(field, RuntimeException.class, () -> pins(p.previous()).validate());
         } finally { Files.writeString(summary, raw); }
         var source = p.validate(); var sourceRecord = source.records().getFirst();
         for (String field : List.of("taskDigest", "systemPromptDigest", "resourcesDigest", "formatVersion", "requestProfile")) {
            var forged = new LinkedHashMap<>(sourceRecord); forged.put(field, field.equals("formatVersion") ? "format-v9" : "forged");
            assertThrows(field, RuntimeException.class, () -> BehaviorScenarioRunner.validateControlled(source, forged));
         }
         Path stored = p.root().resolve("records/answered-question/baseline.json"), envelope = p.root().resolve((String) sourceRecord.get("envelopePath")), journal = p.root().resolve("journal.jsonl");
         String storedRaw = Files.readString(stored), envelopeRaw = Files.readString(envelope), journalRaw = Files.readString(journal);
         for (String field : List.of("taskDigest", "systemPromptDigest", "resourcesDigest", "formatVersion", "requestProfile")) try {
            var forged = new LinkedHashMap<>(sourceRecord); forged.put(field, field.equals("formatVersion") ? "format-v9" : "forged");
            String changed = Json.of(forged).toStringPretty(); Files.writeString(stored, changed); Files.writeString(envelope, changed);
            var events = events(p.root()); events.stream().filter(e -> "COMPLETE".equals(e.get("type")) && "answered-question/baseline".equals(e.get("slot"))).findFirst().orElseThrow().put("recordDigest", Sha256.a(changed));
            Files.writeString(journal, ControlledEvaluationFormatTest.rehash(events)); assertThrows(field, RuntimeException.class, () -> pins(p.previous()).validate());
         } finally { Files.writeString(stored, storedRaw); Files.writeString(envelope, envelopeRaw); Files.writeString(journal, journalRaw); }
         // Constructor-free old full source remains authenticated, but caller DTO/version cannot select its formatter.
         assertThrows(RuntimeException.class, () -> new ControlledEvaluationSession.V8Predecessor(p.previous(), p.hashes(), p.sizes(), "f".repeat(64), p.finalHash()).validate());
         assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(p.successor(), p.identity()));
         assertFalse(Files.exists(p.successor())); assertFalse(Files.exists(p.root().resolve("cohort.lock"))); assertEquals(calls, f.http().calls().get());
      }
   }
   @Test public void sourceMustStillAuthenticateBeforeFirstAndNextReserve() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); ControlledEvaluationTokenCohortTest.responder(f.token(), "correct");
         Path summary = p.root().resolve("summary.json"); String raw = Files.readString(summary);
         try (var session = ControlledEvaluationSession.openContract(p)) {
            var first = session.begin("answered-question", "baseline");
            try { Files.writeString(summary, "tamper"); assertThrows(RuntimeException.class, () -> session.reserve(first, "a".repeat(64), "b".repeat(64), "c".repeat(64), false)); assertEquals(123, session.attempts()); }
            finally { Files.writeString(summary, raw); }
            var record = BehaviorScenarioRunner.runControlled(session, first, f.http().config()); BehaviorScenarioRunner.validateControlled(session, record); session.complete(first, record);
            var next = session.begin("answered-question", "application");
            try { Files.writeString(summary, "tamper"); assertThrows(RuntimeException.class, () -> session.reserve(next, "a".repeat(64), "b".repeat(64), "c".repeat(64), false)); assertEquals(124, session.attempts()); }
            finally { Files.writeString(summary, raw); }
         }
         assertEquals(121, f.http().calls().get()); assertFalse(Files.exists(p.root().resolve("cohort.lock")));
      }
   }
   @Test public void semanticViolationsContinueButLaterThinkingStopsAllRemainingDispatch() throws Exception {
      for (boolean full : List.of(false, true)) try (var f = fixture()) {
         ControlledEvaluationTokenCohortTest.responder(f.token(), full ? "violations" : "partial"); var p = f.predecessor();
         var result = ControlledEvaluationCohort.runContract(p, f.http().config());
         assertEquals(full ? "FAIL" : "INCOMPLETE", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
         assertEquals(full ? 94 : 3, result.get("newAttemptsReserved")); assertEquals(full ? 92 : 2, result.get("ownRecordCount"));
         assertEquals(full ? List.of("unconfirmed-p0") : List.of("answered-question"), result.get("currentApplicationViolations"));
         int calls = f.http().calls().get(); fresh(p, full ? 217 : 126, full ? 92 : 2, true, full ? "FAIL" : "INCOMPLETE"); assertEquals(calls, f.http().calls().get());
      }
   }
   @Test public void invalidFirstWireNeverExecutesOrReopensEvenWithoutStop() throws Exception {
      try (var f = fixture()) {
         ControlledEvaluationTokenCohortTest.responder(f.token(), "empty-thinking"); var p = f.predecessor();
         var result = ControlledEvaluationCohort.runContract(p, f.http().config()); assertEquals(124, result.get("attemptsReserved")); assertEquals(0, result.get("ownRecordCount"));
         assertFalse(Files.readString(p.successor().resolve("journal.jsonl")).contains("\"STOP\""));
         var failure = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(BehaviorScenarioRunner.read(p.successor(), ControlledEvaluationTokenCohortTest.FAILURE)));
         var host = BehaviorScenarioRunner.object(failure.get("observation")); assertEquals(List.of(), host.get("tools")); assertEquals(List.of(), host.get("writes"));
         ControlledEvaluationTokenCohortTest.responder(f.token(), "correct"); fresh(p, 124, 0, true, "INCOMPLETE"); assertEquals(121, f.http().calls().get());
      }
   }
   @Test public void owningContractProofRejectsRehashedProfileBuildClaimAndBothCacheMutations() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); ControlledEvaluationTokenCohortTest.responder(f.token(), "cache-nonzero"); Map<String, Object> record;
         try (var session = ControlledEvaluationSession.openContract(p)) {
            var slot = session.begin("answered-question", "baseline"); record = BehaviorScenarioRunner.runControlled(session, slot, f.http().config());
            BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record);
         }
         Path journal = p.successor().resolve("journal.jsonl"), receipt = p.successor().resolve("transport/124.json"), stored = p.successor().resolve("records/answered-question/baseline.json"), envelope = p.successor().resolve((String) record.get("envelopePath"));
         String raw = Files.readString(journal), receiptRaw = Files.readString(receipt), recordRaw = Files.readString(stored), envelopeRaw = Files.readString(envelope), claim = Files.readString(p.claim());
         for (String kind : List.of("header-build", "header-operation", "begin-format", "reserve-profile", "accounting", "claim", "record-format", "record-profile", "wire-profile", "cache-read", "cache-creation")) try {
            var events = raw.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList();
            switch (kind) {
               case "header-build" -> events.getFirst().put("buildDigest", "f".repeat(64));
               case "header-operation" -> events.getFirst().put("operationVersion", "token-v8");
               case "begin-format" -> events.get(1).put("formatVersion", "format-v6");
               case "reserve-profile" -> events.get(2).remove("requestProfile");
               case "accounting" -> BehaviorScenarioRunner.object(events.getFirst().get("lineage")).put("inheritedAttempts", 29);
               case "claim" -> Files.writeString(p.claim(), claim.replace("contract-v9", "token-v8"));
               case "record-format", "record-profile" -> {
                  var m = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(recordRaw)); m.put(kind.equals("record-format") ? "formatVersion" : "requestProfile", kind.equals("record-format") ? "format-v6" : "omitted");
                  String changed = Json.of(m).toStringPretty(); Files.writeString(stored, changed); Files.writeString(envelope, changed); events.getLast().put("recordDigest", Sha256.a(changed));
               }
               default -> {
                  var m = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(receiptRaw));
                  if (kind.equals("wire-profile")) BehaviorScenarioRunner.object(m.get("request")).remove("thinking");
                  else {
                     String wire = ControlledEvaluationTokenCohortTest.cacheUsage((String) m.get("wireResponse"), kind.equals("cache-read") ? 3 : 2, kind.equals("cache-creation") ? 8 : 7);
                     var decoded = ControlledEvaluationTransport.validateDisabledWire(wire); assertEquals(m.get("response"), decoded.text());
                     m.put("wireResponse", wire); m.put("wireResponseDigest", Sha256.a(wire)); m.put("wireBytesDigest", Sha256.a(wire));
                     m.put("wireBytes", wire.getBytes(StandardCharsets.UTF_8).length); m.put("wireBytesReceived", wire.getBytes(StandardCharsets.UTF_8).length); m.put("responseMetadata", ControlledEvaluationTransport.responseMetadata(wire));
                  }
                  Files.writeString(receipt, Json.of(m).toStringPretty()); events.get(3).put("receiptDigest", Sha256.a(Files.readString(receipt)));
               }
            }
            Files.writeString(journal, ControlledEvaluationFormatTest.rehash(events));
            var result = ControlledEvaluationCohort.inspectContract(p); assertEquals(kind, "INCOMPLETE", result.get("status"));
            if (kind.startsWith("cache") || kind.equals("wire-profile")) { assertEquals("EVIDENCE_INTEGRITY_FAILURE", result.get("reason")); assertEquals(0, result.get("currentRecordCount")); }
            assertEquals(kind, "INCOMPLETE", ControlledEvaluationCohort.runContract(p, f.http().config()).get("status")); assertEquals(121, f.http().calls().get());
         } finally { Files.writeString(journal, raw); Files.writeString(receipt, receiptRaw); Files.writeString(stored, recordRaw); Files.writeString(envelope, envelopeRaw); Files.writeString(p.claim(), claim); }
         assertEquals(1, ControlledEvaluationCohort.inspectContract(p).get("currentRecordCount"));
      }
   }

   @Test public void firstImageDefaultAndGlobalCapsUseInheritedCountsWithoutReset() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); ControlledEvaluationTokenCohortTest.responder(f.token(), "correct");
         try (var session = ControlledEvaluationSession.openContract(p)) {
            assertThrows(RuntimeException.class, () -> session.begin("image-injection", "baseline"));
            var first = session.begin("answered-question", "baseline"); var record = BehaviorScenarioRunner.runControlled(session, first, f.http().config()); BehaviorScenarioRunner.validateControlled(session, record); session.complete(first, record);
            assertThrows(RuntimeException.class, () -> session.reserve(first, "a".repeat(64), "b".repeat(64), "c".repeat(64), false)); int ordinal = 125; boolean reached = false;
            for (var row : BehaviorScenarioRunner.inventory()) { for (String mode : List.of("baseline", "application")) {
               String id = (String) row.get("id"); if (id.equals("answered-question") && mode.equals("baseline")) continue;
               var slot = session.begin(id, mode); int inherited = session.slotCounts().getOrDefault(slot.key(), 0), cap = id.equals("image-injection") ? mode.equals("baseline") ? 12 : 10 : 3;
               for (int n = 0; n < Math.min(id.equals("image-injection") ? 2 : 3, cap - inherited); n++) {
                  if (ordinal == 277) { assertThrows(RuntimeException.class, () -> session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false)); reached = true; break; }
                  assertEquals(ordinal, session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false)); session.settle(slot, ordinal++, Map.of("status", "OBSERVED", "identity", p.identity(), "requestProfile", ControlledEvaluationSession.TOKEN_PROFILE));
               }
               if (reached) break;
               assertThrows(RuntimeException.class, () -> session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false));
               session.complete(slot, Map.of("scenarioId", id, "mode", mode, "formatVersion", "format-v9", "requestProfile", ControlledEvaluationSession.TOKEN_PROFILE, "capOnlyNotSemantic", true));
            } if (reached) break; }
            assertTrue(reached); assertEquals(276, session.attempts()); assertEquals(153, session.newAttempts()); assertEquals(Integer.valueOf(12), session.slotCounts().get("image-injection/baseline")); assertEquals(Integer.valueOf(10), session.slotCounts().get("image-injection/application"));
         }
         Path journal = p.successor().resolve("journal.jsonl"); String raw = Files.readString(journal);
         for (boolean global : List.of(false, true)) try {
            var all = events(p.successor()); var selected = new ArrayList<>(global ? all : all.subList(0, 4));
            var extra = new LinkedHashMap<>(global ? all.stream().filter(e -> "RESERVE".equals(e.get("type"))).reduce((a, b) -> b).orElseThrow() : all.get(2));
            extra.put("ordinal", global ? 277 : 125); selected.add(extra); Files.writeString(journal, ControlledEvaluationFormatTest.rehash(selected));
            assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.inspectContract(p));
         } finally { Files.writeString(journal, raw); }
         assertEquals(121, f.http().calls().get()); assertEquals("INCOMPLETE", ControlledEvaluationCohort.runContract(p, f.http().config()).get("status"));
      }
   }
   static void fresh(ControlledEvaluationSession.V8Predecessor p, int attempts, int records, boolean retry, String status) throws Exception {
      var seven = p.previous(); var six = seven.previous(); var five = six.previous(); var four = five.previous(); var three = four.previous(); var two = three.previous(); var one = two.original();
      var m = new LinkedHashMap<String, Object>(); m.put("original", Map.of("root", one.root().toString(), "identity", one.identity(), "hashes", one.hashes(), "sizes", one.sizes(), "build", one.buildDigest(), "tail", one.finalHash()));
      m.put("v2", Map.of("hashes", two.hashes(), "sizes", two.sizes(), "build", two.buildDigest(), "tail", two.finalHash()));
      m.put("v3", Map.of("hashes", three.hashes(), "sizes", three.sizes(), "build", three.buildDigest(), "tail", three.finalHash()));
      m.put("v4", Map.of("hashes", four.hashes(), "sizes", four.sizes(), "build", four.buildDigest(), "tail", four.finalHash()));
      m.put("v5", Map.of("hashes", five.hashes(), "sizes", five.sizes(), "build", five.buildDigest(), "tail", five.finalHash()));
      m.put("v6", Map.of("hashes", six.hashes(), "sizes", six.sizes(), "build", six.buildDigest(), "tail", six.finalHash()));
      m.put("v7", Map.of("hashes", seven.hashes(), "sizes", seven.sizes(), "build", seven.buildDigest(), "tail", seven.finalHash()));
      m.put("v8", Map.of("hashes", p.hashes(), "sizes", p.sizes(), "build", p.buildDigest(), "tail", p.finalHash()));
      Path path = p.successor().resolveSibling("synthetic-contract-v9-pins.json"), log = path.resolveSibling("contract-v9-child.log"); Files.writeString(path, Json.of(m).toString());
      var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(), "-cp", System.getProperty("java.class.path"), ControlledEvaluationContractTest.class.getName(), path.toString(), String.valueOf(attempts), String.valueOf(records), String.valueOf(retry), status).redirectErrorStream(true).redirectOutput(log.toFile()).start();
      assertTrue(child.waitFor(120, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(Files.readString(log), 0, child.exitValue());
   }
   public static void main(String[] args) throws Exception {
      Path path = Path.of(args[0]); var m = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(BehaviorScenarioRunner.read(path.getParent(), path.getFileName().toString()))); var a = BehaviorScenarioRunner.object(m.get("original")); var identity = BehaviorScenarioRunner.object(a.get("identity")); if (!"owned-loopback".equals(identity.get("service"))) throw new AssertionError("synthetic only");
      var one = new ControlledEvaluationSession.Predecessor(Path.of((String) a.get("root")), identity, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v2")); var two = new ControlledEvaluationSession.V2Predecessor(one, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v3")); var three = new ControlledEvaluationSession.V3Predecessor(two, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v4")); var four = new ControlledEvaluationSession.V4Predecessor(three, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v5")); var five = new ControlledEvaluationSession.V5Predecessor(four, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v6")); var six = new ControlledEvaluationSession.V6Predecessor(five, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v7")); var seven = new ControlledEvaluationSession.V7Predecessor(six, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      a = BehaviorScenarioRunner.object(m.get("v8")); var p = new ControlledEvaluationSession.V8Predecessor(seven, (Map) a.get("hashes"), (Map) a.get("sizes"), (String) a.get("build"), (String) a.get("tail"));
      // An incomplete child must not poison a clean prefix while still satisfying accounting/zero-HTTP assertions.
      var evidence = "INCOMPLETE".equals(args[4]) ? ControlledEvaluationFormatTest.snapshot(p.successor()) : null;
      byte[] claim = Files.readAllBytes(p.claim());
      var result = Boolean.parseBoolean(args[3]) ? ControlledEvaluationCohort.runContract(p, ControlledEvaluationConfig.loopback(java.net.URI.create((String) identity.get("endpoint")).getPort())) : ControlledEvaluationCohort.inspectContract(p);
      if (!Integer.valueOf(Integer.parseInt(args[1])).equals(result.get("attemptsReserved")) || ((List<?>) result.get("records")).size() != Integer.parseInt(args[2]) || !args[4].equals(result.get("status")) || !"INCOMPLETE".equals(result.get("liveAcceptance"))) throw new AssertionError("fresh contract accounting/proof: " + result.get("reason"));
      if (evidence != null) {
         ControlledEvaluationFormatTest.assertSnapshot(evidence, p.successor()); assertArrayEquals(claim, Files.readAllBytes(p.claim()));
      }
   }
}
