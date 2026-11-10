package io.karatelabs.ext.testflow.diagnosis;

import java.util.List;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Conservative, read-only diagnosis tests.
 *
 * <p>A single 5xx, timeout, locator miss or screenshot is never a product verdict on its own; the
 * service must require corroborating approved-expected-versus-real-actual evidence bound to the
 * exact formal run.</p>
 */
public class FailureDiagnosisServiceTest {

   private final FailureDiagnosisService diagnosis = new FailureDiagnosisService();

   @Test
   public void single500OrLocatorSignalIsNotEnoughForProductDefect() {
      assertEquals(FailureClassification.INCONCLUSIVE,
         diagnosis.diagnose(DiagnosisFixtures.onlyHttp500()).classification());
      assertEquals(FailureClassification.AUTOMATION_DEFECT,
         diagnosis.diagnose(DiagnosisFixtures.locatorTypoWithStableDomProof()).classification());
   }

   @Test
   public void everySingleSignalStaysInconclusive() {
      assertEquals(FailureClassification.INCONCLUSIVE,
         diagnosis.diagnose(DiagnosisFixtures.singleTimeout()).classification());
      assertEquals(FailureClassification.INCONCLUSIVE,
         diagnosis.diagnose(DiagnosisFixtures.singleLocatorMissWithoutDomProof()).classification());
      assertEquals(FailureClassification.INCONCLUSIVE,
         diagnosis.diagnose(DiagnosisFixtures.singleScreenshot()).classification());
   }

   @Test
   public void corroboratedFormalExpectedActualMismatchIsAProductDefectCandidate() {
      FailureAnalysis analysis = diagnosis.diagnose(DiagnosisFixtures.formalApprovedMismatch());
      assertEquals(FailureClassification.PRODUCT_DEFECT_CANDIDATE, analysis.classification());
      assertTrue(analysis.productDefectCandidate());
      assertFalse(analysis.repairable());
      assertEquals(DiagnosisFixtures.ASSERTION_ID, analysis.failedAssertionId());
      assertEquals("0", analysis.expected());
      assertEquals("500", analysis.actual());
      assertEquals("formal-run-product", analysis.runId());
      assertEquals(DiagnosisRequest.PHASE_FORMAL, analysis.phase());
      assertTrue(analysis.corroboratingEvidence().contains("approved-assertion.failed"));
   }

   @Test
   public void authoringApprovedMismatchIsNotYetAProductDefectCandidate() {
      FailureAnalysis analysis = diagnosis.diagnose(DiagnosisFixtures.authoringApprovedMismatch());
      assertEquals(FailureClassification.INCONCLUSIVE, analysis.classification());
      assertFalse(analysis.productDefectCandidate());
      assertTrue(analysis.missingEvidence().contains("formal-run.required"));
   }

   @Test
   public void incompleteOrMockOnlyEvidenceCannotBecomeProductDefect() {
      assertEquals(FailureClassification.INCONCLUSIVE,
         diagnosis.diagnose(DiagnosisFixtures.incompleteEvidence()).classification());
      assertEquals(FailureClassification.INCONCLUSIVE,
         diagnosis.diagnose(DiagnosisFixtures.mockOnlyProductRed()).classification());
   }

   @Test
   public void stringAndEvidenceQualifierFormsAlsoStayInconclusive() {
      FailureAnalysis stringQualified = diagnosis.diagnose(
         DiagnosisFixtures.stringQualifiedProductRed());
      assertEquals(FailureClassification.INCONCLUSIVE, stringQualified.classification());
      assertTrue(stringQualified.missingEvidence().contains("evidence.qualifier.mockOnly"));

      FailureAnalysis declared = diagnosis.diagnose(
         DiagnosisFixtures.evidenceQualifierProductRed());
      assertEquals(FailureClassification.INCONCLUSIVE, declared.classification());
      assertTrue(declared.missingEvidence().contains("evidence.qualifier.modelOnly"));
   }

   @Test
   public void failedAssertionMustBeApprovedAndGenuinelyMismatched() {
      assertEquals(FailureClassification.INCONCLUSIVE,
         diagnosis.diagnose(DiagnosisFixtures.missingApprovedAssertion()).classification());
      assertEquals(FailureClassification.INCONCLUSIVE,
         diagnosis.diagnose(DiagnosisFixtures.expectedEqualsActual()).classification());
      assertEquals(FailureClassification.INCONCLUSIVE,
         diagnosis.diagnose(DiagnosisFixtures.unapprovedFailedAssertion()).classification());
   }

   @Test
   public void rulesWrongOnApprovedSemanticsReturnsToRequirementsReview() {
      FailureAnalysis analysis =
         diagnosis.diagnose(DiagnosisFixtures.rulesWrongOnApprovedSemantics());
      assertEquals(FailureClassification.REQUIREMENTS_REVIEW_REQUIRED, analysis.classification());
      assertFalse(analysis.repairable());
      assertTrue(analysis.requiresRequirementsReview());
   }

   @Test
   public void environmentBlockerRequiresCorroboratedTargetEvidence() {
      assertEquals(FailureClassification.ENVIRONMENT_BLOCKER,
         diagnosis.diagnose(DiagnosisFixtures.environmentUnavailable()).classification());
      assertEquals(FailureClassification.INCONCLUSIVE,
         diagnosis.diagnose(DiagnosisFixtures.environmentClaimWithoutEvidence()).classification());
   }

   @Test
   public void greenRunIsNotAProductFailure() {
      FailureAnalysis analysis = diagnosis.diagnose(DiagnosisFixtures.greenRun());
      assertEquals(FailureClassification.INCONCLUSIVE, analysis.classification());
      assertTrue(analysis.missingEvidence().contains("run.failed"));
   }

   @Test
   public void diagnosisRejectsConflictingRunIdentityInsteadOfGuessing() {
      assertThrows(IllegalArgumentException.class,
         () -> new DiagnosisRequest(DiagnosisFixtures.CASE_ID, DiagnosisRequest.PHASE_FORMAL,
            "other-run", DiagnosisFixtures.failedRun(
               "formal", "formal", "formal-run-product",
               DiagnosisFixtures.targetReached(),
               List.of(DiagnosisFixtures.failedAssertion("0", "500")), java.util.Map.of()),
            "sut-bug", List.of(), DiagnosisFixtures.productCorroboration(), List.of()));
   }

   @Test
   public void diagnoseIsDeterministicAndReturnsNoBusinessResult() {
      FailureAnalysis first = diagnosis.diagnose(DiagnosisFixtures.formalApprovedMismatch());
      FailureAnalysis second = diagnosis.diagnose(DiagnosisFixtures.formalApprovedMismatch());
      assertEquals(first, second);
      assertEquals(FailureAnalysis.SCHEMA, first.schema());
      assertEquals(DiagnosisFixtures.APPROVED_CASE_DIGEST, first.approvedCaseDigest());
      assertEquals(DiagnosisFixtures.SOURCE_DIGEST, first.sourceDigest());
   }
}
