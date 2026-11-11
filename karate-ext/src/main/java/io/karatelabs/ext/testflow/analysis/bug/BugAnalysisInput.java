package io.karatelabs.ext.testflow.analysis.bug;

import io.karatelabs.ext.testflow.analysis.AnalysisEnvelope;
import io.karatelabs.ext.testflow.analysis.AnalysisRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Explicit caller-supplied Bug-analysis input (§9.10.3).
 *
 * <p>Required items are title, environment (with the relevant version/build), reproduction
 * steps, actual result and expected result. API/log/screenshot/trace evidence is supplementary.
 * A missing required item is representable so the workflow can extract supplied facts and
 * clarifications without producing a complete ten-section report or a Bug draft. Business
 * expectation is optional; when it contradicts the expected result it forces a clarification.
 * All values are untrusted inert data.</p>
 */
public record BugAnalysisInput(
   String flowId,
   String title,
   String environment,
   String version,
   List<String> reproductionSteps,
   String actualResult,
   String expectedResult,
   String businessExpectation,
   List<String> observations,
   List<String> symptomTags,
   List<String> modules,
   String logEvidence,
   String apiEvidence,
   String sqlEvidence,
   String traceId,
   String logSignature,
   List<String> evidenceGaps,
   List<HistoricalBug> historicalBugs,
   String triggerOrigin,
   String formalFailureRef,
   List<Map<String, Object>> evidenceRefs,
   Boolean businessExpectationContradicts
) {

   /** Historical-risk values are a distinct reference vocabulary, never current risk. */
   public static final List<String> HISTORICAL_RISKS = List.of(
      "historical-critical", "historical-high", "historical-medium", "historical-low",
      "unknown");

   private static final List<String> NEGATION_PREFIXES = List.of(
      "不应", "不需要", "无需", "不必", "不能", "禁止", "不得", "不是", "不会",
      "not", "should not", "must not", "no need");

   /** Backwards-compatible constructor without the explicit contradiction flag. */
   public BugAnalysisInput(String flowId, String title, String environment, String version,
                           List<String> reproductionSteps, String actualResult,
                           String expectedResult, String businessExpectation,
                           List<String> observations, List<String> symptomTags,
                           List<String> modules, String logEvidence, String apiEvidence,
                           String sqlEvidence, String traceId, String logSignature,
                           List<String> evidenceGaps, List<HistoricalBug> historicalBugs,
                           String triggerOrigin, String formalFailureRef,
                           List<Map<String, Object>> evidenceRefs) {
      this(flowId, title, environment, version, reproductionSteps, actualResult, expectedResult,
         businessExpectation, observations, symptomTags, modules, logEvidence, apiEvidence,
         sqlEvidence, traceId, logSignature, evidenceGaps, historicalBugs, triggerOrigin,
         formalFailureRef, evidenceRefs, null);
   }

   public BugAnalysisInput {
      reproductionSteps = copy(reproductionSteps);
      observations = copy(observations);
      symptomTags = copy(symptomTags);
      modules = copy(modules);
      evidenceGaps = copy(evidenceGaps);
      List<HistoricalBug> bugs = new ArrayList<>(
         historicalBugs == null ? List.of() : historicalBugs);
      for (HistoricalBug bug : bugs) {
         Objects.requireNonNull(bug, "historicalBugs must not contain null values");
      }
      historicalBugs = List.copyOf(bugs);
      List<Map<String, Object>> refs = new ArrayList<>();
      if (evidenceRefs != null) {
         for (Map<String, Object> value : evidenceRefs) {
            Objects.requireNonNull(value, "evidenceRefs must not contain null values");
            refs.add(new LinkedHashMap<>(value));
         }
      }
      evidenceRefs = List.copyOf(refs);
      if (!AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(triggerOrigin)
         && !AnalysisEnvelope.TRIGGER_USER_SUPPLIED.equals(triggerOrigin)) {
         throw new IllegalArgumentException(
            "bug triggerOrigin must be formal_run or user_supplied, not " + triggerOrigin);
      }
      if (AnalysisEnvelope.TRIGGER_USER_SUPPLIED.equals(triggerOrigin)
         && formalFailureRef != null) {
         throw new IllegalArgumentException(
            "a user-supplied bug analysis must not claim a formal failure reference");
      }
      if (AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(triggerOrigin)
         && (formalFailureRef == null || formalFailureRef.isBlank())) {
         throw new IllegalArgumentException(
            "a formal_run bug analysis requires a bound formal failure reference");
      }
      for (String gap : evidenceGaps) {
         if (gap == null || gap.isBlank()) {
            throw new BugInputException("analysis.bug.evidenceGaps",
               "evidence_gaps must not contain blank values");
         }
      }
      for (HistoricalBug bug : historicalBugs) {
         if (bug.bugId() == null || bug.bugId().isBlank()) {
            throw new BugInputException("analysis.bug.historicalBugs",
               "historical_bugs entries require a nonblank bugId");
         }
         for (String tag : bug.symptomTags()) {
            if (tag == null || tag.isBlank()) {
               throw new BugInputException("analysis.bug.historicalBugs",
                  "historical_bugs symptomTags must not contain blank values");
            }
         }
         for (String module : bug.modules()) {
            if (module == null || module.isBlank()) {
               throw new BugInputException("analysis.bug.historicalBugs",
                  "historical_bugs modules must not contain blank values");
            }
         }
         if (bug.risk() != null && !HISTORICAL_RISKS.contains(bug.risk())) {
            throw new BugInputException("analysis.bug.historicalRisk",
               "historical risk must be one of " + HISTORICAL_RISKS);
         }
      }
   }

   public BugObservation observation() {
      return new BugObservation(title, symptomTags, modules, logSignature);
   }

   /** Required input names that are missing or blank, in deterministic order. */
   public List<String> missingRequiredInputs() {
      List<String> missing = new ArrayList<>();
      if (blank(title)) {
         missing.add("title");
      }
      if (blank(environment)) {
         missing.add("environment");
      }
      if (blank(version)) {
         missing.add("version");
      }
      if (nonBlank(reproductionSteps).isEmpty()) {
         missing.add("reproduction_steps");
      }
      if (blank(actualResult)) {
         missing.add("actual_result");
      }
      if (blank(expectedResult)) {
         missing.add("expected_result");
      }
      return List.copyOf(missing);
   }

   public boolean requiredInputsPresent() {
      return missingRequiredInputs().isEmpty();
   }

   /**
    * True when the supplied business expectation contradicts the expected result.
    *
    * <p>The optional caller flag is authoritative: {@code true} declares a contradiction and
    * {@code false} declares none, even when the wording differs. When the flag is absent, only an
    * unambiguous exact negation of the whole expected result downgrades the analysis; unrelated
    * negation/opposite words inside otherwise compatible wording stay complete with a supporting
    * note.</p>
    */
   public boolean contradictoryBusinessExpectation() {
      if (blank(businessExpectation) || blank(expectedResult)) {
         return false;
      }
      if (Boolean.TRUE.equals(businessExpectationContradicts)) {
         return true;
      }
      if (Boolean.FALSE.equals(businessExpectationContradicts)) {
         return false;
      }
      return exactNegatedExpected(businessExpectation, expectedResult);
   }

   /**
    * True when the supplied business expectation is non-verbatim but not an explicit
    * contradiction. It remains complete and gets a non-blocking supporting clarification.
    */
   public boolean businessExpectationParaphrase() {
      return !blank(businessExpectation) && !blank(expectedResult)
         && !contradictoryBusinessExpectation()
         && !normalize(businessExpectation).equals(normalize(expectedResult));
   }

   /**
    * Only a whole-result exact negation counts without a caller flag. A negation word inside an
    * unrelated clause (for example "无需人工干预") must not downgrade a compatible expectation.
    */
   private static boolean exactNegatedExpected(String business, String expected) {
      String left = normalize(business);
      String right = normalize(expected);
      for (String prefix : NEGATION_PREFIXES) {
         String normalizedPrefix = normalize(prefix);
         if (left.startsWith(normalizedPrefix)
            && left.substring(normalizedPrefix.length()).trim().equals(right)) {
            return true;
         }
         if (right.startsWith(normalizedPrefix)
            && right.substring(normalizedPrefix.length()).trim().equals(left)) {
            return true;
         }
      }
      return false;
   }

   public Map<String, Object> toInputs() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      put(inputs, "title", title);
      put(inputs, "environment", environment);
      put(inputs, "version", version);
      inputs.put("reproduction_steps", reproductionSteps);
      put(inputs, "actual_result", actualResult);
      put(inputs, "expected_result", expectedResult);
      put(inputs, "business_expectation", businessExpectation);
      inputs.put("observations", observations);
      inputs.put("symptom_tags", symptomTags);
      inputs.put("modules", modules);
      put(inputs, "log_evidence", logEvidence);
      put(inputs, "api_evidence", apiEvidence);
      put(inputs, "sql_evidence", sqlEvidence);
      put(inputs, "trace_id", traceId);
      put(inputs, "log_signature", logSignature);
      inputs.put("evidence_gaps", evidenceGaps);
      inputs.put("historical_bugs", historicalBugMaps());
      inputs.put("evidenceRefs", evidenceRefs);
      if (businessExpectationContradicts != null) {
         inputs.put("business_expectation_contradicts", businessExpectationContradicts);
      }
      return inputs;
   }

   public static BugAnalysisInput from(AnalysisRequest request) {
      Objects.requireNonNull(request, "request");
      Map<String, Object> inputs = request.inputs();
      String title = stringify(inputs, "title", "title");
      String environment = stringify(inputs, "environment", "environment");
      String version = stringify(inputs, "version", "version");
      List<String> reproduction = strings(inputs, "reproduction_steps",
         "reproductionSteps", "reproduction");
      String actual = stringify(inputs, "actual_result", "actualResult", "actual");
      String expected = stringify(inputs, "expected_result", "expectedResult", "expected");
      String business = stringify(inputs, "business_expectation", "businessExpectation");
      List<String> observations = strings(inputs, "observations");
      List<String> tags = strings(inputs, "symptom_tags", "symptomTags", "tags");
      List<String> modules = strings(inputs, "modules", "impacted_modules", "impactedModules");
      String log = stringify(inputs, "log_evidence", "logEvidence", "raw_log", "rawLog");
      String api = stringify(inputs, "api_evidence", "apiEvidence");
      String sql = stringify(inputs, "sql_evidence", "sqlEvidence");
      String trace = stringify(inputs, "trace_id", "traceId");
      String signature = stringify(inputs, "log_signature", "logSignature");
      List<String> gaps = evidenceGaps(inputs);
      return new BugAnalysisInput(request.flowId(), title, environment, version, reproduction,
         actual, expected, business, observations, tags, modules, log, api, sql, trace,
         signature, gaps, historicalBugs(inputs.get("historical_bugs") == null
            ? inputs.get("historicalBugs") : inputs.get("historical_bugs")),
         request.triggerOrigin(), request.formalFailureRef(),
         maps(inputs.get("evidenceRefs")), bool(inputs, "business_expectation_contradicts",
            "businessExpectationContradicts"));
   }

   private static List<String> evidenceGaps(Map<String, Object> inputs) {
      Object raw = inputs.containsKey("evidence_gaps") && inputs.get("evidence_gaps") != null
         ? inputs.get("evidence_gaps") : inputs.get("evidenceGaps");
      if (raw instanceof String text && text.isBlank()) {
         throw new BugInputException("analysis.bug.evidenceGaps",
            "evidence_gaps must not be a blank scalar");
      }
      List<String> gaps;
      try {
         gaps = strings(inputs, "evidence_gaps", "evidenceGaps");
      } catch (IllegalArgumentException e) {
         throw new BugInputException("analysis.bug.evidenceGaps",
            "evidence_gaps must be an array of nonblank strings");
      }
      for (String gap : gaps) {
         if (gap == null || gap.isBlank()) {
            throw new BugInputException("analysis.bug.evidenceGaps",
               "evidence_gaps must not contain blank values");
         }
      }
      return gaps;
   }

   private List<Map<String, Object>> historicalBugMaps() {
      List<Map<String, Object>> values = new ArrayList<>();
      for (HistoricalBug bug : historicalBugs) {
         values.add(bug.toMap());
      }
      return values;
   }

   private static List<HistoricalBug> historicalBugs(Object value) {
      if (value == null) {
         return List.of();
      }
      if (!(value instanceof List<?> list)) {
         throw new BugInputException("analysis.bug.historicalBugs",
            "historical_bugs must be an array of objects");
      }
      List<HistoricalBug> bugs = new ArrayList<>();
      for (Object element : list) {
         if (!(element instanceof Map<?, ?> map)) {
            throw new BugInputException("analysis.bug.historicalBugs",
               "historical_bugs must contain objects");
         }
         Map<String, Object> row = new LinkedHashMap<>();
         map.forEach((key, item) -> row.put(String.valueOf(key), item));
         String bugId = optionalText(row, "analysis.bug.historicalBugs",
            "bugId", "bug_id");
         if (bugId == null || bugId.isBlank()) {
            throw new BugInputException("analysis.bug.historicalBugs",
               "historical_bugs entries require a nonblank bugId");
         }
         List<String> tags;
         List<String> modules;
         try {
            tags = stringList(row.get("symptomTags"), row.get("symptom_tags"));
            modules = stringList(row.get("modules"));
         } catch (IllegalArgumentException e) {
            throw new BugInputException("analysis.bug.historicalBugs",
               "historical_bugs tags/modules must be arrays of nonblank strings");
         }
         if (tags.stream().anyMatch(BugAnalysisInput::blank)
            || modules.stream().anyMatch(BugAnalysisInput::blank)) {
            throw new BugInputException("analysis.bug.historicalBugs",
               "historical_bugs tags/modules must not contain blank values");
         }
         String title = optionalText(row, "analysis.bug.historicalBugs", "title");
         String rootCause = optionalText(row, "analysis.bug.historicalBugs",
            "rootCause", "root_cause");
         String logSignature = optionalText(row, "analysis.bug.historicalBugs",
            "logSignature", "log_signature");
         String risk = optionalText(row, "analysis.bug.historicalRisk", "risk");
         if (risk != null && risk.isBlank()) {
            risk = null;
         }
         if (risk != null && !HISTORICAL_RISKS.contains(risk)) {
            throw new BugInputException("analysis.bug.historicalRisk",
               "historical risk must be one of " + HISTORICAL_RISKS);
         }
         bugs.add(new HistoricalBug(bugId, title, tags, modules, logSignature, rootCause,
            risk));
      }
      return List.copyOf(bugs);
   }

   /** Reads an optional string; an absent/null field stays null, a wrong type is blocked. */
   private static String optionalText(Map<String, Object> row, String code, String... keys) {
      for (String key : keys) {
         if (row.containsKey(key) && row.get(key) != null) {
            Object value = row.get(key);
            if (!(value instanceof String text)) {
               throw new BugInputException(code,
                  "historical_bugs " + key + " must be a string");
            }
            return text;
         }
      }
      return null;
   }

   private static List<Map<String, Object>> maps(Object value) {
      if (value == null) {
         return List.of();
      }
      if (!(value instanceof List<?> list)) {
         throw new IllegalArgumentException("bug input evidenceRefs must be an array");
      }
      List<Map<String, Object>> values = new ArrayList<>();
      for (Object element : list) {
         if (!(element instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("bug input evidenceRefs must contain objects");
         }
         Map<String, Object> row = new LinkedHashMap<>();
         map.forEach((key, item) -> row.put(String.valueOf(key), item));
         values.add(row);
      }
      return List.copyOf(values);
   }

   private static void put(Map<String, Object> inputs, String key, String value) {
      if (value != null) {
         inputs.put(key, value);
      }
   }

   private static Boolean bool(Map<String, Object> inputs, String... keys) {
      for (String key : keys) {
         if (inputs.containsKey(key) && inputs.get(key) != null) {
            Object value = inputs.get(key);
            if (!(value instanceof Boolean flag)) {
               throw new IllegalArgumentException("bug input " + key + " must be a boolean");
            }
            return flag;
         }
      }
      return null;
   }

   private static String stringify(Map<String, Object> inputs, String... keys) {
      for (String key : keys) {
         if (inputs.containsKey(key) && inputs.get(key) != null) {
            Object value = inputs.get(key);
            if (!(value instanceof String text)) {
               throw new IllegalArgumentException("bug input " + key + " must be a string");
            }
            return text;
         }
      }
      return null;
   }

   private static List<String> strings(Map<String, Object> inputs, String... keys) {
      for (String key : keys) {
         if (inputs.containsKey(key) && inputs.get(key) != null) {
            return stringList(inputs.get(key));
         }
      }
      return List.of();
   }

   private static List<String> stringList(Object... values) {
      for (Object value : values) {
         if (value == null) {
            continue;
         }
         if (value instanceof String text) {
            List<String> result = new ArrayList<>();
            for (String line : text.split("\\R")) {
               if (!line.isBlank()) {
                  result.add(line.trim());
               }
            }
            return List.copyOf(result);
         }
         if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("bug input list must be an array");
         }
         List<String> result = new ArrayList<>();
         for (Object element : list) {
            if (!(element instanceof String text)) {
               throw new IllegalArgumentException("bug input list must contain strings");
            }
            result.add(text);
         }
         return List.copyOf(result);
      }
      return List.of();
   }

   private static List<String> copy(List<String> values) {
      return values == null ? List.of() : List.copyOf(values);
   }

   private static List<String> nonBlank(List<String> values) {
      List<String> result = new ArrayList<>();
      for (String value : values) {
         if (!blank(value)) {
            result.add(value);
         }
      }
      return result;
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }

   private static String normalize(String value) {
      return value == null ? "" : value.trim().replaceAll("\\s+", " ")
         .toLowerCase(java.util.Locale.ROOT);
   }
}
