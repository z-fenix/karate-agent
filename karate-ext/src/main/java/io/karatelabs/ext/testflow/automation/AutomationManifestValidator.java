package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Deterministic validation of an automation manifest.
 *
 * <p>The manifest constructor already rejects malformed digest formats and unknown statuses.
 * This validator adds cross-field requirements that only make sense for a saved manifest: stable
 * scenario/assertion mappings, non-bare requirement criteria, and the independence of
 * {@code automationStatus} from {@code technicalValidation}. A verified source always requires a
 * script, source digest, evidence reference and the {@code verified-green} technical state; a
 * {@code validated-product-red} script stays {@code implemented}.</p>
 */
public final class AutomationManifestValidator {

   public List<ValidationIssue> validate(AutomationManifest manifest) {
      Objects.requireNonNull(manifest, "manifest");
      List<ValidationIssue> issues = new ArrayList<>();

      duplicates(issues, "scenarioStableIds", manifest.scenarioStableIds());
      duplicates(issues, "assertionIds", manifest.assertionIds());
      duplicates(issues, "requirementCriteria", manifest.requirementCriteria());
      duplicates(issues, "authoringRunIds", manifest.authoringRunIds());

      for (String scenarioId : manifest.scenarioStableIds()) {
         if (!AssertionMapping.isStableId(scenarioId)) {
            issues.add(ValidationIssue.of("scenarioStableIds.invalid",
               "scenario stable id is not stable: " + scenarioId));
         }
      }
      for (String assertionId : manifest.assertionIds()) {
         if (!AssertionMapping.isStableId(assertionId)) {
            issues.add(ValidationIssue.of("assertionIds.invalid",
               "assertion id is not stable: " + assertionId));
         }
      }
      for (String criterion : manifest.requirementCriteria()) {
         if (AssertionMapping.isBareRequirementParent(criterion)) {
            issues.add(ValidationIssue.of("requirementCriteria.bareParent",
               "a bare requirement parent does not cover a criterion: " + criterion));
         } else if (!AssertionMapping.isRequirementCriterion(criterion)) {
            issues.add(ValidationIssue.of("requirementCriteria.invalid",
               "requirement criterion must use the approved ID/criterion form: " + criterion));
         }
      }

      String status = manifest.automationStatus();
      String technical = manifest.technicalValidation();

      if (AutomationManifest.NOT_IMPLEMENTED.equals(status)) {
         if (!manifest.scriptRef().isBlank()) {
            issues.add(ValidationIssue.of("automationStatus.notImplementedHasScript",
               "not_implemented cannot carry a script reference"));
         }
         if (!manifest.sourceDigest().isBlank()) {
            issues.add(ValidationIssue.of("sourceDigest.notAllowed",
               "not_implemented has no final source and must not claim a source digest"));
         }
         if (!manifest.evidenceRef().isBlank()) {
            issues.add(ValidationIssue.of("evidenceRef.notAllowed",
               "not_implemented has no authored run and must not claim evidence"));
         }
         if (!manifest.authoringRunIds().isEmpty()) {
            issues.add(ValidationIssue.of("authoringRunIds.notAllowed",
               "not_implemented must not claim authoring run evidence"));
         }
         if (!AutomationManifest.NOT_VALIDATED.equals(technical)) {
            issues.add(ValidationIssue.of(
               "technicalValidation.notImplementedRequiresNotValidated",
               "not_implemented can only carry the not-validated technical state"));
         }
      } else {
         requiredIds(issues, "scenarioStableIds", manifest.scenarioStableIds());
         requiredIds(issues, "assertionIds", manifest.assertionIds());
         requiredIds(issues, "requirementCriteria", manifest.requirementCriteria());
         if (manifest.scriptRef().isBlank()) {
            issues.add(ValidationIssue.of("scriptRef.required",
               "an implemented or verified manifest requires a script reference"));
         } else if (manifest.sourceDigest().isBlank()) {
            issues.add(ValidationIssue.of("sourceDigest.required",
               "a saved script requires the exact final source digest"));
         }
      }

      if (AutomationManifest.VERIFIED.equals(status)) {
         if (manifest.evidenceRef().isBlank()) {
            issues.add(ValidationIssue.of("evidenceRef.required",
               "a verified manifest requires assertion evidence"));
         }
         if (!AutomationManifest.VERIFIED_GREEN.equals(technical)) {
            issues.add(ValidationIssue.of("automationStatus.verifiedRequiresVerifiedGreen",
               "verified requires a verified-green technical validation of the exact source"));
         }
      }

      if (AutomationManifest.VERIFIED_GREEN.equals(technical)
         && !AutomationManifest.VERIFIED.equals(status)) {
         issues.add(ValidationIssue.of("technicalValidation.verifiedGreenRequiresVerified",
            "verified-green is the technical state of a verified automation unit"));
      }

      if (AutomationManifest.VALIDATED_PRODUCT_RED.equals(technical)) {
         if (AutomationManifest.VERIFIED.equals(status)) {
            issues.add(ValidationIssue.of("technicalValidation.productRedCannotBeVerified",
               "validated-product-red is not a second verified state"));
         }
         if (manifest.evidenceRef().isBlank()) {
            issues.add(ValidationIssue.of("evidenceRef.required",
               "validated-product-red requires expected/actual assertion evidence"));
         }
      }

      return List.copyOf(issues);
   }

   private static void requiredIds(List<ValidationIssue> issues, String name,
                                   List<String> values) {
      if (values.isEmpty()) {
         issues.add(ValidationIssue.of(name + ".required", name + " must not be empty"));
      }
   }

   private static void duplicates(List<ValidationIssue> issues, String name,
                                  List<String> values) {
      Set<String> seen = new HashSet<>();
      Set<String> reported = new HashSet<>();
      for (String value : values) {
         if (!seen.add(value) && reported.add(value)) {
            issues.add(ValidationIssue.of(name + ".duplicate",
               name + " contains a duplicate value: " + value));
         }
      }
   }
}
