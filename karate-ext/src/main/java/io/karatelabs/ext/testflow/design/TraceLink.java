package io.karatelabs.ext.testflow.design;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A design-time association. Empty dimensions preserve unresolved legacy references. */
public record TraceLink(String requirementCriterion, String testPointId, List<String> plannedAssertions) {

   public TraceLink {
      plannedAssertions = List.copyOf(plannedAssertions);
   }

   public Map<String, Object> toMap() {
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("requirementCriterion", requirementCriterion);
      row.put("testPointId", testPointId);
      row.put("plannedAssertions", plannedAssertions);
      return row;
   }

   /** Project validated canonical metadata, including cases authored before traceLinks existed. */
   public static List<TraceLink> forCase(CanonicalCase value) {
      if (value.metadata().containsKey("traceLinks")) {
         return CanonicalCaseValidator.readTraceLinks(value);
      }

      List<String> criteria = value.metadataStrings("requirementCriteria").stream().distinct().toList();
      List<String> points = value.metadataStrings("testPointIds").stream().distinct().toList();
      if (criteria.size() == 1 && points.size() == 1) {
         return List.of(new TraceLink(criteria.getFirst(), points.getFirst(),
            value.metadataStrings("assertionPlan")));
      }
      List<TraceLink> links = new ArrayList<>();
      if (criteria.size() == 1 && !points.isEmpty()) {
         for (String point : points) {
            links.add(new TraceLink(criteria.getFirst(), point, List.of()));
         }
      } else if (points.size() == 1 && !criteria.isEmpty()) {
         for (String criterion : criteria) {
            links.add(new TraceLink(criterion, points.getFirst(), List.of()));
         }
      } else {
         for (String criterion : criteria) {
            links.add(new TraceLink(criterion, "", List.of()));
         }
         for (String point : points) {
            links.add(new TraceLink("", point, List.of()));
         }
      }
      return List.copyOf(links);
   }
}
