package io.karatelabs.ext.testflow.analysis.regression;

import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Deterministic historical-Bug search terms. Terms are preserved verbatim even when nothing
 * matches, so a no-match result can still show what was searched (the report records {@code 无}).
 */
public record HistoricalQuery(
   List<String> terms,
   List<String> modules,
   String changeType
) {

   public HistoricalQuery {
      terms = clean(terms);
      modules = clean(modules);
   }

   private static List<String> clean(List<String> values) {
      if (values == null) {
         return List.of();
      }
      Set<String> unique = new LinkedHashSet<>();
      for (String value : values) {
         if (value != null && !value.isBlank()) {
            unique.add(value);
         }
      }
      return List.copyOf(unique);
   }
}
