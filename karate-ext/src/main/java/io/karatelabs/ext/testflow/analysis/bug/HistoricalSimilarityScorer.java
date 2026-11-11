package io.karatelabs.ext.testflow.analysis.bug;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Deterministic historical Bug similarity (§9.10.3).
 *
 * <p>The rules are fixed and never model-generated:</p>
 * <ul>
 *   <li>{@code high}: at least two overlapping symptom tags, at least two overlapping modules and
 *       the same non-blank log signature;</li>
 *   <li>{@code medium}: at least one overlapping symptom tag and at least one overlapping
 *       module;</li>
 *   <li>{@code low}: module overlap only;</li>
 *   <li>{@code none}: no overlapping module (tag overlap alone is not a historical match).</li>
 * </ul>
 *
 * <p>Matching is case-insensitive and whitespace-normalized. A historical root cause is never a
 * current fact; the scorer only produces the match level and the matched vocabularies.</p>
 */
public final class HistoricalSimilarityScorer {

   public Similarity score(BugObservation current, HistoricalBug historical) {
      if (current == null || historical == null) {
         return new Similarity(Similarity.NONE, 0, 0, false, List.of(), List.of());
      }
      List<String> matchedSymptoms = overlap(current.symptomTags(), historical.symptomTags());
      List<String> matchedModules = overlap(current.modules(), historical.modules());
      boolean sameSignature = sameSignature(current.logSignature(), historical.logSignature());
      int symptoms = matchedSymptoms.size();
      int modules = matchedModules.size();
      String level;
      if (modules >= 2 && symptoms >= 2 && sameSignature) {
         level = Similarity.HIGH;
      } else if (modules >= 1 && symptoms >= 1) {
         level = Similarity.MEDIUM;
      } else if (modules >= 1) {
         level = Similarity.LOW;
      } else {
         level = Similarity.NONE;
      }
      return new Similarity(level, symptoms, modules, sameSignature, matchedSymptoms,
         matchedModules);
   }

   /** Distinct normalized overlap, preserving the current observation's order. */
   private static List<String> overlap(List<String> current, List<String> historical) {
      Set<String> other = normalizedSet(historical);
      Set<String> seen = new LinkedHashSet<>();
      List<String> matched = new ArrayList<>();
      for (String value : current == null ? List.<String>of() : current) {
         String normalized = normalize(value);
         if (!normalized.isEmpty() && other.contains(normalized) && seen.add(normalized)) {
            matched.add(value.trim());
         }
      }
      return List.copyOf(matched);
   }

   private static Set<String> normalizedSet(List<String> values) {
      Set<String> normalized = new LinkedHashSet<>();
      if (values == null) {
         return normalized;
      }
      for (String value : values) {
         String text = normalize(value);
         if (!text.isEmpty()) {
            normalized.add(text);
         }
      }
      return normalized;
   }

   private static boolean sameSignature(String current, String historical) {
      String left = normalize(current);
      String right = normalize(historical);
      return !left.isEmpty() && left.equals(right);
   }

   private static String normalize(String value) {
      return value == null ? "" : value.trim().replaceAll("\\s+", " ")
         .toLowerCase(Locale.ROOT);
   }
}
