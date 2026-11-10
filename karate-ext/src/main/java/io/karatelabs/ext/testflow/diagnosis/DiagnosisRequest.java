package io.karatelabs.ext.testflow.diagnosis;

import io.karatelabs.ext.testflow.execution.RunEvidence;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Read-only input to one failure diagnosis.
 *
 * <p>The exact run evidence is the primary source of truth. The explicitly supplied
 * {@link Corroboration} value adds the approved expectation, approved assertion identity and
 * target/provider proof; it is a claim that the service still re-checks against the run evidence
 * (for example the failed assertion outcome must exist with matching expected/actual values).
 * Raw single signals are kept separate so they can never authorize a product verdict by
 * themselves.</p>
 */
public record DiagnosisRequest(
   String caseId,
   String phase,
   String runId,
   RunEvidence evidence,
   String verdict,
   List<String> signals,
   Corroboration corroboration,
   List<String> evidenceRefs
) {

   public static final String PHASE_AUTHORING = "authoring";
   public static final String PHASE_FORMAL = "formal";
   public static final Set<String> PHASES = Set.of(PHASE_AUTHORING, PHASE_FORMAL);

   public static final String VERDICT_SUT_BUG = "sut-bug";
   public static final String VERDICT_RULES_WRONG = "rules-wrong";
   public static final String VERDICT_BOT_MISREAD = "bot-misread";
   public static final Set<String> TROUBLESHOOT_VERDICTS = Set.of(
      VERDICT_SUT_BUG, VERDICT_RULES_WRONG, VERDICT_BOT_MISREAD);

   public DiagnosisRequest {
      caseId = required("caseId", caseId);
      if (phase == null || !PHASES.contains(phase)) {
         throw new IllegalArgumentException("phase must be one of " + List.of(PHASE_AUTHORING,
            PHASE_FORMAL));
      }
      runId = text(runId);
      String verdictText = text(verdict).trim();
      if (!verdictText.isEmpty() && !TROUBLESHOOT_VERDICTS.contains(verdictText)) {
         throw new IllegalArgumentException(
            "verdict must be one of " + List.of(VERDICT_SUT_BUG, VERDICT_RULES_WRONG,
               VERDICT_BOT_MISREAD));
      }
      verdict = verdictText;
      if (evidence != null && !runId.isEmpty() && !runId.equals(evidence.runId())) {
         throw new IllegalArgumentException(
            "the requested run id does not match the supplied evidence");
      }
      signals = copy("signals", signals);
      corroboration = Objects.requireNonNull(corroboration, "corroboration");
      evidenceRefs = copy("evidenceRefs", evidenceRefs);
   }

   /** Exact run id, falling back to the supplied evidence; blank only when no run was supplied. */
   public String effectiveRunId() {
      return runId.isEmpty() && evidence != null ? evidence.runId() : runId;
   }

   /** Explicit corroboration needed before a non-inconclusive classification is possible. */
   public record Corroboration(
      String expected,
      String actual,
      String failedAssertionId,
      List<String> approvedAssertionIds,
      boolean targetProviderProvenance,
      boolean realProvider,
      boolean stableDomProof,
      boolean scriptDefectProof,
      boolean environmentProof,
      boolean requirementsSemanticsChanged,
      boolean approvedSemanticsAffected,
      boolean evidenceIncomplete
   ) {

      public Corroboration {
         expected = text(expected);
         actual = text(actual);
         failedAssertionId = text(failedAssertionId);
         approvedAssertionIds = copy("approvedAssertionIds", approvedAssertionIds);
      }

      public static Corroboration none() {
         return new Corroboration("", "", "", List.of(), false, false, false, false, false,
            false, false, false);
      }

      public Corroboration withExpected(String value) {
         return new Corroboration(value, actual, failedAssertionId, approvedAssertionIds,
            targetProviderProvenance, realProvider, stableDomProof, scriptDefectProof,
            environmentProof, requirementsSemanticsChanged, approvedSemanticsAffected,
            evidenceIncomplete);
      }

      public Corroboration withActual(String value) {
         return new Corroboration(expected, value, failedAssertionId, approvedAssertionIds,
            targetProviderProvenance, realProvider, stableDomProof, scriptDefectProof,
            environmentProof, requirementsSemanticsChanged, approvedSemanticsAffected,
            evidenceIncomplete);
      }

      public Corroboration withApprovedAssertionIds(List<String> value) {
         return new Corroboration(expected, actual, failedAssertionId, value,
            targetProviderProvenance, realProvider, stableDomProof, scriptDefectProof,
            environmentProof, requirementsSemanticsChanged, approvedSemanticsAffected,
            evidenceIncomplete);
      }

      public Corroboration withStableDomProof(boolean value) {
         return new Corroboration(expected, actual, failedAssertionId, approvedAssertionIds,
            targetProviderProvenance, realProvider, value, scriptDefectProof, environmentProof,
            requirementsSemanticsChanged, approvedSemanticsAffected, evidenceIncomplete);
      }

      public Corroboration withScriptDefectProof(boolean value) {
         return new Corroboration(expected, actual, failedAssertionId, approvedAssertionIds,
            targetProviderProvenance, realProvider, stableDomProof, value, environmentProof,
            requirementsSemanticsChanged, approvedSemanticsAffected, evidenceIncomplete);
      }

      public Corroboration withEnvironmentProof(boolean value) {
         return new Corroboration(expected, actual, failedAssertionId, approvedAssertionIds,
            targetProviderProvenance, realProvider, stableDomProof, scriptDefectProof, value,
            requirementsSemanticsChanged, approvedSemanticsAffected, evidenceIncomplete);
      }

      public Corroboration withRequirementsSemanticsChanged(boolean value) {
         return new Corroboration(expected, actual, failedAssertionId, approvedAssertionIds,
            targetProviderProvenance, realProvider, stableDomProof, scriptDefectProof,
            environmentProof, value, approvedSemanticsAffected, evidenceIncomplete);
      }

      public Corroboration withApprovedSemanticsAffected(boolean value) {
         return new Corroboration(expected, actual, failedAssertionId, approvedAssertionIds,
            targetProviderProvenance, realProvider, stableDomProof, scriptDefectProof,
            environmentProof, requirementsSemanticsChanged, value, evidenceIncomplete);
      }

      public Corroboration withEvidenceIncomplete(boolean value) {
         return new Corroboration(expected, actual, failedAssertionId, approvedAssertionIds,
            targetProviderProvenance, realProvider, stableDomProof, scriptDefectProof,
            environmentProof, requirementsSemanticsChanged, approvedSemanticsAffected, value);
      }
   }

   private static String required(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
      return value;
   }

   private static String text(String value) {
      return value == null ? "" : value;
   }

   private static List<String> copy(String name, List<String> values) {
      List<String> copy = new ArrayList<>(Objects.requireNonNull(values, name));
      for (String value : copy) {
         if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not contain blank values");
         }
      }
      return List.copyOf(copy);
   }
}
