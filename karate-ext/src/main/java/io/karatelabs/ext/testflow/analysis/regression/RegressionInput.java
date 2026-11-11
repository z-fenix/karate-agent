package io.karatelabs.ext.testflow.analysis.regression;

import io.karatelabs.ext.testflow.analysis.AnalysisEnvelope;
import io.karatelabs.ext.testflow.analysis.AnalysisRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Explicit, caller-supplied regression input.
 *
 * <p>At least one concrete change form is required for a substantive analysis: a named direct
 * module, an explicit API path with a change type, or an explicit scenario list. A free-text note
 * alone ("优化支付") never becomes a guessed module; it produces only clarification items. The
 * historical Bug library is inert reference data.</p>
 */
public record RegressionInput(
   String flowId,
   String releaseNote,
   String requirementChange,
   String apiPath,
   String bugFixDescription,
   String changeType,
   List<String> directModules,
   List<String> impactedModules,
   List<RegressionScenario> scenarios,
   List<HistoricalBug> historicalBugs,
   String environment,
   String version,
   String triggerOrigin,
   String formalFailureRef,
   List<Map<String, Object>> evidenceRefs
) {

   public RegressionInput {
      directModules = clean(directModules);
      impactedModules = clean(impactedModules);
      scenarios = scenarios == null ? List.of() : List.copyOf(scenarios);
      historicalBugs = historicalBugs == null ? List.of() : List.copyOf(historicalBugs);
      evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
      if (!AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(triggerOrigin)
         && !AnalysisEnvelope.TRIGGER_USER_SUPPLIED.equals(triggerOrigin)) {
         throw new IllegalArgumentException(
            "regression triggerOrigin must be formal_run or user_supplied, not " + triggerOrigin);
      }
      if (AnalysisEnvelope.TRIGGER_USER_SUPPLIED.equals(triggerOrigin)
         && formalFailureRef != null) {
         throw new IllegalArgumentException(
            "a user-supplied regression analysis must not claim a formal failure reference");
      }
      if (AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(triggerOrigin)
         && (formalFailureRef == null || formalFailureRef.isBlank())) {
         throw new IllegalArgumentException(
            "a formal_run regression analysis requires a bound formal failure reference");
      }
   }

   /** The first explicitly supplied change statement, or an empty string. */
   public String changeSummary() {
      for (String value : new String[] {releaseNote, requirementChange,
            bugFixDescription, apiPath}) {
         if (value != null && !value.isBlank()) {
            return value;
         }
      }
      return "";
   }

   public boolean substantive() {
      return !directModules.isEmpty() || !scenarios.isEmpty()
         || (apiPath != null && !apiPath.isBlank()
            && changeType != null && !changeType.isBlank());
   }

   public Map<String, Object> toInputs() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      put(inputs, "environment", environment);
      put(inputs, "version", version);
      put(inputs, "releaseNote", releaseNote);
      put(inputs, "requirementChange", requirementChange);
      put(inputs, "apiPath", apiPath);
      put(inputs, "bugFixDescription", bugFixDescription);
      put(inputs, "changeType", changeType);
      inputs.put("directModules", directModules);
      inputs.put("impactedModules", impactedModules);
      List<Map<String, Object>> scenarioRows = new ArrayList<>();
      for (RegressionScenario scenario : scenarios) {
         scenarioRows.add(scenario.toMap());
      }
      inputs.put("scenarios", scenarioRows);
      List<Map<String, Object>> bugRows = new ArrayList<>();
      for (HistoricalBug bug : historicalBugs) {
         bugRows.add(bug.toMap());
      }
      inputs.put("historicalBugs", bugRows);
      inputs.put("evidenceRefs", evidenceRefs);
      return inputs;
   }

   public static RegressionInput from(AnalysisRequest request) {
      Objects.requireNonNull(request, "request");
      Map<String, Object> inputs = request.inputs();
      List<RegressionScenario> scenarios = new ArrayList<>();
      for (Map<String, Object> row : maps(inputs.get("scenarios"))) {
         scenarios.add(RegressionScenario.fromMap(row));
      }
      List<HistoricalBug> bugs = new ArrayList<>();
      for (Map<String, Object> row : maps(inputs.get("historicalBugs"))) {
         bugs.add(HistoricalBug.fromMap(row));
      }
      return new RegressionInput(request.flowId(),
         string(inputs.get("releaseNote")), string(inputs.get("requirementChange")),
         first(string(inputs.get("apiPath")), string(inputs.get("apiChange"))),
         first(string(inputs.get("bugFixDescription")), string(inputs.get("bugFix"))),
         string(inputs.get("changeType")), strings(inputs.get("directModules")),
         strings(inputs.get("impactedModules")), scenarios, bugs,
         string(inputs.get("environment")), string(inputs.get("version")),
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

   private static List<String> clean(List<String> values) {
      if (values == null) {
         return List.of();
      }
      List<String> result = new ArrayList<>();
      for (String value : values) {
         if (value != null && !value.isBlank()) {
            result.add(value);
         }
      }
      return List.copyOf(result);
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static List<String> strings(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<String> values = new ArrayList<>();
      for (Object element : list) {
         if (element instanceof String text && !text.isBlank()) {
            values.add(text);
         }
      }
      return values;
   }

   private static List<Map<String, Object>> maps(Object value) {
      if (value == null) {
         return List.of();
      }
      if (!(value instanceof List<?> list)) {
         throw new IllegalArgumentException("regression input must be an array");
      }
      List<Map<String, Object>> values = new ArrayList<>();
      for (Object element : list) {
         if (!(element instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("regression input array must contain objects");
         }
         Map<String, Object> row = new LinkedHashMap<>();
         map.forEach((key, item) -> row.put(String.valueOf(key), item));
         values.add(row);
      }
      return values;
   }
}
