package io.karatelabs.ext.testflow.analysis.prompt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One trusted control-surface request for controlled Prompt stability testing (§9.10.5).
 *
 * <p>R approves the exact prompt/version/goals/samples and T approves the audited sample matrix,
 * provider/model, independent run count and budget. This value only carries those already-approved
 * selections; the service verifies them against the exact persisted R/T approval snapshots before
 * any fresh-context run. It is not model, document or stage text.</p>
 */
public record PromptTestRequest(
   String flowId,
   String requirementApprovalRef,
   String testApprovalRef,
   String prompt,
   String promptVersion,
   PromptGoalAssessment goals,
   List<Sample> samples,
   List<String> sampleMatrix,
   String provider,
   String model,
   int independentRuns,
   long budget,
   String environment,
   String version,
   String draftPrompt,
   String draftVersion
) {

   public static final List<String> REQUIRED_DIMENSIONS =
      List.of("boundary", "error", "multi-turn", "hallucination");

   public static final String STATUS_BLOCKED = "BLOCKED";
   public static final String STATUS_NOT_RUN = "NOT_RUN";
   public static final String STATUS_INCOMPLETE = "INCOMPLETE";
   public static final String STATUS_COMPLETE = "COMPLETE";

   private static final Pattern FLOW_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");

   public PromptTestRequest {
      if (flowId == null || !FLOW_ID.matcher(flowId).matches()) {
         throw new IllegalArgumentException("invalid Prompt-test flowId: " + flowId);
      }
      List<Sample> sampleCopy = new ArrayList<>();
      if (samples != null) {
         sampleCopy.addAll(samples);
      }
      samples = List.copyOf(sampleCopy);
      sampleMatrix = sampleMatrix == null ? List.of() : List.copyOf(sampleMatrix);
      if (independentRuns < 0) {
         throw new IllegalArgumentException("independentRuns must not be negative");
      }
      if (budget < 0) {
         throw new IllegalArgumentException("budget must not be negative");
      }
   }

   /** One approved sample and the coverage dimensions it exercises. */
   public record Sample(String sampleId, String input, List<String> dimensions, boolean required) {

      public Sample {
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

      public static Sample fromMap(Map<String, Object> value) {
         List<String> dimensions = new ArrayList<>();
         Object raw = value == null ? null : value.get("dimensions");
         if (raw instanceof List<?> list) {
            for (Object element : list) {
               if (element instanceof String text) {
                  dimensions.add(text);
               }
            }
         }
         return new Sample(value == null ? null : string(value.get("sampleId")),
            value == null ? null : string(value.get("input")), dimensions,
            value != null && Boolean.TRUE.equals(value.get("required")));
      }
   }

   public List<Sample> requiredSamples() {
      List<Sample> required = new ArrayList<>();
      for (Sample sample : samples) {
         if (sample.required()) {
            required.add(sample);
         }
      }
      return List.copyOf(required);
   }

   public Map<String, String> sampleInputs() {
      Map<String, String> inputs = new LinkedHashMap<>();
      for (Sample sample : samples) {
         inputs.put(sample.sampleId(), sample.input());
      }
      return Collections.unmodifiableMap(inputs);
   }

   /** True only when a nonblank prompt and at least one required sample exist. */
   public boolean hasRequiredPromptAndSamples() {
      if (prompt == null || prompt.isBlank()) {
         return false;
      }
      for (Sample sample : requiredSamples()) {
         if (sample.sampleId() == null || sample.sampleId().isBlank()
            || sample.input() == null) {
            return false;
         }
      }
      return !requiredSamples().isEmpty();
   }

   public List<String> missingRequiredSamples() {
      List<String> missing = new ArrayList<>();
      if (samples.isEmpty()) {
         missing.add("samples");
      }
      for (Sample sample : samples) {
         if (sample.required() && (sample.sampleId() == null || sample.sampleId().isBlank())) {
            missing.add("sampleId");
         }
      }
      return List.copyOf(missing);
   }

   /** Coverage dimensions proven by the approved sample matrix. */
   public List<String> coveredDimensions() {
      java.util.LinkedHashSet<String> covered = new java.util.LinkedHashSet<>();
      for (String sampleId : sampleMatrix) {
         for (Sample sample : samples) {
            if (Objects.equals(sampleId, sample.sampleId())) {
               covered.addAll(sample.dimensions());
            }
         }
      }
      List<String> values = new ArrayList<>();
      for (String dimension : REQUIRED_DIMENSIONS) {
         if (covered.contains(dimension)) {
            values.add(dimension);
         }
      }
      return List.copyOf(values);
   }

   public List<String> missingDimensions() {
      List<String> covered = coveredDimensions();
      List<String> missing = new ArrayList<>();
      for (String dimension : REQUIRED_DIMENSIONS) {
         if (!covered.contains(dimension)) {
            missing.add(dimension);
         }
      }
      return List.copyOf(missing);
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }
}
