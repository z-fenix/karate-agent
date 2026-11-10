package io.karatelabs.ext.testflow.design;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/**
 * Immutable result of deterministic grouping.
 *
 * <p>Primary suites are a partition of the canonical cases by verification target
 * ({@code functional/api/performance/ui/unclassified}). Automation and explicit smoke/regression
 * suites are ID-reference views: they point at canonical case IDs and never create a case or a
 * new ID, so they cannot inflate {@link #uniqueFormalCount()}.</p>
 *
 * <p>The top-level {@code analysis[]} projection from a normalized legacy document is retained
 * verbatim (source sheet, one-based row, column and value). Analysis rows are never cases.</p>
 */
public record GroupedCases(
   List<CanonicalCase> cases,
   List<SuiteView> views,
   List<JsonNode> analysis
) {

   public static final String PRIMARY = "primary";
   public static final String AUTOMATION = "automation";
   public static final String SUITE = "suite";

   public GroupedCases {
      cases = List.copyOf(cases);
      views = List.copyOf(views);
      analysis = copyAnalysis(analysis);
   }

   /** Defensive copy: callers cannot mutate the retained analysis rows. */
   @Override
   public List<JsonNode> analysis() {
      return copyAnalysis(analysis);
   }

   /** Unique formal IDs only; reference views and candidates never add to this number. */
   public int uniqueFormalCount() {
      Set<String> ids = new LinkedHashSet<>();
      for (CanonicalCase value : cases) {
         if (value.formal()) {
            ids.add(value.caseId());
         }
      }
      return ids.size();
   }

   /** Unique candidate IDs only; the formal and candidate sets are counted separately. */
   public int uniqueCandidateCount() {
      Set<String> ids = new LinkedHashSet<>();
      for (CanonicalCase value : cases) {
         if (value.candidate()) {
            ids.add(value.caseId());
         }
      }
      return ids.size();
   }

   public SuiteView view(String name) {
      for (SuiteView view : views) {
         if (view.name().equals(name)) {
            return view;
         }
      }
      throw new IllegalArgumentException("unknown grouping view: " + name);
   }

   public List<String> viewNames() {
      List<String> names = new ArrayList<>();
      for (SuiteView view : views) {
         names.add(view.name());
      }
      return List.copyOf(names);
   }

   static List<JsonNode> copyAnalysis(List<JsonNode> rows) {
      List<JsonNode> copy = new ArrayList<>();
      for (JsonNode row : rows) {
         copy.add(row.deepCopy());
      }
      return Collections.unmodifiableList(copy);
   }

   /**
    * A named reference view. {@code caseIds} is ordered by canonical base order and contains
    * unique IDs. Selection reasons are keyed by case ID for smoke/regression and automation views.
    */
   public record SuiteView(
      String name,
      String kind,
      List<String> caseIds,
      List<String> formalCaseIds,
      List<String> candidateCaseIds,
      Map<String, String> selectionReasons
   ) {

      public SuiteView {
         Objects.requireNonNull(name, "name");
         Objects.requireNonNull(kind, "kind");
         caseIds = List.copyOf(caseIds);
         formalCaseIds = List.copyOf(formalCaseIds);
         candidateCaseIds = List.copyOf(candidateCaseIds);
         selectionReasons = Collections.unmodifiableMap(
            new LinkedHashMap<>(selectionReasons));
      }
   }
}
