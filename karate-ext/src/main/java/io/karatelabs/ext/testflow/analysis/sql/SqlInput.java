package io.karatelabs.ext.testflow.analysis.sql;

import io.karatelabs.ext.testflow.analysis.AnalysisEnvelope;
import io.karatelabs.ext.testflow.analysis.AnalysisRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Explicit, caller-supplied static SQL-analysis input.
 *
 * <p>The domain inputs are exactly {@code sql, tables, business_scene, data_volume, api_name,
 * symptom, environment, has_explain, explain_result?}; {@code version} and {@code evidenceRefs}
 * belong to the common analysis envelope. SQL/DDL/index/plan text is inert untrusted data. There
 * is deliberately no JDBC, connection, gateway or execution capability here.</p>
 */
public record SqlInput(
   String flowId,
   String sql,
   List<String> tables,
   String businessScene,
   String dataVolume,
   String apiName,
   String symptom,
   String environment,
   String version,
   Boolean hasExplain,
   String explainResult,
   String triggerOrigin,
   String formalFailureRef,
   List<Map<String, Object>> evidenceRefs
) {

   public SqlInput {
      Objects.requireNonNull(sql, "sql");
      if (sql.isBlank()) {
         throw new IllegalArgumentException("sql is required and must not be blank");
      }
      tables = tables == null ? List.of() : List.copyOf(tables);
      Objects.requireNonNull(hasExplain, "hasExplain");
      evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
      if (!AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(triggerOrigin)
         && !AnalysisEnvelope.TRIGGER_USER_SUPPLIED.equals(triggerOrigin)) {
         throw new IllegalArgumentException(
            "sql triggerOrigin must be formal_run or user_supplied, not " + triggerOrigin);
      }
      if (AnalysisEnvelope.TRIGGER_USER_SUPPLIED.equals(triggerOrigin)
         && formalFailureRef != null) {
         throw new IllegalArgumentException(
            "a user-supplied SQL analysis must not claim a formal failure reference");
      }
      if (AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(triggerOrigin)
         && (formalFailureRef == null || formalFailureRef.isBlank())) {
         throw new IllegalArgumentException(
            "a formal_run SQL analysis requires a bound formal failure reference");
      }
   }

   public Map<String, Object> toInputs() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("sql", sql);
      inputs.put("tables", tables);
      put(inputs, "business_scene", businessScene);
      put(inputs, "data_volume", dataVolume);
      put(inputs, "api_name", apiName);
      put(inputs, "symptom", symptom);
      put(inputs, "environment", environment);
      put(inputs, "version", version);
      inputs.put("has_explain", Boolean.TRUE.equals(hasExplain));
      put(inputs, "explain_result", explainResult);
      inputs.put("evidenceRefs", evidenceRefs);
      return inputs;
   }

   public static SqlInput from(AnalysisRequest request) {
      Objects.requireNonNull(request, "request");
      Map<String, Object> inputs = request.inputs();
      Object rawSql = inputs.get("sql");
      if (!(rawSql instanceof String text) || text.isBlank()) {
         throw new SqlInputException("analysis.sql.required",
            "sql is required and must be a non-blank string");
      }
      boolean hasExplain = hasExplain(inputs.get("has_explain"));
      return new SqlInput(request.flowId(), text, tables(inputs.get("tables")),
         string(inputs.get("business_scene"), "business_scene"),
         string(inputs.get("data_volume"), "data_volume"),
         string(inputs.get("api_name"), "api_name"),
         string(inputs.get("symptom"), "symptom"),
         string(inputs.get("environment"), "environment"),
         string(inputs.get("version"), "version"),
         hasExplain, explainResult(inputs.get("explain_result")),
         request.triggerOrigin(), request.formalFailureRef(),
         new ArrayList<>(maps(inputs.get("evidenceRefs"))));
   }

   private static void put(Map<String, Object> inputs, String key, String value) {
      if (value != null && !value.isBlank()) {
         inputs.put(key, value);
      }
   }

   private static String string(Object value, String field) {
      if (value == null) {
         return null;
      }
      if (!(value instanceof String text)) {
         throw new SqlInputException("analysis.sql.input",
            "sql input " + field + " must be a string");
      }
      return text;
   }

   private static boolean hasExplain(Object value) {
      if (!(value instanceof Boolean flag)) {
         throw new SqlInputException("analysis.sql.hasExplain",
            "sql input has_explain is required and must be a boolean");
      }
      return flag;
   }

   private static String explainResult(Object value) {
      if (value == null) {
         return null;
      }
      if (!(value instanceof String text)) {
         throw new SqlInputException("analysis.sql.explainResult",
            "sql input explain_result must be a string");
      }
      return text;
   }

   private static List<String> tables(Object value) {
      if (value == null) {
         return List.of();
      }
      if (value instanceof String text) {
         List<String> tables = new ArrayList<>();
         for (String part : text.split(",")) {
            if (!part.isBlank()) {
               tables.add(part.trim());
            }
         }
         return List.copyOf(tables);
      }
      if (!(value instanceof List<?> list)) {
         throw new SqlInputException("analysis.sql.tables",
            "sql input tables must be an array of strings or a comma-separated string");
      }
      List<String> tables = new ArrayList<>();
      for (Object element : list) {
         if (!(element instanceof String text)) {
            throw new SqlInputException("analysis.sql.tables",
               "sql input tables must contain strings");
         }
         if (!text.isBlank()) {
            tables.add(text.trim());
         }
      }
      return List.copyOf(tables);
   }

   private static List<Map<String, Object>> maps(Object value) {
      if (value == null) {
         return List.of();
      }
      if (!(value instanceof List<?> list)) {
         throw new SqlInputException("analysis.sql.evidence",
            "sql input evidenceRefs must be an array of objects");
      }
      List<Map<String, Object>> values = new ArrayList<>();
      for (Object element : list) {
         if (!(element instanceof Map<?, ?> map)) {
            throw new SqlInputException("analysis.sql.evidence",
               "sql input evidenceRefs must contain objects");
         }
         Map<String, Object> row = new LinkedHashMap<>();
         map.forEach((key, item) -> row.put(String.valueOf(key), item));
         values.add(row);
      }
      return values;
   }
}
