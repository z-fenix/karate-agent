package io.karatelabs.ext.testflow.analysis;

import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * An explicit external human review of one persisted analysis report, bound to the exact report
 * digest the reviewer saw.
 *
 * <p>{@code comments} are the reviewer's bounded 复核意见. {@code source} is the explicit external
 * control surface that recorded the review ({@code cli} or {@code jsapi}; {@code mcp} is reserved
 * for a later adapter). Neither field grants any trust or permission. A stale digest must fail
 * rather than silently reviewing new content.</p>
 */
public record ReviewRequest(
   String analysisId,
   String reviewerRef,
   String expectedReportDigest,
   String comments,
   String source
) {

   public static final int MAX_COMMENTS_LENGTH = 4000;
   public static final Set<String> SOURCES = Set.of("cli", "jsapi", "mcp");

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
      Objects.requireNonNull(comments, "comments");
      comments = comments.trim();
      if (comments.isEmpty()) {
         throw new IllegalArgumentException("review comments must not be blank");
      }
      if (comments.length() > MAX_COMMENTS_LENGTH) {
         throw new IllegalArgumentException(
            "review comments must not exceed " + MAX_COMMENTS_LENGTH + " characters");
      }
      if (!SOURCES.contains(source)) {
         throw new IllegalArgumentException(
            "review source must be one of " + SOURCES + ", not " + source);
      }
   }
}
