package io.karatelabs.ext.testflow.requirements;

import io.karatelabs.ext.testflow.core.ArtifactRef;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The deterministic result of writing one Karate requirements draft. The Markdown is the source
 * of truth; the snapshot is its normalized {@code karate-requirements/v1} projection. Lint and
 * semantic-review results are advisory evidence, never an approval or a readiness verdict.
 */
public record RequirementDraft(
   String markdown,
   Map<String, Object> snapshot,
   Map<String, Object> lint,
   Map<String, Object> semanticReview,
   List<ArtifactRef> artifacts
) {

   public RequirementDraft {
      Objects.requireNonNull(markdown, "markdown");
      snapshot = Map.copyOf(snapshot);
      lint = Map.copyOf(lint);
      semanticReview = Map.copyOf(semanticReview);
      artifacts = List.copyOf(artifacts);
   }

   public ArtifactRef artifact(String path) {
      for (ArtifactRef artifact : artifacts) {
         if (artifact.path().equals(path)) {
            return artifact;
         }
      }
      return null;
   }
}
