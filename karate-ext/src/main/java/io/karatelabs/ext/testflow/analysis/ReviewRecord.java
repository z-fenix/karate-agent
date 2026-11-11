package io.karatelabs.ext.testflow.analysis;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Durable review status of one analysis report.
 *
 * <p>A reviewed record only means a human reviewed the local analysis at the bound digest. It
 * grants no execution, publish, tracker, database, SQL-apply or rule-library permission, and it
 * never becomes an approval or a business verdict.</p>
 */
public record ReviewRecord(
   String analysisId,
   String reportDigest,
   String reviewStatus,
   String reviewerRef,
   String reviewedAt,
   Permissions permissions
) {

   public static final String SCHEMA = "karate-test-flow-analysis-review/v1";
   private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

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
         null, null, Permissions.NONE);
   }

   public Map<String, Object> toMap() {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("schema", SCHEMA);
      map.put("analysisId", analysisId);
      map.put("reportDigest", reportDigest);
      map.put("reviewStatus", reviewStatus);
      map.put("reviewerRef", reviewerRef);
      map.put("reviewedAt", reviewedAt);
      map.put("permissions", permissions.toMap());
      return map;
   }

   public static ReviewRecord fromMap(Map<String, Object> map) {
      if (!SCHEMA.equals(map.get("schema"))) {
         throw new IllegalStateException("unsupported analysis review schema: "
            + map.get("schema"));
      }
      String status = string(map.get("reviewStatus"));
      if (!AnalysisEnvelope.REVIEW_REVIEWED.equals(status)) {
         return unreviewed(string(map.get("analysisId")), string(map.get("reportDigest")));
      }
      return new ReviewRecord(string(map.get("analysisId")), string(map.get("reportDigest")),
         status, string(map.get("reviewerRef")), string(map.get("reviewedAt")),
         Permissions.NONE);
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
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
