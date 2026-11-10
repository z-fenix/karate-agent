package io.karatelabs.ext.testflow.execution;

import io.karatelabs.ext.testflow.automation.AutomationFixtures;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic business-history fixtures for {@link ExecutionResultJoiner}.
 *
 * <p>Formal runs are ordered oldest to newest. Authoring/dry-run/diagnosis evidence is kept in
 * {@code otherRuns} and must never control a business result. No fixture starts a runner, browser,
 * model or network socket.</p>
 */
public final class CaseHistoryFixtures {

   public static final List<String> REQUIRED_SCENARIOS =
      List.of(RunFixtures.SCENARIO_MAIN, RunFixtures.SCENARIO_VALIDATION);
   public static final List<String> REQUIRED_ASSERTIONS =
      List.of(RunFixtures.ASSERTION_1, RunFixtures.ASSERTION_2);
   public static final String SOURCE_DIGEST = AutomationFixtures.valid().sourceDigest();
   public static final String CASE_DIGEST = AutomationFixtures.valid().approvedCaseDigest();

   private CaseHistoryFixtures() {
   }

   public static CaseExecutionHistory mockOnlyGreen() {
      return history(List.of(RunFixtures.formalMockOnlyGreen()), List.of());
   }

   public static CaseExecutionHistory oracleOnlyGreen() {
      return history(List.of(RunFixtures.formalOracleOnlyGreen()), List.of());
   }

   public static CaseExecutionHistory realProviderGreen() {
      return history(List.of(RunFixtures.formalGreen()), List.of());
   }

   public static CaseExecutionHistory oldGreenThenNewProductRed() {
      CaseExecutionHistory base = history(
         List.of(RunFixtures.formalGreen("formal-green-old"),
            RunFixtures.formalProductRed("formal-red-new")),
         List.of());
      return base.withFailureClassification("formal-red-new", "product-defect-candidate");
   }

   public static CaseExecutionHistory oldGreenThenNewRedWithoutDiagnosis() {
      return history(
         List.of(RunFixtures.formalGreen("formal-green-old"),
            RunFixtures.formalProductRed("formal-red-new")),
         List.of());
   }

   public static CaseExecutionHistory formalGreenOverturnsAuthoringProductRed() {
      return history(List.of(RunFixtures.formalGreen()),
         List.of(RunFixtures.productRedWithExpectedActual()));
   }

   public static CaseExecutionHistory automationDefectFormalRed() {
      return history(List.of(RunFixtures.formalProductRed("formal-red-automation")), List.of())
         .withFailureClassification("formal-red-automation", "automation-defect");
   }

   public static CaseExecutionHistory environmentFormalRed() {
      return history(List.of(RunFixtures.formalProductRed("formal-red-environment")), List.of())
         .withFailureClassification("formal-red-environment", "environment-blocker");
   }

   public static CaseExecutionHistory inconclusiveFormalRed() {
      return history(List.of(RunFixtures.formalProductRed("formal-red-inconclusive")), List.of())
         .withFailureClassification("formal-red-inconclusive", "inconclusive");
   }

   public static CaseExecutionHistory requirementsReviewFormalRed() {
      return history(List.of(RunFixtures.formalProductRed("formal-red-requirements")), List.of())
         .withFailureClassification("formal-red-requirements", "requirements-review-required");
   }

   public static CaseExecutionHistory formalRedWithoutDiagnosis() {
      return history(List.of(RunFixtures.formalProductRed("formal-red-undiagnosed")), List.of())
         .withScenarioAndStepCounts(2, 2);
   }

   public static CaseExecutionHistory neverSelected() {
      CaseExecutionHistory base = history(List.of(), List.of());
      return new CaseExecutionHistory(base.caseId(), base.formalRuns(), base.otherRuns(), true,
         false, base.requiredScenarioIds(), base.requiredAssertionIds(),
         base.formalFailureClassifications(), base.expectedSourceDigest(),
         base.expectedApprovedCaseDigest(), base.scenarioCount(), base.stepCount(),
         base.uniqueCaseCount());
   }

   public static CaseExecutionHistory dependencySkipped() {
      CaseExecutionHistory base = history(List.of(), List.of());
      return new CaseExecutionHistory(base.caseId(), base.formalRuns(), base.otherRuns(), false,
         true, base.requiredScenarioIds(), base.requiredAssertionIds(),
         base.formalFailureClassifications(), base.expectedSourceDigest(),
         base.expectedApprovedCaseDigest(), base.scenarioCount(), base.stepCount(),
         base.uniqueCaseCount());
   }

   /** Formal green with only one of two required 1:N assertions executed: cannot pass. */
   public static CaseExecutionHistory incompleteOneToMany() {
      return history(List.of(RunFixtures.formalGreenMissingOneOfMany()), List.of());
   }

   /** A newer unsettled interruption must not hide the older complete terminal green. */
   public static CaseExecutionHistory greenThenInterrupted() {
      return history(
         List.of(RunFixtures.formalGreen("formal-green-old"),
            RunFixtures.formalInterruptedEvidence()),
         List.of());
   }

   /** Authoring-only green never writes a business pass. */
   public static CaseExecutionHistory authoringOnlyGreen() {
      return history(List.of(), List.of(RunFixtures.green()));
   }

   public static CaseExecutionHistory unobservedGreen() {
      return history(List.of(RunFixtures.unobservedFormalGreen()), List.of());
   }

   public static CaseExecutionHistory withCounts(int scenarios, int steps, int uniqueCases) {
      return history(List.of(RunFixtures.formalGreen()), List.of())
         .withScenarioAndStepCounts(scenarios, steps, uniqueCases);
   }

   /** A partial 1:N green with no approved required mappings: must never pass. */
   public static CaseExecutionHistory emptyRequirementsWithPartialGreen() {
      return history(List.of(RunFixtures.formalGreenMissingOneOfMany()), List.of())
         .withRequiredMappings(List.of(), List.of());
   }

   /** A complete green with no approved required mappings: still must never pass. */
   public static CaseExecutionHistory emptyRequirementsWithCompleteGreen() {
      return history(List.of(RunFixtures.formalGreen()), List.of())
         .withRequiredMappings(List.of(), List.of());
   }

   public static CaseExecutionHistory mismatchedExpectedSource() {
      return history(List.of(RunFixtures.formalGreen()), List.of())
         .withExpectedDigests("f".repeat(64), CASE_DIGEST);
   }

   public static CaseExecutionHistory mismatchedExpectedCase() {
      return history(List.of(RunFixtures.formalGreen()), List.of())
         .withExpectedDigests(SOURCE_DIGEST, "f".repeat(64));
   }

   public static CaseExecutionHistory blankExpectedDigests() {
      return history(List.of(RunFixtures.formalGreen()), List.of())
         .withExpectedDigests("", "");
   }

   public static CaseExecutionHistory blankRunId() {
      RunEvidence base = RunFixtures.formalGreen();
      RunEvidence blank = new RunEvidence(base.schema(), "", base.origin(), base.mode(),
         base.terminalStatus(), base.settled(), base.dryRun(), base.modelInvoked(),
         base.cleanReset(), base.simulated(), base.sourceDigest(), base.approvedCaseDigest(),
         base.target(), base.selectedUnits(), base.executedUnits(), base.assertions(),
         base.artifacts(), base.attributes());
      return history(List.of(blank), List.of());
   }

   public static CaseExecutionHistory productRedWithoutApprovedAssertions() {
      return history(List.of(RunFixtures.formalProductRed("formal-red-empty-mapping")),
         List.of())
         .withFailureClassification("formal-red-empty-mapping", "product-defect-candidate")
         .withRequiredMappings(REQUIRED_SCENARIOS, List.of());
   }

   private static CaseExecutionHistory history(List<RunEvidence> formal,
                                               List<RunEvidence> other) {
      return new CaseExecutionHistory(RunFixtures.CASE_ID, formal, other, false, false,
         REQUIRED_SCENARIOS, REQUIRED_ASSERTIONS, Map.of(), SOURCE_DIGEST, CASE_DIGEST, 0, 0, 0);
   }

   static final class Builder {
      private final List<RunEvidence> formal = new ArrayList<>();
      private final List<RunEvidence> other = new ArrayList<>();
      private final Map<String, String> classifications = new LinkedHashMap<>();
      private boolean neverSelected;
      private boolean dependencySkipped;
      private List<String> requiredScenarios = REQUIRED_SCENARIOS;
      private List<String> requiredAssertions = REQUIRED_ASSERTIONS;
      private int scenarioCount;
      private int stepCount;
      private int uniqueCaseCount;

      Builder formal(RunEvidence evidence) {
         formal.add(evidence);
         return this;
      }

      Builder other(RunEvidence evidence) {
         other.add(evidence);
         return this;
      }

      Builder classification(String runId, String classification) {
         classifications.put(runId, classification);
         return this;
      }

      Builder neverSelected() {
         neverSelected = true;
         return this;
      }

      Builder dependencySkipped() {
         dependencySkipped = true;
         return this;
      }

      Builder required(List<String> scenarios, List<String> assertions) {
         requiredScenarios = scenarios;
         requiredAssertions = assertions;
         return this;
      }

      Builder counts(int scenarios, int steps, int uniqueCases) {
         scenarioCount = scenarios;
         stepCount = steps;
         uniqueCaseCount = uniqueCases;
         return this;
      }

      CaseExecutionHistory build() {
         return new CaseExecutionHistory(RunFixtures.CASE_ID, formal, other, neverSelected,
            dependencySkipped, requiredScenarios, requiredAssertions, classifications,
            SOURCE_DIGEST, CASE_DIGEST, scenarioCount, stepCount, uniqueCaseCount);
      }
   }
}
