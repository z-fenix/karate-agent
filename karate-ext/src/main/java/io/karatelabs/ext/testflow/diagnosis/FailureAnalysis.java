package io.karatelabs.ext.testflow.diagnosis;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Read-only diagnosis result bound to the exact run it analysed.
 *
 * <p>The analysis preserves the exact run id so a later result joiner or Bug gate can require a
 * classification for that latest formal run only. It records the approved expectation, observed
 * real actual and failed assertion evidence, plus what corroboration is still missing. It never
 * writes a business execution result, repairs source or starts a run.</p>
 */
public record FailureAnalysis(
   String schema,
   String caseId,
   String runId,
   String phase,
   FailureClassification classification,
   String rationale,
   String expected,
   String actual,
   String failedAssertionId,
   String approvedCaseDigest,
   String sourceDigest,
   String origin,
   List<String> corroboratingEvidence,
   List<String> missingEvidence,
   List<String> evidenceRefs
) {

   public static final String SCHEMA = "karate-test-flow-failure-analysis/v1";

   public FailureAnalysis {
      if (!SCHEMA.equals(schema)) {
         throw new IllegalArgumentException("failure analysis schema must be " + SCHEMA);
      }
      caseId = required("caseId", caseId);
      runId = text(runId);
      if (phase == null || !DiagnosisRequest.PHASES.contains(phase)) {
         throw new IllegalArgumentException("phase must be one of " + DiagnosisRequest.PHASES);
      }
      classification = Objects.requireNonNull(classification, "classification");
      rationale = required("rationale", rationale);
      expected = text(expected);
      actual = text(actual);
      failedAssertionId = text(failedAssertionId);
      approvedCaseDigest = digest("approvedCaseDigest", approvedCaseDigest);
      sourceDigest = digest("sourceDigest", sourceDigest);
      origin = text(origin);
      corroboratingEvidence = copy("corroboratingEvidence", corroboratingEvidence);
      missingEvidence = copy("missingEvidence", missingEvidence);
      evidenceRefs = copy("evidenceRefs", evidenceRefs);
   }

   public boolean productDefectCandidate() {
      return classification == FailureClassification.PRODUCT_DEFECT_CANDIDATE;
   }

   /** Only an automation defect may enter the separate bounded repair operation. */
   public boolean repairable() {
      return classification == FailureClassification.AUTOMATION_DEFECT;
   }

   public boolean requiresRequirementsReview() {
      return classification == FailureClassification.REQUIREMENTS_REVIEW_REQUIRED;
   }

   public boolean formal() {
      return DiagnosisRequest.PHASE_FORMAL.equals(phase);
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

   private static String digest(String name, String value) {
      String text = text(value);
      if (!text.isEmpty() && !text.matches("[0-9a-f]{64}")) {
         throw new IllegalArgumentException(name + " must be 64 lowercase hexadecimal characters");
      }
      return text;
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
