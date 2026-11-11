package io.karatelabs.ext.testflow.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Optional R-approval Prompt scope: the exact prompt/version, six goal answers and samples.
 *
 * <p>It is part of the canonical requirements definition and therefore of the R approval digest.
 * Absence leaves existing requirements approvals and digests unchanged. The scope is supplied only
 * through the trusted {@link ApprovalRequest} control surface.</p>
 */
public record PromptRequirementScope(
   String prompt,
   String promptVersion,
   Map<String, String> goals,
   List<PromptSample> samples
) {

   public static final List<String> REQUIRED_GOALS = List.of(
      "prompt_purpose", "input_output_contract", "success_criteria", "failure_boundary",
      "usage_context", "unacceptable_behavior");

   public PromptRequirementScope {
      Map<String, String> goalCopy = new LinkedHashMap<>();
      if (goals != null) {
         goals.forEach((key, value) -> {
            if (key != null) {
               goalCopy.put(key, value == null ? "" : value);
            }
         });
      }
      goals = Collections.unmodifiableMap(goalCopy);
      samples = samples == null ? List.of() : List.copyOf(samples);
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("prompt", prompt);
      value.put("promptVersion", promptVersion);
      Map<String, Object> goalMap = new LinkedHashMap<>();
      for (String goal : REQUIRED_GOALS) {
         goalMap.put(goal, goals.getOrDefault(goal, ""));
      }
      value.put("goals", goalMap);
      List<Map<String, Object>> sampleMaps = new ArrayList<>();
      for (PromptSample sample : samples) {
         sampleMaps.add(sample.toMap());
      }
      value.put("samples", sampleMaps);
      return value;
   }

   public static PromptRequirementScope fromMap(Object raw) {
      if (!(raw instanceof Map<?, ?> map)) {
         return null;
      }
      Map<String, String> goals = new LinkedHashMap<>();
      Object rawGoals = map.get("goals");
      if (rawGoals instanceof Map<?, ?> goalMap) {
         goalMap.forEach((key, value) -> goals.put(String.valueOf(key),
            value == null ? "" : String.valueOf(value)));
      }
      List<PromptSample> samples = new ArrayList<>();
      Object rawSamples = map.get("samples");
      if (rawSamples instanceof List<?> list) {
         for (Object element : list) {
            PromptSample sample = PromptSample.fromMap(element);
            if (sample != null) {
               samples.add(sample);
            }
         }
      }
      return new PromptRequirementScope(string(map.get("prompt")),
         string(map.get("promptVersion")), goals, samples);
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   /**
    * One approved Prompt sample. Field-level nulls are tolerated so an incomplete R scope can be
    * represented and then blocked by the Prompt gate instead of being silently fabricated.
    */
   public record PromptSample(
      String sampleId,
      String input,
      List<String> dimensions,
      boolean required
   ) {

      public PromptSample {
         dimensions = dimensions == null ? List.of() : List.copyOf(dimensions);
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("sampleId", sampleId);
         value.put("input", input);
         value.put("dimensions", dimensions);
         value.put("required", required);
         return value;
      }

      public static PromptSample fromMap(Object raw) {
         if (!(raw instanceof Map<?, ?> map)) {
            return null;
         }
         List<String> dimensions = new ArrayList<>();
         Object rawDimensions = map.get("dimensions");
         if (rawDimensions instanceof List<?> list) {
            for (Object element : list) {
               if (element instanceof String text) {
                  dimensions.add(text);
               }
            }
         }
         return new PromptSample(string(map.get("sampleId")), string(map.get("input")),
            dimensions, Boolean.TRUE.equals(map.get("required")));
      }
   }
}
