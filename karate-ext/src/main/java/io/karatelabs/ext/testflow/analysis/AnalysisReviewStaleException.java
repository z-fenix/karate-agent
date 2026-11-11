package io.karatelabs.ext.testflow.analysis;

/**
 * The reviewed analysis report no longer matches the digest the reviewer saw, or the current
 * committed report cannot be verified (missing/tampered Markdown, wrong digest or no committed
 * pointer). This is a client conflict, not a server failure.
 */
public final class AnalysisReviewStaleException extends IllegalStateException {

   private final String analysisId;

   public AnalysisReviewStaleException(String analysisId, String message) {
      super(message);
      this.analysisId = analysisId;
   }

   public AnalysisReviewStaleException(String analysisId, String message, Throwable cause) {
      super(message, cause);
      this.analysisId = analysisId;
   }

   public String analysisId() {
      return analysisId;
   }
}
