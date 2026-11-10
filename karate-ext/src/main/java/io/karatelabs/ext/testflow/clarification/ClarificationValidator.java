package io.karatelabs.ext.testflow.clarification;

import io.karatelabs.ext.testflow.design.DesignEvidence;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Contract-specific validator for the fixed clarification report.
 *
 * <p>This is deliberately not a claim of a general Draft-07 engine. The shipped JSON schema
 * documents the contract for external consumers; the cross-field invariants live here because
 * they cannot be expressed cleanly (or at all) in the structural schema. The validator never
 * mutates its input, so a raw product answer survives validation byte-for-byte.</p>
 */
public final class ClarificationValidator {

   public static final List<String> TOP_LEVEL_KEYS = List.of(
      "report_meta",
      "admission",
      "requirement_understanding",
      "confirmed_items",
      "excluded_items",
      "questions"
   );

   public static final String BLOCKING = "⛔ BLOCKING";
   public static final String NON_BLOCKING = "非阻断";
   public static final Set<String> PRIORITIES = Set.of("P0", "P1", "P2");
   public static final Set<String> ADMISSIONS = Set.of(
      "可开测", "有条件开测", "不建议开测", "不可开测");
   public static final Set<String> RESOLUTION_STATUSES = Set.of("open", "answered", "confirmed");

   private static final Set<String> REPORT_META_KEYS = Set.of(
      "requirement_name", "source_name", "generated_at");
   private static final Set<String> ADMISSION_KEYS = Set.of(
      "result", "can_generate_test_cases", "has_p0_blocking", "largest_risk");
   private static final Set<String> UNDERSTANDING_KEYS = Set.of(
      "business_goal", "roles", "entry_path", "operation_object", "main_flow",
      "success_result", "failure_result");
   private static final Set<String> UNDERSTANDING_ALLOWED = Set.of(
      "business_goal", "roles", "entry_path", "operation_object", "main_flow",
      "success_result", "failure_result", "design_evidence");
   private static final Set<String> CONFIRMED_KEYS = Set.of(
      "id", "content", "source", "scope", "note");
   private static final Set<String> EXCLUDED_KEYS = Set.of(
      "id", "content", "reason", "follow_up");
   private static final Set<String> QUESTION_KEYS = Set.of(
      "id", "category", "question", "impact_scope", "priority", "blocking_status",
      "product_answer", "note");
   private static final Set<String> QUESTION_ALLOWED = Set.of(
      "id", "category", "question", "impact_scope", "priority", "blocking_status",
      "product_answer", "note", "resolution");
   private static final Set<String> RESOLUTION_KEYS = Set.of("status", "basis", "actor");

   private static final Pattern QUESTION_ID = Pattern.compile("^Q\\d{3}$");
   private static final Pattern CONFIRMED_ID = Pattern.compile("^C\\d{3}$");
   private static final Pattern EXCLUDED_ID = Pattern.compile("^N\\d{3}$");
   private static final Pattern PLACEHOLDER = Pattern.compile(
      "^(请确认|规则不清|需要补充|待确认|麻烦确认|请补充)$");
   private static final Set<String> BLOCKING_RESULTS = Set.of("不建议开测", "不可开测");
   private static final Set<String> GENERATING_RESULTS = Set.of("可开测", "有条件开测");

   public List<ClarificationIssue> validate(Map<String, Object> report) {
      List<ClarificationIssue> issues = new ArrayList<>();
      if (report == null) {
         issues.add(ClarificationIssue.of("contract.type", "clarification report must be an object"));
         return List.copyOf(issues);
      }
      if (!report.keySet().equals(new LinkedHashSet<>(TOP_LEVEL_KEYS))) {
         issues.add(ClarificationIssue.at("contract.top-level-keys", "$",
            "top-level keys must be exactly " + TOP_LEVEL_KEYS + " but were " + report.keySet()));
      }

      validateReportMeta(report.get("report_meta"), issues);
      validateAdmission(report.get("admission"), issues);
      validateUnderstanding(report.get("requirement_understanding"), issues);
      validateConfirmedItems(report.get("confirmed_items"), issues);
      validateExcludedItems(report.get("excluded_items"), issues);
      validateQuestions(report.get("questions"), issues);
      validateCrossFields(report, issues);
      return List.copyOf(issues);
   }

   private void validateReportMeta(Object value, List<ClarificationIssue> issues) {
      Map<String, Object> map = object(value, "$.report_meta", issues);
      if (map == null) {
         return;
      }
      keys(map, REPORT_META_KEYS, REPORT_META_KEYS, "$.report_meta", issues);
      for (String key : REPORT_META_KEYS) {
         requiredNonBlankString(map, key, "$.report_meta." + key, issues);
      }
   }

   private void validateAdmission(Object value, List<ClarificationIssue> issues) {
      Map<String, Object> map = object(value, "$.admission", issues);
      if (map == null) {
         return;
      }
      keys(map, ADMISSION_KEYS, ADMISSION_KEYS, "$.admission", issues);
      Object result = map.get("result");
      if (!(result instanceof String text) || !ADMISSIONS.contains(text)) {
         issues.add(ClarificationIssue.at("contract.value", "$.admission.result",
            "admission result must be one of " + ADMISSIONS));
      }
      requiredBoolean(map, "can_generate_test_cases", "$.admission.can_generate_test_cases", issues);
      requiredBoolean(map, "has_p0_blocking", "$.admission.has_p0_blocking", issues);
      requiredNonBlankString(map, "largest_risk", "$.admission.largest_risk", issues);
   }

   private void validateUnderstanding(Object value, List<ClarificationIssue> issues) {
      Map<String, Object> map = object(value, "$.requirement_understanding", issues);
      if (map == null) {
         return;
      }
      keys(map, UNDERSTANDING_KEYS, UNDERSTANDING_ALLOWED, "$.requirement_understanding",
         issues);
      for (String key : UNDERSTANDING_KEYS) {
         requiredString(map, key, "$.requirement_understanding." + key, issues);
      }
      validateDesignEvidence(map.get("design_evidence"),
         "$.requirement_understanding.design_evidence", issues);
   }

   /**
    * The optional pre-R structured evidence is untrusted candidate data; it becomes authoritative
    * only through the external R approval. When present it must still satisfy the complete
    * structured-evidence contract, because an empty or partial payload must not become a later
    * coverage bypass.
    */
   private void validateDesignEvidence(Object value, String path, List<ClarificationIssue> issues) {
      if (value == null) {
         return;
      }
      if (!(value instanceof Map<?, ?> map)) {
         issues.add(ClarificationIssue.at("contract.type", path, "expected a JSON object"));
         return;
      }
      for (String error : DesignEvidence.validateMap(cast(map))) {
         issues.add(ClarificationIssue.at("contract.design-evidence", path, error));
      }
   }

   private void validateConfirmedItems(Object value, List<ClarificationIssue> issues) {
      List<Object> items = array(value, "$.confirmed_items", issues);
      if (items == null) {
         return;
      }
      List<String> ids = new ArrayList<>();
      for (int index = 0; index < items.size(); index++) {
         String path = "$.confirmed_items[" + index + "]";
         Map<String, Object> item = object(items.get(index), path, issues);
         if (item == null) {
            continue;
         }
         keys(item, CONFIRMED_KEYS, CONFIRMED_KEYS, path, issues);
         ids.add(string(item.get("id"), path + ".id", issues));
         for (String key : CONFIRMED_KEYS) {
            if (!"id".equals(key)) {
               requiredString(item, key, path + "." + key, issues);
            }
         }
         String id = asString(item.get("id"));
         if (id != null && !CONFIRMED_ID.matcher(id).matches()) {
            issues.add(ClarificationIssue.at("id.format", path + ".id",
               "confirmed item id must match C\\d{3}: " + id));
         }
      }
      continuousIds(ids, "C", "$.confirmed_items", issues);
   }

   private void validateExcludedItems(Object value, List<ClarificationIssue> issues) {
      List<Object> items = array(value, "$.excluded_items", issues);
      if (items == null) {
         return;
      }
      List<String> ids = new ArrayList<>();
      for (int index = 0; index < items.size(); index++) {
         String path = "$.excluded_items[" + index + "]";
         Map<String, Object> item = object(items.get(index), path, issues);
         if (item == null) {
            continue;
         }
         keys(item, EXCLUDED_KEYS, EXCLUDED_KEYS, path, issues);
         ids.add(string(item.get("id"), path + ".id", issues));
         for (String key : EXCLUDED_KEYS) {
            if (!"id".equals(key)) {
               requiredString(item, key, path + "." + key, issues);
            }
         }
         String id = asString(item.get("id"));
         if (id != null && !EXCLUDED_ID.matcher(id).matches()) {
            issues.add(ClarificationIssue.at("id.format", path + ".id",
               "excluded item id must match N\\d{3}: " + id));
         }
      }
      continuousIds(ids, "N", "$.excluded_items", issues);
   }

   private void validateQuestions(Object value, List<ClarificationIssue> issues) {
      List<Object> items = array(value, "$.questions", issues);
      if (items == null) {
         return;
      }
      List<String> ids = new ArrayList<>();
      for (int index = 0; index < items.size(); index++) {
         String path = "$.questions[" + index + "]";
         Map<String, Object> item = object(items.get(index), path, issues);
         if (item == null) {
            continue;
         }
         keys(item, QUESTION_KEYS, QUESTION_ALLOWED, path, issues);
         ids.add(string(item.get("id"), path + ".id", issues));
         String id = asString(item.get("id"));
         if (id != null && !QUESTION_ID.matcher(id).matches()) {
            issues.add(ClarificationIssue.at("id.format", path + ".id",
               "question id must match Q\\d{3}: " + id));
         }
         requiredNonBlankString(item, "category", path + ".category", issues);
         String question = requiredString(item, "question", path + ".question", issues);
         if (question != null && question.trim().length() < 4) {
            issues.add(ClarificationIssue.at("contract.value", path + ".question",
               "a product question must be a concrete sentence (minLength 4)"));
         }
         if (question != null && PLACEHOLDER.matcher(question.trim()).matches()) {
            issues.add(ClarificationIssue.at("question.placeholder", path + ".question",
               "a product question must not be a placeholder such as '" + question.trim() + "'"));
         }
         requiredString(item, "impact_scope", path + ".impact_scope", issues);
         String priority = requiredString(item, "priority", path + ".priority", issues);
         if (priority != null && !PRIORITIES.contains(priority)) {
            issues.add(ClarificationIssue.at("question.priority", path + ".priority",
               "priority must be one of " + PRIORITIES + ": " + priority));
         }
         String blocking = requiredString(item, "blocking_status", path + ".blocking_status", issues);
         if (blocking != null && !BLOCKING.equals(blocking) && !NON_BLOCKING.equals(blocking)) {
            issues.add(ClarificationIssue.at("question.blocking-status", path + ".blocking_status",
               "blocking_status must be '" + BLOCKING + "' or '" + NON_BLOCKING + "': " + blocking));
         }
         requiredString(item, "product_answer", path + ".product_answer", issues);
         requiredString(item, "note", path + ".note", issues);
         Object resolution = item.get("resolution");
         if (resolution != null) {
            validateResolution(resolution, path + ".resolution", issues);
         }
      }
      continuousIds(ids, "Q", "$.questions", issues);
   }

   private void validateResolution(Object value, String path, List<ClarificationIssue> issues) {
      Map<String, Object> map = object(value, path, issues);
      if (map == null) {
         return;
      }
      keys(map, Set.of("status"), RESOLUTION_KEYS, path, issues);
      String status = requiredNonBlankString(map, "status", path + ".status", issues);
      if (status != null && !RESOLUTION_STATUSES.contains(status)) {
         issues.add(ClarificationIssue.at("resolution.status", path + ".status",
            "resolution status must be one of " + RESOLUTION_STATUSES + ": " + status));
      }
      optionalString(map, "basis", path + ".basis", issues);
      optionalString(map, "actor", path + ".actor", issues);
   }

   private void validateCrossFields(Map<String, Object> report, List<ClarificationIssue> issues) {
      boolean p0Blocking = false;
      if (report.get("questions") instanceof List<?> questions) {
         for (int index = 0; index < questions.size(); index++) {
            if (!(questions.get(index) instanceof Map<?, ?> raw)) {
               continue;
            }
            Map<String, Object> question = cast(raw);
            String path = "$.questions[" + index + "]";
            String priority = asString(question.get("priority"));
            String blocking = asString(question.get("blocking_status"));
            Map<String, Object> resolution = asMap(question.get("resolution"));
            String status = resolution == null ? "open" : asString(resolution.get("status"));
            boolean confirmed = "confirmed".equals(status);
            boolean p0 = "P0".equals(priority);
            String answer = asString(question.get("product_answer"));
            String basis = resolution == null ? null : asString(resolution.get("basis"));
            String actor = resolution == null ? null : asString(resolution.get("actor"));

            if (confirmed) {
               boolean answerPresent = nonBlank(answer);
               boolean basisPresent = nonBlank(basis);
               boolean actorPresent = nonBlank(actor);
               if (!answerPresent) {
                  issues.add(ClarificationIssue.at("resolution.answer.required", path + ".product_answer",
                     "a confirmed question must preserve a non-empty raw product_answer"));
               }
               if (!basisPresent) {
                  issues.add(ClarificationIssue.at("resolution.basis.required", path + ".resolution.basis",
                     "a confirmed question must record a non-empty confirmation basis"));
               }
               if (!actorPresent) {
                  issues.add(ClarificationIssue.at("resolution.actor.required", path + ".resolution.actor",
                     "a confirmed question must record the external actor; Task 5 enforces its trust"));
               }
               if (p0 && !(answerPresent && basisPresent && actorPresent)) {
                  p0Blocking = true;
                  issues.add(ClarificationIssue.at("p0.confirmation.required", path,
                     "an unresolved P0 closes only with a non-empty product_answer, "
                        + "resolution.status=confirmed and a non-empty basis/actor"));
               }
               if (p0 && (answerPresent && basisPresent && actorPresent)
                  && !NON_BLOCKING.equals(blocking)) {
                  issues.add(ClarificationIssue.at("question.blocking-status", path + ".blocking_status",
                     "a confirmed historical P0 must be marked '" + NON_BLOCKING + "'"));
               }
               if (!p0 && !NON_BLOCKING.equals(blocking)) {
                  issues.add(ClarificationIssue.at("question.blocking-status", path + ".blocking_status",
                     "P1/P2 questions are never blocking"));
               }
            } else if (p0) {
               p0Blocking = true;
               issues.add(ClarificationIssue.at("p0.confirmation.required", path,
                  "an unresolved P0 closes only with answer + confirmed + basis; status was "
                     + (status == null ? "open" : status)));
               if (!BLOCKING.equals(blocking)) {
                  issues.add(ClarificationIssue.at("p0.blocking-status.required", path + ".blocking_status",
                     "an unresolved P0 must display the fixed literal '" + BLOCKING + "'"));
               }
            } else if (!NON_BLOCKING.equals(blocking)) {
               issues.add(ClarificationIssue.at("question.blocking-status", path + ".blocking_status",
                  "P1/P2 questions are never blocking"));
            }
         }
      }

      Map<String, Object> admission = asMap(report.get("admission"));
      if (admission == null) {
         return;
      }
      Boolean hasP0 = asBoolean(admission.get("has_p0_blocking"));
      Boolean canGenerate = asBoolean(admission.get("can_generate_test_cases"));
      String result = asString(admission.get("result"));
      if (p0Blocking) {
         if (!Boolean.TRUE.equals(hasP0)) {
            issues.add(ClarificationIssue.at("admission.has-p0-blocking.inconsistent",
               "$.admission.has_p0_blocking",
               "has_p0_blocking must be true while any P0 is unresolved"));
         }
         if (!Boolean.FALSE.equals(canGenerate)) {
            issues.add(ClarificationIssue.at("admission.can-generate.inconsistent",
               "$.admission.can_generate_test_cases",
               "can_generate_test_cases must be false while any P0 is unresolved"));
         }
         if (result != null && !BLOCKING_RESULTS.contains(result)) {
            issues.add(ClarificationIssue.at("admission.result.inconsistent", "$.admission.result",
               "an unresolved P0 requires admission result 不建议开测 or 不可开测, not " + result));
         }
      } else {
         if (Boolean.TRUE.equals(hasP0)) {
            issues.add(ClarificationIssue.at("admission.has-p0-blocking.inconsistent",
               "$.admission.has_p0_blocking",
               "has_p0_blocking must be false when every P0 is confirmed"));
         }
         if (canGenerate != null && result != null
            && Boolean.TRUE.equals(canGenerate) != GENERATING_RESULTS.contains(result)) {
            issues.add(ClarificationIssue.at("admission.can-generate.inconsistent",
               "$.admission.can_generate_test_cases",
               "can_generate_test_cases must be true exactly for 可开测/有条件开测 and false "
                  + "for 不建议开测/不可开测; result=" + result + ", can_generate_test_cases="
                  + canGenerate));
         }
      }
   }

   private void continuousIds(List<String> ids, String prefix, String path,
                              List<ClarificationIssue> issues) {
      Set<String> seen = new LinkedHashSet<>();
      for (int index = 0; index < ids.size(); index++) {
         String id = ids.get(index);
         if (id == null) {
            continue;
         }
         String expected = String.format(Locale.ROOT, "%s%03d", prefix, index + 1);
         if (!seen.add(id)) {
            issues.add(ClarificationIssue.at("id.non-continuous", path + "[" + index + "].id",
               "duplicate " + prefix + " id: " + id));
         } else if (!id.equals(expected)) {
            issues.add(ClarificationIssue.at("id.non-continuous", path + "[" + index + "].id",
               "ids must be continuous and ordered: expected " + expected + " but found " + id));
         }
      }
   }

   private Map<String, Object> object(Object value, String path, List<ClarificationIssue> issues) {
      if (!(value instanceof Map<?, ?> map)) {
         issues.add(ClarificationIssue.at("contract.type", path, "expected a JSON object"));
         return null;
      }
      return cast(map);
   }

   private List<Object> array(Object value, String path, List<ClarificationIssue> issues) {
      if (!(value instanceof List<?> list)) {
         issues.add(ClarificationIssue.at("contract.type", path, "expected a JSON array"));
         return null;
      }
      return new ArrayList<>(list);
   }

   private void keys(Map<String, Object> map, Set<String> required, Set<String> allowed,
                     String path, List<ClarificationIssue> issues) {
      for (String key : required) {
         if (!map.containsKey(key)) {
            issues.add(ClarificationIssue.at("contract.required", path + "." + key,
               "required property is missing: " + key));
         }
      }
      for (String key : map.keySet()) {
         if (!allowed.contains(key)) {
            issues.add(ClarificationIssue.at("contract.additional-properties", path + "." + key,
               "additional property is not allowed: " + key));
         }
      }
   }

   private void requiredBoolean(Map<String, Object> map, String key, String path,
                                List<ClarificationIssue> issues) {
      if (!map.containsKey(key)) {
         return;
      }
      Object value = map.get(key);
      if (!(value instanceof Boolean)) {
         issues.add(ClarificationIssue.at("contract.type", path, "expected a boolean"));
      }
   }

   private String requiredString(Map<String, Object> map, String key, String path,
                                 List<ClarificationIssue> issues) {
      if (!map.containsKey(key)) {
         return null;
      }
      return string(map.get(key), path, issues);
   }

   private String requiredNonBlankString(Map<String, Object> map, String key, String path,
                                         List<ClarificationIssue> issues) {
      String value = requiredString(map, key, path, issues);
      if (value != null && value.isBlank()) {
         issues.add(ClarificationIssue.at("contract.value", path, "must not be blank"));
      }
      return value;
   }

   private void optionalString(Map<String, Object> map, String key, String path,
                               List<ClarificationIssue> issues) {
      if (map.containsKey(key)) {
         string(map.get(key), path, issues);
      }
   }

   private String string(Object value, String path, List<ClarificationIssue> issues) {
      if (value == null) {
         issues.add(ClarificationIssue.at("contract.type", path, "expected a string"));
         return null;
      }
      if (!(value instanceof String text)) {
         issues.add(ClarificationIssue.at("contract.type", path, "expected a string"));
         return null;
      }
      return text;
   }

   private static String asString(Object value) {
      return value instanceof String text ? text : null;
   }

   private static Boolean asBoolean(Object value) {
      return value instanceof Boolean bool ? bool : null;
   }

   private static boolean nonBlank(String value) {
      return value != null && !value.isBlank();
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> cast(Map<?, ?> map) {
      return (Map<String, Object>) map;
   }

   private static Map<String, Object> asMap(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         return null;
      }
      return cast(map);
   }
}
