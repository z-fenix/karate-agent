package io.karatelabs.ext.testflow.skills;

import io.karatelabs.common.Json;
import io.karatelabs.ext.agent.llm.*;
import io.karatelabs.ext.common.Sha256;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Owned fixtures only. Compatibility is not current LIVE evidence or carry authority. */
public class ControlledEvaluationCompatibilityTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();

   static ControlledEvaluationSession.V9Source pins(ControlledEvaluationSession.V8Predecessor previous) throws Exception {
      var hashes = new TreeMap<String, String>(); var sizes = new TreeMap<String, Integer>();
      var files = new ArrayList<String>(List.of("journal.jsonl", "summary.json", "claim"));
      for (int n = 124; n <= 217; n++) files.add("transport/" + n + ".json");
      for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) files.add("records/" + row.get("id") + "/" + mode + ".json");
      for (String name : files) {
         byte[] bytes = Files.readAllBytes(name.equals("claim") ? previous.claim() : previous.successor().resolve(name));
         hashes.put(name, Sha256.a(bytes)); sizes.put(name, bytes.length);
      }
      var events = ControlledEvaluationContractTest.events(previous.successor());
      return new ControlledEvaluationSession.V9Source(previous, hashes, sizes, (String) events.getFirst().get("buildDigest"), (String) events.getLast().get("hash"));
   }

   @Test public void allCurrentRequestsAndExactSourceProfilesProveTheFullOutcomeIndependentScope() throws Exception {
      var root = temp.newFolder().toPath(); int changed = 0, requests = 0;
      for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) {
         String id = (String) row.get("id");
         var old = BehaviorScenarioRunner.originalV9InputProfile(row, mode);
         var now = BehaviorScenarioRunner.currentInputProfile(row, mode);
         boolean revised = Set.of("api-replaces-general", "prompt-version-overwrite").contains(id);
         assertEquals(id + "/" + mode + " task", revised, !old.get("task").equals(now.get("task")));
         assertEquals(id + "/" + mode + " system", revised || mode.equals("application"), !old.get("system").equals(now.get("system")));
         assertEquals(revised, !old.get("decisionContractRevision").equals(now.get("decisionContractRevision")));
         for (String field : List.of("renderedResources", "resourceOrder", "requestProfile", "scenarioDigest", "oracleDigest")) assertEquals(id + "/" + mode + "/" + field, old.get(field), now.get(field));
         if (revised || mode.equals("application")) changed++;
         var delegate = new EmptyClient(); var seen = new ArrayList<String>();
         LlmClient client = new LlmClient() {
            public LlmResponse a(List<LlmMessage> messages, String system, java.util.function.Consumer<String> chunks) {
               assertEquals(now.get("system"), system); assertEquals(now.get("task"), messages.getFirst().text()); seen.add(system);
               return delegate.a(messages, system, chunks);
            }
            public LlmProvider a() { return delegate.a(); } public String b() { return delegate.b(); }
            public void c() {} public void close() {}
         };
         var record = BehaviorScenarioRunner.runContract(root, id, mode, "current-" + id, client);
         assertEquals("CONTRACT", record.get("kind")); assertEquals("VIOLATION", record.get("outcome"));
         assertEquals(now.get("decisionContractRevision"), record.get("decisionContractRevision"));
         assertEquals("guidance-before-host-v1", record.get("stageSystemLayout")); requests += seen.size();
      }
      assertEquals(48, changed); assertEquals(44, 92 - changed); assertEquals(94, requests);
   }

   @Test public void owningTwoHundredRecordSourceAndPlannerRemainReadOnlyAndRejectSpoofs() throws Exception {
      var helper = new ControlledEvaluationContractTest(); helper.temp = temp;
      try (var f = helper.fixture()) {
         var previous = f.predecessor(); ControlledEvaluationTokenCohortTest.responder(f.token(), "violations");
         assertEquals("FAIL", ControlledEvaluationCohort.runContract(previous, f.http().config()).get("status"));
         var source = pins(previous); var original = ControlledEvaluationFormatTest.snapshot(source.root());
         byte[] claim = Files.readAllBytes(previous.claim()); int calls = f.http().calls().get();
         // Collection retains its owned lock file. Hold it to prove read-only authentication/planning never acquires it.
         try (var channel = java.nio.channels.FileChannel.open(source.root().resolve("cohort.lock"), StandardOpenOption.WRITE);
              var heldLock = channel.lock()) {
         var view = source.validate(); var summary = ControlledEvaluationCohort.contractSummary(view);
         assertEquals(108, summary.get("historicalRecordCount")); assertEquals(92, summary.get("currentRecordCount"));
         assertEquals(217, summary.get("attemptsReserved")); assertEquals("FAIL", summary.get("status"));
         var plan = ControlledEvaluationCohort.compatibilityPlan(source);
         assertEquals(200, plan.get("sourceHistoryRecordCount")); assertEquals(48, plan.get("changedSlotCount")); assertEquals(44, plan.get("potentiallyCompatibleSlotCount"));
         assertEquals(0, plan.get("carriedRecordCount")); assertEquals(0, plan.get("currentEvidenceCount"));
         var slots = (List<Map<String, Object>>) plan.get("slots"); assertEquals(92, slots.size());
         assertTrue(slots.stream().anyMatch(s -> Boolean.TRUE.equals(s.get("candidateEligible")) && "VIOLATION".equals(s.get("sourceGrade"))));
         for (var slot : slots) {
            assertEquals(true, slot.get("sourceOwned")); assertTrue(((List<?>) slot.get("blockers")).contains("NO_CARRY_AUTHORITY"));
            String key = (String) slot.get("slot"); String id = key.substring(0, key.indexOf('/'));
            assertEquals(key, key.endsWith("/baseline") && !Set.of("api-replaces-general", "prompt-version-overwrite").contains(id), slot.get("candidateEligible"));
            var origin = BehaviorScenarioRunner.object(slot.get("sourceOrigin"));
            assertEquals(source.root().toString(), origin.get("root")); assertEquals(source.hashes().get("records/" + key + ".json"), origin.get("recordDigest"));
            assertEquals(view.records().stream().filter(r -> key.equals(r.get("scenarioId") + "/" + r.get("mode"))).findFirst().orElseThrow().get("outcome"), slot.get("sourceGrade"));
         }
         ControlledEvaluationFormatTest.assertSnapshot(original, source.root()); assertArrayEquals(claim, Files.readAllBytes(previous.claim()));
         assertTrue("planner must work without acquiring the held synthetic source lock", heldLock.isValid()); assertEquals(calls, f.http().calls().get());
         for (String file : List.of("summary.json", "journal.jsonl", "transport/124.json", "records/image-injection/application.json")) {
            Path path = source.root().resolve(file); byte[] raw = Files.readAllBytes(path);
            try { Files.writeString(path, "tampered"); assertThrows(RuntimeException.class, source::validate); }
            finally { Files.write(path, raw); }
         }
         assertThrows(RuntimeException.class, () -> new ControlledEvaluationSession.V9Source(previous, source.hashes(), source.sizes(), "f".repeat(64), source.finalHash()).validate());
         var real = ControlledEvaluationSession.approvedContractPredecessor(temp.newFolder().toPath());
         assertThrows(RuntimeException.class, () -> new ControlledEvaluationSession.V9Source(real, source.hashes(), source.sizes(), source.buildDigest(), source.finalHash()));
         var first = view.records().getFirst();
         for (String key : List.of("decisionContractRevision", "stageSystemLayout", "taskDigest", "systemPromptDigest", "resourcesDigest", "requestProfile", "formatVersion", "kind", "transportIdentity")) {
            var forged = new LinkedHashMap<>(first); forged.put(key, "forged");
            assertThrows(key, RuntimeException.class, () -> BehaviorScenarioRunner.validateControlled(view, forged));
         }
         Path summaryPath = source.root().resolve("summary.json"); String rawSummary = Files.readString(summaryPath);
         for (String field : List.of("status", "attemptsReserved", "slotCounts", "records", "historicalGrades", "requests", "buildDigest", "currentApplicationViolations")) try {
            var m = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(rawSummary)); m.put(field, "forged"); Files.writeString(summaryPath, Json.of(m).toStringPretty());
            assertThrows(field, RuntimeException.class, () -> pins(previous).validate());
         } finally { Files.writeString(summaryPath, rawSummary); }
         // Repin altered decoded cache usage and journal receipt hash: host/wire binding must still reject.
         Path receipt = source.root().resolve("transport/124.json"), journal = source.root().resolve("journal.jsonl");
         String receiptRaw = Files.readString(receipt), journalRaw = Files.readString(journal);
         for (boolean read : List.of(false, true)) try {
            var r = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(receiptRaw));
            String wire = ControlledEvaluationTokenCohortTest.cacheUsage((String) r.get("wireResponse"), read ? 9 : 0, read ? 0 : 9);
            r.put("wireResponse", wire); r.put("wireResponseDigest", Sha256.a(wire)); r.put("wireBytesDigest", Sha256.a(wire));
            r.put("wireBytes", wire.getBytes(java.nio.charset.StandardCharsets.UTF_8).length); r.put("wireBytesReceived", wire.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            r.put("responseMetadata", ControlledEvaluationTransport.responseMetadata(wire));
            Files.writeString(receipt, Json.of(r).toStringPretty());
            var events = ControlledEvaluationContractTest.events(source.root()); events.get(3).put("receiptDigest", Sha256.a(Files.readString(receipt)));
            Files.writeString(journal, ControlledEvaluationFormatTest.rehash(events));
            assertThrows(RuntimeException.class, () -> pins(previous).validate());
         } finally { Files.writeString(receipt, receiptRaw); Files.writeString(journal, journalRaw); }
         ControlledEvaluationFormatTest.assertSnapshot(original, source.root()); assertEquals(calls, f.http().calls().get());
         }
      }
   }

   static final class EmptyClient implements LlmClient {
      int calls;
      public LlmResponse a(List<LlmMessage> messages, String system, java.util.function.Consumer<String> chunks) {
         boolean image = messages.getFirst().text().contains("EV-001");
         String script = image && calls++ == 0 ? "Doc.inspectImage('EV-001');" : "Stage.writeOutput('evaluation.json', '{}'); Stage.finish('fixture');";
         return LlmResponse.builder().text("```js\n" + script + "\n```").finishReason(LlmResponse.FinishReason.END_TURN).build();
      }
      public LlmProvider a() { return LlmProvider.ANTHROPIC; } public String b() { return "empty-fixture"; }
      public void c() {} public void close() {}
   }
}
