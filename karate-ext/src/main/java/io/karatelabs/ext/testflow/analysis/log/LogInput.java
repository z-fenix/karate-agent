package io.karatelabs.ext.testflow.analysis.log;

import io.karatelabs.ext.testflow.analysis.AnalysisEnvelope;
import io.karatelabs.ext.testflow.analysis.AnalysisRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Explicit, caller-supplied log-analysis input.
 *
 * <p>{@code rawLog} is required and is inert data. Trace id, time, environment and business
 * context are optional; missing context is reported, never synthesized. The owner map is an
 * optional explicit reference so an unconfigured module owner stays blank.</p>
 */
public record LogInput(
   String flowId,
   String rawLog,
   String traceId,
   String occurredAt,
   String environment,
   String version,
   String businessScene,
   Map<String, String> ownerMap,
   String triggerOrigin,
   String formalFailureRef,
   List<Map<String, Object>> evidenceRefs
) {

   public LogInput {
      Objects.requireNonNull(rawLog, "rawLog");
      if (rawLog.isBlank()) {
         throw new IllegalArgumentException("raw_log is required and must not be blank");
      }
      ownerMap = ownerMap == null ? Map.of() : Map.copyOf(ownerMap);
      evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
      if (!AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(triggerOrigin)
         && !AnalysisEnvelope.TRIGGER_USER_SUPPLIED.equals(triggerOrigin)) {
         throw new IllegalArgumentException(
            "log triggerOrigin must be formal_run or user_supplied, not " + triggerOrigin);
      }
      if (AnalysisEnvelope.TRIGGER_USER_SUPPLIED.equals(triggerOrigin)
         && formalFailureRef != null) {
         throw new IllegalArgumentException(
            "a user-supplied log analysis must not claim a formal failure reference");
      }
      if (AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(triggerOrigin)
         && (formalFailureRef == null || formalFailureRef.isBlank())) {
         throw new IllegalArgumentException(
            "a formal_run log analysis requires a bound formal failure reference");
      }
   }

   /** The configured owner for a module/service, or {@code null} without an owner map. */
   public String owner(String module) {
      return module == null ? null : ownerMap.get(module);
   }

   public Map<String, Object> toInputs() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("raw_log", rawLog);
      put(inputs, "trace_id", traceId);
      put(inputs, "occurred_at", occurredAt);
      put(inputs, "environment", environment);
      put(inputs, "version", version);
      put(inputs, "business_scene", businessScene);
      inputs.put("owner_map", ownerMap);
      inputs.put("evidenceRefs", evidenceRefs);
      return inputs;
   }

   public static LogInput from(AnalysisRequest request) {
      Objects.requireNonNull(request, "request");
      Map<String, Object> inputs = request.inputs();
      Object raw = inputs.get("raw_log");
      if (!(raw instanceof String text) || text.isBlank()) {
         throw new LogInputException("analysis.rawLog.required",
            "raw_log is required and must be a non-blank string");
      }
      Object ownerValue = inputs.get("owner_map") != null
         ? inputs.get("owner_map") : inputs.get("ownerMap");
      return new LogInput(request.flowId(), text,
         first(stringify(inputs.get("trace_id"), "trace_id"),
            stringify(inputs.get("traceId"), "traceId")),
         first(stringify(inputs.get("occurred_at"), "occurred_at"),
            first(stringify(inputs.get("occurredAt"), "occurredAt"),
               stringify(inputs.get("time"), "time"))),
         stringify(inputs.get("environment"), "environment"),
         stringify(inputs.get("version"), "version"),
         first(stringify(inputs.get("business_scene"), "business_scene"),
            stringify(inputs.get("businessScene"), "businessScene")),
         ownerMap(ownerValue),
         request.triggerOrigin(), request.formalFailureRef(),
         new ArrayList<>(maps(inputs.get("evidenceRefs"))));
   }

   private static void put(Map<String, Object> inputs, String key, String value) {
      if (value != null) {
         inputs.put(key, value);
      }
   }

   private static String first(String first, String second) {
      return first != null ? first : second;
   }

   private static Map<String, String> ownerMap(Object value) {
      if (value == null) {
         return Map.of();
      }
      if (!(value instanceof Map<?, ?> map)) {
         throw new LogInputException("analysis.rawLog.ownerMap",
            "log input owner_map must be an object");
      }
      Map<String, String> owners = new LinkedHashMap<>();
      map.forEach((key, item) -> {
         if (item != null && !(item instanceof String)) {
            throw new LogInputException("analysis.rawLog.ownerMap",
               "log input owner_map values must be strings");
         }
         if (key != null) {
            owners.put(String.valueOf(key), item == null ? "" : String.valueOf(item));
         }
      });
      return owners;
   }

   private static String stringify(Object value, String field) {
      if (value == null) {
         return null;
      }
      if (!(value instanceof String text)) {
         throw new LogInputException("analysis.rawLog.context",
            "log input " + field + " must be a string");
      }
      return text;
   }

   private static List<Map<String, Object>> maps(Object value) {
      if (value == null) {
         return List.of();
      }
      if (!(value instanceof List<?> list)) {
         throw new LogInputException("analysis.rawLog.evidence",
            "log input evidenceRefs must be an array of objects");
      }
      List<Map<String, Object>> values = new ArrayList<>();
      for (Object element : list) {
         if (!(element instanceof Map<?, ?> map)) {
            throw new LogInputException("analysis.rawLog.evidence",
               "log input evidenceRefs must contain objects");
         }
         Map<String, Object> row = new LinkedHashMap<>();
         map.forEach((key, item) -> row.put(String.valueOf(key), item));
         values.add(row);
      }
      return values;
   }
}
