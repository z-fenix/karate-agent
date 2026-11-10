package io.karatelabs.ext.testflow.execution;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Complete execution history for one approved case, split by layer.
 *
 * <p>{@code formalRuns} contains only formal-layer evidence, ordered oldest to newest. Authoring,
 * dry-run and diagnosis evidence stays in {@code otherRuns} and is never consulted for the
 * business result. A formal red is joined only with a fresh diagnosis classification bound to the
 * exact latest formal run id; an older or authoring diagnosis cannot authorize it.</p>
 *
 * <p>{@code requiredScenarioIds}/{@code requiredAssertionIds} preserve the approved 1:N mapping so
 * a green run missing any required scenario or assertion cannot become {@code 通过}. Empty required
 * lists are never treated as "use executed IDs"; they fail closed to {@code 待定} with an explicit
 * issue. {@code expectedSourceDigest}/{@code expectedApprovedCaseDigest} carry the trusted exact-run
 * binding so a mismatched/unlinked green evidence cannot be promoted. The scenario, step and
 * unique-case counts are independent fields and are never added together.</p>
 */
public record CaseExecutionHistory(
   String caseId,
   List<RunEvidence> formalRuns,
   List<RunEvidence> otherRuns,
   boolean neverSelected,
   boolean dependencySkipped,
   List<String> requiredScenarioIds,
   List<String> requiredAssertionIds,
   Map<String, String> formalFailureClassifications,
   String expectedSourceDigest,
   String expectedApprovedCaseDigest,
   int scenarioCount,
   int stepCount,
   int uniqueCaseCount
) {

   private static final String DIGEST = "[0-9a-f]{64}";

   public CaseExecutionHistory {
      if (caseId == null || caseId.isBlank()) {
         throw new IllegalArgumentException("caseId must not be blank");
      }
      formalRuns = copyRuns("formalRuns", formalRuns);
      otherRuns = copyRuns("otherRuns", otherRuns);
      requiredScenarioIds = copyIds("requiredScenarioIds", requiredScenarioIds);
      requiredAssertionIds = copyIds("requiredAssertionIds", requiredAssertionIds);
      Map<String, String> classifications = new LinkedHashMap<>();
      Objects.requireNonNull(formalFailureClassifications, "formalFailureClassifications")
         .forEach((runId, classification) -> {
            if (runId == null || runId.isBlank() || classification == null
               || classification.isBlank()) {
               throw new IllegalArgumentException(
                  "formal failure classifications must bind nonblank run ids and values");
            }
            classifications.put(runId, classification);
         });
      formalFailureClassifications = Map.copyOf(classifications);
      expectedSourceDigest = digest("expectedSourceDigest", expectedSourceDigest);
      expectedApprovedCaseDigest = digest("expectedApprovedCaseDigest",
         expectedApprovedCaseDigest);
      if (scenarioCount < 0 || stepCount < 0 || uniqueCaseCount < 0) {
         throw new IllegalArgumentException("execution history counts must not be negative");
      }
   }

   public CaseExecutionHistory withFormalRuns(List<RunEvidence> value) {
      return new CaseExecutionHistory(caseId, value, otherRuns, neverSelected, dependencySkipped,
         requiredScenarioIds, requiredAssertionIds, formalFailureClassifications,
         expectedSourceDigest, expectedApprovedCaseDigest, scenarioCount, stepCount,
         uniqueCaseCount);
   }

   public CaseExecutionHistory withFailureClassification(String runId, String classification) {
      Map<String, String> merged = new LinkedHashMap<>(formalFailureClassifications);
      merged.put(runId, classification);
      return new CaseExecutionHistory(caseId, formalRuns, otherRuns, neverSelected,
         dependencySkipped, requiredScenarioIds, requiredAssertionIds, merged,
         expectedSourceDigest, expectedApprovedCaseDigest, scenarioCount, stepCount,
         uniqueCaseCount);
   }

   public CaseExecutionHistory withRequiredMappings(List<String> scenarios,
                                                     List<String> assertions) {
      return new CaseExecutionHistory(caseId, formalRuns, otherRuns, neverSelected,
         dependencySkipped, scenarios, assertions, formalFailureClassifications,
         expectedSourceDigest, expectedApprovedCaseDigest, scenarioCount, stepCount,
         uniqueCaseCount);
   }

   public CaseExecutionHistory withExpectedDigests(String sourceDigest,
                                                    String approvedCaseDigest) {
      return new CaseExecutionHistory(caseId, formalRuns, otherRuns, neverSelected,
         dependencySkipped, requiredScenarioIds, requiredAssertionIds,
         formalFailureClassifications, sourceDigest, approvedCaseDigest, scenarioCount,
         stepCount, uniqueCaseCount);
   }

   public CaseExecutionHistory withScenarioAndStepCounts(int scenarios, int steps) {
      return withScenarioAndStepCounts(scenarios, steps, uniqueCaseCount);
   }

   public CaseExecutionHistory withScenarioAndStepCounts(int scenarios, int steps,
                                                          int uniqueCases) {
      return new CaseExecutionHistory(caseId, formalRuns, otherRuns, neverSelected,
         dependencySkipped, requiredScenarioIds, requiredAssertionIds,
         formalFailureClassifications, expectedSourceDigest, expectedApprovedCaseDigest,
         scenarios, steps, uniqueCases);
   }

   private static String digest(String name, String value) {
      String text = value == null ? "" : value;
      if (!text.isEmpty() && !text.matches(DIGEST)) {
         throw new IllegalArgumentException(name + " must be 64 lowercase hexadecimal characters");
      }
      return text;
   }

   private static List<RunEvidence> copyRuns(String name, List<RunEvidence> values) {
      List<RunEvidence> copy = new ArrayList<>(Objects.requireNonNull(values, name));
      for (RunEvidence evidence : copy) {
         Objects.requireNonNull(evidence, name + " must not contain null evidence");
      }
      return List.copyOf(copy);
   }

   private static List<String> copyIds(String name, List<String> values) {
      List<String> copy = new ArrayList<>(Objects.requireNonNull(values, name));
      for (String value : copy) {
         if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not contain blank values");
         }
      }
      return List.copyOf(copy);
   }
}
