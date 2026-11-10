package io.karatelabs.ext.testflow.diagnosis;

/**
 * The exact five TestFlow failure classifications.
 *
 * <p>The wire value is stable and is the string persisted in failure analysis, execution history
 * and later Bug gating. There is deliberately no "product-defect" certainty value: only a
 * corroborated formal run may become {@link #PRODUCT_DEFECT_CANDIDATE}, and a single HTTP 5xx,
 * timeout, locator miss or screenshot is never enough on its own.</p>
 */
public enum FailureClassification {

   PRODUCT_DEFECT_CANDIDATE("product-defect-candidate"),
   AUTOMATION_DEFECT("automation-defect"),
   ENVIRONMENT_BLOCKER("environment-blocker"),
   REQUIREMENTS_REVIEW_REQUIRED("requirements-review-required"),
   INCONCLUSIVE("inconclusive");

   private final String wire;

   FailureClassification(String wire) {
      this.wire = wire;
   }

   /** Stable lowercase wire value used in persisted evidence. */
   public String wire() {
      return wire;
   }

   public static FailureClassification fromWire(String value) {
      if (value != null) {
         for (FailureClassification classification : values()) {
            if (classification.wire.equals(value)) {
               return classification;
            }
         }
      }
      throw new IllegalArgumentException("unknown failure classification: " + value);
   }
}
