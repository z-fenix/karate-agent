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
 * a green run missing any required scenario or assertion cannot become {@code 通过}. The scenario,
 * step and unique-case counts are independent fields and are never added together.</p>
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
   int scenarioCount,
   int stepCount,
   int uniqueCaseCount
) {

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
      if (scenarioCount < 0 || stepCount < 0 || uniqueCaseCount < 0) {
         throw new IllegalArgumentException("execution history counts must not be negative");
      }
   }

   public CaseExecutionHistory withFormalRuns(List<RunEvidence> value) {
      return new CaseExecutionHistory(caseId, value, otherRuns, neverSelected, dependencySkipped,
         requiredScenarioIds, requiredAssertionIds, formalFailureClassifications, scenarioCount,
         stepCount, uniqueCaseCount);
   }

   public CaseExecutionHistory withFailureClassification(String runId, String classification) {
      Map<String, String> merged = new LinkedHashMap<>(formalFailureClassifications);
      merged.put(runId, classification);
      return new CaseExecutionHistory(caseId, formalRuns, otherRuns, neverSelected,
         dependencySkipped, requiredScenarioIds, requiredAssertionIds, merged, scenarioCount,
         stepCount, uniqueCaseCount);
   }

   public CaseExecutionHistory withScenarioAndStepCounts(int scenarios, int steps) {
      return withScenarioAndStepCounts(scenarios, steps, uniqueCaseCount);
   }

   public CaseExecutionHistory withScenarioAndStepCounts(int scenarios, int steps,
                                                          int uniqueCases) {
      return new CaseExecutionHistory(caseId, formalRuns, otherRuns, neverSelected,
         dependencySkipped, requiredScenarioIds, requiredAssertionIds,
         formalFailureClassifications, scenarios, steps, uniqueCases);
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
