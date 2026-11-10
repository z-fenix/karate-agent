package io.karatelabs.ext.testflow.design;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Deterministic coverage gate for design evidence.
 *
 * <p>The gate checks presence, disposition and isolation, not business correctness. A coverage
 * minimum is satisfied only by a <em>formal</em> case whose {@code metadata.testPointIds} names the
 * evidence id. Every approved module needs a formal or candidate disposition, no design may persist
 * with zero cases, an incomplete performance target must stay a candidate gap/{@code notMeasured},
 * and source/effective-rule conflicts may only be carried by a nonempty candidate gap.</p>
 */
public final class DesignCoverageValidator {

   public List<ValidationIssue> validate(DesignEvidence evidence, List<CanonicalCase> cases) {
      List<ValidationIssue> issues = new ArrayList<>();
      if (evidence == null) {
         issues.add(ValidationIssue.of("evidence.required",
            "design coverage requires an explicit approved evidence projection"));
         return List.copyOf(issues);
      }
      List<CanonicalCase> safeCases = cases == null ? List.of() : cases;

      if (!evidence.formalScope() && safeCases.stream().anyMatch(CanonicalCase::formal)) {
         issues.add(ValidationIssue.of("evidenceLevel.L0.formal.forbidden",
            "L0 evidence must not produce formal cases"));
      }

      if (safeCases.isEmpty() && (!evidence.modules().isEmpty()
         || !evidence.coverageRequirements().isEmpty()
         || !evidence.performanceTargets().isEmpty())) {
         issues.add(ValidationIssue.of("design.cases.required",
            "approved design evidence declares modules or minima; zero cases cannot bypass them"));
      }

      for (String module : evidence.modules()) {
         boolean disposition = safeCases.stream().anyMatch(value -> module.equals(value.module())
            && (value.formal() || (value.candidate() && !blank(value.gap()))));
         if (!disposition) {
            issues.add(ValidationIssue.of("module.disposition.missing:" + module,
               "approved module has no formal or candidate case disposition: " + module));
         }
      }

      Set<String> conflictIds = new LinkedHashSet<>();
      for (DesignEvidence.SourceConflict conflict : evidence.sourceConflicts()) {
         conflictIds.add(conflict.id());
      }

      for (DesignEvidence.CoverageRequirement requirement : evidence.coverageRequirements()) {
         if (DesignEvidence.KIND_SOURCE_CONFLICT.equals(requirement.kind())) {
            String conflictId = blank(requirement.value()) ? requirement.id() : requirement.value();
            if (!conflictIds.contains(conflictId)) {
               issues.add(ValidationIssue.of(
                  "source.effective-change.conflict.unknown:" + conflictId,
                  "coverage requirement names an unknown source conflict: " + conflictId));
            } else {
               enforceConflict(conflictId, safeCases, issues);
            }
            continue;
         }
         boolean covered = safeCases.stream().anyMatch(value -> value.formal()
            && value.metadataStrings("testPointIds").contains(requirement.id()));
         if (!covered) {
            issues.add(ValidationIssue.of(requirement.issueCode(),
               "no formal case covers test point " + requirement.id()
                  + " (" + requirement.description() + ")"));
         }
      }
      for (String conflictId : conflictIds) {
         boolean encoded = evidence.coverageRequirements().stream()
            .anyMatch(requirement -> DesignEvidence.KIND_SOURCE_CONFLICT.equals(requirement.kind())
               && conflictId.equals(blank(requirement.value())
                  ? requirement.id() : requirement.value()));
         if (!encoded) {
            enforceConflict(conflictId, safeCases, issues);
         }
      }

      for (DesignEvidence.PerformanceTarget target : evidence.performanceTargets()) {
         if (target.measurable()) {
            continue;
         }
         boolean disposition = safeCases.stream().anyMatch(value -> value.candidate()
            && !blank(value.gap())
            && value.metadataStrings("testPointIds").contains(target.id()));
         if (!disposition) {
            issues.add(ValidationIssue.of("performance.measurable-target.required",
               "incomplete performance target " + target.id()
                  + " must stay a candidate gap or explicit notMeasured"));
         }
      }
      for (CanonicalCase value : safeCases) {
         if (!value.formal() || !"performance".equals(value.metadataText("caseType"))) {
            continue;
         }
         List<String> references = value.metadataStrings("testPointIds");
         boolean measurable = !references.isEmpty() && evidence.performanceTargets().stream()
            .filter(DesignEvidence.PerformanceTarget::measurable)
            .anyMatch(target -> references.contains(target.id()));
         if (!measurable) {
            issues.add(ValidationIssue.of("performance.measurable-target.required",
               "formal performance case " + value.caseId() + " requires an approved measurable "
                  + "target with metric, threshold, environment, load and pass criteria"));
         }
      }

      for (DesignEvidence.PageEvidence page : evidence.pageMatrix()) {
         if (page.testPointIds().isEmpty() && page.caseIds().isEmpty()) {
            issues.add(ValidationIssue.of("page-matrix.link.required:" + page.pageId(),
               "page " + page.pageId() + " must link a test point or a formal case"));
         }
         for (String testPointId : page.testPointIds()) {
            boolean covered = safeCases.stream().anyMatch(value -> value.formal()
               && value.metadataStrings("testPointIds").contains(testPointId));
            if (!covered) {
               issues.add(ValidationIssue.of("page-matrix.test-point.missing:" + testPointId,
                  "page " + page.pageId() + " links an uncovered test point " + testPointId));
            }
         }
         for (String caseId : page.caseIds()) {
            boolean present = safeCases.stream().anyMatch(value -> value.formal()
               && value.caseId().equals(caseId));
            if (!present) {
               issues.add(ValidationIssue.of("page-matrix.case.missing:" + caseId,
                  "page " + page.pageId() + " links a missing formal case " + caseId));
            }
         }
      }

      return List.copyOf(issues);
   }

   private static void enforceConflict(String conflictId, List<CanonicalCase> cases,
                                       List<ValidationIssue> issues) {
      boolean candidateGap = cases.stream().anyMatch(value -> value.candidate()
         && !blank(value.gap())
         && value.metadataStrings("testPointIds").contains(conflictId));
      boolean formal = cases.stream().anyMatch(value -> value.formal()
         && value.metadataStrings("testPointIds").contains(conflictId));
      if (!candidateGap || formal) {
         issues.add(ValidationIssue.of("source.effective-change.conflict:" + conflictId,
            "effective-rule conflict must stay a candidate gap: " + conflictId));
      }
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank()
         || Objects.equals("", value);
   }
}
