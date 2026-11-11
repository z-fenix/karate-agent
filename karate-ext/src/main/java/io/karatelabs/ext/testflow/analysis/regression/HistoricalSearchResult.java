package io.karatelabs.ext.testflow.analysis.regression;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Deterministic outcome of one historical-Bug search.
 *
 * <p>{@code performed} is true for every regression request, including a no-match result. The
 * query terms are always retained. A historical match is a reference/hypothesis only, never
 * current-defect evidence.</p>
 */
public record HistoricalSearchResult(
   boolean performed,
   List<String> queryTerms,
   List<Match> matches,
   String noMatchText
) {

   public static final String NO_MATCH = "无";

   public HistoricalSearchResult {
      queryTerms = queryTerms == null ? List.of() : List.copyOf(queryTerms);
      matches = matches == null ? List.of() : List.copyOf(matches);
      if (performed && matches.isEmpty() && noMatchText == null) {
         noMatchText = NO_MATCH;
      }
   }

   public static HistoricalSearchResult performed(List<String> terms, List<Match> matches) {
      return new HistoricalSearchResult(true, terms, matches,
         matches == null || matches.isEmpty() ? NO_MATCH : null);
   }

   public static HistoricalSearchResult notPerformed() {
      return new HistoricalSearchResult(false, List.of(), List.of(), NO_MATCH);
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("performed", performed);
      value.put("queryTerms", queryTerms);
      List<Map<String, Object>> rows = new ArrayList<>();
      for (Match match : matches) {
         rows.add(match.toMap());
      }
      value.put("matches", rows);
      value.put("noMatchText", noMatchText);
      return value;
   }

   public static HistoricalSearchResult fromMap(Map<String, Object> value) {
      List<Match> matches = new ArrayList<>();
      Object raw = value.get("matches");
      if (raw instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof Map<?, ?> map) {
               Map<String, Object> row = new LinkedHashMap<>();
               map.forEach((key, item) -> row.put(String.valueOf(key), item));
               matches.add(Match.fromMap(row));
            }
         }
      }
      return new HistoricalSearchResult(Boolean.TRUE.equals(value.get("performed")),
         strings(value.get("queryTerms")), matches, string(value.get("noMatchText")));
   }

   /**
    * A versioned historical Bug hit. {@code matchedTerms} records exactly why it matched so the
    * reference can be traced back to the supplied library.
    */
   public record Match(
      String bugId,
      String title,
      String module,
      String risk,
      List<String> matchedTerms
   ) {
      public Match {
         Objects.requireNonNull(bugId, "bugId");
         Objects.requireNonNull(title, "title");
         Objects.requireNonNull(module, "module");
         Objects.requireNonNull(risk, "risk");
         matchedTerms = matchedTerms == null ? List.of() : List.copyOf(matchedTerms);
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("bugId", bugId);
         value.put("title", title);
         value.put("module", module);
         value.put("risk", risk);
         value.put("matchedTerms", matchedTerms);
         return value;
      }

      public static Match fromMap(Map<String, Object> value) {
         return new Match(string(value.get("bugId")), string(value.get("title")),
            string(value.get("module")), string(value.get("risk")),
            strings(value.get("matchedTerms")));
      }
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
