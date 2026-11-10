package io.karatelabs.ext.testflow.automation;

import java.util.regex.Pattern;

/**
 * Stable link from one observable assertion to its scenario and approved acceptance criterion.
 *
 * <p>Ids are stable source identifiers, not row numbers or prose. A requirement criterion must
 * use the approved {@code ID/criterion} form; a bare requirement parent does not cover a
 * criterion. These mappings are definition inputs and are never rewritten by run projections or
 * bounded repair.</p>
 */
public record AssertionMapping(
   String assertionId,
   String scenarioStableId,
   String requirementCriterion
) {

   private static final Pattern STABLE_ID =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
   private static final Pattern REQUIREMENT_PARENT =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
   private static final Pattern REQUIREMENT_CRITERION =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*/[A-Za-z0-9][A-Za-z0-9._:-]*");

   public AssertionMapping {
      assertionId = requireStableId("assertionId", assertionId);
      scenarioStableId = requireStableId("scenarioStableId", scenarioStableId);
      requirementCriterion = requireCriterion(requirementCriterion);
   }

   static boolean isStableId(String value) {
      return value != null && STABLE_ID.matcher(value).matches();
   }

   static boolean isBareRequirementParent(String value) {
      return value != null && REQUIREMENT_PARENT.matcher(value).matches();
   }

   static boolean isRequirementCriterion(String value) {
      return value != null && REQUIREMENT_CRITERION.matcher(value).matches();
   }

   private static String requireStableId(String name, String value) {
      if (!isStableId(value)) {
         throw new IllegalArgumentException(name
            + " must be a stable id: letters/digits then letters, digits, '.', ':', '_' or '-'");
      }
      return value;
   }

   private static String requireCriterion(String value) {
      if (!isRequirementCriterion(value)) {
         throw new IllegalArgumentException(
            "requirementCriterion must use the approved ID/criterion form: " + value);
      }
      return value;
   }
}
