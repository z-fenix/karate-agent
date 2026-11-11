package io.karatelabs.ext.testflow.analysis.linkage;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.analysis.AnalysisEnvelope;
import io.karatelabs.ext.testflow.analysis.AnalysisKind;
import io.karatelabs.ext.testflow.analysis.AnalysisRequest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Explicit input for the linkage composition workflow (§9.10.6).
 *
 * <p>Linkage is enabled only for one genuinely related formal failure. The four mandatory child
 * inputs are supplied as the same inert JSON objects the standalone child workflows accept; a
 * missing child object is a real missing input and makes the linkage report {@code incomplete}
 * rather than fabricating a stand-in. The optional fifth Prompt branch only records whether the
 * Bug-analysis prompt regressed; it is never mandatory and never replaces a mandatory child.
 * Inputs are deep-copied inert data and are never executed.</p>
 */
public record LinkageInput(
   String flowId,
   String environment,
   String version,
   String triggerOrigin,
   String formalFailureRef,
   Map<String, Object> bug,
   Map<String, Object> log,
   Map<String, Object> sql,
   Map<String, Object> regression,
   Map<String, Object> prompt,
   List<Map<String, Object>> evidenceRefs
) {

   private static final Pattern FLOW_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");

   public LinkageInput {
      if (flowId != null && !FLOW_ID.matcher(flowId).matches()) {
         throw new IllegalArgumentException("invalid linkage flowId: " + flowId);
      }
      if (!AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(triggerOrigin)) {
         throw new IllegalArgumentException(
            "linkage is only enabled for one genuinely related formal failure, not "
               + triggerOrigin);
      }
      if (formalFailureRef == null || formalFailureRef.isBlank()) {
         throw new IllegalArgumentException(
            "linkage requires the exact formal failure reference");
      }
      if (environment == null || environment.isBlank()) {
         throw new IllegalArgumentException("linkage requires the exact environment");
      }
      if (version == null || version.isBlank()) {
         throw new IllegalArgumentException("linkage requires the exact product/build version");
      }
      bug = copy(bug);
      log = copy(log);
      sql = copy(sql);
      regression = copy(regression);
      prompt = copy(prompt);
      evidenceRefs = copies(evidenceRefs);
   }

   /** The fixed mandatory child order of §9.10.6. */
   public static List<String> childOrder() {
      return List.of("bug", "log", "sql", "regression");
   }

   /** The raw child input map for the exact mandatory workflow, or {@code null} when missing. */
   public Map<String, Object> child(String workflow) {
      return switch (workflow) {
         case "bug" -> bug;
         case "log" -> log;
         case "sql" -> sql;
         case "regression" -> regression;
         default -> throw new IllegalArgumentException("unknown mandatory linkage child: "
            + workflow);
      };
   }

   public Map<String, Object> toInputs() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("environment", environment);
      inputs.put("version", version);
      put(inputs, "bug", bug);
      put(inputs, "log", log);
      put(inputs, "sql", sql);
      put(inputs, "regression", regression);
      put(inputs, "prompt", prompt);
      inputs.put("evidenceRefs", evidenceRefs);
      return inputs;
   }

   public AnalysisRequest toRequest() {
      return new AnalysisRequest(flowId, AnalysisKind.LINKAGE, toInputs(), triggerOrigin,
         formalFailureRef);
   }

   public static LinkageInput from(AnalysisRequest request) {
      Objects.requireNonNull(request, "request");
      if (request.workflowKind() != AnalysisKind.LINKAGE) {
         throw new IllegalArgumentException("linkage preparation requires the linkage workflow kind");
      }
      Map<String, Object> inputs = request.inputs();
      return new LinkageInput(request.flowId(), string(inputs.get("environment")),
         string(inputs.get("version")), request.triggerOrigin(), request.formalFailureRef(),
         map(inputs.get("bug")), map(inputs.get("log")), map(inputs.get("sql")),
         map(inputs.get("regression")), map(inputs.get("prompt")),
         mapList(inputs.get("evidenceRefs")));
   }

   private static void put(Map<String, Object> inputs, String key, Map<String, Object> value) {
      if (value != null) {
         inputs.put(key, value);
      }
   }

   private static Map<String, Object> copy(Map<String, Object> value) {
      if (value == null) {
         return null;
      }
      Object copied = Json.copy(value, true, false);
      if (!(copied instanceof Map<?, ?> map)) {
         throw new IllegalArgumentException("linkage child inputs must be JSON objects");
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return Collections.unmodifiableMap(copy);
   }

   private static List<Map<String, Object>> copies(List<Map<String, Object>> values) {
      if (values == null) {
         return List.of();
      }
      List<Map<String, Object>> copy = new ArrayList<>();
      for (Map<String, Object> value : values) {
         Map<String, Object> row = copy(value);
         copy.add(row == null ? Map.of() : row);
      }
      return List.copyOf(copy);
   }

   private static Map<String, Object> map(Object value) {
      if (value == null) {
         return null;
      }
      if (!(value instanceof Map<?, ?> map)) {
         throw new IllegalArgumentException("linkage child inputs must be JSON objects");
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }

   private static List<Map<String, Object>> mapList(Object value) {
      if (value == null) {
         return List.of();
      }
      if (!(value instanceof List<?> list)) {
         throw new IllegalArgumentException("linkage evidenceRefs must be an array");
      }
      List<Map<String, Object>> values = new ArrayList<>();
      for (Object element : list) {
         if (!(element instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("linkage evidenceRefs must contain objects");
         }
         Map<String, Object> copy = new LinkedHashMap<>();
         map.forEach((key, item) -> copy.put(String.valueOf(key), item));
         values.add(copy);
      }
      return values;
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }
}
