package io.karatelabs.ext.testflow.design;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Deterministic coverage gate for design evidence.
 *
 * <p>The gate checks presence and isolation, not business correctness. A coverage minimum is
 * satisfied only by a <em>formal</em> case whose {@code metadata.testPointIds} names the evidence
 * id, so a model cannot satisfy a minimum with candidate material or a prose claim. Performance
 * acceptance additionally requires an explicitly measurable approved target; missing target,
 * environment, load or pass criteria keep the item a candidate gap/{@code notMeasured}. Source and
 * effective-rule conflicts may only be carried by a nonempty candidate gap, never a formal case.</p>
 */
public final class DesignCoverageValidator {

   public List<ValidationIssue> validate(DesignEvidence evidence, List<CanonicalCase> cases) {
      List<ValidationIssue> issues = new ArrayList<>();
      LinkedHashSet<String> emitted = new LinkedHashSet<>();
      if (evidence == null) {
         add(issues, emitted, "evidence.required",
            "design coverage requires an explicit evidence projection");
         return List.copyOf(issues);
      }
      List<CanonicalCase> safeCases = cases == null ? List.of() : cases;

      if (!evidence.formalScope() && safeCases.stream().anyMatch(CanonicalCase::formal)) {
         add(issues, emitted, "evidenceLevel.L0.formal.forbidden",
            "L0 evidence must not produce formal cases");
      }

      for (DesignEvidence.CoverageRequirement requirement : evidence.coverageRequirements()) {
         if (DesignEvidence.KIND_SOURCE_CONFLICT.equals(requirement.kind())) {
            boolean candidateGap = safeCases.stream().anyMatch(value -> value.candidate()
               && !blank(value.gap())
               && value.metadataStrings("testPointIds").contains(requirement.id()));
            boolean formal = safeCases.stream().anyMatch(value -> value.formal()
               && value.metadataStrings("testPointIds").contains(requirement.id()));
            if (!candidateGap || formal) {
               add(issues, emitted, requirement.issueCode(),
                  "effective-rule conflict must stay a candidate gap: " + requirement.id());
            }
            continue;
         }
         boolean covered = safeCases.stream().anyMatch(value -> value.formal()
            && value.metadataStrings("testPointIds").contains(requirement.id()));
         if (!covered) {
            add(issues, emitted, requirement.issueCode(),
               "no formal case covers test point " + requirement.id()
                  + " (" + requirement.description() + ")");
         }
      }

      for (CanonicalCase value : safeCases) {
         if (!value.formal() || !"performance".equals(value.metadataText("caseType"))) {
            continue;
         }
         List<String> references = value.metadataStrings("testPointIds");
         boolean measurable = evidence.performanceTargets().stream()
            .filter(DesignEvidence.PerformanceTarget::measurable)
            .anyMatch(target -> references.isEmpty() || references.contains(target.id()));
         if (!measurable) {
            add(issues, emitted, "performance.measurable-target.required",
               "formal performance case " + value.caseId()
                  + " requires an approved measurable target (metric, threshold, environment, "
                  + "load and pass criteria)");
         }
      }

      for (DesignEvidence.PageEvidence page : evidence.pageMatrix()) {
         if (page.testPointIds().isEmpty() && page.caseIds().isEmpty()) {
            add(issues, emitted, "page-matrix.link.required:" + page.pageId(),
               "page " + page.pageId() + " must link a test point or a formal case");
         }
         for (String testPointId : page.testPointIds()) {
            boolean covered = safeCases.stream().anyMatch(value -> value.formal()
               && value.metadataStrings("testPointIds").contains(testPointId));
            if (!covered) {
               add(issues, emitted, "page-matrix.test-point.missing:" + testPointId,
                  "page " + page.pageId() + " links an uncovered test point " + testPointId);
            }
         }
         for (String caseId : page.caseIds()) {
            boolean present = safeCases.stream().anyMatch(value -> value.formal()
               && value.caseId().equals(caseId));
            if (!present) {
               add(issues, emitted, "page-matrix.case.missing:" + caseId,
                  "page " + page.pageId() + " links a missing formal case " + caseId);
            }
         }
      }

      return List.copyOf(issues);
   }

   private static void add(List<ValidationIssue> issues, Set<String> emitted, String code,
                           String message) {
      if (emitted.add(code)) {
         issues.add(ValidationIssue.of(code, message));
      }
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }
}
