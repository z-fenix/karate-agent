package io.karatelabs.ext.testflow.execution;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.api.ApiTechnicalReviewGate;
import io.karatelabs.ext.testflow.automation.api.TechnicalReviewResult;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;

/**
 * Loads and verifies the actual saved REST technical-review artifact.
 *
 * <p>The artifact is not trusted because it exists. The exact saved source is re-hashed, the
 * built-in {@link ApiTechnicalReviewGate} is recomputed from the approved canonical case and
 * those exact bytes, and the persisted artifact must be byte-identical to that deterministic
 * result. This binds the review to the approved case, source digest and approved
 * assertion/criterion mapping; a stale, tampered or caller-invented review fails closed.</p>
 */
public final class SavedTechnicalReview {

   private SavedTechnicalReview() {
   }

   public static TechnicalReviewResult load(Workspace workspace, CanonicalCase approvedCase,
                                            AutomationManifest manifest) {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(approvedCase, "approvedCase");
      Objects.requireNonNull(manifest, "manifest");
      if (!approvedCase.caseId().equals(manifest.caseId())) {
         throw new ReviewUnavailableException("review.caseId",
            "the review case does not match the approved case");
      }
      String caseDigest = AutomationManifest.caseDigest(approvedCase);
      if (!caseDigest.equals(manifest.approvedCaseDigest())) {
         throw new ReviewUnavailableException("review.approvedCaseDigest",
            "the manifest approved-case digest does not match the current approved case");
      }
      byte[] source = sourceBytes(workspace, manifest);
      String sourceDigest = Sha256.a(source);
      if (manifest.sourceDigest().isBlank() || !sourceDigest.equals(manifest.sourceDigest())) {
         throw new ReviewUnavailableException("review.sourceDigest",
            "the saved source does not match the manifest source digest");
      }
      TechnicalReviewResult review;
      try {
         review = new ApiTechnicalReviewGate().review(approvedCase, FeatureSource.of(source));
      } catch (RuntimeException e) {
         throw new ReviewUnavailableException("review.error",
            "the approved REST source could not be reviewed: " + message(e));
      }
      if (!review.passed()) {
         throw new ReviewUnavailableException("review.failed",
            "the exact saved source does not pass the built-in REST technical review");
      }
      if (!review.caseId().equals(manifest.caseId())
         || !review.approvedCaseDigest().equals(caseDigest)
         || !review.covers(sourceDigest)) {
         throw new ReviewUnavailableException("review.binding",
            "the saved review is not bound to the exact approved case and source");
      }
      Path artifact = workspace.resolve(review.reviewArtifactPath());
      if (!Files.isRegularFile(artifact)) {
         throw new ReviewUnavailableException("review.required",
            "no saved passing REST technical-review artifact: "
               + review.reviewArtifactPath());
      }
      byte[] saved = read(artifact);
      if (!Arrays.equals(saved, review.artifactBytes())) {
         throw new ReviewUnavailableException("review.artifact",
            "the saved REST technical-review artifact does not match the exact source review");
      }
      return review;
   }

   private static byte[] sourceBytes(Workspace workspace, AutomationManifest manifest) {
      if (manifest.scriptRef().isBlank()) {
         throw new ReviewUnavailableException("review.source",
            "the manifest has no saved source to review");
      }
      Path source;
      try {
         source = workspace.resolve(manifest.scriptRef());
      } catch (RuntimeException e) {
         throw new ReviewUnavailableException("review.source",
            "the saved source path is not confined to the flow workspace");
      }
      if (!Files.isRegularFile(source)) {
         throw new ReviewUnavailableException("review.source",
            "the saved source is missing: " + manifest.scriptRef());
      }
      return read(source);
   }

   private static byte[] read(Path path) {
      try {
         return Files.readAllBytes(path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read reviewed artifact: " + path, e);
      }
   }

   private static String message(Throwable throwable) {
      String message = throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable.getClass().getSimpleName() : message;
   }

   /** A fail-closed review-loading result with a stable reason code. */
   public static final class ReviewUnavailableException extends IllegalStateException {

      private final String code;

      public ReviewUnavailableException(String code, String message) {
         super(message);
         this.code = code;
      }

      public String code() {
         return code;
      }
   }
}
