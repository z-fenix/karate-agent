package io.karatelabs.ext.testflow.analysis.prompt;

import java.util.LinkedHashMap;
import java.util.Map;

/** Read-back status of the external Prompt review/confirmation sidecar. */
public record PromptReviewStatus(
   String flowId,
   String analysisId,
   String reportDigest,
   String reviewStatus,
   String proposedConclusion,
   String confirmedConclusion,
   String reviewerRef,
   String reviewedAt,
   String source,
   PromptReviewRecord review
) {

   public static PromptReviewStatus unreviewed(String flowId) {
      return new PromptReviewStatus(flowId, null, null,
         PromptReviewRecord.STATUS_UNREVIEWED, null, null, null, null, null, null);
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("flowId", flowId);
      value.put("analysisId", analysisId);
      value.put("reportDigest", reportDigest);
      value.put("reviewStatus", reviewStatus);
      value.put("proposedConclusion", proposedConclusion);
      value.put("confirmedConclusion", confirmedConclusion);
      value.put("reviewerRef", reviewerRef);
      value.put("reviewedAt", reviewedAt);
      value.put("source", source);
      value.put("comments", review == null ? null : review.comments());
      value.put("review", review == null ? null : review.toMap());
      Map<String, Object> permissions = new LinkedHashMap<>();
      permissions.put("canExecute", false);
      permissions.put("canPublish", false);
      permissions.put("canWriteTracker", false);
      permissions.put("canQueryDatabase", false);
      permissions.put("canApplySql", false);
      permissions.put("canUpdateRuleLibrary", false);
      permissions.put("canChangeBusinessVerdict", false);
      permissions.put("canCreateProductBug", false);
      value.put("permissions", permissions);
      return value;
   }
}
