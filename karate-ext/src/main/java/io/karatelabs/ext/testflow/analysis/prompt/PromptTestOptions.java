package io.karatelabs.ext.testflow.analysis.prompt;

import java.util.List;

/**
 * Bounded external options for the controlled Prompt-test route. Null fields mean "use the exact
 * T-approved value"; supplied values must still match the exact T approval. Prompt/version/goals/
 * samples and the R/T approval ids are always derived from current approvals, never caller text.
 */
public record PromptTestOptions(
   List<String> sampleMatrix,
   String provider,
   String model,
   Integer independentRuns,
   Long budget,
   String draftPrompt,
   String draftVersion,
   String environment,
   String version
) {

   public PromptTestOptions {
      sampleMatrix = sampleMatrix == null ? null : List.copyOf(sampleMatrix);
      if (independentRuns != null && independentRuns < 0) {
         throw new IllegalArgumentException("independentRuns must not be negative");
      }
      if (budget != null && budget < 0) {
         throw new IllegalArgumentException("budget must not be negative");
      }
   }

   public static PromptTestOptions none() {
      return new PromptTestOptions(null, null, null, null, null, null, null, null, null);
   }
}
