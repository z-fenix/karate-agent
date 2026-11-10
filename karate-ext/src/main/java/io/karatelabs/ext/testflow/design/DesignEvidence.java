package io.karatelabs.ext.testflow.design;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Trusted projection of the verified current R approval that the Design gate must cover.
 *
 * <p>Production evidence is never supplied by a caller. The clarification stage writes it under
 * {@code requirement_understanding.design_evidence} as untrusted candidate data; the human R
 * approval accepts it, {@code RequirementDraftService} copies it into the immutable requirements
 * snapshot, and {@link TestCaseDesigner} derives this value only from the verified approval
 * snapshot. {@link #fromApprovedMap(Map, String)} enforces the complete contract before the stage
 * runs and again before persistence.</p>
 */
public record DesignEvidence(
   String evidenceLevel,
   String requirementsDigest,
   List<String> modules,
   List<CoverageRequirement> coverageRequirements,
   List<PerformanceTarget> performanceTargets,
   List<SourceConflict> sourceConflicts,
   List<PageEvidence> pageMatrix
) {

   public static final Set<String> EVIDENCE_LEVELS = Set.of("L0", "L1", "L2");

   public static final String KIND_MODULE = "module";
   public static final String KIND_GENERAL_MAIN_FLOW = "general.main-flow";
   public static final String KIND_GENERAL_NEGATIVE = "general.negative";
   public static final String KIND_GENERAL_BOUNDARY = "general.boundary";
   public static final String KIND_API_REQUIRED_PARAMETER = "api.required-parameter";
   public static final String KIND_API_OPTIONAL_PARAMETER = "api.optional-parameter";
   public static final String KIND_API_ERROR_CODE = "api.error-code";
   public static final String KIND_API_CREDENTIAL = "api.credential";
   public static final String KIND_API_TENANT_ISOLATION = "api.tenant-isolation";
   public static final String KIND_API_IDEMPOTENCY = "api.idempotency";
   public static final String KIND_API_NO_DIRTY_DATA = "api.no-dirty-data";
   public static final String KIND_STATE_INTERRUPTION = "state.interruption";
   public static final String KIND_STATE_BACKTRACKING = "state.backtracking";
   public static final String KIND_SOURCE_CONFLICT = "source.conflict";

   public static final List<String> EVIDENCE_KEYS = List.of(
      "evidenceLevel", "modules", "coverageRequirements", "performanceTargets",
      "sourceConflicts", "pageMatrix");
   public static final Set<String> COVERAGE_KINDS = Set.of(
      KIND_MODULE, KIND_GENERAL_MAIN_FLOW, KIND_GENERAL_NEGATIVE, KIND_GENERAL_BOUNDARY,
      KIND_API_REQUIRED_PARAMETER, KIND_API_OPTIONAL_PARAMETER, KIND_API_ERROR_CODE,
      KIND_API_CREDENTIAL, KIND_API_TENANT_ISOLATION, KIND_API_IDEMPOTENCY,
      KIND_API_NO_DIRTY_DATA, KIND_STATE_INTERRUPTION, KIND_STATE_BACKTRACKING);
   public static final Set<String> GENERAL_KINDS = Set.of(
      KIND_GENERAL_MAIN_FLOW, KIND_GENERAL_NEGATIVE, KIND_GENERAL_BOUNDARY);
   public static final Set<String> VALUE_REQUIRED_KINDS = Set.of(
      KIND_MODULE, KIND_API_REQUIRED_PARAMETER, KIND_API_OPTIONAL_PARAMETER,
      KIND_API_ERROR_CODE, KIND_API_CREDENTIAL);

   private static final List<String> COVERAGE_KEYS =
      List.of("id", "kind", "value", "description");
   private static final List<String> PERFORMANCE_KEYS =
      List.of("id", "scenario", "metric", "threshold", "environment", "passCriteria", "load");
   private static final List<String> CONFLICT_KEYS = List.of("id", "description");
   private static final List<String> PAGE_KEYS =
      List.of("pageId", "module", "testPointIds", "caseIds");

   public DesignEvidence {
      if (evidenceLevel == null || !EVIDENCE_LEVELS.contains(evidenceLevel)) {
         throw new IllegalArgumentException(
            "evidenceLevel must be one of " + EVIDENCE_LEVELS + ", not " + evidenceLevel);
      }
      if (requirementsDigest == null || !requirementsDigest.matches("[0-9a-f]{64}")) {
         throw new IllegalArgumentException(
            "requirementsDigest must be the 64-character lowercase R digest");
      }
      modules = copyStrings(modules, "modules");
      coverageRequirements = List.copyOf(
         Objects.requireNonNull(coverageRequirements, "coverageRequirements"));
      performanceTargets = List.copyOf(
         Objects.requireNonNull(performanceTargets, "performanceTargets"));
      sourceConflicts = List.copyOf(Objects.requireNonNull(sourceConflicts, "sourceConflicts"));
      pageMatrix = List.copyOf(Objects.requireNonNull(pageMatrix, "pageMatrix"));
   }

   /**
    * Parse and validate the approved structured evidence. Any missing, injected, unknown or
    * internally inconsistent entry fails closed; the value is not usable for a design.
    */
   public static DesignEvidence fromApprovedMap(Map<String, Object> raw, String digest) {
      List<String> errors = validateMap(raw);
      if (!errors.isEmpty()) {
         throw new IllegalArgumentException(
            "approved design_evidence is invalid: " + String.join("; ", errors));
      }
      String level = text(raw.get("evidenceLevel"));
      List<String> modules = strings(raw.get("modules"));
      List<CoverageRequirement> coverage = new ArrayList<>();
      for (Map<String, Object> row : maps(raw.get("coverageRequirements"))) {
         coverage.add(new CoverageRequirement(text(row.get("id")), text(row.get("kind")),
            text(row.get("value")), text(row.get("description"))));
      }
      List<PerformanceTarget> performance = new ArrayList<>();
      for (Map<String, Object> row : maps(raw.get("performanceTargets"))) {
         performance.add(new PerformanceTarget(text(row.get("id")), text(row.get("scenario")),
            text(row.get("metric")), text(row.get("threshold")), text(row.get("environment")),
            text(row.get("passCriteria")), text(row.get("load"))));
      }
      List<SourceConflict> conflicts = new ArrayList<>();
      for (Map<String, Object> row : maps(raw.get("sourceConflicts"))) {
         conflicts.add(new SourceConflict(text(row.get("id")), text(row.get("description"))));
      }
      List<PageEvidence> pages = new ArrayList<>();
      for (Map<String, Object> row : maps(raw.get("pageMatrix"))) {
         pages.add(new PageEvidence(text(row.get("pageId")), text(row.get("module")),
            strings(row.get("testPointIds")), strings(row.get("caseIds"))));
      }
      return new DesignEvidence(level, digest, modules, coverage, performance, conflicts, pages);
   }

   /**
    * Structural and cross-field validation for the approved structured evidence. Returned
    * messages are deterministic; an empty list is the only acceptable result.
    */
   public static List<String> validateMap(Map<String, Object> raw) {
      List<String> errors = new ArrayList<>();
      if (raw == null) {
         errors.add("design_evidence must be an object");
         return errors;
      }
      for (String key : raw.keySet()) {
         if (!EVIDENCE_KEYS.contains(key)) {
            errors.add("unknown design_evidence key: " + key);
         }
      }
      for (String key : EVIDENCE_KEYS) {
         if (!raw.containsKey(key)) {
            errors.add("design_evidence." + key + " is required");
         }
      }
      for (String key : List.of("modules", "coverageRequirements", "performanceTargets",
         "sourceConflicts", "pageMatrix")) {
         if (raw.containsKey(key) && !(raw.get(key) instanceof List<?>)) {
            errors.add("design_evidence." + key + " must be an array");
         }
      }
      if (raw.get("modules") instanceof List<?> list) {
         for (Object element : list) {
            if (!(element instanceof String)) {
               errors.add("modules entries must be strings");
            }
         }
      }
      String level = text(raw.get("evidenceLevel"));
      if (!EVIDENCE_LEVELS.contains(level)) {
         errors.add("evidenceLevel must be one of " + EVIDENCE_LEVELS);
      }
      List<String> modules = strings(raw.get("modules"));
      if (modules.isEmpty()) {
         errors.add("modules must be a nonempty array");
      }
      if (new LinkedHashSet<>(modules).size() != modules.size()) {
         errors.add("modules must be unique");
      }

      List<Map<String, Object>> coverage = maps(raw.get("coverageRequirements"));
      if (coverage.isEmpty()) {
         errors.add("coverageRequirements must be a nonempty array");
      }
      Set<String> ids = new LinkedHashSet<>();
      Set<String> kinds = new LinkedHashSet<>();
      Map<String, String> moduleCoverage = new LinkedHashMap<>();
      for (Map<String, Object> row : coverage) {
         if (row == null) {
            errors.add("coverageRequirements entries must be objects");
            continue;
         }
         for (String key : row.keySet()) {
            if (!COVERAGE_KEYS.contains(key)) {
               errors.add("unknown coverageRequirements key: " + key);
            }
         }
         for (String key : List.of("id", "kind")) {
            if (!row.containsKey(key)) {
               errors.add("coverageRequirements entry is missing field: " + key);
            }
         }
         String id = text(row.get("id"));
         String kind = text(row.get("kind"));
         String value = text(row.get("value"));
         if (id.isBlank()) {
            errors.add("coverage requirement id must not be blank");
         } else if (!ids.add(id)) {
            errors.add("duplicate test-point id: " + id);
         }
         if (!COVERAGE_KINDS.contains(kind)) {
            errors.add("unknown coverage requirement kind: " + kind);
         } else {
            kinds.add(kind);
         }
         if (VALUE_REQUIRED_KINDS.contains(kind) && value.isBlank()) {
            errors.add("coverage requirement " + id + " of kind " + kind
               + " requires a nonblank value");
         }
         for (String field : List.of("value", "description")) {
            if (row.containsKey(field) && !(row.get(field) instanceof String)) {
               errors.add("coverage requirement " + id + " field " + field
                  + " must be a string");
            }
         }
         if (KIND_MODULE.equals(kind) && !modules.contains(value)) {
            errors.add("module coverage value is not an approved module: " + value);
         }
         if (KIND_MODULE.equals(kind)) {
            moduleCoverage.put(value, id);
         }
      }
      for (String kind : GENERAL_KINDS) {
         if (!kinds.contains(kind)) {
            errors.add("general methods always apply: missing coverage requirement " + kind);
         }
      }
      for (String module : modules) {
         if (!moduleCoverage.containsKey(module)) {
            errors.add("approved module has no coverage requirement: " + module);
         }
      }

      List<Map<String, Object>> performance = maps(raw.get("performanceTargets"));
      Set<String> performanceIds = new LinkedHashSet<>();
      for (Map<String, Object> row : performance) {
         if (row == null) {
            errors.add("performanceTargets entries must be objects");
            continue;
         }
         keys(row, PERFORMANCE_KEYS, "performanceTargets", errors);
         String id = text(row.get("id"));
         if (id.isBlank()) {
            errors.add("performance target id must not be blank");
         } else if (!performanceIds.add(id)) {
            errors.add("duplicate performance target id: " + id);
         }
         if (!ids.add(id)) {
            errors.add("duplicate test-point id: " + id);
         }
         for (String field : PERFORMANCE_KEYS) {
            if (!(row.get(field) instanceof String)) {
               errors.add("performance target " + id + " field " + field + " must be a string");
            }
         }
      }

      List<Map<String, Object>> conflicts = maps(raw.get("sourceConflicts"));
      Set<String> conflictIds = new LinkedHashSet<>();
      for (Map<String, Object> row : conflicts) {
         if (row == null) {
            errors.add("sourceConflicts entries must be objects");
            continue;
         }
         keys(row, CONFLICT_KEYS, "sourceConflicts", errors);
         String id = text(row.get("id"));
         if (id.isBlank()) {
            errors.add("source conflict id must not be blank");
         } else if (!conflictIds.add(id)) {
            errors.add("duplicate source conflict id: " + id);
         }
         if (!ids.add(id)) {
            errors.add("duplicate test-point id: " + id);
         }
         if (!(row.get("description") instanceof String)) {
            errors.add("source conflict " + id + " description must be a string");
         }
      }

      List<Map<String, Object>> pages = maps(raw.get("pageMatrix"));
      Set<String> pageIds = new LinkedHashSet<>();
      Set<String> knownPoints = new LinkedHashSet<>(ids);
      knownPoints.removeAll(conflictIds);
      for (Map<String, Object> row : pages) {
         if (row == null) {
            errors.add("pageMatrix entries must be objects");
            continue;
         }
         keys(row, PAGE_KEYS, "pageMatrix", errors);
         String pageId = text(row.get("pageId"));
         if (pageId.isBlank()) {
            errors.add("pageMatrix pageId must not be blank");
         } else if (!pageIds.add(pageId)) {
            errors.add("duplicate page id: " + pageId);
         }
         String pageModule = text(row.get("module"));
         if (pageModule.isBlank()) {
            errors.add("pageMatrix " + pageId + " module must not be blank");
         } else if (!modules.contains(pageModule)) {
            errors.add("pageMatrix " + pageId + " module is not approved: " + pageModule);
         }
         for (String field : List.of("testPointIds", "caseIds")) {
            if (row.containsKey(field) && !(row.get(field) instanceof List<?>)) {
               errors.add("pageMatrix " + pageId + " " + field + " must be an array");
            }
            if (row.get(field) instanceof List<?> list) {
               for (Object element : list) {
                  if (!(element instanceof String)) {
                     errors.add("pageMatrix " + pageId + " " + field
                        + " entries must be strings");
                  }
               }
            }
         }
         for (String point : strings(row.get("testPointIds"))) {
            if (!knownPoints.contains(point)) {
               errors.add("pageMatrix " + pageId + " links unknown test point: " + point);
            }
         }
      }
      return errors;
   }

   public boolean formalScope() {
      return !"L0".equals(evidenceLevel);
   }

   public record CoverageRequirement(String id, String kind, String value, String description) {

      public CoverageRequirement {
         requireNonBlank("id", id);
         requireNonBlank("kind", kind);
         value = value == null ? "" : value;
         description = description == null ? "" : description;
      }

      public String issueCode() {
         return switch (kind) {
            case KIND_MODULE -> "module.coverage.missing:" + value;
            case KIND_GENERAL_MAIN_FLOW -> "general.main-flow.required";
            case KIND_GENERAL_NEGATIVE -> "general.negative.required";
            case KIND_GENERAL_BOUNDARY -> "general.boundary.required";
            case KIND_API_REQUIRED_PARAMETER -> "api.required-parameter.missing:" + value;
            case KIND_API_OPTIONAL_PARAMETER -> "api.optional-parameter.untested:" + value;
            case KIND_API_ERROR_CODE -> "api.error-code.missing:" + value;
            case KIND_API_CREDENTIAL -> "api.credential.untested:" + value;
            case KIND_API_TENANT_ISOLATION -> "api.tenant-isolation.required";
            case KIND_API_IDEMPOTENCY -> "api.idempotency.required";
            case KIND_API_NO_DIRTY_DATA -> "data.no-dirty-data.required";
            case KIND_STATE_INTERRUPTION -> "state.interruption.required";
            case KIND_STATE_BACKTRACKING -> "state.backtracking.required";
            case KIND_SOURCE_CONFLICT -> "source.effective-change.conflict:" + value;
            default -> "coverage.requirement.unknown:" + kind;
         };
      }
   }

   public record PerformanceTarget(
      String id,
      String scenario,
      String metric,
      String threshold,
      String environment,
      String passCriteria,
      String load
   ) {

      public PerformanceTarget {
         requireNonBlank("id", id);
         scenario = scenario == null ? "" : scenario;
         metric = metric == null ? "" : metric;
         threshold = threshold == null ? "" : threshold;
         environment = environment == null ? "" : environment;
         passCriteria = passCriteria == null ? "" : passCriteria;
         load = load == null ? "" : load;
      }

      public boolean measurable() {
         return !blank(scenario) && !blank(metric) && !blank(threshold)
            && !blank(environment) && !blank(passCriteria) && !blank(load);
      }
   }

   public record SourceConflict(String id, String description) {

      public SourceConflict {
         requireNonBlank("id", id);
         description = description == null ? "" : description;
      }
   }

   public record PageEvidence(String pageId, String module, List<String> testPointIds,
                              List<String> caseIds) {

      public PageEvidence {
         requireNonBlank("pageId", pageId);
         module = module == null ? "" : module;
         testPointIds = copyStrings(testPointIds, "testPointIds");
         caseIds = copyStrings(caseIds, "caseIds");
      }
   }

   private static void keys(Map<String, Object> row, List<String> allowed, String path,
                            List<String> errors) {
      for (String key : row.keySet()) {
         if (!allowed.contains(key)) {
            errors.add("unknown " + path + " key: " + key);
         }
      }
      for (String key : allowed) {
         if (!row.containsKey(key)) {
            errors.add(path + " entry is missing field: " + key);
         }
      }
   }

   private static List<String> copyStrings(List<String> values, String name) {
      List<String> copy = new ArrayList<>(Objects.requireNonNull(values, name));
      for (String value : copy) {
         if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not contain blank values");
         }
      }
      return List.copyOf(copy);
   }

   @SuppressWarnings("unchecked")
   private static List<Map<String, Object>> maps(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<Map<String, Object>> maps = new ArrayList<>();
      for (Object element : list) {
         if (element instanceof Map<?, ?> map) {
            maps.add((Map<String, Object>) map);
         } else {
            maps.add(null);
         }
      }
      return maps;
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
      return List.copyOf(values);
   }

   private static String text(Object value) {
      return value instanceof String text ? text : "";
   }

   private static void requireNonBlank(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }
}
