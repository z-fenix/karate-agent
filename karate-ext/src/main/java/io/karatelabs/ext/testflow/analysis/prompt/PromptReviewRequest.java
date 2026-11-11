package io.karatelabs.ext.testflow.analysis.prompt;

import io.karatelabs.ext.testflow.analysis.AnalysisReviewService;
import io.karatelabs.ext.testflow.analysis.ReviewRequest;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * One explicit external human confirmation of a persisted Prompt report. It binds the exact report
 * and Markdown digests, the flow/analysis identity, the reviewer, comments, time/source and the
 * confirmed final conclusion. It never changes the generation-time report.
 */
public record PromptReviewRequest(
   String flowId,
   String analysisId,
   String reportDigest,
   String reviewerRef,
   String comments,
   String confirmedConclusion,
   String source
) {

   public static final int MAX_COMMENTS_LENGTH = ReviewRequest.MAX_COMMENTS_LENGTH;
   public static final Set<String> INTERNAL_ACTORS = AnalysisReviewService.INTERNAL_ACTORS;

   public PromptReviewRequest {
      Objects.requireNonNull(flowId, "flowId");
      Objects.requireNonNull(analysisId, "analysisId");
      Objects.requireNonNull(reportDigest, "reportDigest");
      if (flowId.isBlank() || analysisId.isBlank()) {
         throw new IllegalArgumentException("flowId and analysisId must not be blank");
      }
      if (reportDigest == null || !reportDigest.matches("[0-9a-f]{64}")) {
         throw new IllegalArgumentException(
            "reportDigest must be 64 lowercase hexadecimal characters");
      }
      if (reviewerRef == null || reviewerRef.isBlank()) {
         throw new IllegalArgumentException("reviewerRef must not be blank");
      }
      if (INTERNAL_ACTORS.contains(reviewerRef.trim().toLowerCase(Locale.ROOT))) {
         throw new IllegalArgumentException(
            "stage/model text cannot be recorded as a human reviewer: " + reviewerRef);
      }
      if (comments == null || comments.isBlank()) {
         throw new IllegalArgumentException("comments must not be blank");
      }
      if (comments.length() > MAX_COMMENTS_LENGTH) {
         throw new IllegalArgumentException(
            "review comments must not exceed " + MAX_COMMENTS_LENGTH + " characters");
      }
      if (!PromptProjection.CONCLUSIONS.contains(confirmedConclusion)) {
         throw new IllegalArgumentException(
            "confirmedConclusion must be 通过, 基本可用 or 不通过, not " + confirmedConclusion);
      }
      if (!"cli".equals(source) && !"jsapi".equals(source)) {
         throw new IllegalArgumentException(
            "review source must be cli or jsapi, not " + source);
      }
   }
}
