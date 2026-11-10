package io.karatelabs.ext.testflow.design;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Trusted projection of the verified current R approval that the Design gate must cover.
 *
 * <p>The evidence is produced by the control plane from the approved snapshot, never by the stage
 * agent. The designer checks that {@link #requirementsDigest()} equals the approval digest, so a
 * caller cannot add requirements or drop evidence minima while the model designs. Every entry is
 * an explicit minimum: a test point id that a formal case must reference through
 * {@code metadata.testPointIds}.</p>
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

   public DesignEvidence withRequirementsDigest(String digest) {
      return new DesignEvidence(evidenceLevel, digest, modules, coverageRequirements,
         performanceTargets, sourceConflicts, pageMatrix);
   }

   public boolean formalScope() {
      return !"L0".equals(evidenceLevel);
   }

   /**
    * One deterministic coverage minimum. {@link #id()} is the test point id a formal case must
    * reference; {@link #issueCode()} is the stable machine-readable finding when it is missing.
    */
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

   /**
    * An approved performance target. A target is measurable only when every contract element the
    * reference standard requires is explicit; otherwise a formal performance case is forbidden and
    * the design must stay a candidate with a nonempty gap or {@code notMeasured}.
    */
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

   /** A source/effective-rule conflict that may only be carried by a candidate gap. */
   public record SourceConflict(String id, String description) {

      public SourceConflict {
         requireNonBlank("id", id);
         description = description == null ? "" : description;
      }
   }

   /** A prototype page link that must point at real formal cases and covered test points. */
   public record PageEvidence(String pageId, String module, List<String> testPointIds,
                              List<String> caseIds) {

      public PageEvidence {
         requireNonBlank("pageId", pageId);
         module = module == null ? "" : module;
         testPointIds = copyStrings(testPointIds, "testPointIds");
         caseIds = copyStrings(caseIds, "caseIds");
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

   private static void requireNonBlank(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }
}
