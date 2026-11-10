package io.karatelabs.ext.testflow.execution;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

/**
 * Business execution result joining: only the latest complete settled terminal formal evidence
 * controls; authoring/dry-run/diagnosis history never writes a business result; real provider
 * green is required for {@code 通过}; mock/model/oracle-only green, incomplete 1:N coverage and
 * undiagnosed formal red stay {@code 待定}; never-selected and dependency-skipped cases stay
 * explicit.
 */
public class ExecutionResultJoinerTest {

   private final ExecutionResultJoiner joiner = new ExecutionResultJoiner();

   @Test
   public void mockOnlyGreenIsPending() {
      CaseExecutionResult result = joiner.join(CaseHistoryFixtures.mockOnlyGreen());

      assertEquals(CaseExecutionResult.PENDING, result.executionResult());
      assertEquals(RunEvidence.STATUS_PASSED, result.rawStatus());
      assertEquals("mockOnly", result.evidenceQualifier());
      assertEquals("formal", result.runType());
   }

   @Test
   public void oracleAndModelOnlyGreenAreAlsoPending() {
      CaseExecutionResult oracle = joiner.join(CaseHistoryFixtures.oracleOnlyGreen());
      assertEquals(CaseExecutionResult.PENDING, oracle.executionResult());
      assertEquals("oracleOnly", oracle.evidenceQualifier());

      CaseExecutionResult model = joiner.join(
         CaseHistoryFixtures.oldGreenThenNewProductRed().withFormalRuns(
            java.util.List.of(RunFixtures.formalModelOnlyGreen())));
      assertEquals(CaseExecutionResult.PENDING, model.executionResult());
      assertEquals("modelOnly", model.evidenceQualifier());
   }

   @Test
   public void realProviderFormalGreenPassesWithRawStatus() {
      CaseExecutionResult result = joiner.join(CaseHistoryFixtures.realProviderGreen());

      assertEquals(CaseExecutionResult.PASS, result.executionResult());
      assertEquals(RunEvidence.STATUS_PASSED, result.rawStatus());
      assertEquals("", result.evidenceQualifier());
      assertEquals(RunEvidence.STATUS_PASSED, result.rawStatus());
      assertFalse(result.diagnosisRequired());
      assertEquals("formal", result.runType());
   }

   @Test
   public void oldGreenCannotHideNewerProductRed() {
      CaseExecutionResult result = joiner.join(
         CaseHistoryFixtures.oldGreenThenNewProductRed());

      assertEquals(CaseExecutionResult.FAIL, result.executionResult());
      assertEquals(RunEvidence.STATUS_FAILED, result.rawStatus());
      assertEquals("product-defect-candidate", result.failureClassification());
      assertFalse(result.diagnosisRequired());
   }

   @Test
   public void formalRedRequiresFreshDiagnosis() {
      CaseExecutionResult result = joiner.join(CaseHistoryFixtures.formalRedWithoutDiagnosis());

      assertEquals(CaseExecutionResult.PENDING, result.executionResult());
      assertEquals(RunEvidence.STATUS_FAILED, result.rawStatus());
      assertTrue(result.diagnosisRequired());
      assertEquals("", result.failureClassification());
   }

   @Test
   public void automationEnvironmentRequirementsAndInconclusiveRedArePending() {
      assertEquals(CaseExecutionResult.PENDING,
         joiner.join(CaseHistoryFixtures.automationDefectFormalRed()).executionResult());
      assertEquals("automation-defect",
         joiner.join(CaseHistoryFixtures.automationDefectFormalRed()).failureClassification());

      CaseExecutionResult environment = joiner.join(CaseHistoryFixtures.environmentFormalRed());
      assertEquals(CaseExecutionResult.PENDING, environment.executionResult());
      assertEquals("environment-blocker", environment.failureClassification());

      CaseExecutionResult inconclusive = joiner.join(CaseHistoryFixtures.inconclusiveFormalRed());
      assertEquals(CaseExecutionResult.PENDING, inconclusive.executionResult());

      CaseExecutionResult requirements = joiner.join(
         CaseHistoryFixtures.requirementsReviewFormalRed());
      assertEquals(CaseExecutionResult.PENDING, requirements.executionResult());
      assertEquals("requirements-review-required", requirements.failureClassification());
   }

   @Test
   public void authoringProductRedNeverControlsBusinessResult() {
      CaseExecutionResult result = joiner.join(
         CaseHistoryFixtures.formalGreenOverturnsAuthoringProductRed());
      assertEquals(CaseExecutionResult.PASS, result.executionResult());
      assertEquals(RunEvidence.STATUS_PASSED, result.rawStatus());

      CaseExecutionResult authoringOnly = joiner.join(CaseHistoryFixtures.authoringOnlyGreen());
      assertEquals(CaseExecutionResult.NOT_RUN, authoringOnly.executionResult());
      assertEquals("not-run", authoringOnly.rawStatus());
   }

   @Test
   public void neverSelectedAndDependencySkippedStayExplicit() {
      CaseExecutionResult never = joiner.join(CaseHistoryFixtures.neverSelected());
      assertEquals(CaseExecutionResult.NOT_RUN, never.executionResult());
      assertEquals("not-run", never.rawStatus());

      CaseExecutionResult skipped = joiner.join(CaseHistoryFixtures.dependencySkipped());
      assertEquals(CaseExecutionResult.PENDING, skipped.executionResult());
      assertEquals("skipped", skipped.rawStatus());
   }

   @Test
   public void incompleteOneToManyCannotPass() {
      CaseExecutionResult result = joiner.join(CaseHistoryFixtures.incompleteOneToMany());

      assertEquals(CaseExecutionResult.PENDING, result.executionResult());
      assertEquals(RunEvidence.STATUS_PASSED, result.rawStatus());
      assertTrue(result.issues().stream().anyMatch(issue -> issue.contains("assertion")));
   }

   @Test
   public void newerUnsettledInterruptionDoesNotHideOlderTerminalGreen() {
      CaseExecutionResult result = joiner.join(CaseHistoryFixtures.greenThenInterrupted());
      assertEquals(CaseExecutionResult.PASS, result.executionResult());
      assertEquals("formal-green-old", result.runId());
   }

   @Test
   public void unobservedFormalGreenCannotPass() {
      CaseExecutionResult result = joiner.join(CaseHistoryFixtures.unobservedGreen());
      assertEquals(CaseExecutionResult.PENDING, result.executionResult());
      assertEquals(RunEvidence.STATUS_PASSED, result.rawStatus());
      assertTrue(result.issues().stream()
         .anyMatch(issue -> issue.contains("provider") || issue.contains("target")));
   }

   @Test
   public void emptyApprovedMappingsCannotPassEvenForCompleteGreen() {
      CaseExecutionResult partial = joiner.join(
         CaseHistoryFixtures.emptyRequirementsWithPartialGreen());
      assertEquals(CaseExecutionResult.PENDING, partial.executionResult());
      assertTrue(partial.issues().stream().anyMatch(issue -> issue.contains("required")));

      CaseExecutionResult complete = joiner.join(
         CaseHistoryFixtures.emptyRequirementsWithCompleteGreen());
      assertEquals(CaseExecutionResult.PENDING, complete.executionResult());
      assertEquals(RunEvidence.STATUS_PASSED, complete.rawStatus());
      assertTrue(complete.issues().stream().anyMatch(issue -> issue.contains("required")));
   }

   @Test
   public void unverifiedOrMismatchedRunDigestsCannotPass() {
      assertEquals(CaseExecutionResult.PENDING,
         joiner.join(CaseHistoryFixtures.mismatchedExpectedSource()).executionResult());
      assertEquals(CaseExecutionResult.PENDING,
         joiner.join(CaseHistoryFixtures.mismatchedExpectedCase()).executionResult());
      CaseExecutionResult blank = joiner.join(CaseHistoryFixtures.blankExpectedDigests());
      assertEquals(CaseExecutionResult.PENDING, blank.executionResult());
      assertTrue(blank.issues().stream()
         .anyMatch(issue -> issue.contains("verification") || issue.contains("source")));
   }

   @Test
   public void blankRunIdCannotPass() {
      CaseExecutionResult result = joiner.join(CaseHistoryFixtures.blankRunId());
      assertEquals(CaseExecutionResult.PENDING, result.executionResult());
      assertTrue(result.issues().stream().anyMatch(issue -> issue.contains("runId")));
   }

   @Test
   public void productRedWithoutApprovedAssertionMappingStaysPending() {
      CaseExecutionResult result = joiner.join(
         CaseHistoryFixtures.productRedWithoutApprovedAssertions());
      assertEquals(CaseExecutionResult.PENDING, result.executionResult());
      assertEquals(RunEvidence.STATUS_FAILED, result.rawStatus());
      assertTrue(result.issues().stream().anyMatch(issue -> issue.contains("required.assertion")
         || issue.contains("product-red")));
   }

   @Test
   public void scenarioStepAndUniqueCaseCountsStaySeparate() {
      CaseExecutionResult result = joiner.join(CaseHistoryFixtures.withCounts(2, 5, 1));
      assertEquals(2, result.scenarioCount());
      assertEquals(5, result.stepCount());
      assertEquals(1, result.uniqueCaseCount());
      assertNotEquals(result.scenarioCount(), result.stepCount());
      assertNotEquals(result.uniqueCaseCount(), result.scenarioCount());
   }
}
