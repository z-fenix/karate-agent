package io.karatelabs.ext.testflow.analysis.prompt;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable external confirmation sidecar for one Prompt report. It is stored beside, never inside,
 * the generation-time report and grants no side effects.
 */
public record PromptReviewRecord(
   String reviewId,
   String flowId,
   String analysisId,
   String reportDigest,
   String jsonPath,
   String markdownPath,
   String markdownSha256,
   String reviewerRef,
   String comments,
   String reviewedAt,
   String source,
   String proposedConclusion,
   String confirmedConclusion,
   String reviewStatus
) {

   public static final String STATUS_CONFIRMED = "confirmed";
   public static final String STATUS_UNREVIEWED = "unreviewed";

   public PromptReviewRecord {
      Objects.requireNonNull(reviewId, "reviewId");
      Objects.requireNonNull(flowId, "flowId");
      Objects.requireNonNull(analysisId, "analysisId");
      Objects.requireNonNull(reportDigest, "reportDigest");
      Objects.requireNonNull(jsonPath, "jsonPath");
      Objects.requireNonNull(markdownPath, "markdownPath");
      Objects.requireNonNull(markdownSha256, "markdownSha256");
      Objects.requireNonNull(reviewerRef, "reviewerRef");
      Objects.requireNonNull(comments, "comments");
      Objects.requireNonNull(reviewedAt, "reviewedAt");
      Objects.requireNonNull(source, "source");
      Objects.requireNonNull(confirmedConclusion, "confirmedConclusion");
      Objects.requireNonNull(reviewStatus, "reviewStatus");
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("schema", "karate-test-flow-prompt-review/v1");
      value.put("reviewId", reviewId);
      value.put("flowId", flowId);
      value.put("analysisId", analysisId);
      value.put("reportDigest", reportDigest);
      value.put("jsonPath", jsonPath);
      value.put("markdownPath", markdownPath);
      value.put("markdownSha256", markdownSha256);
      value.put("reviewerRef", reviewerRef);
      value.put("comments", comments);
      value.put("reviewedAt", reviewedAt);
      value.put("source", source);
      value.put("proposedConclusion", proposedConclusion);
      value.put("confirmedConclusion", confirmedConclusion);
      value.put("reviewStatus", reviewStatus);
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

   public static PromptReviewRecord fromMap(Map<String, Object> value) {
      if (value == null) {
         return null;
      }
      return new PromptReviewRecord(string(value.get("reviewId")),
         string(value.get("flowId")), string(value.get("analysisId")),
         string(value.get("reportDigest")), string(value.get("jsonPath")),
         string(value.get("markdownPath")), string(value.get("markdownSha256")),
         string(value.get("reviewerRef")), string(value.get("comments")),
         string(value.get("reviewedAt")), string(value.get("source")),
         string(value.get("proposedConclusion")), string(value.get("confirmedConclusion")),
         string(value.get("reviewStatus")));
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }
}
