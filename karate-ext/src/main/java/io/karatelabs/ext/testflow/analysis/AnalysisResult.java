package io.karatelabs.ext.testflow.analysis;

import java.util.Objects;

/**
 * Result of one auxiliary analysis.
 *
 * <p>Analysis-only flows never produce a business test verdict. The accessor exists so callers
 * can see that explicitly; a non-null value is rejected rather than letting an auxiliary analysis
 * masquerade as an execution result.</p>
 */
public record AnalysisResult(
   String flowId,
   AnalysisReport report,
   String businessTestVerdict
) {

   public AnalysisResult {
      Objects.requireNonNull(flowId, "flowId");
      if (flowId.isBlank()) {
         throw new IllegalArgumentException("flowId must not be blank");
      }
      Objects.requireNonNull(report, "report");
      if (businessTestVerdict != null) {
         throw new IllegalArgumentException(
            "analysis-only flows cannot carry a business test verdict");
      }
   }
}
