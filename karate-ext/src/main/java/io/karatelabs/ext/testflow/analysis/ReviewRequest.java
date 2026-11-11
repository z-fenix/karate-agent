package io.karatelabs.ext.testflow.analysis;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * An explicit external human review of one persisted analysis report, bound to the exact report
 * digest the reviewer saw. A stale digest must fail rather than silently reviewing new content.
 */
public record ReviewRequest(
   String analysisId,
   String reviewerRef,
   String expectedReportDigest
) {

   private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

   public ReviewRequest {
      Objects.requireNonNull(analysisId, "analysisId");
      if (analysisId.isBlank()) {
         throw new IllegalArgumentException("analysisId must not be blank");
      }
      Objects.requireNonNull(reviewerRef, "reviewerRef");
      if (reviewerRef.isBlank()) {
         throw new IllegalArgumentException("reviewerRef must not be blank");
      }
      Objects.requireNonNull(expectedReportDigest, "expectedReportDigest");
      if (!DIGEST.matcher(expectedReportDigest).matches()) {
         throw new IllegalArgumentException(
            "expectedReportDigest must be 64 lowercase hexadecimal characters");
      }
   }
}
