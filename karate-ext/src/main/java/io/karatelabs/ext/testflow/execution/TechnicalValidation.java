package io.karatelabs.ext.testflow.execution;

import io.karatelabs.ext.testflow.automation.AutomationManifest;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Structured final-source technical validation of one automation unit.
 *
 * <p>{@link #status()} is exactly one of the seven design wire states. Only
 * {@code verified-green} projects automation status {@code verified}; a
 * {@code validated-product-red} source remains {@code implemented}. Neither path writes a
 * canonical business execution result, so {@link #businessExecutionResult()} is always
 * {@code null} and is kept explicit for consumers that must not mistake technical eligibility for
 * a business verdict.</p>
 */
public record TechnicalValidation(
   String status,
   String automationStatus,
   boolean formalEligible,
   String businessExecutionResult,
   String runId,
   String origin,
   String sourceDigest,
   String approvedCaseDigest,
   boolean targetReached,
   List<String> executedAssertionIds,
   List<String> missingAssertionIds,
   List<String> issues
) {

   private static final String DIGEST = "[0-9a-f]{64}";

   public TechnicalValidation {
      if (!AutomationManifest.TECHNICAL_VALIDATIONS.contains(status)) {
         throw new IllegalArgumentException(
            "status must be one of " + AutomationManifest.TECHNICAL_VALIDATIONS);
      }
      if (!AutomationManifest.AUTOMATION_STATUSES.contains(automationStatus)) {
         throw new IllegalArgumentException(
            "automationStatus must be one of " + AutomationManifest.AUTOMATION_STATUSES);
      }
      if (businessExecutionResult != null) {
         throw new IllegalArgumentException(
            "technical validation never writes a business execution result");
      }
      runId = text(runId);
      origin = text(origin);
      sourceDigest = digest("sourceDigest", sourceDigest);
      approvedCaseDigest = digest("approvedCaseDigest", approvedCaseDigest);
      executedAssertionIds = copy("executedAssertionIds", executedAssertionIds);
      missingAssertionIds = copy("missingAssertionIds", missingAssertionIds);
      issues = copy("issues", issues);
   }

   public boolean verifiedGreen() {
      return AutomationManifest.VERIFIED_GREEN.equals(status);
   }

   public boolean validatedProductRed() {
      return AutomationManifest.VALIDATED_PRODUCT_RED.equals(status);
   }

   public String evidenceRef() {
      return runId;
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

   private static String text(String value) {
      return value == null ? "" : value;
   }

   private static String digest(String name, String value) {
      String text = text(value);
      if (!text.isEmpty() && !text.matches(DIGEST)) {
         throw new IllegalArgumentException(name + " must be 64 lowercase hexadecimal characters");
      }
      return text;
   }
}
