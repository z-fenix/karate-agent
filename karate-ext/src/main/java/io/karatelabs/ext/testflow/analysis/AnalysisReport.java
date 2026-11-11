package io.karatelabs.ext.testflow.analysis;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The persisted common report projection of one auxiliary analysis.
 *
 * <p>{@code reportDigest} is the SHA-256 of the exact persisted JSON sidecar. The digest binds the
 * report content (including the Markdown digest recorded in the sidecar) for review; a report that
 * changes after review becomes unreviewed again. {@code linkageStatus} is only populated by the
 * linkage workflow; for standalone workflows it is null rather than a fabricated domain result.
 * Workflow-specific typed projections are added by Tasks 2–7 without changing these fields.</p>
 */
public record AnalysisReport(
   String analysisId,
   AnalysisEnvelope envelope,
   String markdownPath,
   String jsonPath,
   String reportDigest,
   String linkageStatus
) {

   public static final String SCHEMA = "karate-test-flow-analysis-report/v1";

   private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

   public AnalysisReport {
      Objects.requireNonNull(analysisId, "analysisId");
      if (analysisId.isBlank()) {
         throw new IllegalArgumentException("analysisId must not be blank");
      }
      Objects.requireNonNull(envelope, "envelope");
      Objects.requireNonNull(markdownPath, "markdownPath");
      Objects.requireNonNull(jsonPath, "jsonPath");
      Objects.requireNonNull(reportDigest, "reportDigest");
      if (!DIGEST.matcher(reportDigest).matches()) {
         throw new IllegalArgumentException(
            "reportDigest must be 64 lowercase hexadecimal characters");
      }
   }

   /**
    * Builds the JSON sidecar that is persisted at {@code jsonPath}. {@code reportDigest} is not a
    * field of the sidecar; it is the SHA-256 of the exact bytes this map serializes to.
    */
   public Map<String, Object> toDocument(String flowId, String markdownSha256) {
      Map<String, Object> document = new LinkedHashMap<>();
      document.put("schema", SCHEMA);
      document.put("analysisId", analysisId);
      document.put("flowId", flowId);
      document.put("envelope", envelope.toMap());
      document.put("markdownPath", markdownPath);
      document.put("markdownSha256", markdownSha256);
      document.put("jsonPath", jsonPath);
      document.put("linkageStatus", linkageStatus);
      // Analysis-only reports never carry a business verdict or a release decision.
      document.put("businessTestVerdict", null);
      return document;
   }

   public static AnalysisReport fromDocument(Map<String, Object> document, String reportDigest) {
      Objects.requireNonNull(document, "document");
      if (!SCHEMA.equals(document.get("schema"))) {
         throw new IllegalStateException(
            "unsupported analysis report schema: " + document.get("schema"));
      }
      return new AnalysisReport(string(document.get("analysisId")),
         AnalysisEnvelope.fromMap(object(document.get("envelope"))),
         string(document.get("markdownPath")), string(document.get("jsonPath")),
         reportDigest, string(document.get("linkageStatus")));
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static Map<String, Object> object(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         throw new IllegalStateException("analysis report envelope must be a JSON object");
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }
}
