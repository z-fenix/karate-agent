package io.karatelabs.ext.testflow.design;

import java.util.List;
import java.util.Objects;
import tools.jackson.databind.JsonNode;

/**
 * Result of a deterministic merge.
 *
 * <p>{@code cases} preserves base order followed by supplement order. {@code grouped} is always
 * rebuilt from the validated merged canonical input; callers must not reuse a stale grouping.
 * {@code analysis} combines base and supplement legacy-extra rows with source correlation.
 * {@code evidenceLevel} is the common declared level, or the sole level declared by either
 * input; it is carried into the validated merged document.</p>
 */
public record MergeResult(
   List<CanonicalCase> cases,
   GroupedCases grouped,
   List<JsonNode> analysis,
   String evidenceLevel
) {

   public MergeResult {
      cases = List.copyOf(cases);
      grouped = Objects.requireNonNull(grouped, "grouped");
      analysis = GroupedCases.copyAnalysis(analysis);
   }

   @Override
   public List<JsonNode> analysis() {
      return GroupedCases.copyAnalysis(analysis);
   }

   public int uniqueFormalCount() {
      return grouped.uniqueFormalCount();
   }

   public int uniqueCandidateCount() {
      return grouped.uniqueCandidateCount();
   }
}
