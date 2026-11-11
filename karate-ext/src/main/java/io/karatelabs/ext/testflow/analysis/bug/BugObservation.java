package io.karatelabs.ext.testflow.analysis.bug;

import java.util.List;

/**
 * The current Bug observation used only for deterministic historical similarity.
 *
 * <p>Symptom tags, modules and the log signature are distinct vocabularies. No observed fact or
 * historical root cause is stored here; this record is matching input only.</p>
 */
public record BugObservation(
   String title,
   List<String> symptomTags,
   List<String> modules,
   String logSignature
) {

   public BugObservation {
      symptomTags = symptomTags == null ? List.of() : List.copyOf(symptomTags);
      modules = modules == null ? List.of() : List.copyOf(modules);
   }
}
