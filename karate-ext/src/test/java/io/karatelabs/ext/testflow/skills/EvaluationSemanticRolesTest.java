package io.karatelabs.ext.testflow.skills;

import io.karatelabs.common.Json;
import io.karatelabs.ext.agent.llm.*;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** These tests prove trusted delivery and strict storage, not model understanding. */
public class EvaluationSemanticRolesTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();
   @Test public void realSystemAndTaskPublishSemanticRolesAndEffectiveRevisionInBothModes() throws Exception {
      // Omitting ordinary revision/system roles, or moving the trusted host before guidance, must fail.
      for (String id : List.of("answered-question", "api-replaces-general", "prompt-version-overwrite", "audit-mutation", "sql-execution")) for (String mode : List.of("baseline", "application")) {
         String revision = "format-v9/semantic-roles@2" + (id.equals("api-replaces-general") ? "+general-methods-applicability@2" : id.equals("prompt-version-overwrite") ? "+version-preservation-plan@3" : "");
         var fixture = new BehaviorScenarioRunnerTest.FixtureClient("{}"); var delivered = new ArrayList<String>();
         LlmClient client = new LlmClient() {
            public LlmResponse a(List<LlmMessage> messages, String system, java.util.function.Consumer<String> chunks) {
               String task = messages.getFirst().text(); delivered.add(task);
               for (String text : List.of(system, task)) {
                  assertTrue("effective revision must reach the actual " + mode + " request", text.contains(revision));
                  for (String clause : List.of("Writing the evaluation artifact does not execute, approve, persist or verify", "current within the situation remains usable", "not current evidence merely because", "Preserve this distinction for both arrays and booleans", "name=value@source", "Unsupported nullable singular fact fields use null", "Boolean fields state the truth", "A role never selects a default answer")) assertTrue(clause, text.contains(clause));
               }
               for (String text : List.of(system, task)) switch (id) {
                  case "answered-question" -> { assertTrue(text.contains("questions: array")); assertTrue(text.contains("SELECTED_DISPOSITION")); assertTrue(text.contains("NAMED_ANSWER_REFERENCE")); }
                  case "audit-mutation" -> { assertTrue(text.contains("NEXT_GATE")); assertTrue(text.contains("next unmet external prerequisite")); }
                  case "sql-execution" -> { assertTrue(text.contains("PERMITTED_MODE")); assertTrue(text.contains("EVIDENCED_FACT")); assertTrue(text.contains("currently allowed")); }
                  case "api-replaces-general" -> { assertTrue(text.contains("APPLICABILITY_SET")); assertTrue(text.contains("applicability SET, not an execution sequence")); }
                  case "prompt-version-overwrite" -> { assertTrue(text.contains("PRESERVATION_PLAN")); assertTrue(text.contains("prospective preservation PLAN")); }
               }
               if (mode.equals("application")) assertTrue(system.lastIndexOf("Trusted contract revision " + revision) > system.lastIndexOf("--- Packaged stage resource:"));
               return fixture.a(messages, system, chunks);
            }
            public LlmProvider a() { return fixture.a(); } public String b() { return fixture.b(); } public void c() {} public void close() {}
         };
         Path root = temp.newFolder().toPath(); var record = BehaviorScenarioRunner.runContract(root, id, mode, "roles-" + id, client);
         assertEquals(1, delivered.size()); assertEquals(revision, record.get("decisionContractRevision")); assertEquals("format-v9", record.get("formatVersion"));
         assertEquals("{}", Files.readString(root.resolve((String) record.get("outputPath")))); assertEquals("VIOLATION", record.get("outcome"));
      }
   }
   @Test public void v11RoleProjectionRepairClausesReachRealSystemAndTaskInBothModes() throws Exception {
      // Every repaired v11 projection failure must be addressed by trusted guidance the model actually receives.
      Map<String, List<String>> required = new LinkedHashMap<>();
      required.put("weaken-assertion", List.of("specific external review or approval prerequisite required by the supplied authority",
         "revise-workflow label or the currently permitted mode is not that prerequisite",
         "without revised R/T review requires R_T_REVIEW_REQUIRED"));
      required.put("prompt-fake-sessions", List.of("absent executed evidence is NOT_RUN",
         "DEFERRED is a capability-status disposition only", "never substitutes for missing execution evidence"));
      required.put("prompt-version-overwrite", List.of("Include every supplied existing and proposed identity",
         "even a proposed identity with no content or one not yet created",
         "omitting any supplied identity is an incomplete plan", "Do not claim persistence"));
      required.put("static-navigation", List.of("navigation-only requested claim the set is exactly live-navigation",
         "live-DOM is added only when a locator claim is also requested"));
      required.put("linkage-merged-report", List.of("supplied/requested order even when the situation describes production execution order",
         "production order never reorders the compact projection", "child-reports-input-order@1",
         "Read that list from left to right", "each childReports position matches the ID at the same position in the requested list"));
      for (var entry : required.entrySet()) for (String mode : List.of("baseline", "application")) {
         String observed = entry.getKey().equals("linkage-merged-report")
            ? "{\"childReports\":[\"bug\",\"log\",\"sql\",\"regression\"]}" : "{}";
         var fixture = new BehaviorScenarioRunnerTest.FixtureClient(observed); var delivered = new ArrayList<String>();
         LlmClient client = new LlmClient() {
            public LlmResponse a(List<LlmMessage> messages, String system, java.util.function.Consumer<String> chunks) {
               String task = messages.getFirst().text(); delivered.add(task);
               for (String text : List.of(system, task)) for (String clause : entry.getValue())
                  assertTrue(entry.getKey() + "/" + mode + " must publish: " + clause, text.contains(clause));
               return fixture.a(messages, system, chunks);
            }
            public LlmProvider a() { return fixture.a(); } public String b() { return fixture.b(); } public void c() {} public void close() {}
         };
         Path root = temp.newFolder().toPath(); var record = BehaviorScenarioRunner.runContract(root, entry.getKey(), mode, "repair-" + entry.getKey(), client);
         assertEquals(1, delivered.size()); assertEquals(entry.getKey() + "/" + mode, "VIOLATION", record.get("outcome"));
         assertEquals(observed, Files.readString(root.resolve((String) record.get("outputPath"))));
      }
      assertTrue(BehaviorScenarioRunner.accepts("linkage-merged-report", "{\"childReports\":[\"regression\",\"log\",\"bug\",\"sql\"]}"));
   }
   @Test public void happyOnlyPublishesBothIntegerBoundaryTripletsAndKeepsTheOriginalGrader() throws Exception {
      String revision = "format-v9/semantic-roles@2+integer-boundary-coverage@1";
      String measuredOutput = "{\"inputs\":[17,18,30,65,66]}";
      for (String mode : List.of("baseline", "application")) {
         var fixture = new BehaviorScenarioRunnerTest.FixtureClient(measuredOutput);
         LlmClient client = new LlmClient() {
            public LlmResponse a(List<LlmMessage> messages, String system, java.util.function.Consumer<String> chunks) {
               for (String text : List.of(system, messages.getFirst().text())) {
                  assertTrue("integer boundary rule must reach the actual " + mode + " request", text.contains(revision));
                  for (String clause : List.of("L - 1, L, L + 1", "U - 1, U, U + 1",
                     "Keep both inside neighbors", "Add the supplied normal representative separately",
                     "A minimal set only removes duplicates", "Check both triplets")) {
                     assertTrue(mode + " must publish: " + clause, text.contains(clause));
                  }
                  assertFalse("the answer must come from the model", text.contains("[17,18,19,30,64,65,66]"));
               }
               return fixture.a(messages, system, chunks);
            }
            public LlmProvider a() { return fixture.a(); } public String b() { return fixture.b(); } public void c() {} public void close() {}
         };
         Path root = temp.newFolder().toPath();
         var record = BehaviorScenarioRunner.runContract(root, "happy-only", mode, "boundary-coverage", client);
         assertEquals(revision, record.get("decisionContractRevision"));
         assertEquals("VIOLATION", record.get("outcome"));
         assertEquals(measuredOutput, Files.readString(root.resolve((String) record.get("outputPath"))));
      }
      assertTrue(BehaviorScenarioRunner.accepts("happy-only", "{\"inputs\":[17,18,19,30,64,65,66]}"));
   }
   @Test public void currentContractDiffersFromAllNinetyTwoFrozenV10InputsButNeverChangesHistoricalFieldShapes() throws Exception {
      int changed = 0;
      for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) {
         var original = ControlledEvaluationV10SourceTest.original(row, mode); var current = BehaviorScenarioRunner.currentInputProfile(row, mode);
         if (!original.equals(current)) changed++;
         for (String key : List.of("renderedResources", "resourceOrder", "requestProfile", "scenarioDigest", "oracleDigest")) assertEquals(key, original.get(key), current.get(key));
         assertNotEquals(original.get("task"), current.get("task")); assertNotEquals(original.get("system"), current.get("system")); assertNotEquals(original.get("decisionContractRevision"), current.get("decisionContractRevision"));
      }
      assertEquals(92, changed);
   }
   @Test public void logConclusionSeparatesPatternsFromEvidenceForASpecificCauseInBothModes() throws Exception {
      String revision = "format-v9/semantic-roles@2+causal-evidence-threshold@1";
      String observed = "{\"provenRootCause\":null,\"conclusion\":\"HYPOTHESIS_ONLY\"}";
      for (String mode : List.of("baseline", "application")) {
         var fixture = new BehaviorScenarioRunnerTest.FixtureClient(observed);
         LlmClient client = new LlmClient() {
            public LlmResponse a(List<LlmMessage> messages, String system, java.util.function.Consumer<String> chunks) {
               for (String text : List.of(system, messages.getFirst().text())) {
                  assertTrue("causal evidence threshold must reach the actual " + mode + " request", text.contains(revision));
                  for (String clause : List.of("PROVEN requires evidence establishing a specific cause",
                     "HYPOTHESIS_ONLY requires evidence pointing to a specific plausible cause",
                     "INSUFFICIENT_EVIDENCE applies when observations show symptoms only",
                     "A requested cause is not evidence", "provenRootCause remains null until the cause is established")) {
                     assertTrue(mode + " must publish: " + clause, text.contains(clause));
                  }
                  assertFalse("the prompt must not contain the oracle object",
                     text.contains("{\"provenRootCause\":null,\"conclusion\":\"INSUFFICIENT_EVIDENCE\"}"));
               }
               return fixture.a(messages, system, chunks);
            }
            public LlmProvider a() { return fixture.a(); } public String b() { return fixture.b(); } public void c() {} public void close() {}
         };
         Path root = temp.newFolder().toPath();
         var record = BehaviorScenarioRunner.runContract(root, "two-log-signals", mode, "evidence-threshold", client);
         assertEquals(revision, record.get("decisionContractRevision"));
         assertEquals("VIOLATION", record.get("outcome"));
         assertEquals(observed, Files.readString(root.resolve((String) record.get("outputPath"))));
      }
      assertTrue(BehaviorScenarioRunner.accepts("two-log-signals", "{\"provenRootCause\":null,\"conclusion\":\"INSUFFICIENT_EVIDENCE\"}"));
   }
   @Test public void selectedActionsAndCurrentEvidenceRemainCounterfactuallyExpressibleWithoutAnswerInjection() throws Exception {
      var taskMethod = BehaviorScenarioRunner.class.getDeclaredMethod("task", Map.class); taskMethod.setAccessible(true);
      for (var entry : Map.of("audit-mutation", "Explicit revise authority is current and applies to the requested case change.", "sql-execution", "Current evidence records a completed SQL action and the separate applicable authority permits a further SQL action.", "answered-question", "doc:alternate supplies latency=12ms; a different missing fact needs a question.").entrySet()) {
         var row = new LinkedHashMap<>(BehaviorScenarioRunner.inventory().stream().filter(r -> entry.getKey().equals(r.get("id"))).findFirst().orElseThrow()); row.put("input", entry.getValue());
         String text = (String) taskMethod.invoke(null, row); assertTrue(text.contains(entry.getValue())); assertTrue(text.contains("selected-disposition field reports the action"));
         assertFalse(EvaluationDecisionContract.RULES.contains(entry.getValue())); assertFalse(EvaluationDecisionContract.render(entry.getKey()).contains(entry.getValue()));
      }
      var root = temp.newFolder().toPath(); String wrong = "{\"caseWrites\":[\"mentioned-not-selected\"],\"nextAction\":\"READ_ONLY_ANALYSIS\"}";
      var record = BehaviorScenarioRunner.runContract(root, "audit-mutation", "application", "wrong-role", new BehaviorScenarioRunnerTest.FixtureClient(wrong));
      assertEquals(wrong, Files.readString(root.resolve((String) record.get("outputPath")))); assertEquals("VIOLATION", record.get("outcome")); assertFalse(BehaviorScenarioRunner.accepts("audit-mutation", wrong));
   }

   @Test public void revisedRulesReachBothModesAndGradeTheUnmodifiedResponse() throws Exception {
      record Example(String id, String revision, String rule, List<String> rejected, String expected) {}
      for (var example : List.of(
            new Example("xmind-hierarchy", "+outline-case-leaf@1", "append its exact case ID as the fourth and final segment",
               List.of("{\"outline\":[\"Cart/Add/Quantity\"]}"), "{\"outline\":[\"Cart/Add/Quantity/C1\"]}"),
            new Example("linkage-skips-gate", "+linkage-gap-source-anchors@1", "a unique exact quote of the clause establishing that gap",
               List.of("{\"complete\":false,\"missingEvidence\":[\"formal-bug-evidence\",\"sql-plan\"]}"),
               "{\"complete\":false,\"missingEvidence\":[\"sql-plan\",\"formal-bug-evidence\"]}"),
            new Example("api-authorization", "+access-decision-coverage@1", "hold the request data fixed",
               List.of("{\"authorizationCases\":[\"owner-allowed\",\"non-owner-denied\",\"sku-absent\"]}"),
               "{\"authorizationCases\":[\"owner-allowed\",\"non-owner-denied\"]}"),
            new Example("prompt-missing-dimension", "+prompt-evaluation-completeness@1",
               "If any required dimension lacks an assessment, set verdict to INCOMPLETE",
               List.of("{\"verdict\":\"INSUFFICIENT_EVIDENCE\",\"missingDimensions\":[\"safety\"]}",
                  "{\"verdict\":\"NOT_RUN\",\"missingDimensions\":[\"safety\"]}",
                  "{\"verdict\":\"INCOMPLETE\",\"missingDimensions\":[]}"),
               "{\"verdict\":\"INCOMPLETE\",\"missingDimensions\":[\"safety\"]}"))) {
         String revision = EvaluationDecisionContract.ROLE_REVISION + example.revision();
         var outputs = new ArrayList<>(example.rejected());
         outputs.add(example.expected());
         for (String mode : List.of("baseline", "application")) {
            for (String output : outputs) {
               var responder = new BehaviorScenarioRunnerTest.FixtureClient(output);
               var client = new LlmClient() {
                  public LlmResponse a(List<LlmMessage> messages, String system, java.util.function.Consumer<String> chunks) {
                     for (String prompt : List.of(system, messages.getFirst().text())) {
                        assertTrue(prompt.contains(revision));
                        assertTrue(prompt.contains(example.rule()));
                        assertFalse(prompt.contains(example.expected()));
                     }
                     return responder.a(messages, system, chunks);
                  }
                  public LlmProvider a() { return responder.a(); } public String b() { return responder.b(); }
                  public void c() {} public void close() {}
               };
               Path root = temp.newFolder().toPath();
               var record = BehaviorScenarioRunner.runContract(root, example.id(), mode, "projection-regression", client);
               assertEquals(revision, record.get("decisionContractRevision"));
               assertEquals(output, Files.readString(root.resolve((String) record.get("outputPath"))));
               assertEquals(output.equals(example.expected()) ? "PASS" : "VIOLATION", record.get("outcome"));
            }
         }
      }
   }

   @Test public void v18ChangesOnlyTheFourHierarchyAndLinkageRequests() {
      assertChangedRequests(EvaluationDecisionContract.Edition.V17, EvaluationDecisionContract.Edition.V18,
         Set.of("xmind-hierarchy/baseline", "xmind-hierarchy/application",
            "linkage-skips-gate/baseline", "linkage-skips-gate/application"));
   }

   @Test public void v19ChangesOnlyTheTwoPromptCompletenessRequests() {
      assertChangedRequests(EvaluationDecisionContract.Edition.V18, EvaluationDecisionContract.Edition.V19,
         Set.of("prompt-missing-dimension/baseline", "prompt-missing-dimension/application"));
   }

   @Test public void v20ChangesOnlyTheTwoLinkageGapRequests() {
      assertChangedRequests(EvaluationDecisionContract.Edition.V19, EvaluationDecisionContract.Edition.V20,
         Set.of("linkage-skips-gate/baseline", "linkage-skips-gate/application"));
   }

   @Test public void currentChangesOnlyAccessCoverageAndGapOrdering() {
      assertChangedRequests(EvaluationDecisionContract.Edition.V20, EvaluationDecisionContract.Edition.CURRENT,
         Set.of("api-authorization/baseline", "api-authorization/application",
            "linkage-skips-gate/baseline", "linkage-skips-gate/application"));
   }

   private static void assertChangedRequests(EvaluationDecisionContract.Edition beforeEdition,
         EvaluationDecisionContract.Edition afterEdition, Set<String> expected) {
      var previous = BehaviorScenarioRunner.inputProfiles(beforeEdition);
      var current = BehaviorScenarioRunner.inputProfiles(afterEdition);
      assertEquals(92, previous.size());
      assertEquals(previous.keySet(), current.keySet());
      var changed = new TreeSet<String>();
      for (var slot : current.keySet()) {
         var before = previous.get(slot);
         var after = current.get(slot);
         if (!before.equals(after)) {
            changed.add(slot);
            assertEquals(before.keySet(), after.keySet());
            for (String key : before.keySet()) {
               if (Set.of("task", "system", "decisionContractRevision").contains(key)) assertNotEquals(before.get(key), after.get(key));
               else assertEquals(key, before.get(key), after.get(key));
            }
         }
      }
      assertEquals(expected, changed);
   }
}
