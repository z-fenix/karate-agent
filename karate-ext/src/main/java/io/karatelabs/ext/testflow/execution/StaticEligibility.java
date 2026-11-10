package io.karatelabs.ext.testflow.execution;

import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Complete pre-formal static checklist for every T-approved case.
 *
 * <p>Every approved case stays in {@link #approvedCases()} and appears exactly once in
 * {@link #cases()}, including blocked and unimplemented cases. Dry-run evidence is represented by
 * a separate run id/reference and is never merged with authoring or formal execution evidence.
 * The record carries no business execution result.</p>
 */
public record StaticEligibility(
   String schema,
   List<CaseEligibility> cases,
   int approvedCases,
   int formalEligibleGreen,
   int formalEligibleProductRed,
   int blocked,
   int unimplemented,
   List<ArtifactRef> artifacts
) {

   public static final String SCHEMA = "karate-test-flow-static-eligibility/v1";

   public static final String FORMAL_ELIGIBLE_GREEN = "formal-eligible-green";
   public static final String FORMAL_ELIGIBLE_PRODUCT_RED = "formal-eligible-product-red";
   public static final String BLOCKED = "blocked";
   public static final String UNIMPLEMENTED = "unimplemented";
   public static final Set<String> ELIGIBILITIES = Set.of(
      FORMAL_ELIGIBLE_GREEN, FORMAL_ELIGIBLE_PRODUCT_RED, BLOCKED, UNIMPLEMENTED);

   public StaticEligibility {
      if (!SCHEMA.equals(schema)) {
         throw new IllegalArgumentException("static eligibility schema must be " + SCHEMA);
      }
      List<CaseEligibility> caseCopy = new ArrayList<>(Objects.requireNonNull(cases, "cases"));
      for (CaseEligibility item : caseCopy) {
         Objects.requireNonNull(item, "cases must not contain null items");
      }
      cases = List.copyOf(caseCopy);
      if (approvedCases < 0 || formalEligibleGreen < 0 || formalEligibleProductRed < 0
         || blocked < 0 || unimplemented < 0) {
         throw new IllegalArgumentException("static eligibility counts must not be negative");
      }
      if (cases.size() != approvedCases) {
         throw new IllegalArgumentException(
            "every approved case must appear exactly once in the checklist");
      }
      if (formalEligibleGreen + formalEligibleProductRed + blocked + unimplemented
         != approvedCases) {
         throw new IllegalArgumentException(
            "eligibility counts must add up to the approved-case denominator");
      }
      List<ArtifactRef> artifactCopy = new ArrayList<>(
         Objects.requireNonNull(artifacts, "artifacts"));
      for (ArtifactRef artifact : artifactCopy) {
         Objects.requireNonNull(artifact, "artifacts must not contain null references");
      }
      artifacts = List.copyOf(artifactCopy);
   }

   /** The authoritative denominator: every T-approved case, never a smoke-filtered subset. */
   public int denominator() {
      return approvedCases;
   }

   public int formalEligible() {
      return formalEligibleGreen + formalEligibleProductRed;
   }

   public CaseEligibility caseResult(String caseId) {
      for (CaseEligibility item : cases) {
         if (item.caseId().equals(caseId)) {
            return item;
         }
      }
      return null;
   }

   public List<CaseEligibility> notRun() {
      List<CaseEligibility> notRun = new ArrayList<>();
      for (CaseEligibility item : cases) {
         if (BLOCKED.equals(item.eligibility())
            || UNIMPLEMENTED.equals(item.eligibility())) {
            notRun.add(item);
         }
      }
      return List.copyOf(notRun);
   }

   public List<CaseEligibility> eligible() {
      List<CaseEligibility> eligible = new ArrayList<>();
      for (CaseEligibility item : cases) {
         if (item.formalEligible()) {
            eligible.add(item);
         }
      }
      return List.copyOf(eligible);
   }

   /** One approved case's static result. */
   public record CaseEligibility(
      String caseId,
      String eligibility,
      List<UnitEligibility> units,
      List<String> issues
   ) {

      public CaseEligibility {
         if (caseId == null || caseId.isBlank()) {
            throw new IllegalArgumentException("caseId must not be blank");
         }
         if (!ELIGIBILITIES.contains(eligibility)) {
            throw new IllegalArgumentException("eligibility must be one of " + ELIGIBILITIES);
         }
         List<UnitEligibility> unitCopy = new ArrayList<>(
            Objects.requireNonNull(units, "units"));
         for (UnitEligibility unit : unitCopy) {
            Objects.requireNonNull(unit, "units must not contain null items");
         }
         units = List.copyOf(unitCopy);
         issues = copy("issues", issues);
      }

      public boolean formalEligible() {
         return FORMAL_ELIGIBLE_GREEN.equals(eligibility)
            || FORMAL_ELIGIBLE_PRODUCT_RED.equals(eligibility);
      }

      public String dryRunRunId() {
         for (UnitEligibility unit : units) {
            if (!unit.dryRunRunId().isBlank()) {
               return unit.dryRunRunId();
            }
         }
         return "";
      }
   }

   /** One automation unit (script/manifest) belonging to an approved case. */
   public record UnitEligibility(
      String scriptRef,
      String eligibility,
      String technicalStatus,
      String sourceDigest,
      String dryRunRunId,
      String technicalValidationRef,
      List<String> issues
   ) {

      public UnitEligibility {
         scriptRef = scriptRef == null ? "" : scriptRef;
         if (!ELIGIBILITIES.contains(eligibility)) {
            throw new IllegalArgumentException("eligibility must be one of " + ELIGIBILITIES);
         }
         if (!AutomationManifest.TECHNICAL_VALIDATIONS.contains(technicalStatus)) {
            throw new IllegalArgumentException(
               "technicalStatus must be one of "
                  + AutomationManifest.TECHNICAL_VALIDATIONS);
         }
         sourceDigest = sourceDigest == null ? "" : sourceDigest;
         if (!sourceDigest.isEmpty() && !sourceDigest.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
               "sourceDigest must be 64 lowercase hexadecimal characters");
         }
         dryRunRunId = dryRunRunId == null ? "" : dryRunRunId;
         technicalValidationRef = technicalValidationRef == null ? "" : technicalValidationRef;
         issues = copy("issues", issues);
      }

      public boolean formalEligible() {
         return FORMAL_ELIGIBLE_GREEN.equals(eligibility)
            || FORMAL_ELIGIBLE_PRODUCT_RED.equals(eligibility);
      }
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
