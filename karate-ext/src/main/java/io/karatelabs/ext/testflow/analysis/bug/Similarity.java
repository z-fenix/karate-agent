package io.karatelabs.ext.testflow.analysis.bug;

import java.util.List;
import java.util.Objects;

/**
 * Deterministic historical-Bug similarity result.
 *
 * <p>The level vocabulary is exactly {@code high}, {@code medium}, {@code low} and {@code none}
 * (no matching module). Matched symptoms and modules are separate vocabularies and are never
 * merged with risk or severity.</p>
 */
public record Similarity(
   String level,
   int symptomOverlap,
   int moduleOverlap,
   boolean sameLogSignature,
   List<String> matchedSymptoms,
   List<String> matchedModules
) {

   public static final String HIGH = "high";
   public static final String MEDIUM = "medium";
   public static final String LOW = "low";
   public static final String NONE = "none";
   public static final List<String> LEVELS = List.of(HIGH, MEDIUM, LOW, NONE);

   public Similarity {
      Objects.requireNonNull(level, "level");
      if (!LEVELS.contains(level)) {
         throw new IllegalArgumentException("unknown similarity level: " + level);
      }
      matchedSymptoms = matchedSymptoms == null ? List.of() : List.copyOf(matchedSymptoms);
      matchedModules = matchedModules == null ? List.of() : List.copyOf(matchedModules);
   }

   public boolean matched() {
      return !NONE.equals(level);
   }
}
