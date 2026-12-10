package io.karatelabs.ext.testflow.design;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Deterministic structural validator for {@code design/canonical-cases.json}.
 *
 * <p>The external contract is the fixed eight columns; {@code executionResult} is an execution
 * projection. Candidate isolation, evidence gaps, source citations, case types and automation
 * metadata are validated here because they are cross-field invariants rather than expression
 * rules. The validator never infers business correctness: it only checks that the declared
 * evidence, oracle and automation fields are present and internally consistent.</p>
 */
public final class CanonicalCaseValidator {

   public static final String SCHEMA = "karate-test-flow-canonical-cases/v2";
   static final String LEGACY_SCHEMA = "karate-test-flow-canonical-cases/v1";

   static boolean supportedSchema(JsonNode schema) {
      return schema != null && schema.isTextual()
         && (SCHEMA.equals(schema.asText()) || LEGACY_SCHEMA.equals(schema.asText()));
   }

   public static final List<String> TOP_LEVEL_KEYS = List.of(
      "schema", "evidenceLevel", "analysis", "cases");

   public static final String NO_CHANGE = "NONE";

   public static final List<String> CASE_FIELDS = List.of(
      "caseId", "module", "title", "preconditions", "steps", "expectedResult",
      "priority", "executionResult", "caseSet", "gap", "metadata");

   public static final List<String> METADATA_KEYS = List.of(
      "requirementCriteria", "testPointIds", "sourceCitations", "sourceVersions", "changeIds",
      "priorityRationale", "protocol", "surface", "target", "fixtures", "assertionPlan",
      "oracle", "mockPolicy", "destructive", "evidencePlan", "caseType", "automation");

   public static final List<String> EXTERNAL_COLUMNS = List.of(
      "用例 ID", "所属模块", "用例标题", "前置条件", "测试步骤", "预期结果", "优先级", "执行结果");

   public static final Set<String> EXECUTION_RESULTS = ordered("未执行", "通过", "不通过", "待定");
   public static final Set<String> PRIORITIES = ordered("P0", "P1", "P2", "待确认");
   public static final Set<String> FORMAL_PRIORITIES = ordered("P0", "P1", "P2");
   public static final Set<String> CASE_SETS = ordered("formal", "candidate");
   public static final Set<String> CASE_TYPES = ordered(
      "functional", "api", "performance", "ui", "unclassified");
   public static final Set<String> EVIDENCE_LEVELS = ordered("L0", "L1", "L2");
   public static final Set<String> AUTOMATION_CANDIDATES = ordered(
      "yes", "no", "blocked", "unassessed");
   public static final Set<String> AUTOMATION_LAYERS = ordered(
      "ui", "api", "performance", "none");
   public static final Set<String> AUTOMATION_STATUSES = ordered(
      "not_implemented", "implemented", "verified");

   private static final Set<String> AUTOMATION_KEYS = Set.of(
      "candidate", "layer", "status", "reason", "script_ref", "evidence_ref");
   private static final List<String> CITATION_KEYS = List.of(
      "sourceId", "version", "section", "changeId", "rule", "effective");
   private static final List<String> ANALYSIS_KEYS = List.of(
      "sheet", "row", "column", "value");
   private static final Set<String> NON_MARKER_SENTINELS = Set.of(
      "none", "n/a", "na", "initial", "no-change", "no_change", "unchanged");
   private static final List<String> FORMAL_REQUIRED_LISTS = List.of(
      "requirementCriteria", "testPointIds", "sourceVersions", "changeIds", "evidencePlan");
   private static final List<String> STRING_LIST_KEYS = List.of(
      "requirementCriteria", "testPointIds", "sourceVersions", "changeIds",
      "fixtures", "assertionPlan", "evidencePlan");
   private static final List<String> STRING_METADATA_KEYS = List.of(
      "priorityRationale", "protocol", "surface", "target", "oracle", "mockPolicy");
   private static final Set<String> LEGACY_DOCUMENT_KEYS = Set.of(
      "columns", "rows", "sheets", "case_set", "input_quality", "evidenceLevel",
      "title", "generated_at", "skill_invocation");
   private static final Pattern CANDIDATE_SHEET = Pattern.compile(
      "候选|candidate", Pattern.CASE_INSENSITIVE);

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   /**
    * Validate a canonical document (or a legacy 8/10/11-column table). The returned list is
    * deterministic, ordered by input traversal, and empty only when the contract holds.
    */
   public List<ValidationIssue> validate(JsonNode input) {
      List<ValidationIssue> issues = new ArrayList<>();
      if (input == null || !input.isObject()) {
         issues.add(ValidationIssue.of("contract.type", "canonical cases must be a JSON object"));
         return List.copyOf(issues);
      }
      if (isLegacy(input)) {
         LegacyDocument legacy = normalizeLegacyInternal(input, issues);
         validateCases(legacy.cases(), legacy.evidenceLevel(), false, issues);
         validateAnalysis(legacy.analysis(), issues);
         return List.copyOf(issues);
      }
      validateCanonicalDocument(input, issues);
      return List.copyOf(issues);
   }

   /**
    * Read and validate canonical cases. Invalid input fails closed instead of returning a
    * partially trusted subset.
    */
   public List<CanonicalCase> read(JsonNode input) {
      List<ValidationIssue> issues = validate(input);
      if (!issues.isEmpty()) {
         throw new IllegalArgumentException("canonical cases violate the contract: "
            + summarize(issues));
      }
      JsonNode cases;
      if (isLegacy(input)) {
         cases = normalizeLegacy(input).get("cases");
      } else {
         cases = input.get("cases");
      }
      List<CanonicalCase> result = new ArrayList<>();
      for (int index = 0; index < cases.size(); index++) {
         result.add(toCanonical(cases.get(index)));
      }
      return List.copyOf(result);
   }

   private void validateCanonicalDocument(JsonNode input, List<ValidationIssue> issues) {
      for (String field : input.propertyNames()) {
         if (!TOP_LEVEL_KEYS.contains(field)) {
            issues.add(ValidationIssue.at("contract.unknown-field", "$." + field,
               "unknown top-level field: " + field));
         }
      }
      JsonNode schema = input.get("schema");
      if (schema != null && !supportedSchema(schema)) {
         issues.add(ValidationIssue.at("schema.value", "$.schema",
            "schema must be " + SCHEMA + " or " + LEGACY_SCHEMA));
      }
      String evidenceLevel = null;
      JsonNode evidence = input.get("evidenceLevel");
      if (evidence != null) {
         if (!evidence.isTextual() || !EVIDENCE_LEVELS.contains(evidence.asText())) {
            issues.add(ValidationIssue.at("evidenceLevel.value", "$.evidenceLevel",
               "evidenceLevel must be one of " + EVIDENCE_LEVELS));
         } else {
            evidenceLevel = evidence.asText();
         }
      }
      JsonNode cases = input.get("cases");
      if (cases == null) {
         issues.add(ValidationIssue.at("cases.required", "$.cases",
            "cases array is required"));
         return;
      }
      if (!cases.isArray()) {
         issues.add(ValidationIssue.at("cases.type", "$.cases", "cases must be an array"));
         return;
      }
      validateCases(cases, evidenceLevel, SCHEMA.equals(text(input, "schema")), issues);
      validateAnalysis(input.get("analysis"), issues);
   }

   private void validateAnalysis(JsonNode analysis, List<ValidationIssue> issues) {
      if (analysis == null) {
         return;
      }
      if (!analysis.isArray()) {
         issues.add(ValidationIssue.at("analysis.type", "$.analysis",
            "analysis must be an array"));
         return;
      }
      for (int index = 0; index < analysis.size(); index++) {
         JsonNode row = analysis.get(index);
         String path = "$.analysis[" + index + "]";
         if (row == null || !row.isObject()) {
            issues.add(ValidationIssue.at("analysis.row.type", path,
               "analysis row must be an object"));
            continue;
         }
         for (String field : row.propertyNames()) {
            if (!ANALYSIS_KEYS.contains(field)) {
               issues.add(ValidationIssue.at("analysis.unknown-field", path + "." + field,
                  "unknown analysis field: " + field));
            }
         }
         for (String field : List.of("sheet", "column", "value")) {
            JsonNode value = row.get(field);
            if (value == null) {
               issues.add(ValidationIssue.at("analysis." + field + ".required",
                  path + "." + field, field + " is required"));
            } else if (!value.isTextual()) {
               issues.add(ValidationIssue.at("analysis." + field + ".type",
                  path + "." + field, field + " must be a string"));
            }
         }
         JsonNode rowNumber = row.get("row");
         if (rowNumber == null) {
            issues.add(ValidationIssue.at("analysis.row.required", path + ".row",
               "row is required"));
         } else if (!rowNumber.isIntegralNumber() || !rowNumber.canConvertToInt()
               || rowNumber.asInt() < 1) {
            issues.add(ValidationIssue.at("analysis.row.value", path + ".row",
               "row must be a positive integer"));
         }
      }
   }

   private void validateCases(JsonNode cases, String evidenceLevel, boolean allowTraceLinks,
                              List<ValidationIssue> issues) {
      List<IdRef> ids = new ArrayList<>();
      List<String> formalIds = new ArrayList<>();
      boolean formalSeen = false;
      for (int index = 0; index < cases.size(); index++) {
         JsonNode value = cases.get(index);
         String path = "$.cases[" + index + "]";
         boolean formal = validateCase(value, path, allowTraceLinks, issues);
         if (value != null && value.isObject()) {
            String id = text(value, "caseId");
            if (id != null && !id.isBlank()) {
               ids.add(new IdRef(id, path + ".caseId"));
               if (formal) {
                  formalIds.add(id);
               }
            }
            formalSeen |= formal;
         }
      }
      validateDuplicateIds(ids, issues);
      validateExportedIdContinuity(formalIds, issues);
      if ("L0".equals(evidenceLevel) && formalSeen) {
         issues.add(ValidationIssue.at("evidenceLevel.L0.formal.forbidden", "$.cases",
            "evidenceLevel L0 must not produce formal cases"));
      }
   }

   private boolean validateCase(JsonNode value, String path, boolean allowTraceLinks,
                                List<ValidationIssue> issues) {
      if (value == null || !value.isObject()) {
         issues.add(ValidationIssue.at("case.type", path, "case must be an object"));
         return false;
      }
      for (String field : value.propertyNames()) {
         if (!CASE_FIELDS.contains(field)) {
            issues.add(ValidationIssue.at("case.unknown-field", path + "." + field,
               "unknown case field: " + field));
         }
      }
      String caseSet = textField(value, "caseSet", path, true, true, issues);
      boolean formal = CanonicalCase.FORMAL.equals(caseSet);
      boolean candidate = CanonicalCase.CANDIDATE.equals(caseSet);
      if (caseSet != null && !CASE_SETS.contains(caseSet)) {
         issues.add(ValidationIssue.at("caseSet.value", path + ".caseSet",
            "caseSet must be one of " + CASE_SETS));
      }

      textField(value, "caseId", path, true, true, issues);
      textField(value, "module", path, true, formal, issues);
      textField(value, "title", path, true, formal, issues);
      textField(value, "preconditions", path, true, formal, issues);
      textField(value, "steps", path, true, formal, issues);
      textField(value, "expectedResult", path, true, formal, issues);

      String priority = textField(value, "priority", path, true, true, issues);
      if (priority != null) {
         if (!PRIORITIES.contains(priority)) {
            issues.add(ValidationIssue.at("priority.value", path + ".priority",
               "priority must be one of " + PRIORITIES));
         } else if (formal && !FORMAL_PRIORITIES.contains(priority)) {
            issues.add(ValidationIssue.at("formal.priority.forbidden", path + ".priority",
               "formal cases must use P0/P1/P2; 待确认 is candidate-only"));
         }
      }
      String executionResult = textField(value, "executionResult", path, true, true, issues);
      if (executionResult != null && !EXECUTION_RESULTS.contains(executionResult)) {
         issues.add(ValidationIssue.at("executionResult.value", path + ".executionResult",
            "executionResult must be one of " + EXECUTION_RESULTS));
      }

      String gap = optionalText(value, "gap", path, issues);
      if (formal && gap != null && !gap.isBlank()) {
         issues.add(ValidationIssue.at("formal.gap.forbidden", path + ".gap",
            "formal cases must not carry a gap"));
      }
      if (candidate && (gap == null || gap.isBlank())) {
         issues.add(ValidationIssue.at("candidate.gap.required", path + ".gap",
            "candidate cases must carry a nonempty gap"));
      }

      validateMetadata(value.get("metadata"), path + ".metadata", formal, allowTraceLinks, issues);
      return formal;
   }

   private void validateMetadata(JsonNode metadata, String path, boolean formal, boolean allowTraceLinks,
                                 List<ValidationIssue> issues) {
      if (metadata == null) {
         issues.add(ValidationIssue.at("metadata.required", path, "metadata is required"));
         return;
      }
      if (!metadata.isObject()) {
         issues.add(ValidationIssue.at("metadata.type", path, "metadata must be an object"));
         return;
      }
      for (String key : METADATA_KEYS) {
         if (!metadata.has(key)) {
            issues.add(ValidationIssue.at(key + ".required", path + "." + key,
               "required metadata field is missing: " + key));
         }
      }
      for (String key : metadata.propertyNames()) {
         if (allowTraceLinks && "traceLinks".equals(key)) {
            validateTraceLinks(metadata, path, issues);
         } else if (!METADATA_KEYS.contains(key)) {
            issues.add(ValidationIssue.at("metadata.unknown-field", path + "." + key,
               "unknown metadata field: " + key));
         }
      }
      for (String key : STRING_LIST_KEYS) {
         validateStringArray(metadata.get(key), path + "." + key, key, formal, issues);
      }
      for (String key : STRING_METADATA_KEYS) {
         validateOptionalString(metadata.get(key), path + "." + key, key, issues);
      }
      JsonNode rationale = metadata.get("priorityRationale");
      if (formal && rationale != null && rationale.isTextual()
            && rationale.asText().isBlank()) {
         issues.add(ValidationIssue.at("priorityRationale.required",
            path + ".priorityRationale",
            "formal cases must explain their priority"));
      }
      JsonNode oracle = metadata.get("oracle");
      if (formal && oracle != null && oracle.isTextual() && oracle.asText().isBlank()) {
         issues.add(ValidationIssue.at("oracle.required", path + ".oracle",
            "formal cases must declare an observable oracle"));
      }

      JsonNode destructive = metadata.get("destructive");
      if (destructive == null) {
         if (metadata.has("destructive")) {
            issues.add(ValidationIssue.at("destructive.type", path + ".destructive",
               "destructive must be a boolean"));
         }
      } else if (!destructive.isBoolean()) {
         issues.add(ValidationIssue.at("destructive.type", path + ".destructive",
            "destructive must be a boolean"));
      }

      JsonNode caseTypeNode = metadata.get("caseType");
      if (caseTypeNode != null) {
         if (!caseTypeNode.isTextual()) {
            issues.add(ValidationIssue.at("caseType.type", path + ".caseType",
               "caseType must be a string"));
         } else if (caseTypeNode.asText().isBlank()) {
            issues.add(ValidationIssue.at("caseType.required", path + ".caseType",
               "caseType must be one of " + CASE_TYPES));
         } else if (!CASE_TYPES.contains(caseTypeNode.asText())) {
            issues.add(ValidationIssue.at("caseType.value", path + ".caseType",
               "caseType must be one of " + CASE_TYPES));
         }
      }

      validateSourceCitations(metadata, path, formal, issues);
      validateAutomation(metadata.get("automation"), path + ".automation", issues);
   }

   static List<TraceLink> readTraceLinks(CanonicalCase value) {
      List<ValidationIssue> issues = new ArrayList<>();
      List<TraceLink> links = validateTraceLinks(MAPPER.valueToTree(value.metadata()),
         value.caseId() + ".metadata", issues);
      if (!issues.isEmpty()) {
         throw new IllegalArgumentException(summarize(issues));
      }
      return links;
   }

   private static List<TraceLink> validateTraceLinks(JsonNode metadata, String path,
                                                      List<ValidationIssue> issues) {
      JsonNode links = metadata.get("traceLinks");
      String linksPath = path + ".traceLinks";
      if (!links.isArray() || links.isEmpty()) {
         issues.add(ValidationIssue.at("traceLinks.type", linksPath, "expected a nonempty array"));
         return List.of();
      }
      Set<String> criteria = strings(metadata.get("requirementCriteria"));
      Set<String> points = strings(metadata.get("testPointIds"));
      Set<String> assertions = strings(metadata.get("assertionPlan"));
      Set<String> usedCriteria = new LinkedHashSet<>();
      Set<String> usedPoints = new LinkedHashSet<>();
      Set<String> usedAssertions = new LinkedHashSet<>();
      Set<List<String>> pairs = new LinkedHashSet<>();
      List<TraceLink> rows = new ArrayList<>();
      for (int i = 0; i < links.size(); i++) {
         JsonNode link = links.get(i);
         String row = linksPath + "[" + i + "]";
         int before = issues.size();
         if (!link.isObject()) {
            issues.add(ValidationIssue.at("traceLinks.row.type", row, "expected an object"));
            continue;
         }
         for (String key : link.propertyNames()) {
            if (!Set.of("requirementCriterion", "testPointId", "plannedAssertions").contains(key)) {
               issues.add(ValidationIssue.at("traceLinks.unknown-field", row + "." + key, "unknown field"));
            }
         }
         String criterion = text(link, "requirementCriterion");
         String point = text(link, "testPointId");
         checkReference(criterion, row + ".requirementCriterion", criteria, usedCriteria, issues);
         checkReference(point, row + ".testPointId", points, usedPoints, issues);
         if (criterion != null && point != null && !pairs.add(List.of(criterion, point))) {
            issues.add(ValidationIssue.at("traceLinks.duplicate", row, "duplicate criterion and point"));
         }
         JsonNode planned = link.get("plannedAssertions");
         if (planned == null || !planned.isArray() || planned.isEmpty()) {
            issues.add(ValidationIssue.at("traceLinks.assertions.required", row + ".plannedAssertions",
               "expected at least one assertionPlan reference"));
            continue;
         }
         Set<String> seen = new LinkedHashSet<>();
         for (int j = 0; j < planned.size(); j++) {
            String assertion = planned.get(j).isTextual() ? planned.get(j).asText() : null;
            String refPath = row + ".plannedAssertions[" + j + "]";
            checkReference(assertion, refPath, assertions, usedAssertions, issues);
            if (!seen.add(assertion)) {
               issues.add(ValidationIssue.at("traceLinks.duplicate", refPath, "duplicate assertion reference"));
            }
         }
         if (issues.size() == before) {
            rows.add(new TraceLink(criterion, point, List.copyOf(seen)));
         }
      }
      checkUnmapped(criteria, usedCriteria, path + ".requirementCriteria", issues);
      checkUnmapped(points, usedPoints, path + ".testPointIds", issues);
      checkUnmapped(assertions, usedAssertions, path + ".assertionPlan", issues);
      return List.copyOf(rows);
   }

   private static void checkReference(String ref, String path, Set<String> allowed,
                                      Set<String> used, List<ValidationIssue> issues) {
      if (ref == null || !allowed.contains(ref)) {
         issues.add(ValidationIssue.at("traceLinks.reference", path,
            "expected an exact reference to a declared case metadata entry"));
      } else {
         used.add(ref);
      }
   }

   private static void checkUnmapped(Set<String> declared, Set<String> used, String path,
                                     List<ValidationIssue> issues) {
      for (String ref : declared) {
         if (!used.contains(ref)) {
            issues.add(ValidationIssue.at("traceLinks.unmapped", path, "missing mapping for " + ref));
         }
      }
   }

   private void validateStringArray(JsonNode node, String path, String key, boolean formal,
                                    List<ValidationIssue> issues) {
      if (node == null) {
         return;
      }
      if (!node.isArray()) {
         issues.add(ValidationIssue.at(key + ".type", path, key + " must be an array"));
         return;
      }
      for (int index = 0; index < node.size(); index++) {
         JsonNode item = node.get(index);
         if (item == null || !item.isTextual() || item.asText().isBlank()) {
            issues.add(ValidationIssue.at(key + ".value", path + "[" + index + "]",
               key + " entries must be nonempty strings"));
         }
      }
      if (formal && node.isEmpty() && FORMAL_REQUIRED_LISTS.contains(key)) {
         issues.add(ValidationIssue.at(key + ".required", path,
            "formal cases require at least one " + key + " entry"));
      }
   }

   private void validateOptionalString(JsonNode node, String path, String key,
                                       List<ValidationIssue> issues) {
      if (node != null && !node.isTextual()) {
         issues.add(ValidationIssue.at(key + ".type", path, key + " must be a string"));
      }
   }

   private void validateSourceCitations(JsonNode metadata, String path, boolean formal,
                                        List<ValidationIssue> issues) {
      JsonNode citations = metadata.get("sourceCitations");
      String citationsPath = path + ".sourceCitations";
      if (citations == null) {
         return;
      }
      if (!citations.isArray()) {
         issues.add(ValidationIssue.at("sourceCitations.type", citationsPath,
            "sourceCitations must be an array"));
         return;
      }
      if (formal && citations.isEmpty()) {
         issues.add(ValidationIssue.at("sourceCitations.required", citationsPath,
            "formal cases require at least one source citation"));
      }
      Set<String> versions = strings(metadata.get("sourceVersions"));
      Set<String> changeIds = strings(metadata.get("changeIds"));
      Map<String, String> seen = new LinkedHashMap<>();
      boolean effective = false;
      for (int index = 0; index < citations.size(); index++) {
         JsonNode citation = citations.get(index);
         String citationPath = citationsPath + "[" + index + "]";
         if (citation == null || !citation.isObject()) {
            issues.add(ValidationIssue.at("sourceCitation.type", citationPath,
               "source citation must be an object"));
            continue;
         }
         for (String field : citation.propertyNames()) {
            if (!CITATION_KEYS.contains(field)) {
               issues.add(ValidationIssue.at("sourceCitation.unknown-field",
                  citationPath + "." + field, "unknown source citation field: " + field));
            }
         }
         String sourceId = citationField(citation, "sourceId", citationPath, issues);
         String version = citationField(citation, "version", citationPath, issues);
         String section = citationField(citation, "section", citationPath, issues);
         String changeId = citationField(citation, "changeId", citationPath, issues);
         citationField(citation, "rule", citationPath, issues);
         if (changeId != null && !NO_CHANGE.equals(changeId)
               && NON_MARKER_SENTINELS.contains(changeId.toLowerCase(Locale.ROOT))) {
            issues.add(ValidationIssue.at("sourceCitation.changeId.marker",
               citationPath + ".changeId",
               "use the explicit no-change marker " + NO_CHANGE
                  + "; actual changes use a real change ID"));
         }
         JsonNode effectiveNode = citation.get("effective");
         if (effectiveNode == null) {
            issues.add(ValidationIssue.at("sourceCitation.effective.required",
               citationPath + ".effective", "effective is required"));
         } else if (!effectiveNode.isBoolean()) {
            issues.add(ValidationIssue.at("sourceCitation.effective.type",
               citationPath + ".effective", "effective must be a boolean"));
         } else if (effectiveNode.asBoolean()) {
            effective = true;
         }

         if (sourceId != null && section != null) {
            String key = sourceId + "\u0000" + section;
            String previous = seen.put(key, version + "\u0000" + changeId);
            if (previous != null) {
               String code = previous.equals(version + "\u0000" + changeId)
                  ? "sourceCitation.duplicate" : "sourceCitation.historical.duplicate";
               issues.add(ValidationIssue.at(code, citationPath,
                  "source citation duplicates " + sourceId + " / " + section));
            }
         }
         if (version != null && !versions.isEmpty() && !versions.contains(version)) {
            issues.add(ValidationIssue.at("sourceVersions.missing", citationPath + ".version",
               "sourceVersions does not list cited version: " + version));
         }
         if (changeId != null && !changeIds.isEmpty() && !changeIds.contains(changeId)) {
            issues.add(ValidationIssue.at("changeIds.missing", citationPath + ".changeId",
               "changeIds does not list cited change: " + changeId));
         }
      }
      if (formal && !citations.isEmpty() && !effective) {
         issues.add(ValidationIssue.at("sourceCitation.effective.required", citationsPath,
            "formal cases need at least one effective source citation"));
      }
   }

   private String citationField(JsonNode citation, String field, String path,
                                List<ValidationIssue> issues) {
      JsonNode value = citation.get(field);
      if (value == null) {
         issues.add(ValidationIssue.at("sourceCitation." + field + ".required",
            path + "." + field, field + " is required"));
         return null;
      }
      if (!value.isTextual()) {
         issues.add(ValidationIssue.at("sourceCitation." + field + ".type",
            path + "." + field, field + " must be a string"));
         return null;
      }
      if (value.asText().isBlank()) {
         issues.add(ValidationIssue.at("sourceCitation." + field + ".required",
            path + "." + field, field + " must not be blank"));
         return null;
      }
      return value.asText();
   }

   private void validateAutomation(JsonNode automation, String path,
                                   List<ValidationIssue> issues) {
      if (automation == null) {
         return;
      }
      if (!automation.isObject()) {
         issues.add(ValidationIssue.at("automation.type", path,
            "automation must be an object"));
         return;
      }
      for (String field : automation.propertyNames()) {
         if (!AUTOMATION_KEYS.contains(field)) {
            issues.add(ValidationIssue.at("automation.unknown-field", path + "." + field,
               "unknown automation field: " + field));
         }
      }
      String candidate = automationField(automation, "candidate", path, issues);
      String layer = automationField(automation, "layer", path, issues);
      String status = automationField(automation, "status", path, issues);
      String reason = text(automation, "reason");
      String scriptRef = text(automation, "script_ref");
      String evidenceRef = text(automation, "evidence_ref");

      if (candidate != null && !AUTOMATION_CANDIDATES.contains(candidate)) {
         issues.add(ValidationIssue.at("automation.candidate.value", path + ".candidate",
            "candidate must be one of " + AUTOMATION_CANDIDATES));
      }
      if (layer != null && !AUTOMATION_LAYERS.contains(layer)) {
         issues.add(ValidationIssue.at("automation.layer.value", path + ".layer",
            "layer must be one of " + AUTOMATION_LAYERS));
      }
      if (status != null && !AUTOMATION_STATUSES.contains(status)) {
         issues.add(ValidationIssue.at("automation.status.value", path + ".status",
            "status must be one of " + AUTOMATION_STATUSES));
      }
      for (String field : List.of("reason", "script_ref", "evidence_ref")) {
         JsonNode value = automation.get(field);
         if (value != null && !value.isTextual()) {
            issues.add(ValidationIssue.at("automation." + field + ".type",
               path + "." + field, field + " must be a string"));
         }
      }
      if (("yes".equals(candidate) || "blocked".equals(candidate))
            && "none".equals(layer)) {
         issues.add(ValidationIssue.at("automation.layer.required", path + ".layer",
            "candidate yes/blocked requires a non-none automation layer"));
      }
      if ((Set.of("yes", "no", "blocked").contains(candidate)) && blank(reason)) {
         issues.add(ValidationIssue.at("automation.reason.required", path + ".reason",
            "candidate yes/no/blocked requires a reason"));
      }
      if (("implemented".equals(status) || "verified".equals(status)) && blank(scriptRef)) {
         issues.add(ValidationIssue.at("automation.script_ref.required", path + ".script_ref",
            "implemented/verified automation requires a script_ref"));
      }
      if ("verified".equals(status) && blank(evidenceRef)) {
         issues.add(ValidationIssue.at("automation.evidence_ref.required",
            path + ".evidence_ref", "verified automation requires an evidence_ref"));
      }
   }

   private String automationField(JsonNode automation, String field, String path,
                                  List<ValidationIssue> issues) {
      JsonNode value = automation.get(field);
      if (value == null) {
         issues.add(ValidationIssue.at("automation." + field + ".required",
            path + "." + field, field + " is required"));
         return null;
      }
      if (!value.isTextual()) {
         issues.add(ValidationIssue.at("automation." + field + ".type",
            path + "." + field, field + " must be a string"));
         return null;
      }
      return value.asText();
   }

   private void validateDuplicateIds(List<IdRef> ids, List<ValidationIssue> issues) {
      Set<String> seen = new LinkedHashSet<>();
      for (IdRef reference : ids) {
         if (!seen.add(reference.value())) {
            issues.add(ValidationIssue.at("caseId.duplicate", reference.path(),
               "duplicate case ID: " + reference.value()));
         }
      }
   }

   private void validateExportedIdContinuity(List<String> ids, List<ValidationIssue> issues) {
      Map<String, List<Integer>> groups = new TreeMap<>();
      for (String id : ids) {
         int separator = id.lastIndexOf('-');
         if (separator <= 0 || separator == id.length() - 1) {
            continue;
         }
         String suffix = id.substring(separator + 1);
         if (!suffix.chars().allMatch(Character::isDigit)) {
            continue;
         }
         int number;
         try {
            number = Integer.parseInt(suffix);
         } catch (NumberFormatException ignored) {
            continue;
         }
         groups.computeIfAbsent(id.substring(0, separator), key -> new ArrayList<>()).add(number);
      }
      for (Map.Entry<String, List<Integer>> entry : groups.entrySet()) {
         List<Integer> numbers = new ArrayList<>(new LinkedHashSet<>(entry.getValue()));
         numbers.sort(Integer::compareTo);
         if (numbers.size() < 2) {
            continue;
         }
         for (int index = 1; index < numbers.size(); index++) {
            if (numbers.get(index) != numbers.get(index - 1) + 1) {
               issues.add(ValidationIssue.at("caseId.contiguous", "$.cases",
                  "exported case IDs for prefix " + entry.getKey()
                     + " must be contiguous but were " + numbers));
               break;
            }
         }
      }
   }

   /**
    * Normalize a legacy 8/10/11-column table (or report with test-case sheets) into a canonical
    * document. Extra columns are preserved deterministically in the top-level {@code analysis}
    * projection with source sheet, source row, column and value; no CanonicalCase field or
    * metadata key is extended.
    *
    * <p>This method validates the normalizer contract only. Call {@link #validate(JsonNode)} or
    * {@link #read(JsonNode)} afterwards: a formal row without canonical evidence fails closed and
    * must be explicitly imported as a candidate with a nonempty gap.</p>
    */
   public ObjectNode normalizeLegacy(JsonNode input) {
      if (input == null || !input.isObject() || !isLegacy(input)) {
         throw new IllegalArgumentException("legacy table input required");
      }
      List<ValidationIssue> issues = new ArrayList<>();
      LegacyDocument legacy = normalizeLegacyInternal(input, issues);
      if (!issues.isEmpty()) {
         throw new IllegalArgumentException("legacy input violates the normalizer: "
            + summarize(issues));
      }
      ObjectNode document = MAPPER.createObjectNode();
      document.put("schema", SCHEMA);
      if (legacy.evidenceLevel() != null) {
         document.put("evidenceLevel", legacy.evidenceLevel());
      }
      document.set("cases", legacy.cases());
      document.set("analysis", legacy.analysis());
      return document;
   }

   private LegacyDocument normalizeLegacyInternal(JsonNode input, List<ValidationIssue> issues) {
      List<LegacyTable> tables = new ArrayList<>();
      String evidenceLevel = resolveEvidenceLevel(input, issues);
      ArrayNode analysis = MAPPER.createArrayNode();

      if (input.has("sheets")) {
         for (String field : input.propertyNames()) {
            if (!LEGACY_DOCUMENT_KEYS.contains(field)) {
               issues.add(ValidationIssue.at("contract.unknown-field", "$." + field,
                  "unknown top-level field: " + field));
            }
         }
         JsonNode sheets = input.get("sheets");
         if (!sheets.isArray()) {
            issues.add(ValidationIssue.at("legacy.sheets.invalid", "$.sheets",
               "sheets must be an array"));
            return new LegacyDocument(MAPPER.createArrayNode(), evidenceLevel, analysis);
         }
         for (int index = 0; index < sheets.size(); index++) {
            JsonNode sheet = sheets.get(index);
            String path = "$.sheets[" + index + "]";
            if (sheet == null || !sheet.isObject()) {
               issues.add(ValidationIssue.at("legacy.sheet.invalid", path,
                  "sheet must be an object"));
               continue;
            }
            String kind = text(sheet, "kind");
            if (kind != null && !"test_cases".equals(kind)) {
               continue;
            }
            tables.add(new LegacyTable(sheet, path));
         }
      } else {
         for (String field : input.propertyNames()) {
            if (!LEGACY_DOCUMENT_KEYS.contains(field)) {
               issues.add(ValidationIssue.at("contract.unknown-field", "$." + field,
                  "unknown top-level field: " + field));
            }
         }
         tables.add(new LegacyTable(input, "$"));
      }

      ArrayNode cases = MAPPER.createArrayNode();
      boolean sheetInput = input.has("sheets");
      String documentCaseSet = sheetInput ? legacyCaseSet(input, "$", issues) : null;
      for (LegacyTable table : tables) {
         String explicit = legacyCaseSet(table.node(), table.path(), issues);
         String sheetName = firstNonBlank(text(table.node(), "name"), "");
         String caseSet = explicit;
         if (caseSet == null && CANDIDATE_SHEET.matcher(sheetName).find()) {
            caseSet = "candidate";
         }
         if (caseSet == null) {
            caseSet = documentCaseSet;
         }
         if (caseSet == null) {
            caseSet = "formal";
         }
         normalizeLegacyTable(table.node(), table.path(), sheetName, caseSet, cases, analysis,
            issues);
      }
      return new LegacyDocument(cases, evidenceLevel, analysis);
   }

   private String resolveEvidenceLevel(JsonNode input, List<ValidationIssue> issues) {
      JsonNode quality = input.get("input_quality");
      String qualityLevel = null;
      if (quality != null) {
         if (!quality.isObject()) {
            issues.add(ValidationIssue.at("input_quality.type", "$.input_quality",
               "input_quality must be an object"));
         } else {
            qualityLevel = evidenceLevelAt(quality.get("level"), "$.input_quality.level", issues);
         }
      }
      String directLevel = evidenceLevelAt(input.get("evidenceLevel"), "$.evidenceLevel", issues);
      if (qualityLevel != null && directLevel != null && !qualityLevel.equals(directLevel)) {
         issues.add(ValidationIssue.at("evidenceLevel.conflict", "$.evidenceLevel",
            "input_quality.level " + qualityLevel + " conflicts with evidenceLevel "
               + directLevel + "; the most restrictive level is used"));
         return mostRestrictive(qualityLevel, directLevel);
      }
      return directLevel != null ? directLevel : qualityLevel;
   }

   private String evidenceLevelAt(JsonNode level, String path, List<ValidationIssue> issues) {
      if (level == null) {
         return null;
      }
      if (!level.isTextual() || !EVIDENCE_LEVELS.contains(level.asText())) {
         issues.add(ValidationIssue.at("evidenceLevel.value", path,
            "evidence level must be one of " + EVIDENCE_LEVELS));
         return null;
      }
      return level.asText();
   }

   private static String mostRestrictive(String left, String right) {
      return evidenceRank(left) <= evidenceRank(right) ? left : right;
   }

   private static int evidenceRank(String level) {
      return switch (level) {
         case "L0" -> 0;
         case "L1" -> 1;
         default -> 2;
      };
   }

   private String legacyCaseSet(JsonNode node, String path, List<ValidationIssue> issues) {
      if (node == null || !node.has("case_set")) {
         return null;
      }
      JsonNode value = node.get("case_set");
      if (!value.isTextual()) {
         issues.add(ValidationIssue.at("legacy.case_set.type", path + ".case_set",
            "case_set must be a string"));
         return null;
      }
      return value.asText().isBlank() ? null : value.asText();
   }

   private String legacyGap(JsonNode row, String path, List<ValidationIssue> issues) {
      if (row == null || !row.has("gap")) {
         return null;
      }
      JsonNode value = row.get("gap");
      if (!value.isTextual()) {
         issues.add(ValidationIssue.at("legacy.gap.type", path + ".gap",
            "gap must be a string"));
         return null;
      }
      return value.asText();
   }

   private void normalizeLegacyTable(JsonNode table, String tablePath, String sheetName,
                                     String defaultCaseSet, ArrayNode cases, ArrayNode analysis,
                                     List<ValidationIssue> issues) {
      JsonNode columnsNode = table.get("columns");
      JsonNode rows = table.get("rows");
      if (columnsNode == null || !columnsNode.isArray()) {
         issues.add(ValidationIssue.at("legacy.columns.invalid", tablePath + ".columns",
            "legacy columns must be an array"));
         return;
      }
      if (rows == null || !rows.isArray()) {
         issues.add(ValidationIssue.at("legacy.rows.invalid", tablePath + ".rows",
            "legacy rows must be an array"));
         return;
      }
      List<String> columns = new ArrayList<>();
      Set<String> unique = new LinkedHashSet<>();
      for (int index = 0; index < columnsNode.size(); index++) {
         JsonNode column = columnsNode.get(index);
         if (column == null || !column.isTextual() || column.asText().isBlank()) {
            issues.add(ValidationIssue.at("legacy.columns.invalid",
               tablePath + ".columns[" + index + "]",
               "legacy column names must be nonempty strings"));
            return;
         }
         if (!unique.add(column.asText())) {
            issues.add(ValidationIssue.at("legacy.columns.invalid", tablePath + ".columns",
               "duplicate legacy column: " + column.asText()));
            return;
         }
         columns.add(column.asText());
      }
      if (columns.size() != 8 && columns.size() != 10 && columns.size() != 11) {
         issues.add(ValidationIssue.at("legacy.columns.invalid", tablePath + ".columns",
            "legacy input must have 8, 10 or 11 columns but had " + columns.size()));
         return;
      }
      if (!unique.containsAll(EXTERNAL_COLUMNS)) {
         issues.add(ValidationIssue.at("legacy.columns.invalid", tablePath + ".columns",
            "legacy columns must contain all eight canonical columns"));
         return;
      }

      for (int index = 0; index < rows.size(); index++) {
         JsonNode row = rows.get(index);
         String path = tablePath + ".rows[" + index + "]";
         if (row == null || (!row.isObject() && !row.isArray())) {
            issues.add(ValidationIssue.at("legacy.row.invalid", path,
               "legacy row must be an object or array"));
            continue;
         }
         if (row.isObject()) {
            JsonNode divider = row.get("divider");
            if (divider != null && divider.isBoolean() && divider.asBoolean()) {
               continue;
            }
         }
         JsonNode values = row.isObject() ? row.get("values") : row;
         if (values == null || !values.isArray()) {
            issues.add(ValidationIssue.at("legacy.row.invalid", path + ".values",
               "legacy row values must be an array"));
            continue;
         }
         if (values.size() != columns.size()) {
            issues.add(ValidationIssue.at("legacy.row.width", path + ".values",
               "row width " + values.size() + " does not match " + columns.size() + " columns"));
            continue;
         }
         ObjectNode value = MAPPER.createObjectNode();
         Map<String, JsonNode> byName = new LinkedHashMap<>();
         for (int columnIndex = 0; columnIndex < columns.size(); columnIndex++) {
            byName.put(columns.get(columnIndex), values.get(columnIndex));
         }
         value.put("caseId", cell(byName, "用例 ID"));
         value.put("module", cell(byName, "所属模块"));
         value.put("title", cell(byName, "用例标题"));
         value.put("preconditions", cell(byName, "前置条件"));
         value.put("steps", cell(byName, "测试步骤"));
         value.put("expectedResult", cell(byName, "预期结果"));
         value.put("priority", cell(byName, "优先级"));
         value.put("executionResult", cell(byName, "执行结果"));
         String caseSet = defaultCaseSet;
         String gap = null;
         if (row.isObject()) {
            String rowCaseSet = legacyCaseSet(row, path, issues);
            if (rowCaseSet != null) {
               if ("candidate".equals(defaultCaseSet) && !"candidate".equals(rowCaseSet)) {
                  issues.add(ValidationIssue.at("legacy.case_set.conflict", path + ".case_set",
                     "a candidate sheet/table cannot be overridden as formal by a row"));
               } else {
                  caseSet = rowCaseSet;
               }
            }
            gap = legacyGap(row, path, issues);
         }
         if (gap != null) {
            value.put("gap", gap);
         }
         value.put("caseSet", caseSet);
         value.set("metadata", legacyMetadata());
         cases.add(value);

         for (String column : columns) {
            if (EXTERNAL_COLUMNS.contains(column)) {
               continue;
            }
            ObjectNode extra = MAPPER.createObjectNode();
            extra.put("sheet", sheetName);
            extra.put("row", index + 1);
            extra.put("column", column);
            extra.put("value", cell(byName, column));
            analysis.add(extra);
         }
      }
   }

   private ObjectNode legacyMetadata() {
      ObjectNode metadata = MAPPER.createObjectNode();
      for (String key : STRING_LIST_KEYS) {
         metadata.putArray(key);
      }
      metadata.putArray("sourceCitations");
      metadata.put("priorityRationale", "");
      metadata.put("protocol", "");
      metadata.put("surface", "");
      metadata.put("target", "");
      metadata.put("oracle", "");
      metadata.put("mockPolicy", "");
      metadata.put("destructive", false);
      metadata.put("caseType", "unclassified");
      ObjectNode automation = metadata.putObject("automation");
      automation.put("candidate", "unassessed");
      automation.put("layer", "none");
      automation.put("status", "not_implemented");
      automation.put("reason", "");
      automation.put("script_ref", "");
      automation.put("evidence_ref", "");
      return metadata;
   }

   private CanonicalCase toCanonical(JsonNode value) {
      JsonNode gap = value.get("gap");
      Map<String, Object> metadata = new LinkedHashMap<>();
      JsonNode metadataNode = value.get("metadata");
      if (metadataNode != null && metadataNode.isObject()) {
         for (String key : metadataNode.propertyNames()) {
            metadata.put(key, toJava(metadataNode.get(key)));
         }
      }
      return new CanonicalCase(
         value.get("caseId").asText(),
         value.get("module").asText(),
         value.get("title").asText(),
         value.get("preconditions").asText(),
         value.get("steps").asText(),
         value.get("expectedResult").asText(),
         value.get("priority").asText(),
         value.get("executionResult").asText(),
         value.get("caseSet").asText(),
         gap == null || gap.isNull() ? null : gap.asText(),
         metadata);
   }

   private static Object toJava(JsonNode node) {
      if (node == null || node.isNull()) {
         return null;
      }
      if (node.isObject()) {
         Map<String, Object> map = new LinkedHashMap<>();
         for (String field : node.propertyNames()) {
            map.put(field, toJava(node.get(field)));
         }
         return map;
      }
      if (node.isArray()) {
         List<Object> list = new ArrayList<>();
         for (int index = 0; index < node.size(); index++) {
            list.add(toJava(node.get(index)));
         }
         return list;
      }
      if (node.isBoolean()) {
         return node.asBoolean();
      }
      if (node.isNumber()) {
         return node.asDouble();
      }
      return node.asText();
   }

   private static boolean isLegacy(JsonNode input) {
      return !input.has("cases")
         && (input.has("columns") || input.has("rows") || input.has("sheets"));
   }

   private static String summarize(List<ValidationIssue> issues) {
      List<String> parts = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         String path = issue.path() == null ? "" : " at " + issue.path();
         parts.add(issue.code() + path + ": " + issue.message());
      }
      return String.join("; ", parts);
   }

   private static Set<String> strings(JsonNode node) {
      Set<String> values = new LinkedHashSet<>();
      if (node != null && node.isArray()) {
         for (int index = 0; index < node.size(); index++) {
            JsonNode item = node.get(index);
            if (item != null && item.isTextual()) {
               values.add(item.asText());
            }
         }
      }
      return values;
   }

   private static String textField(JsonNode object, String field, String path,
                                   boolean required, boolean nonBlank,
                                   List<ValidationIssue> issues) {
      JsonNode node = object.get(field);
      if (node == null) {
         if (required) {
            issues.add(ValidationIssue.at(field + ".required", path + "." + field,
               field + " is required"));
         }
         return null;
      }
      if (!node.isTextual()) {
         issues.add(ValidationIssue.at(field + ".type", path + "." + field,
            field + " must be a string"));
         return null;
      }
      String value = node.asText();
      if (nonBlank && value.isBlank()) {
         issues.add(ValidationIssue.at(field + ".required", path + "." + field,
            field + " must not be blank"));
         return null;
      }
      return value;
   }

   private static String optionalText(JsonNode object, String field, String path,
                                      List<ValidationIssue> issues) {
      JsonNode node = object.get(field);
      if (node == null || node.isNull()) {
         return null;
      }
      if (!node.isTextual()) {
         issues.add(ValidationIssue.at(field + ".type", path + "." + field,
            field + " must be a string"));
         return null;
      }
      return node.asText();
   }

   private static String text(JsonNode object, String field) {
      if (object == null) {
         return null;
      }
      JsonNode node = object.get(field);
      return node != null && node.isTextual() ? node.asText() : null;
   }

   private static String cell(Map<String, JsonNode> values, String column) {
      JsonNode node = values.get(column);
      if (node == null || node.isNull()) {
         return "";
      }
      return node.isTextual() ? node.asText() : node.toString();
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }

   private static Set<String> ordered(String... values) {
      return Collections.unmodifiableSet(new LinkedHashSet<>(List.of(values)));
   }

   private static String firstNonBlank(String first, String second) {
      return !blank(first) ? first : second;
   }

   private record LegacyDocument(ArrayNode cases, String evidenceLevel, ArrayNode analysis) {
   }

   private record LegacyTable(JsonNode node, String path) {
   }

   private record IdRef(String value, String path) {
   }
}
