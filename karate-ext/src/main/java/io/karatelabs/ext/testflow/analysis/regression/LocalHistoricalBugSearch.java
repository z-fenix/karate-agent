package io.karatelabs.ext.testflow.analysis.regression;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Deterministic, offline historical-Bug search over an explicitly supplied library.
 *
 * <p>A Bug matches when its module equals one of the query modules or one of the query terms
 * occurs in its title, module, tags or keywords. Results preserve library order and the exact
 * matched terms. The search is always performed; an empty/no-match library is not a stop reason
 * and the query terms remain in the result. It performs no tracker/network/database access.</p>
 */
public final class LocalHistoricalBugSearch implements HistoricalBugSearch {

   private final List<HistoricalBug> library;

   public LocalHistoricalBugSearch(List<HistoricalBug> library) {
      this.library = library == null ? List.of() : List.copyOf(library);
   }

   @Override
   public HistoricalSearchResult search(HistoricalQuery query) {
      Objects.requireNonNull(query, "query");
      List<HistoricalSearchResult.Match> matches = new ArrayList<>();
      for (HistoricalBug bug : library) {
         Set<String> matched = new LinkedHashSet<>();
         for (String module : query.modules()) {
            if (module.equalsIgnoreCase(bug.module())) {
               matched.add(module);
            }
         }
         for (String term : query.terms()) {
            if (matchesTerm(bug, term)) {
               matched.add(term);
            }
         }
         if (!matched.isEmpty()) {
            matches.add(new HistoricalSearchResult.Match(bug.bugId(), bug.title(),
               bug.module(), bug.risk(), List.copyOf(matched)));
         }
      }
      return HistoricalSearchResult.performed(query.terms(), matches);
   }

   private static boolean matchesTerm(HistoricalBug bug, String term) {
      if (term == null || term.isBlank()) {
         return false;
      }
      String needle = term.toLowerCase(Locale.ROOT);
      return contains(bug.title(), needle) || contains(bug.module(), needle)
         || anyContains(bug.tags(), needle) || anyContains(bug.keywords(), needle);
   }

   private static boolean anyContains(List<String> values, String needle) {
      for (String value : values) {
         if (contains(value, needle)) {
            return true;
         }
      }
      return false;
   }

   private static boolean contains(String value, String needle) {
      return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
   }
}
