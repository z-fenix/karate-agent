package io.karatelabs.ext.testflow.requirements;

import java.nio.file.Path;
import java.util.Map;

/**
 * The narrow bridge to Karate's existing deterministic requirement tooling. It deliberately
 * exposes only lint and the tier-3 semantic-review resource: readiness is a post-execution
 * verdict and is never called from the clarification/draft layer.
 */
public interface RequirementGateway {

   String SEMANTIC_REVIEW_RESOURCE =
      "META-INF/karate/skills/requirements/topics/semantic-review.md";

   /**
    * Runs the real {@code Requirement.lint()} over one requirements Markdown file.
    */
   Map<String, Object> lint(Path requirementsFile);

   /**
    * The shipped tier-3 semantic-review guidance. It is judgment material for a human/model
    * reviewer, never an automated pass.
    */
   String semanticReviewResource();
}
