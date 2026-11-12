package io.karatelabs.ext.testflow.analysis.prompt;

import io.karatelabs.ext.testflow.core.PromptRequirementScope;
import io.karatelabs.ext.testflow.core.PromptTestScope;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Bounded strict parsing of external CLI/JS Prompt R/T approval scopes. */
public final class PromptScopeParser {

   private static final Set<String> R_FIELDS =
      Set.of("prompt", "promptVersion", "goals", "samples");
   private static final Set<String> GOAL_FIELDS =
      new LinkedHashSet<>(PromptRequirementScope.REQUIRED_GOALS);
   private static final Set<String> SAMPLE_FIELDS =
      Set.of("sampleId", "input", "dimensions", "required");
   private static final Set<String> T_FIELDS =
      Set.of("sampleMatrix", "provider", "model", "independentRuns", "budget");

   private PromptScopeParser() {
   }

   public static PromptRequirementScope parseRequirementScope(Object raw) {
      Map<String, Object> map = object(raw, "promptRequirementScope");
      rejectUnknown(map, R_FIELDS, "promptRequirementScope");
      String prompt = requiredString(map, "prompt", "promptRequirementScope.prompt");
      String version = requiredString(map, "promptVersion",
         "promptRequirementScope.promptVersion");
      Map<String, Object> goalsRaw = object(map.get("goals"),
         "promptRequirementScope.goals");
      rejectUnknown(goalsRaw, GOAL_FIELDS, "promptRequirementScope.goals");
      Map<String, String> goals = new LinkedHashMap<>();
      for (String goal : PromptRequirementScope.REQUIRED_GOALS) {
         if (!goalsRaw.containsKey(goal)) {
            throw new IllegalArgumentException(
               "promptRequirementScope.goals is missing " + goal);
         }
         Object value = goalsRaw.get(goal);
         if (!(value instanceof String text)) {
            throw new IllegalArgumentException(
               "promptRequirementScope.goals." + goal + " must be a string");
         }
         goals.put(goal, text);
      }
      Object rawSamples = map.get("samples");
      if (!(rawSamples instanceof List<?> list)) {
         throw new IllegalArgumentException("promptRequirementScope.samples must be an array");
      }
      if (list.isEmpty()) {
         throw new IllegalArgumentException(
            "promptRequirementScope.samples must not be empty");
      }
      List<PromptRequirementScope.PromptSample> samples = new ArrayList<>();
      Set<String> sampleIds = new LinkedHashSet<>();
      int index = 0;
      for (Object element : list) {
         Map<String, Object> sample = object(element,
            "promptRequirementScope.samples[" + index + "]");
         rejectUnknown(sample, SAMPLE_FIELDS,
            "promptRequirementScope.samples[" + index + "]");
         String sampleId = requiredString(sample, "sampleId",
            "promptRequirementScope.samples[" + index + "].sampleId");
         if (!sampleIds.add(sampleId)) {
            throw new IllegalArgumentException("promptRequirementScope.samples has duplicate sampleId: " + sampleId);
         }
         Object input = sample.get("input");
         if (!(input instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException(
               "promptRequirementScope.samples[" + index + "].input must be a nonblank string");
         }
         Object rawDimensions = sample.get("dimensions");
         if (!(rawDimensions instanceof List<?> dimensions)) {
            throw new IllegalArgumentException(
               "promptRequirementScope.samples[" + index + "].dimensions must be an array");
         }
         List<String> values = new ArrayList<>();
         for (Object dimension : dimensions) {
            if (!(dimension instanceof String dimensionText)
               || !PromptTestRequest.REQUIRED_DIMENSIONS.contains(dimensionText)) {
               throw new IllegalArgumentException(
                  "promptRequirementScope.samples[" + index
                     + "] has an unknown coverage dimension: " + dimension);
            }
            if (values.contains(dimensionText)) {
               throw new IllegalArgumentException("promptRequirementScope.samples[" + index + "] has duplicate coverage dimension: " + dimensionText);
            }
            values.add(dimensionText);
         }
         Object required = sample.get("required");
         if (!(required instanceof Boolean)) {
            throw new IllegalArgumentException(
               "promptRequirementScope.samples[" + index + "].required must be boolean");
         }
         samples.add(new PromptRequirementScope.PromptSample(sampleId, text, values,
            (Boolean) required));
         index++;
      }
      return new PromptRequirementScope(prompt, version, goals, samples);
   }

   public static PromptTestScope parseTestScope(Object raw) {
      Map<String, Object> map = object(raw, "promptTestScope");
      rejectUnknown(map, T_FIELDS, "promptTestScope");
      Object rawMatrix = map.get("sampleMatrix");
      if (!(rawMatrix instanceof List<?> list)) {
         throw new IllegalArgumentException("promptTestScope.sampleMatrix must be an array");
      }
      if (list.isEmpty()) {
         throw new IllegalArgumentException("promptTestScope.sampleMatrix must not be empty");
      }
      List<String> matrix = new ArrayList<>();
      for (Object element : list) {
         if (!(element instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException(
               "promptTestScope.sampleMatrix must contain nonblank ids");
         }
         if (matrix.contains(text)) {
            throw new IllegalArgumentException("promptTestScope.sampleMatrix has duplicate id: " + text);
         }
         matrix.add(text);
      }
      String provider = requiredString(map, "provider", "promptTestScope.provider");
      String model = requiredString(map, "model", "promptTestScope.model");
      Object rawRuns = map.get("independentRuns");
      if (!(rawRuns instanceof Number number) || number.intValue() < 0
         || number.doubleValue() != number.intValue()) {
         throw new IllegalArgumentException(
            "promptTestScope.independentRuns must be a non-negative integer");
      }
      Object rawBudget = map.get("budget");
      if (!(rawBudget instanceof Number budget) || budget.longValue() < 0
         || budget.doubleValue() != budget.longValue()) {
         throw new IllegalArgumentException(
            "promptTestScope.budget must be a non-negative integer");
      }
      return new PromptTestScope(matrix, provider, model, number.intValue(),
         budget.longValue());
   }

   private static Map<String, Object> object(Object raw, String label) {
      if (!(raw instanceof Map<?, ?> map)) {
         throw new IllegalArgumentException(label + " must be an object");
      }
      Map<String, Object> value = new LinkedHashMap<>();
      map.forEach((key, item) -> value.put(String.valueOf(key), item));
      return value;
   }

   private static void rejectUnknown(Map<String, Object> value, Set<String> allowed,
                                     String label) {
      for (String key : value.keySet()) {
         if (!allowed.contains(key)) {
            throw new IllegalArgumentException(label + " has unknown field: " + key);
         }
      }
   }

   private static String requiredString(Map<String, Object> value, String key, String label) {
      Object raw = value.get(key);
      if (!(raw instanceof String text) || text.isBlank()) {
         throw new IllegalArgumentException(label + " must be a nonblank string");
      }
      return text;
   }
}
