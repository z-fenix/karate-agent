package io.karatelabs.ext.testflow.diagnosis;

import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.ext.testflow.execution.RunQualifiers;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Read-only, conservative failure diagnosis.
 *
 * <p>The service never runs automation, repairs source, calls a model/network/tracker/database or
 * writes an artifact. It classifies only from the supplied settled run evidence plus explicit
 * corroboration, and every classification is re-checked against the evidence:</p>
 *
 * <ul>
 *   <li>A single HTTP 5xx, timeout, locator miss or screenshot is always {@code inconclusive}.</li>
 *   <li>A product-defect candidate requires a formal-origin, settled, real-provider failed run of
 *       the exact source, an approved assertion whose executed failed outcome carries matching
 *       approved expected versus real actual values, and target/provider/navigation provenance.</li>
 *   <li>{@code rules-wrong} touching an approved business expectation returns to R/T as
 *       {@code requirements-review-required}; it is never repaired into green.</li>
 *   <li>Incomplete, mock/model/oracle-only, authoring-only or non-failing evidence stays
 *       {@code inconclusive}.</li>
 * </ul>
 */
public final class FailureDiagnosisService {

   /** A separately authenticated transport capability; incomplete business evidence is unchanged. */
   public FailureAnalysis diagnoseUnavailableTarget(io.karatelabs.ext.testflow.execution.NativeTransportProof proof) {
      return Objects.requireNonNull(proof, "authenticated native transport proof").analysis();
   }

   private static final List<String> LOCATOR_SIGNALS =
      List.of("locator", "locator-miss", "locator-failure");

   public FailureAnalysis diagnose(DiagnosisRequest request) {
      Objects.requireNonNull(request, "request");
      DiagnosisRequest.Corroboration corroboration = request.corroboration();
      List<String> corroborating = new ArrayList<>();
      List<String> missing = new ArrayList<>();

      if (corroboration.evidenceIncomplete()) {
         add(missing, "evidence.incomplete");
         return analysis(request, FailureClassification.INCONCLUSIVE,
            "the run evidence is incomplete; no product conclusion is possible", corroborating,
            missing);
      }

      RunEvidence evidence = request.evidence();
      if (evidence == null) {
         add(missing, "run-evidence.required");
         return analysis(request, FailureClassification.INCONCLUSIVE,
            "no exact run evidence was supplied; a raw signal alone is not proof",
            corroborating, missing);
      }

      boolean real = evidence.realRun();
      boolean failed = RunEvidence.STATUS_FAILED.equals(evidence.terminalStatus());
      boolean formal = RunEvidence.ORIGIN_FORMAL.equals(evidence.origin());
      boolean targetProofComplete = !evidence.target().environment().isBlank()
         && !evidence.target().provider().isBlank();
      String qualifier = RunQualifiers.qualifier(evidence.attributes());

      // Approved semantics drift is an R/T gate, never an automatic repair.
      if (corroboration.requirementsSemanticsChanged()
         || corroboration.approvedSemanticsAffected()
         || DiagnosisRequest.VERDICT_RULES_WRONG.equals(request.verdict())) {
         if (!real || !failed) {
            add(missing, runRequirement(real, failed));
            return analysis(request, FailureClassification.INCONCLUSIVE,
               "a rules-wrong claim needs settled failed run evidence before it can return to R/T",
               corroborating, missing);
         }
         corroborating.add("requirements.approved-semantics");
         return analysis(request, FailureClassification.REQUIREMENTS_REVIEW_REQUIRED,
            "an approved expectation may be wrong; return to R/T instead of repairing the script",
            corroborating, missing);
      }

      if (corroboration.environmentProof()) {
         if (real && failed && (!targetProofComplete || !evidence.target().navigationReached())) {
            corroborating.add("environment.target-unavailable");
            if (!targetProofComplete) {
               corroborating.add("target-provider.missing");
            }
            if (!evidence.target().navigationReached()) {
               corroborating.add("target.navigation-unreached");
            }
            return analysis(request, FailureClassification.ENVIRONMENT_BLOCKER,
               "the authorized target/provider was unavailable, so no product verdict is possible",
               corroborating, missing);
         }
         add(missing, "environment.evidence");
      }

      boolean locatorSignal = locatorSignal(request.signals());
      if (corroboration.scriptDefectProof()
         || corroboration.stableDomProof() && locatorSignal
         || DiagnosisRequest.VERDICT_BOT_MISREAD.equals(request.verdict())) {
         if (!real || !failed) {
            add(missing, runRequirement(real, failed));
            return analysis(request, FailureClassification.INCONCLUSIVE,
               "an automation-defect claim needs settled failed run evidence", corroborating,
               missing);
         }
         corroborating.add("automation.script-proof");
         if (corroboration.stableDomProof()) {
            corroborating.add("automation.stable-dom");
         }
         return analysis(request, FailureClassification.AUTOMATION_DEFECT,
            "corroborated locator/setup proof makes this an automation defect", corroborating,
            missing);
      }

      // A product-defect candidate needs complete, corroborated formal evidence.
      if (!DiagnosisRequest.PHASE_FORMAL.equals(request.phase())) {
         add(missing, "formal-run.required");
      }
      if (!formal) {
         add(missing, "formal-run.origin");
      }
      if (!real) {
         add(missing, "run.settled");
      }
      if (!failed) {
         add(missing, "run.failed");
      }
      if (!qualifier.isEmpty()) {
         add(missing, "evidence.qualifier." + qualifier);
      }
      if (!corroboration.targetProviderProvenance() || !corroboration.realProvider()) {
         add(missing, "target-provider.provenance");
      }
      if (!targetProofComplete) {
         add(missing, "target-provider.evidence");
      }
      if (!evidence.target().navigationReached()) {
         add(missing, "target.navigation-reached");
      }
      if (corroboration.approvedAssertionIds().isEmpty()) {
         add(missing, "approved-assertion.mapping");
      } else if (corroboration.failedAssertionId().isBlank()
         || !corroboration.approvedAssertionIds().contains(corroboration.failedAssertionId())) {
         add(missing, "approved-assertion.mapping");
      }
      RunEvidence.AssertionOutcome outcome =
         failedOutcome(evidence, corroboration.failedAssertionId());
      if (outcome == null) {
         add(missing, "approved-assertion.failed");
      } else if (corroboration.expected().isBlank() || corroboration.actual().isBlank()) {
         add(missing, "expected-actual.evidence");
      } else if (!corroboration.expected().equals(outcome.expected())
         || !corroboration.actual().equals(outcome.actual())) {
         add(missing, "expected-actual.mismatch");
      } else if (corroboration.expected().equals(corroboration.actual())) {
         add(missing, "expected-actual.not-mismatched");
      }
      if (request.effectiveRunId().isBlank()) {
         add(missing, "run.id");
      }

      if (missing.isEmpty()) {
         corroborating.add("approved-assertion.failed");
         corroborating.add("target-provider.provenance");
         corroborating.add("approved-expected-vs-real-actual");
         return analysis(request, FailureClassification.PRODUCT_DEFECT_CANDIDATE,
            "the exact formal run failed an approved assertion whose approved expected value "
               + "contradicts the observed real-provider actual value",
            corroborating, missing);
      }
      return analysis(request, FailureClassification.INCONCLUSIVE,
         "the available evidence does not corroborate a product defect; unresolved signals stay "
            + "inconclusive",
         corroborating, missing);
   }

   private static RunEvidence.AssertionOutcome failedOutcome(RunEvidence evidence,
                                                              String assertionId) {
      if (assertionId == null || assertionId.isBlank()) {
         return null;
      }
      for (RunEvidence.AssertionOutcome outcome : evidence.assertions()) {
         if (outcome.actualAssertion()
            && RunEvidence.STATUS_FAILED.equals(outcome.status())
            && assertionId.equals(outcome.assertionId())) {
            return outcome;
         }
      }
      return null;
   }

   private static String runRequirement(boolean real, boolean failed) {
      return real ? "run.failed" : "run.settled";
   }

   private static boolean locatorSignal(List<String> signals) {
      for (String signal : signals) {
         if (LOCATOR_SIGNALS.contains(signal.toLowerCase(java.util.Locale.ROOT))) {
            return true;
         }
      }
      return false;
   }

   private static FailureAnalysis analysis(DiagnosisRequest request,
                                            FailureClassification classification,
                                            String rationale,
                                            List<String> corroborating,
                                            List<String> missing) {
      RunEvidence evidence = request.evidence();
      return new FailureAnalysis(FailureAnalysis.SCHEMA, request.caseId(),
         request.effectiveRunId(), request.phase(), classification, rationale,
         request.corroboration().expected(), request.corroboration().actual(),
         request.corroboration().failedAssertionId(),
         evidence == null ? "" : evidence.approvedCaseDigest(),
         evidence == null ? "" : evidence.sourceDigest(),
         evidence == null ? "" : evidence.origin(), corroborating, missing,
         request.evidenceRefs());
   }

   private static void add(List<String> values, String value) {
      if (!values.contains(value)) {
         values.add(value);
      }
   }
}
