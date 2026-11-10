package io.karatelabs.ext.testflow.execution;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AutomationFixtures;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.automation.api.ApiTechnicalReviewGate;
import io.karatelabs.ext.testflow.automation.web.WebFixtures;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.nio.charset.StandardCharsets;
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
   public static final String REST_CASE_ID = "USR-001";
   public static final String REST_SCENARIO = "USR-001-main";
   public static final List<String> REST_ASSERTIONS =
      List.of("USR-001-A1", "USR-001-A2", "USR-001-A3", "USR-001-A4");
   public static final String REST_SOURCE = "automation/features/USR-001.feature";
   public static final String REST_EVIDENCE =
      "automation/evidence/USR-001-authoring-evidence.json";
   public static final String WEB_JS_SOURCE = "automation/checks/WEB-001.js";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private RunFixtures() {
   }

   public static AutomationManifest manifest() {
      return AutomationFixtures.valid();
   }

   public static CanonicalCase nonRestCase() {
      return AutomationFixtures.formalCase(REST_CASE_ID, "用户", "api", "grpc", "grpc",
         "user-service", "TP-API-001");
   }

   public static CanonicalCase performanceCaseCandidateYes() {
      return AutomationFixtures.withAutomationCandidate(
         AutomationFixtures.performanceCase(), "yes");
   }

   public static CanonicalCase nonYesApiCase() {
      return AutomationFixtures.withAutomationCandidate(restCase(), "no");
   }

   public static CanonicalCase nonFormalApiCase() {
      CanonicalCase base = restCase();
      return new CanonicalCase(base.caseId(), base.module(), base.title(), base.preconditions(),
         base.steps(), base.expectedResult(), base.priority(), base.executionResult(),
         CanonicalCase.CANDIDATE, base.gap(), base.metadata());
   }

   public static CanonicalCase functionalApiCase() {
      return ApiFixtures.withMetadata(restCase(), Map.of("caseType", "functional"));
   }

   public static CanonicalCase functionalUiCase() {
      return WebFixtures.withMetadata(AutomationFixtures.webCase(),
         Map.of("caseType", "functional"));
   }

   public static AutomationManifest greenManifest() {
      return new AutomationManifest(CASE_ID, AutomationManifest.caseDigest(nonRestCase()),
         "automation/features/USR-001.feature",
         List.of(SCENARIO_MAIN, SCENARIO_VALIDATION),
         List.of("REQ-001/criterion-1"), List.of(ASSERTION_1, ASSERTION_2),
         Sha256.a(greenFeatureSource().getBytes(StandardCharsets.UTF_8)),
         AutomationManifest.IMPLEMENTED,
         AutomationManifest.NOT_VALIDATED, "runs/authoring/USR-001.json",
         List.of("run-authoring-1"), List.of(), AutomationManifest.RunProjection.empty());
   }

   public static String greenFeatureSource() {
      return taggedFeature(List.of(SCENARIO_MAIN, SCENARIO_VALIDATION),
         List.of(ASSERTION_1, ASSERTION_2), List.of("REQ-001/criterion-1"));
   }

   public static AutomationManifest restManifest() {
      return restManifest(REST_EVIDENCE);
   }

   public static CanonicalCase restCase() {
      return ApiFixtures.withMetadata(ApiFixtures.approvedCase(),
         Map.of("requirementCriteria", List.of(ApiFixtures.CRITERION_1)));
   }

   public static FeatureSource restFeature() {
      return FeatureSource.of(ApiFixtures.approvedFeature().text().replace(
         "    @req=REQ-001/criterion-1 @req=REQ-001/criterion-2\n",
         "    @req=REQ-001/criterion-1\n"));
   }

   public static AutomationManifest restManifest(String evidenceRef) {
      CanonicalCase testCase = restCase();
      return new AutomationManifest(testCase.caseId(),
         AutomationManifest.caseDigest(testCase), REST_SOURCE, List.of(REST_SCENARIO),
         testCase.metadataStrings("requirementCriteria"), REST_ASSERTIONS,
         Sha256.a(restFeature().bytes()), AutomationManifest.IMPLEMENTED,
         AutomationManifest.NOT_VALIDATED, evidenceRef, List.of(), List.of(),
         AutomationManifest.RunProjection.empty());
   }

   public static String webCheckSource() {
      return "// @scenario: WEB-001-main\n"
         + "// @assertion: WEB-001-A1\n"
         + "// @req: REQ-001/criterion-1\n"
         + "var value = 1;\n";
   }

   public static AutomationManifest webJsManifest() {
      CanonicalCase testCase = WebFixtures.approvedCase();
      String source = WebFixtures.directCheckSource();
      return new AutomationManifest(testCase.caseId(),
         AutomationManifest.caseDigest(testCase), WEB_JS_SOURCE,
         List.of(WebFixtures.SCENARIO_ID), testCase.metadataStrings("requirementCriteria"),
         List.of(WebFixtures.ASSERTION_1, WebFixtures.ASSERTION_2),
         Sha256.a(source.getBytes(StandardCharsets.UTF_8)), AutomationManifest.IMPLEMENTED,
         AutomationManifest.NOT_VALIDATED, WebFixtures.EVIDENCE_REF, List.of(), List.of(),
         AutomationManifest.RunProjection.empty());
   }

   public static AutomationManifest abortedScenarioManifest() {
      return AutomationFixtures.valid().withScenarioStableIds(List.of(SCENARIO_MAIN));
   }

   public static String taggedFeature(String scenario, List<String> assertions,
                                      List<String> criteria) {
      return taggedFeature(List.of(scenario), assertions, criteria);
   }

   public static String taggedFeature(List<String> scenarios, List<String> assertions,
                                      List<String> criteria) {
      StringBuilder text = new StringBuilder("Feature: fixture\n\n");
      for (String scenario : scenarios) {
         text.append("  @scenario=").append(scenario).append('\n');
         for (String assertion : assertions) {
            text.append("  @assertion=").append(assertion).append('\n');
         }
         for (String criterion : criteria) {
            text.append("  @req=").append(criterion).append('\n');
         }
         text.append("  Scenario: fixture scenario\n    * match 1 == 1\n\n");
      }
      return text.toString();
   }

   public static AutomationManifest manifestForSource(CanonicalCase testCase, String scriptRef,
                                                      String source, List<String> scenarioIds,
                                                      List<String> criteria,
                                                      List<String> assertionIds,
                                                      String evidenceRef) {
      return new AutomationManifest(testCase.caseId(),
         AutomationManifest.caseDigest(testCase), scriptRef, scenarioIds, criteria,
         assertionIds, Sha256.a(source.getBytes(StandardCharsets.UTF_8)),
         AutomationManifest.IMPLEMENTED, AutomationManifest.NOT_VALIDATED, evidenceRef,
         List.of(), List.of(), AutomationManifest.RunProjection.empty());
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

   /**
    * A legitimate product red where the failed step aborted later assertions in the same
    * scenario. All selected scenario units are present; only the executed failed assertion has
    * evidence. This is the deliberate product-red exception.
    */
   public static RunEvidence productRedAbortedWithinScenario() {
      AutomationManifest manifest = abortedScenarioManifest();
      return new RunEvidence(RunEvidence.SCHEMA, "authoring-red-aborted",
         RunEvidence.ORIGIN_AUTHORING, "authoring", RunEvidence.STATUS_FAILED, true, false,
         false, true, false, manifest.sourceDigest(), manifest.approvedCaseDigest(),
         targetEvidence(true),
         List.of(unit(SCENARIO_MAIN, true, true, List.of(ASSERTION_1, ASSERTION_2), "failed")),
         List.of(unit(SCENARIO_MAIN, true, true, List.of(ASSERTION_1), "failed")),
         List.of(outcome(ASSERTION_1, SCENARIO_MAIN, RunEvidence.STATUS_FAILED,
            "0", "500", "match response.code == 0")),
         List.of(), Map.of("channel", "fixture"));
   }

   /** A failed run that skipped a declared scenario unit must never become product red. */
   public static RunEvidence productRedMissingScenarioUnit() {
      return new RunEvidence(RunEvidence.SCHEMA, "authoring-red-missing-unit",
         RunEvidence.ORIGIN_AUTHORING, "authoring", RunEvidence.STATUS_FAILED, true, false,
         false, true, false, manifest().sourceDigest(), manifest().approvedCaseDigest(),
         targetEvidence(true),
         List.of(unit(SCENARIO_MAIN, true, true, List.of(ASSERTION_1), "failed")),
         List.of(unit(SCENARIO_MAIN, true, true, List.of(ASSERTION_1), "failed")),
         List.of(outcome(ASSERTION_1, SCENARIO_MAIN, RunEvidence.STATUS_FAILED,
            "0", "500", "match response.code == 0")),
         List.of(), Map.of("channel", "fixture"));
   }

   /**
    * A failed run where one scenario failed and a different executed scenario silently omitted an
    * approved assertion. The aborted-tail exception does not cover this coverage gap.
    */
   public static RunEvidence productRedAbortedDifferentScenario() {
      return new RunEvidence(RunEvidence.SCHEMA, "authoring-red-other-scenario",
         RunEvidence.ORIGIN_AUTHORING, "authoring", RunEvidence.STATUS_FAILED, true, false,
         false, true, false, manifest().sourceDigest(), manifest().approvedCaseDigest(),
         targetEvidence(true),
         List.of(unit(SCENARIO_MAIN, true, true, List.of(ASSERTION_1), "failed"),
            unit(SCENARIO_VALIDATION, true, true, List.of(ASSERTION_2), "passed")),
         List.of(unit(SCENARIO_MAIN, true, true, List.of(ASSERTION_1), "failed"),
            unit(SCENARIO_VALIDATION, true, true, List.of(ASSERTION_2), "passed")),
         List.of(outcome(ASSERTION_1, SCENARIO_MAIN, RunEvidence.STATUS_FAILED,
            "0", "500", "match response.code == 0")),
         List.of(), Map.of("channel", "fixture"));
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

   private static RunEvidence.TargetEvidence targetEvidence(boolean navigationReached) {
      return new RunEvidence.TargetEvidence(ENVIRONMENT, TARGET_URL, PROVIDER,
         navigationReached, navigationReached ? TARGET_URL : "", "User USR-001");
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

   // ---- formal run records and evidence (Task 5) ----

   /** A settled terminal formal product-red record for confirmation-ledger settlement tests. */
   public static RunRecord terminalFormalRed() {
      AutomationManifest manifest = AutomationFixtures.valid();
      return formalRecord("formal-red-1", RunEvidence.STATUS_FAILED, true,
         manifest.sourceDigest());
   }

   /** A settled terminal formal green record; green also consumes a confirmation key. */
   public static RunRecord terminalFormalGreen() {
      AutomationManifest manifest = AutomationFixtures.valid();
      return formalRecord("formal-green-1", RunEvidence.STATUS_PASSED, true,
         manifest.sourceDigest());
   }

   /** An unsettled infrastructure interruption: the only settlement that releases the key. */
   public static RunRecord unsettledInfrastructureInterruption() {
      AutomationManifest manifest = AutomationFixtures.valid();
      return formalRecord("formal-interrupted-1", RunEvidence.STATUS_INTERRUPTED, false,
         manifest.sourceDigest());
   }

   /** A settled non-confirmation (stopped) record: fail-closed, it does not release. */
   public static RunRecord settledStoppedRun() {
      AutomationManifest manifest = AutomationFixtures.valid();
      return formalRecord("formal-stopped-1", RunEvidence.STATUS_STOPPED, true,
         manifest.sourceDigest());
   }

   public static RunRecord formalRecord(String runId, String terminalStatus, boolean settled,
                                        String sourceDigest) {
      return new RunRecord(runId, RunRecord.TYPE_SUITE, SuiteRequest.ORIGIN_FORMAL,
         SuiteRequest.MODE_FORMAL, "formal://" + ENVIRONMENT, PROVIDER, ENVIRONMENT, "cfg-1",
         "none", "", "rest", sourceDigest, settled, terminalStatus, false,
         RunEvidence.STATUS_PASSED.equals(terminalStatus) ? 1 : 0,
         RunEvidence.STATUS_FAILED.equals(terminalStatus) ? 1 : 0,
         RunEvidence.STATUS_PASSED.equals(terminalStatus)
            || RunEvidence.STATUS_FAILED.equals(terminalStatus) ? 1 : 0,
         List.of(), Map.of("formal", true));
   }

   /** A real settled formal green with origin=formal, target/provider and all assertions. */
   public static RunEvidence formalGreen() {
      return formalize(green(), "formal-green-1");
   }

   public static RunEvidence formalGreen(String runId) {
      return formalize(green(), runId);
   }

   /** Manifest-bound formal green, including the exact approved case/source digests. */
   public static RunEvidence formalGreenFor(AutomationManifest manifest, String runId) {
      return formalize(greenFor(manifest), runId);
   }

   public static RunEvidence formalGreenFor(AutomationManifest manifest) {
      return formalGreenFor(manifest, "formal-green-" + manifest.caseId());
   }

   /** Manifest-bound settled formal product red with complete failed-assertion evidence. */
   public static RunEvidence formalProductRedFor(AutomationManifest manifest, String runId) {
      return formalize(productRedFor(manifest), runId);
   }

   /** Manifest-bound unsettled infrastructure interruption. */
   public static RunEvidence formalInterruptedFor(AutomationManifest manifest, String runId) {
      return new RunEvidence(RunEvidence.SCHEMA, runId, RunEvidence.ORIGIN_FORMAL, "formal",
         RunEvidence.STATUS_INTERRUPTED, false, false, false, false, false,
         manifest.sourceDigest(), manifest.approvedCaseDigest(), RunEvidence.TargetEvidence.none(),
         List.of(), List.of(), List.of(), List.of(), Map.of("channel", "fixture"));
   }

   /** Manifest-bound formal green with no honest target/provider observation. */
   public static RunEvidence unobservedFormalGreenFor(AutomationManifest manifest, String runId) {
      RunEvidence base = greenFor(manifest);
      return new RunEvidence(RunEvidence.SCHEMA, runId, "unsupported", "formal",
         RunEvidence.STATUS_PASSED, true, false, false, false, false, base.sourceDigest(),
         base.approvedCaseDigest(), RunEvidence.TargetEvidence.none(), base.selectedUnits(),
         base.executedUnits(), base.assertions(), List.of(), Map.of("channel", "runner"));
   }

   /** Real settled formal product red carrying the required failed assertion evidence. */
   public static RunEvidence formalProductRed() {
      return formalProductRed("formal-red-1");
   }

   public static RunEvidence formalProductRed(String runId) {
      return formalize(productRedWithExpectedActual(), runId);
   }

   /** Formal red whose failed step evidence is missing; cannot become a product failure. */
   public static RunEvidence formalRedWithoutAssertionFailure() {
      return formalize(failedWithoutApprovedAssertion(), "formal-red-no-assertion");
   }

   /** Formal green carrying a mock-only qualifier: technical green, business pending. */
   public static RunEvidence formalMockOnlyGreen() {
      return withAttributes(formalGreen("formal-mock-green-1"),
         Map.of("mockOnly", true, "provider", "mock"));
   }

   public static RunEvidence formalOracleOnlyGreen() {
      return withAttributes(formalGreen("formal-oracle-green-1"),
         Map.of("oracleOnly", true));
   }

   public static RunEvidence formalModelOnlyGreen() {
      return withAttributes(formalGreen("formal-model-green-1"),
         Map.of("modelOnly", true));
   }

   /** Formal green executed by an unobserved gateway: no honest target/provider proof. */
   public static RunEvidence unobservedFormalGreen() {
      return new RunEvidence(RunEvidence.SCHEMA, "formal-unobserved-1",
         "unsupported", "formal", RunEvidence.STATUS_PASSED, true, false, false, false, false,
         green().sourceDigest(), green().approvedCaseDigest(), RunEvidence.TargetEvidence.none(),
         green().selectedUnits(), green().executedUnits(), green().assertions(), List.of(),
         Map.of("channel", "runner"));
   }

   /** An unsettled formal interruption evidence, used for the interrupted-run linkage path. */
   public static RunEvidence formalInterruptedEvidence() {
      AutomationManifest manifest = AutomationFixtures.valid();
      return new RunEvidence(RunEvidence.SCHEMA, "formal-interrupted-1",
         RunEvidence.ORIGIN_FORMAL, "formal", RunEvidence.STATUS_INTERRUPTED, false, false,
         false, false, false, manifest.sourceDigest(), manifest.approvedCaseDigest(),
         RunEvidence.TargetEvidence.none(), List.of(), List.of(), List.of(), List.of(),
         Map.of("channel", "fixture"));
   }

   /** Formal green with only one of the two required assertions executed. */
   public static RunEvidence formalGreenMissingOneOfMany() {
      RunEvidence base = green();
      return new RunEvidence(base.schema(), "formal-green-incomplete", RunEvidence.ORIGIN_FORMAL,
         "formal", RunEvidence.STATUS_PASSED, true, false, false, true, false,
         base.sourceDigest(), base.approvedCaseDigest(), base.target(), base.selectedUnits(),
         base.executedUnits(),
         List.of(outcome(ASSERTION_1, SCENARIO_MAIN, RunEvidence.STATUS_PASSED, "0", "0", "")),
         base.artifacts(), Map.of("channel", "fixture"));
   }

   private static RunEvidence formalize(RunEvidence base, String runId) {
      Map<String, Object> attributes = new LinkedHashMap<>(base.attributes());
      attributes.put("channel", "formal-fixture");
      return new RunEvidence(base.schema(), runId, RunEvidence.ORIGIN_FORMAL, "formal",
         base.terminalStatus(), base.settled(), base.dryRun(), base.modelInvoked(),
         base.cleanReset(), base.simulated(), base.sourceDigest(), base.approvedCaseDigest(),
         base.target(), base.selectedUnits(), base.executedUnits(), base.assertions(),
         base.artifacts(), attributes);
   }

   // ---- persistence helpers ----

   public static void installRestSource(Workspace workspace, AutomationManifest manifest) {
      workspace.replaceAtomic(manifest.scriptRef(), restFeature().bytes());
   }

   public static void installPassingRestReview(Workspace workspace) {
      new ApiTechnicalReviewGate().review(restCase(), restFeature()).persist(workspace);
   }

   public static void installWebCheck(Workspace workspace, AutomationManifest manifest) {
      workspace.replaceAtomic(manifest.scriptRef(),
         WebFixtures.directCheckSource().getBytes(StandardCharsets.UTF_8));
   }

   public static void writeSource(Workspace workspace, String relative, String source) {
      workspace.replaceAtomic(relative, source.getBytes(StandardCharsets.UTF_8));
   }

   public static RunObservation.Adapter observation(AutomationManifest manifest, String origin,
                                                    String target, String provider,
                                                    String environment,
                                                    boolean navigationReached,
                                                    String reachedUrl, boolean cleanReset) {
      return (request, runId, sourceDigest) -> RunObservation.observed(origin, request.mode(),
         manifest.approvedCaseDigest(), target, provider, environment, navigationReached,
         reachedUrl, cleanReset);
   }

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
