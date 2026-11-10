package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class AutomationManifestValidatorTest {

   private final AutomationManifestValidator validator = new AutomationManifestValidator();

   @Test
   public void manifestRequiresStableScenarioAndAssertionMappings() {
      AutomationManifest manifest = AutomationFixtures.valid().withAssertionIds(List.of());
      assertTrue(codes(new AutomationManifestValidator().validate(manifest))
         .contains("assertionIds.required"));
   }

   @Test
   public void manifestRequiresScenarioStableIdsAndRequirementCriteria() {
      assertTrue(codes(validator.validate(AutomationFixtures.valid()
         .withScenarioStableIds(List.of()))).contains("scenarioStableIds.required"));
      assertTrue(codes(validator.validate(AutomationFixtures.valid()
         .withRequirementCriteria(List.of()))).contains("requirementCriteria.required"));
   }

   @Test
   public void bareRequirementParentDoesNotCoverACriterion() {
      AutomationManifest manifest = AutomationFixtures.valid()
         .withRequirementCriteria(List.of("REQ-001"));
      assertTrue(codes(validator.validate(manifest)).contains("requirementCriteria.bareParent"));
   }

   @Test
   public void malformedRequirementCriterionIsRejected() {
      AutomationManifest manifest = AutomationFixtures.valid()
         .withRequirementCriteria(List.of("REQ-001/"));
      assertTrue(codes(validator.validate(manifest)).contains("requirementCriteria.invalid"));
   }

   @Test
   public void duplicateStableIdsAreRejected() {
      assertTrue(codes(validator.validate(AutomationFixtures.valid()
         .withScenarioStableIds(List.of("USR-001-main", "USR-001-main"))))
         .contains("scenarioStableIds.duplicate"));
      assertTrue(codes(validator.validate(AutomationFixtures.valid()
         .withAssertionIds(List.of("USR-001-A1", "USR-001-A1"))))
         .contains("assertionIds.duplicate"));
      assertTrue(codes(validator.validate(AutomationFixtures.valid()
         .withAuthoringRunIds(List.of("run-1", "run-1"))))
         .contains("authoringRunIds.duplicate"));
   }

   @Test
   public void unstableStableIdFormatIsRejected() {
      assertTrue(codes(validator.validate(AutomationFixtures.valid()
         .withScenarioStableIds(List.of("not a stable id"))))
         .contains("scenarioStableIds.invalid"));
      assertTrue(codes(validator.validate(AutomationFixtures.valid()
         .withAssertionIds(List.of("USR-001/A1"))))
         .contains("assertionIds.invalid"));
   }

   @Test
   public void exactDigestFormatsAreEnforced() {
      CanonicalCase testCase = AutomationFixtures.formalApiCase();
      String digest = AutomationManifest.caseDigest(testCase);
      assertTrue(digest, digest.matches("[0-9a-f]{64}"));
      assertEquals(digest, AutomationManifest.caseDigest(AutomationFixtures.formalApiCase()));

      assertThrows(IllegalArgumentException.class,
         () -> AutomationFixtures.valid().withApprovedCaseDigest(digest.toUpperCase(Locale.ROOT)));
      assertThrows(IllegalArgumentException.class,
         () -> AutomationFixtures.valid().withApprovedCaseDigest(digest.substring(1)));
      assertThrows(IllegalArgumentException.class,
         () -> AutomationFixtures.valid().withSourceDigest("deadbeef"));
   }

   @Test
   public void sourceDigestIsRequiredForAnImplementedScript() {
      AutomationManifest manifest = AutomationFixtures.valid().withSourceDigest("");
      assertTrue(codes(validator.validate(manifest)).contains("sourceDigest.required"));
   }

   @Test
   public void verifiedManifestRequiresScriptSourceEvidenceAndAssertions() {
      assertTrue(codes(validator.validate(AutomationFixtures.valid().withScriptRef("")))
         .contains("scriptRef.required"));
      assertTrue(codes(validator.validate(AutomationFixtures.valid().withSourceDigest("")))
         .contains("sourceDigest.required"));
      assertTrue(codes(validator.validate(AutomationFixtures.valid().withEvidenceRef("")))
         .contains("evidenceRef.required"));
      assertTrue(codes(validator.validate(AutomationFixtures.valid().withAssertionIds(List.of())))
         .contains("assertionIds.required"));
   }

   @Test
   public void threeAutomationStatusesArePinned() {
      AutomationManifest notImplemented = AutomationFixtures.valid()
         .withAutomationStatus(AutomationManifest.NOT_IMPLEMENTED)
         .withTechnicalValidation(AutomationManifest.NOT_VALIDATED)
         .withScriptRef("")
         .withSourceDigest("")
         .withEvidenceRef("")
         .withAuthoringRunIds(List.of());
      assertEquals(List.of(), validator.validate(notImplemented));

      AutomationManifest implemented = AutomationFixtures.valid()
         .withAutomationStatus(AutomationManifest.IMPLEMENTED)
         .withTechnicalValidation(AutomationManifest.VALIDATED_PRODUCT_RED);
      assertEquals(List.of(), validator.validate(implemented));

      assertEquals(List.of(), validator.validate(AutomationFixtures.valid()));
      assertEquals(Set.of(AutomationManifest.NOT_IMPLEMENTED,
         AutomationManifest.IMPLEMENTED, AutomationManifest.VERIFIED),
         AutomationManifest.AUTOMATION_STATUSES);
      assertThrows(IllegalArgumentException.class,
         () -> AutomationFixtures.valid().withAutomationStatus("passed"));
   }

   @Test
   public void unimplementedBaselineNeedsNoImplementationMappingsOrEvidence() {
      AutomationManifest baseline = AutomationFixtures.valid()
         .withAutomationStatus(AutomationManifest.NOT_IMPLEMENTED)
         .withTechnicalValidation(AutomationManifest.NOT_VALIDATED)
         .withScriptRef("")
         .withSourceDigest("")
         .withEvidenceRef("")
         .withScenarioStableIds(List.of())
         .withAssertionIds(List.of())
         .withRequirementCriteria(List.of())
         .withAuthoringRunIds(List.of());
      assertEquals(List.of(), validator.validate(baseline));
   }

   @Test
   public void notImplementedRejectsSourceBackedTechnicalStatesAndEvidence() {
      AutomationManifest baseline = AutomationFixtures.valid()
         .withAutomationStatus(AutomationManifest.NOT_IMPLEMENTED)
         .withTechnicalValidation(AutomationManifest.NOT_VALIDATED)
         .withScriptRef("")
         .withSourceDigest("")
         .withEvidenceRef("")
         .withAuthoringRunIds(List.of());

      for (String state : AutomationManifest.TECHNICAL_VALIDATIONS) {
         if (AutomationManifest.NOT_VALIDATED.equals(state)) {
            continue;
         }
         AutomationManifest contradictory = baseline.withTechnicalValidation(state);
         assertTrue(state + ": " + codes(validator.validate(contradictory)),
            codes(validator.validate(contradictory))
               .contains("technicalValidation.notImplementedRequiresNotValidated"));
      }

      assertTrue(codes(validator.validate(baseline.withSourceDigest(AutomationFixtures.SOURCE_SHA)))
         .contains("sourceDigest.notAllowed"));
      assertTrue(codes(validator.validate(baseline.withEvidenceRef("runs/authoring/run-1.json")))
         .contains("evidenceRef.notAllowed"));
      assertTrue(codes(validator.validate(baseline.withScriptRef(
         "automation/features/USR-001.feature")))
         .contains("automationStatus.notImplementedHasScript"));
      assertTrue(codes(validator.validate(baseline.withAuthoringRunIds(List.of("run-1"))))
         .contains("authoringRunIds.notAllowed"));
   }

   @Test
   public void everyNonNotValidatedTechnicalStateRequiresImplementedOrVerified() {
      for (String state : AutomationManifest.TECHNICAL_VALIDATIONS) {
         if (AutomationManifest.NOT_VALIDATED.equals(state)) {
            continue;
         }
         AutomationManifest implemented = AutomationFixtures.valid()
            .withAutomationStatus(AutomationManifest.VERIFIED_GREEN.equals(state)
               ? AutomationManifest.VERIFIED : AutomationManifest.IMPLEMENTED)
            .withTechnicalValidation(state);
         assertEquals(state + ": " + codes(validator.validate(implemented)), List.of(),
            validator.validate(implemented));
      }
   }

   @Test
   public void implementedAndVerifiedAreNotDerivedFromTechnicalValidationAlone() {
      AutomationManifest contradictory = AutomationFixtures.valid()
         .withAutomationStatus(AutomationManifest.IMPLEMENTED);
      assertTrue(codes(validator.validate(contradictory))
         .contains("technicalValidation.verifiedGreenRequiresVerified"));

      AutomationManifest productRed = AutomationFixtures.valid()
         .withAutomationStatus(AutomationManifest.IMPLEMENTED)
         .withTechnicalValidation(AutomationManifest.VALIDATED_PRODUCT_RED);
      assertEquals(AutomationManifest.IMPLEMENTED, productRed.automationStatus());
      assertEquals(AutomationManifest.VALIDATED_PRODUCT_RED, productRed.technicalValidation());
      assertEquals(List.of(), validator.validate(productRed));

      AutomationManifest verifiedProductRed = AutomationFixtures.valid()
         .withTechnicalValidation(AutomationManifest.VALIDATED_PRODUCT_RED);
      assertTrue(codes(validator.validate(verifiedProductRed))
         .contains("technicalValidation.productRedCannotBeVerified"));
   }

   @Test
   public void exactSevenTechnicalValidationStatesAreAccepted() {
      assertEquals(Set.of("verified-green", "validated-product-red", "automation-defect",
         "environment-blocker", "requirements-review-required", "inconclusive", "not-validated"),
         AutomationManifest.TECHNICAL_VALIDATIONS);

      for (String state : AutomationManifest.TECHNICAL_VALIDATIONS) {
         AutomationManifest manifest = AutomationFixtures.valid()
            .withAutomationStatus(state.equals(AutomationManifest.VERIFIED_GREEN)
               ? AutomationManifest.VERIFIED : AutomationManifest.IMPLEMENTED)
            .withTechnicalValidation(state);
         assertEquals(state + ": " + codes(validator.validate(manifest)), List.of(),
            validator.validate(manifest));
      }
      assertThrows(IllegalArgumentException.class,
         () -> AutomationFixtures.valid().withTechnicalValidation("flaky"));
   }

   @Test
   public void approvedCaseDigestExcludesExecutionAndAutomationProjections() {
      CanonicalCase approved = AutomationFixtures.formalApiCase();
      CanonicalCase projected = AutomationFixtures.withExecutionProjection(approved, "通过",
         AutomationManifest.VERIFIED, "automation/features/USR-001.feature", "runs/run-1.json");

      assertEquals(AutomationManifest.caseDigest(approved),
         AutomationManifest.caseDigest(projected));
   }

   @Test
   public void runProjectionSidecarIsVersionedAndDoesNotChangeApprovedIdentity() {
      AutomationManifest base = AutomationFixtures.valid();
      AutomationManifest.RunProjection projection = new AutomationManifest.RunProjection(
         AutomationManifest.RUN_PROJECTION_SCHEMA, "run-2", "formal", "green",
         base.sourceDigest(), "runs/formal/run-2.json", List.of("run-1", "run-2"));
      AutomationManifest projected = base.withRunProjection(projection);

      assertEquals(base.approvedCaseDigest(), projected.approvedCaseDigest());
      assertEquals(base.automationStatus(), projected.automationStatus());
      assertEquals(base.technicalValidation(), projected.technicalValidation());
      assertEquals("run-2", projected.runProjection().latestRunId());
      assertNotEquals(base.runProjection(), projected.runProjection());

      assertThrows(IllegalArgumentException.class, () -> new AutomationManifest.RunProjection(
         "v0", "run-2", "formal", "green", base.sourceDigest(), "runs/formal/run-2.json",
         List.of("run-2")));
   }

   @Test
   public void recordingBackedAndDirectWebShareAuthoringResultContract() {
      io.karatelabs.ext.testflow.core.ArtifactRef artifact =
         new io.karatelabs.ext.testflow.core.ArtifactRef("automation/checks/WEB-001.js",
            AutomationFixtures.ARTIFACT_SHA, 10);
      AuthoringResult recording = new AuthoringResult(AutomationFixtures.valid(),
         List.of(artifact), true, "yes");
      AuthoringResult direct = new AuthoringResult(AutomationFixtures.valid(),
         List.of(artifact), false, "yes");

      assertEquals(recording.manifest(), direct.manifest());
      assertEquals(recording.artifacts(), direct.artifacts());
      assertTrue(recording.usedRecording());
      assertTrue(!direct.usedRecording());
      assertEquals("yes", direct.automationCandidate());
      assertThrows(IllegalArgumentException.class, () -> new AuthoringResult(
         AutomationFixtures.valid(), List.of(artifact), false, "passed"));
   }

   static List<String> codes(List<ValidationIssue> issues) {
      return issues.stream().map(ValidationIssue::code).toList();
   }
}
