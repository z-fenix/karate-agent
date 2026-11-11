package io.karatelabs.ext.testflow.analysis;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Durable review status of one analysis report.
 *
 * <p>A reviewed record only means a human reviewed the local analysis at the bound digest, with
 * explicit bounded comments and the external source that recorded them. It grants no execution,
 * publish, tracker, database, SQL-apply or rule-library permission, and it never becomes an
 * approval or a business verdict. A malformed/truncated stored record is never reviewed.</p>
 */
public record ReviewRecord(
   String analysisId,
   String reportDigest,
   String reviewStatus,
   String reviewerRef,
   String reviewedAt,
   String comments,
   String source,
   Permissions permissions
) {

   public static final String SCHEMA = "karate-test-flow-analysis-review/v1";
   private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
   private static final java.util.Set<String> INTERNAL_REVIEWERS = java.util.Set.of(
      "stage", "model", "llm", "agent", "system", "document", "flow");

   public ReviewRecord {
      Objects.requireNonNull(analysisId, "analysisId");
      if (analysisId.isBlank()) {
         throw new IllegalArgumentException("analysisId must not be blank");
      }
      Objects.requireNonNull(reportDigest, "reportDigest");
      if (!DIGEST.matcher(reportDigest).matches()) {
         throw new IllegalArgumentException(
            "reportDigest must be 64 lowercase hexadecimal characters");
      }
      if (!AnalysisEnvelope.REVIEW_STATUSES.contains(reviewStatus)) {
         throw new IllegalArgumentException("unknown review status: " + reviewStatus);
      }
      permissions = permissions == null ? Permissions.NONE : permissions;
   }

   public boolean reviewed() {
      return AnalysisEnvelope.REVIEW_REVIEWED.equals(reviewStatus);
   }

   public static ReviewRecord unreviewed(String analysisId, String reportDigest) {
      return new ReviewRecord(analysisId, reportDigest, AnalysisEnvelope.REVIEW_UNREVIEWED,
         null, null, null, null, Permissions.NONE);
   }

   public Map<String, Object> toMap() {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("schema", SCHEMA);
      map.put("analysisId", analysisId);
      map.put("reportDigest", reportDigest);
      map.put("reviewStatus", reviewStatus);
      map.put("reviewerRef", reviewerRef);
      map.put("reviewedAt", reviewedAt);
      map.put("comments", comments);
      map.put("source", source);
      map.put("permissions", permissions.toMap());
      return map;
   }

   /**
    * Strict read path: a reviewed record must carry actor, a valid digest, a parseable review
    * time, comments and an explicit external source. Anything less is malformed and must never be
    * treated as reviewed.
    */
   public static ReviewRecord fromMap(Map<String, Object> map) {
      if (!SCHEMA.equals(map.get("schema"))) {
         throw new IllegalStateException("unsupported analysis review schema: "
            + map.get("schema"));
      }
      String analysisId = requiredString(map, "analysisId");
      String digest = requiredString(map, "reportDigest");
      if (!DIGEST.matcher(digest).matches()) {
         throw new IllegalStateException("analysis review digest is malformed");
      }
      String status = requiredString(map, "reviewStatus");
      if (AnalysisEnvelope.REVIEW_UNREVIEWED.equals(status)) {
         return unreviewed(analysisId, digest);
      }
      if (!AnalysisEnvelope.REVIEW_REVIEWED.equals(status)) {
         throw new IllegalStateException("unknown analysis review status: " + status);
      }
      String reviewer = requiredString(map, "reviewerRef");
      if (INTERNAL_REVIEWERS.contains(reviewer.trim().toLowerCase(java.util.Locale.ROOT))) {
         throw new IllegalStateException(
            "a stage/model identity cannot be a stored human reviewer");
      }
      String reviewedAt = requiredString(map, "reviewedAt");
      try {
         Instant.parse(reviewedAt);
      } catch (DateTimeParseException e) {
         throw new IllegalStateException("analysis review time is not a valid timestamp", e);
      }
      if (!map.containsKey("comments") || !(map.get("comments") instanceof String comments)) {
         throw new IllegalStateException("analysis review is missing its comments field");
      }
      comments = comments.trim();
      if (comments.isEmpty()
         || comments.length() > ReviewRequest.MAX_COMMENTS_LENGTH) {
         throw new IllegalStateException(
            "analysis review comments are blank or exceed the bounded length");
      }
      String source = requiredString(map, "source");
      if (!ReviewRequest.SOURCES.contains(source)) {
         throw new IllegalStateException("analysis review has an unknown source: " + source);
      }
      return new ReviewRecord(analysisId, digest, status, reviewer, reviewedAt, comments, source,
         Permissions.NONE);
   }

   private static String requiredString(Map<String, Object> map, String key) {
      Object value = map.get(key);
      if (!(value instanceof String text) || text.isBlank()) {
         throw new IllegalStateException("analysis review is missing required field: " + key);
      }
      return text;
   }

   /**
    * The complete set of side-effect permissions an analysis review may ever grant: none.
    */
   public record Permissions() {

      public static final Permissions NONE = new Permissions();

      public boolean canExecute() {
         return false;
      }

      public boolean canPublish() {
         return false;
      }

      public boolean canWriteTracker() {
         return false;
      }

      public boolean canQueryDatabase() {
         return false;
      }

      public boolean canApplySql() {
         return false;
      }

      public boolean canUpdateRuleLibrary() {
         return false;
      }

      public Map<String, Object> toMap() {
         Map<String, Object> map = new LinkedHashMap<>();
         map.put("canExecute", canExecute());
         map.put("canPublish", canPublish());
         map.put("canWriteTracker", canWriteTracker());
         map.put("canQueryDatabase", canQueryDatabase());
         map.put("canApplySql", canApplySql());
         map.put("canUpdateRuleLibrary", canUpdateRuleLibrary());
         return map;
      }
   }
}
