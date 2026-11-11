package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.ext.common.Sha256;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Digest-bound review requests for one already persisted analysis report. */
public final class ReviewFixtures {

   public static final String REVIEWER = "reviewer-1";
   public static final String COMMENTS = "Reviewed the local evidence and hypotheses.";
   public static final String SOURCE = "cli";

   private ReviewFixtures() {
   }

   /** A valid review of the single report currently in the installed project. */
   public static ReviewRequest valid() {
      Path report = AnalysisFixtures.singleReportPath();
      String analysisId = report.getParent().getFileName().toString();
      try {
         return new ReviewRequest(analysisId, REVIEWER,
            Sha256.a(Files.readAllBytes(report)), COMMENTS, SOURCE);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   public static ReviewRequest forAnalysis(String analysisId, String expectedDigest) {
      return new ReviewRequest(analysisId, REVIEWER, expectedDigest, COMMENTS, SOURCE);
   }

   public static ReviewRequest withReviewer(String analysisId, String reviewer,
                                            String expectedDigest) {
      return new ReviewRequest(analysisId, reviewer, expectedDigest, COMMENTS, SOURCE);
   }

   public static ReviewRequest withCommentsAndSource(String analysisId, String digest,
                                                     String comments, String source) {
      return new ReviewRequest(analysisId, REVIEWER, digest, comments, source);
   }

   public static String staleDigest() {
      return "0000000000000000000000000000000000000000000000000000000000000000";
   }
}
