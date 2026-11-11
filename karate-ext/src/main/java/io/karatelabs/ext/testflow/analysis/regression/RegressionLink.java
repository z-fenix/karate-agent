package io.karatelabs.ext.testflow.analysis.regression;

import java.util.Objects;

/**
 * A flow-owned reference to one exact standalone regression analysis, recorded at the current R
 * gate. It is a reference only: it is not an approval, a T decision or an execution permission.
 */
public record RegressionLink(
   String flowId,
   String analysisId,
   String reportDigest,
   String changeDigest,
   String requirementsApprovalId,
   String requirementsDigest,
   String analysisJsonPath,
   String analysisMarkdownPath,
   String analysisMarkdownSha256,
   String reviewStatus,
   String linkedAt,
   String actor,
   String origin
) {

   public RegressionLink {
      Objects.requireNonNull(flowId, "flowId");
      Objects.requireNonNull(analysisId, "analysisId");
      Objects.requireNonNull(reportDigest, "reportDigest");
      Objects.requireNonNull(changeDigest, "changeDigest");
      Objects.requireNonNull(requirementsApprovalId, "requirementsApprovalId");
      Objects.requireNonNull(requirementsDigest, "requirementsDigest");
      Objects.requireNonNull(linkedAt, "linkedAt");
      Objects.requireNonNull(actor, "actor");
      Objects.requireNonNull(origin, "origin");
   }
}
