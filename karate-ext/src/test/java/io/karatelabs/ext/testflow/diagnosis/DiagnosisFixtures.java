package io.karatelabs.ext.testflow.diagnosis;

import io.karatelabs.ext.testflow.execution.RunEvidence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic diagnosis fixtures for conservative classification tests.
 *
 * <p>Every fixture is an in-memory {@link RunEvidence} value plus explicit corroboration. No
 * fixture starts a runner, browser, model, network socket, tracker or database, and no fixture
 * writes to the filesystem: the diagnosis service is read-only.</p>
 */
public final class DiagnosisFixtures {

   public static final String CASE_ID = "USR-001";
   public static final String SCENARIO_ID = "USR-001-main";
   public static final String ASSERTION_ID = "USR-001-A1";
   public static final String SOURCE_DIGEST = "a".repeat(64);
   public static final String APPROVED_CASE_DIGEST = "b".repeat(64);
   public static final String ENVIRONMENT = "staging";
   public static final String TARGET_URL = "https://api.example.test/users/USR-001";
   public static final String PROVIDER = "rest";

   private DiagnosisFixtures() {
   }

   // ---- single-signal pressure ----

   public static DiagnosisRequest onlyHttp500() {
      return request(DiagnosisRequest.PHASE_FORMAL,
         failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-5xx", targetReached(),
            List.of(failedAssertion("0", "500")), Map.of()),
         "sut-bug", List.of("http-500"), corroboration());
   }

   public static DiagnosisRequest singleTimeout() {
      return request(DiagnosisRequest.PHASE_FORMAL,
         failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-timeout", targetReached(),
            List.of(), Map.of("timeout", true)),
         "", List.of("timeout"), corroboration());
   }

   public static DiagnosisRequest singleLocatorMissWithoutDomProof() {
      return request(DiagnosisRequest.PHASE_FORMAL,
         failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-locator", targetReached(),
            List.of(), Map.of("locatorMiss", true)),
         "", List.of("locator-miss"), corroboration());
   }

   public static DiagnosisRequest singleScreenshot() {
      return request(DiagnosisRequest.PHASE_FORMAL,
         failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-shot", targetReached(),
            List.of(), Map.of("screenshot", "failure.png")),
         "", List.of("screenshot"), corroboration());
   }

   public static DiagnosisRequest locatorTypoWithStableDomProof() {
      return request(DiagnosisRequest.PHASE_FORMAL,
         failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-locator-proof",
            targetReached(), List.of(), Map.of("locatorMiss", true)),
         "bot-misread", List.of("locator-miss", "stable-dom"),
         corroboration().withScriptDefectProof(true).withStableDomProof(true));
   }

   // ---- product-defect candidate ----

   public static DiagnosisRequest formalApprovedMismatch() {
      return request(DiagnosisRequest.PHASE_FORMAL,
         failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-product", targetReached(),
            List.of(failedAssertion("0", "500")), Map.of()),
         "sut-bug", List.of("http-500", "assertion-failure"),
         productCorroboration());
   }

   public static DiagnosisRequest authoringApprovedMismatch() {
      return request(DiagnosisRequest.PHASE_AUTHORING,
         failedRun(RunEvidence.ORIGIN_AUTHORING, "authoring", "authoring-red",
            targetReached(), List.of(failedAssertion("0", "500")), Map.of()),
         "sut-bug", List.of("assertion-failure"), productCorroboration());
   }

   public static DiagnosisRequest incompleteEvidence() {
      return request(DiagnosisRequest.PHASE_FORMAL,
         failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-incomplete",
            targetReached(), List.of(failedAssertion("0", "500")), Map.of()),
         "sut-bug", List.of("assertion-failure"),
         productCorroboration().withEvidenceIncomplete(true));
   }

   public static DiagnosisRequest mockOnlyProductRed() {
      return request(DiagnosisRequest.PHASE_FORMAL,
         failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-mock", targetReached(),
            List.of(failedAssertion("0", "500")), Map.of("mockOnly", true)),
         "sut-bug", List.of("assertion-failure"), productCorroboration());
   }

   public static DiagnosisRequest stringQualifiedProductRed() {
      return request(DiagnosisRequest.PHASE_FORMAL,
         failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-string-mock",
            targetReached(), List.of(failedAssertion("0", "500")),
            Map.of("mockOnly", "true")),
         "sut-bug", List.of("assertion-failure"), productCorroboration());
   }

   public static DiagnosisRequest evidenceQualifierProductRed() {
      return request(DiagnosisRequest.PHASE_FORMAL,
         failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-declared-model",
            targetReached(), List.of(failedAssertion("0", "500")),
            Map.of("evidenceQualifier", "modelOnly")),
         "sut-bug", List.of("assertion-failure"), productCorroboration());
   }

   public static DiagnosisRequest missingApprovedAssertion() {
      return request(DiagnosisRequest.PHASE_FORMAL,
         failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-unapproved",
            targetReached(), List.of(failedAssertion("0", "500")), Map.of()),
         "sut-bug", List.of("assertion-failure"),
         productCorroboration().withApprovedAssertionIds(List.of()));
   }

   public static DiagnosisRequest expectedEqualsActual() {
      return request(DiagnosisRequest.PHASE_FORMAL,
         failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-equal",
            targetReached(), List.of(failedAssertion("0", "0")), Map.of()),
         "sut-bug", List.of("assertion-failure"),
         productCorroboration().withExpected("0").withActual("0"));
   }

   public static DiagnosisRequest unapprovedFailedAssertion() {
      return request(DiagnosisRequest.PHASE_FORMAL,
         failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-other-assertion",
            targetReached(), List.of(failedAssertion("0", "500")), Map.of()),
         "sut-bug", List.of("assertion-failure"),
         productCorroboration().withApprovedAssertionIds(List.of("USR-001-A9")));
   }

   // ---- non-product-backed outcomes ----

   public static DiagnosisRequest rulesWrongOnApprovedSemantics() {
      return request(DiagnosisRequest.PHASE_FORMAL,
         failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-rules",
            targetReached(), List.of(failedAssertion("0", "500")), Map.of()),
         "rules-wrong", List.of("assertion-failure"),
         productCorroboration().withRequirementsSemanticsChanged(true)
            .withApprovedSemanticsAffected(true));
   }

   public static DiagnosisRequest environmentUnavailable() {
      return request(DiagnosisRequest.PHASE_FORMAL,
         failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-environment",
            new RunEvidence.TargetEvidence("", TARGET_URL, "", false, "", ""),
            List.of(), Map.of()),
         "", List.of("timeout", "dependency-unavailable"),
         corroboration().withEnvironmentProof(true));
   }

   public static DiagnosisRequest environmentClaimWithoutEvidence() {
      return request(DiagnosisRequest.PHASE_FORMAL,
         failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-env-claim",
            targetReached(), List.of(), Map.of()),
         "", List.of("timeout"), corroboration().withEnvironmentProof(true));
   }

   public static DiagnosisRequest greenRun() {
      RunEvidence base = failedRun(RunEvidence.ORIGIN_FORMAL, "formal", "formal-run-green",
         targetReached(), List.of(), Map.of());
      RunEvidence green = new RunEvidence(base.schema(), base.runId(), base.origin(),
         base.mode(), RunEvidence.STATUS_PASSED, base.settled(), base.dryRun(),
         base.modelInvoked(), base.cleanReset(), base.simulated(), base.sourceDigest(),
         base.approvedCaseDigest(), base.target(), base.selectedUnits(), base.executedUnits(),
         passedAssertion(), base.artifacts(), base.attributes());
      return request(DiagnosisRequest.PHASE_FORMAL, green, "sut-bug", List.of(),
         productCorroboration());
   }

   // ---- builders ----

   public static DiagnosisRequest request(String phase, RunEvidence evidence, String verdict,
                                           List<String> signals,
                                           DiagnosisRequest.Corroboration corroboration) {
      return new DiagnosisRequest(CASE_ID, phase, evidence == null ? "" : evidence.runId(),
         evidence, verdict, signals, corroboration, List.of());
   }

   public static DiagnosisRequest.Corroboration corroboration() {
      return DiagnosisRequest.Corroboration.none();
   }

   public static DiagnosisRequest.Corroboration productCorroboration() {
      return new DiagnosisRequest.Corroboration("0", "500", ASSERTION_ID,
         List.of(ASSERTION_ID), true, true, false, false, false, false, false, false);
   }

   public static RunEvidence failedRun(String origin, String mode, String runId,
                                        RunEvidence.TargetEvidence target,
                                        List<RunEvidence.AssertionOutcome> outcomes,
                                        Map<String, Object> attributes) {
      List<RunEvidence.Unit> units = List.of(new RunEvidence.Unit(CASE_ID, SCENARIO_ID, true,
         true, List.of(ASSERTION_ID), RunEvidence.STATUS_FAILED));
      Map<String, Object> merged = new LinkedHashMap<>(attributes);
      merged.put("channel", "fixture");
      return new RunEvidence(RunEvidence.SCHEMA, runId, origin, mode,
         RunEvidence.STATUS_FAILED, true, false, false, true, false, SOURCE_DIGEST,
         APPROVED_CASE_DIGEST, target, units, units, outcomes, List.of(), merged);
   }

   public static RunEvidence.TargetEvidence targetReached() {
      return new RunEvidence.TargetEvidence(ENVIRONMENT, TARGET_URL, PROVIDER, true,
         TARGET_URL, "User USR-001");
   }

   public static RunEvidence.AssertionOutcome failedAssertion(String expected, String actual) {
      return new RunEvidence.AssertionOutcome(ASSERTION_ID, CASE_ID, SCENARIO_ID,
         RunEvidence.KIND_ASSERTION, RunEvidence.STATUS_FAILED, true, expected, actual,
         "match response.code == 0", "");
   }

   public static List<RunEvidence.AssertionOutcome> passedAssertion() {
      return List.of(new RunEvidence.AssertionOutcome(ASSERTION_ID, CASE_ID, SCENARIO_ID,
         RunEvidence.KIND_ASSERTION, RunEvidence.STATUS_PASSED, true, "0", "0", "", ""));
   }
}
