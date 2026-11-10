package io.karatelabs.ext.testflow.bug;

import io.karatelabs.ext.testflow.automation.AutomationFixtures;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.diagnosis.DiagnosisRequest;
import io.karatelabs.ext.testflow.diagnosis.FailureAnalysis;
import io.karatelabs.ext.testflow.diagnosis.FailureClassification;
import io.karatelabs.ext.testflow.diagnosis.FailureDiagnosisService;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.ext.testflow.execution.RunFixtures;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic formal-evidence fixtures for the Bug gate and draft tests.
 *
 * <p>No fixture runs a test, browser, model, network socket, tracker or database. Every value is
 * built from the shared run-evidence and diagnosis contracts so the gate is exercised against the
 * same formal vocabulary later stages produce.</p>
 */
public final class BugFixtures {

   public static final String CASE_ID = RunFixtures.CASE_ID;
   public static final String SCENARIO_ID = RunFixtures.SCENARIO_MAIN;
   public static final String ASSERTION_ID = RunFixtures.ASSERTION_1;
   public static final String FORMAL_RUN_ID = "formal-red-bug-1";
   public static final String AUTHORING_RUN_ID = "authoring-red-bug-1";
   public static final String SECRET_VALUE = "secret-value";
   public static final String SECRET_REFERENCE = "secret://QA_JIRA_TOKEN";
   public static final String ARTIFACT_SHA = "e".repeat(64);

   private BugFixtures() {
   }

   public static CanonicalCase approvedCase() {
      return AutomationFixtures.formalApiCase();
   }

   public static AutomationManifest manifest() {
      return AutomationFixtures.valid();
   }

   public static RunEvidence authoringRun() {
      return RunFixtures.productRedFor(manifest());
   }

   public static RunEvidence formalRun() {
      return RunFixtures.formalProductRedFor(manifest(), FORMAL_RUN_ID);
   }

   public static RunEvidence mockOnlyFormalRun() {
      return RunFixtures.withAttributes(formalRun(),
         Map.of("mockOnly", true, "provider", "mock-provider"));
   }

   public static FailureAnalysis authoringProductDefectDiagnosis() {
      return analysis("authoring", FailureClassification.PRODUCT_DEFECT_CANDIDATE,
         "the authoring run looked like a product defect", AUTHORING_RUN_ID, "authoring");
   }

   public static FailureAnalysis productDefectDiagnosis() {
      DiagnosisRequest request = new DiagnosisRequest(CASE_ID, DiagnosisRequest.PHASE_FORMAL,
         FORMAL_RUN_ID, formalRun(), DiagnosisRequest.VERDICT_SUT_BUG,
         List.of("assertion-failure"), corroboration(), List.of(evidencePath(FORMAL_RUN_ID)));
      return new FailureDiagnosisService().diagnose(request);
   }

   public static FailureAnalysis mockOnlyDiagnosis() {
      return analysis("formal", FailureClassification.PRODUCT_DEFECT_CANDIDATE,
         "a mock-only claim cannot become a product defect", FORMAL_RUN_ID, "formal");
   }

   private static DiagnosisRequest.Corroboration corroboration() {
      return new DiagnosisRequest.Corroboration("expected-0", "actual-0", ASSERTION_ID,
         manifest().assertionIds(), true, true, false, false, false, false, false, false);
   }

   public static BugEvidence completeRealProviderFormalRed() {
      return new BugEvidence(BugEvidence.SCHEMA, approvedCase(), manifest(), formalRun(),
         productDefectDiagnosis(), completeEvidence(FORMAL_RUN_ID, "formal_run"),
         auxiliaryView(), "2026-11-10T00:00:00Z", "2026-11-11T00:00:00Z",
         List.of("formal-red-bug-0"), List.of(), manifest().scriptRef());
   }

   public static BugEvidence authoringValidatedProductRed() {
      return new BugEvidence(BugEvidence.SCHEMA, approvedCase(), manifest(), authoringRun(),
         authoringProductDefectDiagnosis(), completeEvidence(AUTHORING_RUN_ID, "formal_run"),
         auxiliaryView(), "2026-11-10T00:00:00Z", "2026-11-10T00:00:00Z",
         List.of(), List.of(), manifest().scriptRef());
   }

   public static BugEvidence mockOnlyFormalRed() {
      return new BugEvidence(BugEvidence.SCHEMA, approvedCase(), manifest(), mockOnlyFormalRun(),
         mockOnlyDiagnosis(), completeEvidence(FORMAL_RUN_ID, "formal_run"), auxiliaryView(),
         "2026-11-10T00:00:00Z", "2026-11-10T00:00:00Z", List.of(), List.of(),
         manifest().scriptRef());
   }

   public static BugEvidence missingRequiredFormalEvidence() {
      List<BugEvidence.Evidence> evidence = List.of(
         new BugEvidence.Evidence("EV-LOG", "log", "user_supplied", FORMAL_RUN_ID,
            "analyses/log-analysis/run.log", ARTIFACT_SHA, "text/plain",
            "supplementary log only"));
      return new BugEvidence(BugEvidence.SCHEMA, approvedCase(), manifest(), formalRun(),
         productDefectDiagnosis(), evidence, auxiliaryView(), "2026-11-10T00:00:00Z",
         "2026-11-10T00:00:00Z", List.of(), List.of(), manifest().scriptRef());
   }

   public static BugEvidence wrongRunDiagnosis() {
      FailureAnalysis diagnosis = analysis("formal", FailureClassification.PRODUCT_DEFECT_CANDIDATE,
         "stale diagnosis bound to another run", "formal-red-stale", "formal");
      return new BugEvidence(BugEvidence.SCHEMA, approvedCase(), manifest(), formalRun(),
         diagnosis, completeEvidence(FORMAL_RUN_ID, "formal_run"), auxiliaryView(),
         "2026-11-10T00:00:00Z", "2026-11-10T00:00:00Z", List.of(), List.of(),
         manifest().scriptRef());
   }

   public static BugEvidence supplementaryEvidenceMislabeledAsRequired() {
      return new BugEvidence(BugEvidence.SCHEMA, approvedCase(), manifest(), formalRun(),
         productDefectDiagnosis(), completeEvidence(FORMAL_RUN_ID, "user_supplied"),
         auxiliaryView(), "2026-11-10T00:00:00Z", "2026-11-10T00:00:00Z", List.of(), List.of(),
         manifest().scriptRef());
   }

   public static BugEvidence blankMandatoryEvidencePaths() {
      List<BugEvidence.Evidence> evidence = List.of(
         new BugEvidence.Evidence("EV-EXPECTED", "approved-expectation", "formal_run",
            FORMAL_RUN_ID, "", "", "application/json", "blank expected"),
         new BugEvidence.Evidence("EV-ACTUAL", "real-actual", "formal_run", FORMAL_RUN_ID,
            "", "", "application/json", "blank actual"),
         new BugEvidence.Evidence("EV-ASSERTION", "failed-assertion", "formal_run",
            FORMAL_RUN_ID, "", "", "application/json", "blank assertion"),
         new BugEvidence.Evidence("EV-RUN", "terminal-run", "formal_run", FORMAL_RUN_ID,
            "", "", "application/json", "blank run"),
         new BugEvidence.Evidence("EV-LOG", "log", "user_supplied", FORMAL_RUN_ID,
            "analyses/log-analysis/run.log", ARTIFACT_SHA, "text/plain", "supplementary"));
      return new BugEvidence(BugEvidence.SCHEMA, approvedCase(), manifest(), formalRun(),
         productDefectDiagnosis(), evidence, auxiliaryView(), "2026-11-10T00:00:00Z",
         "2026-11-10T00:00:00Z", List.of(), List.of(), manifest().scriptRef());
   }

   public static BugEvidence wrongDigestDiagnosis() {
      FailureAnalysis diagnosis = new FailureAnalysis(FailureAnalysis.SCHEMA, CASE_ID,
         FORMAL_RUN_ID, "formal", FailureClassification.PRODUCT_DEFECT_CANDIDATE,
         "diagnosis bound to another source/case", "expected-0", "actual-0", ASSERTION_ID,
         "f".repeat(64), "f".repeat(64), "formal",
         List.of("approved-assertion.failed", "approved-expected-vs-real-actual",
            "target-provider.provenance"), List.of(),
         List.of(evidencePath(FORMAL_RUN_ID)));
      return new BugEvidence(BugEvidence.SCHEMA, approvedCase(), manifest(), formalRun(),
         diagnosis, completeEvidence(FORMAL_RUN_ID, "formal_run"), auxiliaryView(),
         "2026-11-10T00:00:00Z", "2026-11-10T00:00:00Z", List.of(), List.of(),
         manifest().scriptRef());
   }

   public static List<BugEvidence.Evidence> completeEvidence(String runId, String requiredOrigin) {
      return List.of(
         new BugEvidence.Evidence("EV-EXPECTED", "approved-expectation", requiredOrigin, runId,
            evidencePath(runId), ARTIFACT_SHA, "application/json",
            "approved expected value from the formal run"),
         new BugEvidence.Evidence("EV-ACTUAL", "real-actual", requiredOrigin, runId,
            evidencePath(runId), ARTIFACT_SHA, "application/json",
            "real SUT/provider actual value from the formal run"),
         new BugEvidence.Evidence("EV-ASSERTION", "failed-assertion", requiredOrigin, runId,
            evidencePath(runId), ARTIFACT_SHA, "application/json",
            "failed approved assertion " + ASSERTION_ID),
         new BugEvidence.Evidence("EV-RUN", "terminal-run", requiredOrigin, runId,
            evidencePath(runId), ARTIFACT_SHA, "application/json",
            "settled terminal formal run " + runId),
         new BugEvidence.Evidence("EV-LOG", "log", "user_supplied", runId,
            "analyses/log-analysis/" + runId + ".log", ARTIFACT_SHA, "text/plain",
            "Authorization: Bearer " + SECRET_VALUE + "; reference " + SECRET_REFERENCE));
   }

   public static String evidencePath(String runId) {
      return "runs/" + runId + "/testflow-run-evidence.json";
   }

   public static BugEvidence.AuxiliaryView auxiliaryView() {
      return new BugEvidence.AuxiliaryView(
         "formal-eligible API case from the approved T selection",
         "the approved order creation expectation was contradicted by the real service",
         List.of("订单"),
         List.of("inspect the correlation id in the formal run artifact"),
         List.of("no SQL statement was supplied for this failure"),
         List.of("historical BUG-OLD-001 is a hypothesis, not this failure"),
         Map.of("mustTest", "approved order creation", "suggested", "order validation",
            "sampled", "payment callback"),
         "P1",
         List.of("possibly a server-side order validation regression; unconfirmed"),
         List.of("confirm with the product owner before any tracker write"));
   }

   public static FailureAnalysis analysis(String phase, FailureClassification classification,
                                          String rationale, String runId, String origin) {
      Map<String, Object> unused = new LinkedHashMap<>();
      unused.put("fixture", true);
      return new FailureAnalysis(FailureAnalysis.SCHEMA, CASE_ID, runId, phase, classification,
         rationale, "expected-0", "actual-0", ASSERTION_ID,
         manifest().approvedCaseDigest(), manifest().sourceDigest(), origin,
         List.of("approved-assertion.failed"), List.of(),
         List.of(evidencePath(runId)));
   }
}
