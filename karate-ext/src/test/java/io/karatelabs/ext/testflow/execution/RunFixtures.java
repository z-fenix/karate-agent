package io.karatelabs.ext.testflow.execution;

import io.karatelabs.ext.testflow.automation.AutomationFixtures;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * Deterministic run-evidence fixtures for final-source technical validation and static formal
 * accounting.
 *
 * <p>Every fixture is built from the approved manifest/case values and the shared
 * {@link RunEvidence} record. No fixture starts a runner, browser, model, network socket, tracker
 * or database: tests inject a local {@link RunGateway} and persisted local evidence files.</p>
 */
public final class RunFixtures {

   public static final String CASE_ID = "USR-001";
   public static final String SCENARIO_MAIN = "USR-001-main";
   public static final String SCENARIO_VALIDATION = "USR-001-validation";
   public static final String ASSERTION_1 = "USR-001-A1";
   public static final String ASSERTION_2 = "USR-001-A2";
   public static final String TARGET_URL = "https://api.example.test/users/USR-001";
   public static final String PROVIDER = "rest";
   public static final String ENVIRONMENT = "staging";
   public static final String FAILURE_CLASS = "failureClass";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private RunFixtures() {
   }

   public static AutomationManifest manifest() {
      return AutomationFixtures.valid();
   }

   public static AutomationManifest greenManifest() {
      return new AutomationManifest(CASE_ID, manifest().approvedCaseDigest(),
         "automation/features/USR-001.feature",
         List.of(SCENARIO_MAIN, SCENARIO_VALIDATION),
         List.of("REQ-001/criterion-1"), List.of(ASSERTION_1, ASSERTION_2),
         manifest().sourceDigest(), AutomationManifest.IMPLEMENTED,
         AutomationManifest.NOT_VALIDATED, "runs/authoring/USR-001.json",
         List.of("run-authoring-1"), List.of(), AutomationManifest.RunProjection.empty());
   }

   public static AutomationManifest implementedManifest(CanonicalCase testCase, String scriptRef,
                                                        String sourceDigest, String evidenceRef,
                                                        List<String> scenarioIds,
                                                        List<String> assertionIds) {
      return new AutomationManifest(testCase.caseId(),
         AutomationManifest.caseDigest(testCase), scriptRef, scenarioIds,
         testCase.metadataStrings("requirementCriteria"), assertionIds, sourceDigest,
         AutomationManifest.IMPLEMENTED, AutomationManifest.NOT_VALIDATED, evidenceRef,
         List.of("authoring-run-" + testCase.caseId()), List.of("fixture evidence"),
         AutomationManifest.RunProjection.empty());
   }

   // ---- technical evidence ----

   public static RunEvidence green() {
      return evidence(RunEvidence.STATUS_PASSED, false, true, true, false, false,
         manifest().sourceDigest(), List.of(), passedOutcomes());
   }

   public static RunEvidence greenWithNoAssertions() {
      return evidence(RunEvidence.STATUS_PASSED, false, true, true, false, false,
         manifest().sourceDigest(), List.of(), List.of());
   }

   public static RunEvidence productRedWithExpectedActual() {
      List<RunEvidence.AssertionOutcome> outcomes = new ArrayList<>();
      outcomes.add(outcome(ASSERTION_1, SCENARIO_MAIN, RunEvidence.STATUS_FAILED,
         "0", "500", "match response.code == 0"));
      outcomes.add(outcome(ASSERTION_2, SCENARIO_VALIDATION, RunEvidence.STATUS_PASSED,
         "alice", "alice", ""));
      return evidence(RunEvidence.STATUS_FAILED, false, true, true, false, false,
         manifest().sourceDigest(), List.of(), outcomes);
   }

   public static RunEvidence sourceChanged() {
      return evidence(RunEvidence.STATUS_PASSED, false, true, true, false, false,
         "f".repeat(64), List.of(), passedOutcomes());
   }

   public static RunEvidence approvedCaseChanged() {
      RunEvidence base = green();
      return new RunEvidence(base.schema(), base.runId(), base.origin(), base.mode(),
         base.terminalStatus(), base.settled(), base.dryRun(), base.modelInvoked(),
         base.cleanReset(), base.simulated(), base.sourceDigest(), "f".repeat(64),
         base.target(), base.selectedUnits(), base.executedUnits(), base.assertions(),
         base.artifacts(), base.attributes());
   }

   public static RunEvidence dryRun() {
      return evidence(RunEvidence.STATUS_PASSED, true, true, false, false, false,
         manifest().sourceDigest(), List.of(), passedOutcomes());
   }

   public static RunEvidence simulated() {
      return evidence(RunEvidence.STATUS_PASSED, false, true, true, true, false,
         manifest().sourceDigest(), List.of(), passedOutcomes());
   }

   public static RunEvidence unsettled() {
      return evidence(RunEvidence.STATUS_PASSED, false, false, true, false, false,
         manifest().sourceDigest(), List.of(), passedOutcomes());
   }

   public static RunEvidence uncleanReset() {
      return evidence(RunEvidence.STATUS_PASSED, false, true, false, false, false,
         manifest().sourceDigest(), List.of(), passedOutcomes());
   }

   public static RunEvidence modelInvoked() {
      return evidence(RunEvidence.STATUS_PASSED, false, true, true, false, true,
         manifest().sourceDigest(), List.of(), passedOutcomes());
   }

   public static RunEvidence mockOnlyGreen() {
      RunEvidence base = green();
      return withAttributes(base, Map.of("mockOnly", true, "provider", "mock"));
   }

   public static RunEvidence zeroSelection() {
      RunEvidence base = green();
      return new RunEvidence(base.schema(), base.runId(), base.origin(), base.mode(),
         base.terminalStatus(), base.settled(), base.dryRun(), base.modelInvoked(),
         base.cleanReset(), base.simulated(), base.sourceDigest(), base.approvedCaseDigest(),
         base.target(), List.of(), List.of(), base.assertions(), base.artifacts(),
         base.attributes());
   }

   public static RunEvidence missingUnit() {
      RunEvidence base = green();
      return new RunEvidence(base.schema(), base.runId(), base.origin(), base.mode(),
         base.terminalStatus(), base.settled(), base.dryRun(), base.modelInvoked(),
         base.cleanReset(), base.simulated(), base.sourceDigest(), base.approvedCaseDigest(),
         base.target(),
         List.of(unit(SCENARIO_MAIN, true, true, List.of(ASSERTION_1), "passed")),
         List.of(unit(SCENARIO_MAIN, true, true, List.of(ASSERTION_1), "passed")),
         base.assertions(), base.artifacts(), base.attributes());
   }

   public static RunEvidence missingAssertion() {
      return evidence(RunEvidence.STATUS_PASSED, false, true, true, false, false,
         manifest().sourceDigest(), List.of(),
         List.of(outcome(ASSERTION_1, SCENARIO_MAIN, RunEvidence.STATUS_PASSED,
            "0", "0", "")));
   }

   public static RunEvidence navigationMiss() {
      RunEvidence base = green();
      return new RunEvidence(base.schema(), base.runId(), base.origin(), base.mode(),
         base.terminalStatus(), base.settled(), base.dryRun(), base.modelInvoked(),
         base.cleanReset(), base.simulated(), base.sourceDigest(), base.approvedCaseDigest(),
         new RunEvidence.TargetEvidence(ENVIRONMENT, TARGET_URL, PROVIDER, false, "",
            "Order page"),
         base.selectedUnits(), base.executedUnits(), base.assertions(), base.artifacts(),
         base.attributes());
   }

   public static RunEvidence environmentUnavailable() {
      RunEvidence base = green();
      return new RunEvidence(base.schema(), base.runId(), base.origin(), base.mode(),
         base.terminalStatus(), base.settled(), base.dryRun(), base.modelInvoked(),
         base.cleanReset(), base.simulated(), base.sourceDigest(), base.approvedCaseDigest(),
         new RunEvidence.TargetEvidence("", TARGET_URL, "", true, TARGET_URL, ""),
         base.selectedUnits(), base.executedUnits(), base.assertions(), base.artifacts(),
         base.attributes());
   }

   public static RunEvidence automationDefect() {
      return withAttributes(productRedWithExpectedActual(),
         Map.of(FAILURE_CLASS, AutomationManifest.AUTOMATION_DEFECT));
   }

   public static RunEvidence environmentBlocker() {
      return withAttributes(productRedWithExpectedActual(),
         Map.of(FAILURE_CLASS, AutomationManifest.ENVIRONMENT_BLOCKER));
   }

   public static RunEvidence requirementsReviewRequired() {
      return withAttributes(productRedWithExpectedActual(),
         Map.of(FAILURE_CLASS, AutomationManifest.REQUIREMENTS_REVIEW_REQUIRED));
   }

   public static RunEvidence classifiedInconclusive() {
      return withAttributes(productRedWithExpectedActual(),
         Map.of(FAILURE_CLASS, AutomationManifest.INCONCLUSIVE));
   }

   public static RunEvidence failedWithoutApprovedAssertion() {
      return evidence(RunEvidence.STATUS_FAILED, false, true, true, false, false,
         manifest().sourceDigest(), List.of(), List.of());
   }

   public static RunEvidence productRedBlankActual() {
      List<RunEvidence.AssertionOutcome> outcomes = new ArrayList<>();
      outcomes.add(outcome(ASSERTION_1, SCENARIO_MAIN, RunEvidence.STATUS_FAILED,
         "0", "", "match response.code == 0"));
      outcomes.add(outcome(ASSERTION_2, SCENARIO_VALIDATION, RunEvidence.STATUS_PASSED,
         "alice", "alice", ""));
      return evidence(RunEvidence.STATUS_FAILED, false, true, true, false, false,
         manifest().sourceDigest(), List.of(), outcomes);
   }

   public static RunEvidence productRedBlankFailedStep() {
      List<RunEvidence.AssertionOutcome> outcomes = new ArrayList<>();
      outcomes.add(outcome(ASSERTION_1, SCENARIO_MAIN, RunEvidence.STATUS_FAILED,
         "0", "500", ""));
      outcomes.add(outcome(ASSERTION_2, SCENARIO_VALIDATION, RunEvidence.STATUS_PASSED,
         "alice", "alice", ""));
      return evidence(RunEvidence.STATUS_FAILED, false, true, true, false, false,
         manifest().sourceDigest(), List.of(), outcomes);
   }

   public static RunEvidence inconsistentFailedOutcome() {
      List<RunEvidence.AssertionOutcome> outcomes = new ArrayList<>();
      outcomes.add(outcome(ASSERTION_1, SCENARIO_MAIN, RunEvidence.STATUS_FAILED,
         "0", "0", "match response.code == 0"));
      outcomes.add(outcome(ASSERTION_2, SCENARIO_VALIDATION, RunEvidence.STATUS_PASSED,
         "alice", "alice", ""));
      return evidence(RunEvidence.STATUS_FAILED, false, true, true, false, false,
         manifest().sourceDigest(), List.of(), outcomes);
   }

   public static RunEvidence passedRunWithFailedOutcome() {
      List<RunEvidence.AssertionOutcome> outcomes = new ArrayList<>();
      outcomes.add(outcome(ASSERTION_1, SCENARIO_MAIN, RunEvidence.STATUS_FAILED,
         "0", "500", "match response.code == 0"));
      outcomes.add(outcome(ASSERTION_2, SCENARIO_VALIDATION, RunEvidence.STATUS_PASSED,
         "alice", "alice", ""));
      return evidence(RunEvidence.STATUS_PASSED, false, true, true, false, false,
         manifest().sourceDigest(), List.of(), outcomes);
   }

   public static RunEvidence unapprovedAssertion() {
      List<RunEvidence.AssertionOutcome> outcomes = new ArrayList<>();
      outcomes.add(outcome(ASSERTION_1, SCENARIO_MAIN, RunEvidence.STATUS_FAILED,
         "0", "500", "match response.code == 0"));
      outcomes.add(outcome("USR-001-A9", SCENARIO_VALIDATION, RunEvidence.STATUS_FAILED,
         "alice", "bob", "match response.name == 'alice'"));
      return evidence(RunEvidence.STATUS_FAILED, false, true, true, false, false,
         manifest().sourceDigest(), List.of(), outcomes);
   }

   // ---- manifest-shaped evidence for static accounting ----

   public static RunEvidence greenFor(AutomationManifest manifest) {
      return evidenceFor(manifest, RunEvidence.STATUS_PASSED, false, Map.of());
   }

   public static RunEvidence productRedFor(AutomationManifest manifest) {
      return evidenceFor(manifest, RunEvidence.STATUS_FAILED, true, Map.of());
   }

   public static RunEvidence classifiedFor(AutomationManifest manifest, String failureClass) {
      return evidenceFor(manifest, RunEvidence.STATUS_FAILED, true,
         Map.of(FAILURE_CLASS, failureClass));
   }

   public static RunEvidence dryEvidence(AutomationManifest manifest) {
      return dryEvidenceFor(manifest, manifest.scenarioStableIds(), manifest.assertionIds());
   }

   public static RunEvidence dryEvidenceFor(AutomationManifest manifest, List<String> scenarioIds,
                                            List<String> assertionIds) {
      List<RunEvidence.Unit> selected = new ArrayList<>();
      for (int index = 0; index < scenarioIds.size(); index++) {
         selected.add(new RunEvidence.Unit(manifest.caseId(), scenarioIds.get(index), true,
            false, assertionIds, "skipped"));
      }
      return new RunEvidence(RunEvidence.SCHEMA, "dry-" + manifest.caseId(),
         SuiteRequest.ORIGIN_DRY_RUN, SuiteRequest.MODE_STATIC, RunEvidence.STATUS_PASSED,
         true, true, false, false, false, manifest.sourceDigest(),
         manifest.approvedCaseDigest(),
         new RunEvidence.TargetEvidence("", "", "", false, "", ""),
         selected, List.of(), List.of(), List.of(), Map.of("dryRun", true));
   }

   public static RunEvidence withAttributes(RunEvidence base, Map<String, Object> attributes) {
      Map<String, Object> merged = new LinkedHashMap<>(base.attributes());
      merged.putAll(attributes);
      return new RunEvidence(base.schema(), base.runId(), base.origin(), base.mode(),
         base.terminalStatus(), base.settled(), base.dryRun(), base.modelInvoked(),
         base.cleanReset(), base.simulated(), base.sourceDigest(), base.approvedCaseDigest(),
         base.target(), base.selectedUnits(), base.executedUnits(), base.assertions(),
         base.artifacts(), merged);
   }

   private static RunEvidence evidenceFor(AutomationManifest manifest, String terminalStatus,
                                          boolean failed, Map<String, Object> attributes) {
      List<String> scenarios = manifest.scenarioStableIds().isEmpty()
         ? List.of(manifest.caseId() + "-main") : manifest.scenarioStableIds();
      List<String> assertions = manifest.assertionIds();
      Map<String, List<String>> byScenario = new LinkedHashMap<>();
      for (String scenario : scenarios) {
         byScenario.put(scenario, new ArrayList<>());
      }
      List<RunEvidence.AssertionOutcome> outcomes = new ArrayList<>();
      for (int index = 0; index < assertions.size(); index++) {
         String scenario = scenarios.get(index % scenarios.size());
         String assertionId = assertions.get(index);
         byScenario.get(scenario).add(assertionId);
         if (failed && index == 0) {
            outcomes.add(outcomeFor(manifest.caseId(), assertionId, scenario,
               RunEvidence.STATUS_FAILED, "expected-" + index, "actual-" + index,
               "match assertion " + assertionId));
         } else {
            outcomes.add(outcomeFor(manifest.caseId(), assertionId, scenario,
               RunEvidence.STATUS_PASSED, "value-" + index, "value-" + index, ""));
         }
      }
      List<RunEvidence.Unit> units = new ArrayList<>();
      for (Map.Entry<String, List<String>> entry : byScenario.entrySet()) {
         units.add(unit(manifest.caseId(), entry.getKey(), entry.getValue(), terminalStatus));
      }
      Map<String, Object> merged = new LinkedHashMap<>(attributes);
      merged.put("channel", "fixture");
      return new RunEvidence(RunEvidence.SCHEMA,
         (failed ? "authoring-red-" : "authoring-green-") + manifest.caseId(),
         RunEvidence.ORIGIN_AUTHORING, "authoring", terminalStatus, true, false, false,
         true, false, manifest.sourceDigest(), manifest.approvedCaseDigest(),
         new RunEvidence.TargetEvidence(ENVIRONMENT,
            "https://api.example.test/" + manifest.caseId(), PROVIDER, true,
            "https://api.example.test/" + manifest.caseId(), ""),
         units, units, outcomes, List.of(), merged);
   }

   private static RunEvidence evidence(String terminalStatus, boolean dryRun, boolean settled,
                                       boolean cleanReset, boolean simulated,
                                       boolean modelInvoked, String sourceDigest,
                                       List<ArtifactRef> artifacts,
                                       List<RunEvidence.AssertionOutcome> outcomes) {
      List<RunEvidence.Unit> main = List.of(
         unit(SCENARIO_MAIN, true, !dryRun, List.of(ASSERTION_1), terminalStatus),
         unit(SCENARIO_VALIDATION, true, !dryRun, List.of(ASSERTION_2), terminalStatus));
      return new RunEvidence(RunEvidence.SCHEMA, "authoring-run-1",
         RunEvidence.ORIGIN_AUTHORING, "authoring", terminalStatus, settled, dryRun,
         modelInvoked, cleanReset, simulated, sourceDigest, manifest().approvedCaseDigest(),
         new RunEvidence.TargetEvidence(ENVIRONMENT, TARGET_URL, PROVIDER,
            !simulated && !dryRun, TARGET_URL, "User USR-001"),
         main, main, outcomes, artifacts, Map.of("channel", "fixture"));
   }

   private static List<RunEvidence.AssertionOutcome> passedOutcomes() {
      return List.of(
         outcome(ASSERTION_1, SCENARIO_MAIN, RunEvidence.STATUS_PASSED, "0", "0", ""),
         outcome(ASSERTION_2, SCENARIO_VALIDATION, RunEvidence.STATUS_PASSED,
            "alice", "alice", ""));
   }

   private static RunEvidence.Unit unit(String scenario, boolean selected, boolean executed,
                                        List<String> assertionIds, String status) {
      return new RunEvidence.Unit(CASE_ID, scenario, selected, executed, assertionIds, status);
   }

   private static RunEvidence.Unit unit(String caseId, String scenario, List<String> assertionIds,
                                        String status) {
      return new RunEvidence.Unit(caseId, scenario, true, true, assertionIds, status);
   }

   private static RunEvidence.AssertionOutcome outcome(String assertionId, String scenario,
                                                       String status, String expected,
                                                       String actual, String failedStep) {
      return outcomeFor(CASE_ID, assertionId, scenario, status, expected, actual, failedStep);
   }

   private static RunEvidence.AssertionOutcome outcomeFor(String caseId, String assertionId,
                                                          String scenario, String status,
                                                          String expected, String actual,
                                                          String failedStep) {
      return new RunEvidence.AssertionOutcome(assertionId, caseId, scenario,
         RunEvidence.KIND_ASSERTION, status, true, expected, actual, failedStep, "");
   }

   // ---- persistence helpers ----

   public static void writeEvidence(Workspace workspace, String relative, RunEvidence evidence) {
      workspace.replaceAtomic(relative, evidenceBytes(evidence));
   }

   public static byte[] evidenceBytes(RunEvidence evidence) {
      try {
         return (MAPPER.writeValueAsString(evidence) + "\n")
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
      } catch (RuntimeException e) {
         throw new IllegalStateException("cannot serialize fixture run evidence", e);
      }
   }

   public static RunEvidence readEvidence(byte[] bytes) {
      try {
         return MAPPER.readValue(bytes, RunEvidence.class);
      } catch (RuntimeException e) {
         throw new IllegalStateException("cannot read fixture run evidence", e);
      }
   }

   /**
    * Local gateway: serves only dry-run requests and returns the pre-installed evidence. It never
    * executes a shell, browser, model or network action.
    */
   public static final class FakeRunGateway implements RunGateway {

      public final List<SuiteRequest> requests = new ArrayList<>();

      private final Map<String, RunEvidence> dryRunByScript = new LinkedHashMap<>();
      private final Map<String, RunEvidence> evidenceByRunId = new LinkedHashMap<>();
      private int sequence;

      public FakeRunGateway dryRun(String scriptRef, RunEvidence evidence) {
         dryRunByScript.put(scriptRef, evidence);
         return this;
      }

      public FakeRunGateway evidence(String runId, RunEvidence evidence) {
         evidenceByRunId.put(runId, evidence);
         return this;
      }

      public List<SuiteRequest> requests() {
         return List.copyOf(requests);
      }

      @Override
      public RunRecord suite(SuiteRequest request) {
         requests.add(request);
         if (!request.dryRun()) {
            throw new IllegalArgumentException("the fixture gateway is dry-run only");
         }
         String script = request.paths().get(0);
         RunEvidence evidence = dryEvidenceFor(script);
         String runId = "dry-" + request.caseId() + "-" + (++sequence);
         if (evidence != null) {
            evidenceByRunId.put(runId, evidence);
         }
         return new RunRecord(runId, "suite", request.origin(), request.mode(),
            request.target(), request.provider(), request.environment(), request.configVersion(),
            request.mockPolicy(), request.browser(), request.protocol(), request.sourceDigest(),
            true, evidence == null ? RunEvidence.STATUS_UNKNOWN : evidence.terminalStatus(), true,
            0, 0, evidence == null ? 0 : evidence.selectedUnits().size(), List.of(),
            Map.of("dryRun", true));
      }

      @Override
      public RunEvidence readEvidence(String runId) {
         RunEvidence evidence = evidenceByRunId.get(runId);
         if (evidence == null) {
            throw new IllegalArgumentException("no fixture run evidence: " + runId);
         }
         return evidence;
      }

      private RunEvidence dryEvidenceFor(String path) {
         RunEvidence direct = dryRunByScript.get(path);
         if (direct != null) {
            return direct;
         }
         for (Map.Entry<String, RunEvidence> entry : dryRunByScript.entrySet()) {
            if (path != null && path.endsWith(entry.getKey())) {
               return entry.getValue();
            }
         }
         return null;
      }
   }
}
