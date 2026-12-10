package io.karatelabs.ext.testflow.design;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Validated Design stage result.
 *
 * <p>The five conceptual parts are intentionally separate: {@code formalCases} are the only cases a
 * later T gate may approve and execute, {@code candidateCases} keep their nonempty gaps,
 * {@code testPoints} and {@code traceability} preserve the evidence chain, and {@code pageMatrix}
 * records the prototype page links that were actually covered. There is no second case model here;
 * both case lists contain the same {@link CanonicalCase} type the rest of the flow uses.</p>
 */
public record DesignResult(
   List<CanonicalCase> formalCases,
   List<CanonicalCase> candidateCases,
   List<TestPoint> testPoints,
   List<Traceability> traceability,
   List<PageMatrixEntry> pageMatrix
) {

   public DesignResult {
      formalCases = copy(formalCases, "formalCases");
      candidateCases = copy(candidateCases, "candidateCases");
      testPoints = List.copyOf(Objects.requireNonNull(testPoints, "testPoints"));
      traceability = List.copyOf(Objects.requireNonNull(traceability, "traceability"));
      pageMatrix = List.copyOf(Objects.requireNonNull(pageMatrix, "pageMatrix"));
      for (CanonicalCase value : formalCases) {
         if (!value.formal()) {
            throw new IllegalArgumentException(
               "formalCases contains a non-formal case: " + value.caseId());
         }
      }
      for (CanonicalCase value : candidateCases) {
         if (!value.candidate()) {
            throw new IllegalArgumentException(
               "candidateCases contains a non-candidate case: " + value.caseId());
         }
      }
   }

   public record TestPoint(String testPointId, String module, String description,
                           List<String> evidenceIds) {

      public TestPoint {
         requireNonBlank("testPointId", testPointId);
         module = module == null ? "" : module;
         description = description == null ? "" : description;
         evidenceIds = List.copyOf(evidenceIds == null ? List.of() : evidenceIds);
      }
   }

   public record Traceability(String requirementCriterion, String testPointId, List<String> caseIds,
                              List<String> sourceCitations, List<String> changeIds,
                              List<String> plannedAssertions) {

      public Traceability(String requirementCriterion, String testPointId, List<String> caseIds,
                          List<String> sourceCitations, List<String> changeIds) {
         this(requirementCriterion, testPointId, caseIds, sourceCitations, changeIds, List.of());
      }

      public Traceability {
         requirementCriterion = requirementCriterion == null ? "" : requirementCriterion;
         testPointId = testPointId == null ? "" : testPointId;
         caseIds = List.copyOf(caseIds == null ? List.of() : caseIds);
         sourceCitations = List.copyOf(sourceCitations == null ? List.of() : sourceCitations);
         plannedAssertions = List.copyOf(plannedAssertions);
         changeIds = List.copyOf(changeIds == null ? List.of() : changeIds);
      }
   }

   public record PageMatrixEntry(String pageId, String module, List<String> testPointIds,
                                 List<String> caseIds) {

      public PageMatrixEntry {
         requireNonBlank("pageId", pageId);
         module = module == null ? "" : module;
         testPointIds = List.copyOf(testPointIds == null ? List.of() : testPointIds);
         caseIds = List.copyOf(caseIds == null ? List.of() : caseIds);
      }
   }

   private static List<CanonicalCase> copy(List<CanonicalCase> values, String name) {
      List<CanonicalCase> copy = new ArrayList<>(Objects.requireNonNull(values, name));
      for (CanonicalCase value : copy) {
         Objects.requireNonNull(value, name + " must not contain null cases");
      }
      return List.copyOf(copy);
   }

   private static void requireNonBlank(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
   }
}
