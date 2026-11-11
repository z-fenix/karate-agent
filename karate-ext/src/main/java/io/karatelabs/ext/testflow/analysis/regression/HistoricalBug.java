package io.karatelabs.ext.testflow.analysis.regression;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One entry from the explicitly supplied historical Bug library.
 *
 * <p>It is inert reference data. A match may raise a regression risk floor or add a related-Bug
 * reference, but it is never current-defect evidence and its root cause is never copied into the
 * current analysis.</p>
 */
public record HistoricalBug(
   String bugId,
   String title,
   String module,
   String risk,
   List<String> tags,
   List<String> keywords
) {

   public HistoricalBug {
      Objects.requireNonNull(bugId, "bugId");
      if (bugId.isBlank()) {
         throw new IllegalArgumentException("historical Bug id must not be blank");
      }
      Objects.requireNonNull(title, "title");
      Objects.requireNonNull(module, "module");
      if (!RegressionScenario.RISKS.contains(risk)) {
         throw new IllegalArgumentException(
            "historical Bug risk must be one of " + RegressionScenario.RISKS + ", not " + risk);
      }
      tags = tags == null ? List.of() : List.copyOf(tags);
      keywords = keywords == null ? List.of() : List.copyOf(keywords);
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("bugId", bugId);
      value.put("title", title);
      value.put("module", module);
      value.put("risk", risk);
      value.put("tags", tags);
      value.put("keywords", keywords);
      return value;
   }

   public static HistoricalBug fromMap(Map<String, Object> value) {
      return new HistoricalBug(string(value.get("bugId")), string(value.get("title")),
         string(value.get("module")), string(value.get("risk")),
         strings(value.get("tags")), strings(value.get("keywords")));
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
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
      return values;
   }
}
