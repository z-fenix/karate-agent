package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** Digest-bound, side-effect-free human review of a persisted analysis report. */
public class AnalysisReviewServiceTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path projectRoot;
   private AnalysisResult analysis;

   @Before
   public void setUp() throws Exception {
      projectRoot = temp.newFolder("review-" + System.nanoTime()).toPath();
      AnalysisFixtures.install(projectRoot);
      analysis = AnalysisFixtures.analyses().analyze(AnalysisFixtures.standaloneLogRequest());
   }

   @Test
   public void reviewIsDigestBoundAndDoesNotAuthorizeSideEffects() {
      ReviewRecord review = AnalysisFixtures.reviews().review(ReviewFixtures.valid());
      assertEquals("reviewed",
         AnalysisFixtures.reviews().status(review.analysisId()).reviewStatus());

      AnalysisFixtures.changeReportBody(review.analysisId());
      assertEquals("unreviewed",
         AnalysisFixtures.reviews().status(review.analysisId()).reviewStatus());

      assertFalse(review.permissions().canExecute());
      assertFalse(review.permissions().canPublish());
      assertFalse(review.permissions().canWriteTracker());
      assertFalse(review.permissions().canQueryDatabase());
      assertFalse(review.permissions().canApplySql());
      assertFalse(review.permissions().canUpdateRuleLibrary());
   }

   @Test
   public void markdownOnlyChangeInvalidatesTheReviewAndStaleReviewFailsClosed() {
      ReviewRecord review = AnalysisFixtures.reviews().review(ReviewFixtures.valid());
      assertEquals("reviewed", AnalysisFixtures.reviews().status(review.analysisId()).reviewStatus());

      AnalysisFixtures.changeMarkdownBody(review.analysisId());

      assertEquals("the reviewed Markdown changed, so the review is stale",
         "unreviewed", AnalysisFixtures.reviews().status(review.analysisId()).reviewStatus());
      assertThrows(AnalysisReviewStaleException.class,
         () -> AnalysisFixtures.reviews().review(ReviewFixtures.valid()));
   }

   @Test
   public void missingMarkdownInvalidatesTheReview() {
      ReviewRecord review = AnalysisFixtures.reviews().review(ReviewFixtures.valid());
      AnalysisFixtures.deleteMarkdown(review.analysisId());

      assertEquals("unreviewed",
         AnalysisFixtures.reviews().status(review.analysisId()).reviewStatus());
      assertThrows(AnalysisReviewStaleException.class,
         () -> AnalysisFixtures.reviews().review(ReviewFixtures.valid()));
   }

   @Test
   public void tamperedMarkdownDigestInTheSidecarInvalidatesTheReview() {
      ReviewRecord review = AnalysisFixtures.reviews().review(ReviewFixtures.valid());
      AnalysisFixtures.tamperMarkdownSha(review.analysisId());

      assertEquals("unreviewed",
         AnalysisFixtures.reviews().status(review.analysisId()).reviewStatus());
      assertThrows(AnalysisReviewStaleException.class,
         () -> AnalysisFixtures.reviews().review(new ReviewRequest(review.analysisId(),
            ReviewFixtures.REVIEWER, review.reportDigest(), ReviewFixtures.COMMENTS,
            ReviewFixtures.SOURCE)));
   }

   @Test
   public void missingCommittedReportPointerIsNotReviewable() {
      AnalysisFixtures.removeFlowPointer(analysis.report().analysisId());
      ReviewRecord status = AnalysisFixtures.reviews().status(analysis.report().analysisId());
      assertEquals("unreviewed", status.reviewStatus());

      assertThrows(AnalysisReviewStaleException.class,
         () -> AnalysisFixtures.reviews().review(ReviewFixtures.valid()));
   }

   @Test
   public void markdownOnlyCrashShapeIsNotDiscoverableAsAReport() {
      String analysisId = analysis.report().analysisId();
      AnalysisFixtures.deleteReportJson(analysisId);
      assertThrows(IllegalArgumentException.class,
         () -> AnalysisFixtures.reviews().status(analysisId));
      assertThrows(IllegalArgumentException.class, () -> AnalysisFixtures.reviews().review(
         new ReviewRequest(analysisId, ReviewFixtures.REVIEWER, analysis.report().reportDigest(),
            ReviewFixtures.COMMENTS, ReviewFixtures.SOURCE)));
   }

   @Test
   public void reviewStoresCommentsAndExplicitExternalSource() {
      ReviewRequest request = ReviewFixtures.withCommentsAndSource(
         analysis.report().analysisId(), analysis.report().reportDigest(),
         "Accepted the log hypotheses; no product Bug.", "jsapi");

      ReviewRecord review = AnalysisFixtures.reviews().review(request);
      assertEquals("Accepted the log hypotheses; no product Bug.", review.comments());
      assertEquals("jsapi", review.source());

      ReviewRecord status = AnalysisFixtures.reviews().status(review.analysisId());
      assertEquals(review.comments(), status.comments());
      assertEquals(review.source(), status.source());
      assertTrue(read(AnalysisFixtures.reviewPath(review.analysisId()))
         .contains("Accepted the log hypotheses"));
   }

   @Test
   public void reviewCommentsAreRedactedBeforePersistenceAndReturn() {
      ReviewRequest request = ReviewFixtures.withCommentsAndSource(
         analysis.report().analysisId(), analysis.report().reportDigest(),
         "password=hunter2 token=abc12345", "cli");

      ReviewRecord review = AnalysisFixtures.reviews().review(request);
      assertFalse(review.comments(), review.comments().contains("hunter2"));
      assertFalse(review.comments(), review.comments().contains("abc12345"));
      assertTrue(review.comments(), review.comments().contains("‹masked›"));
      String persisted = read(AnalysisFixtures.reviewPath(review.analysisId()));
      assertFalse(persisted, persisted.contains("hunter2"));
      assertFalse(persisted, persisted.contains("abc12345"));
   }

   @Test
   public void malformedStoredReviewsAreUnreviewed() {
      ReviewRecord review = AnalysisFixtures.reviews().review(ReviewFixtures.valid());
      String analysisId = review.analysisId();

      AnalysisFixtures.mutateReviewRecord(analysisId, value -> value.remove("reviewedAt"));
      assertEquals("unreviewed", AnalysisFixtures.reviews().status(analysisId).reviewStatus());

      AnalysisFixtures.mutateReviewRecord(analysisId, value -> value.put("reviewedAt",
         "not-a-timestamp"));
      assertEquals("unreviewed", AnalysisFixtures.reviews().status(analysisId).reviewStatus());

      AnalysisFixtures.mutateReviewRecord(analysisId, value -> value.remove("source"));
      assertEquals("unreviewed", AnalysisFixtures.reviews().status(analysisId).reviewStatus());

      AnalysisFixtures.mutateReviewRecord(analysisId, value -> value.remove("comments"));
      assertEquals("unreviewed", AnalysisFixtures.reviews().status(analysisId).reviewStatus());

      AnalysisFixtures.mutateReviewRecord(analysisId, value -> value.put("reviewerRef", ""));
      assertEquals("unreviewed", AnalysisFixtures.reviews().status(analysisId).reviewStatus());
   }

   @Test
   public void nearLimitSecretCommentsAreRejectedOnWriteAfterRedaction() {
      String prefix = "password=hunter2 ";
      String secretComments = prefix
         + "x".repeat(ReviewRequest.MAX_COMMENTS_LENGTH - prefix.length());
      assertEquals(ReviewRequest.MAX_COMMENTS_LENGTH, secretComments.length());

      assertThrows(IllegalArgumentException.class, () ->
         AnalysisFixtures.reviews().review(ReviewFixtures.withCommentsAndSource(
            analysis.report().analysisId(), analysis.report().reportDigest(),
            secretComments, "cli")));
      assertFalse(Files.exists(AnalysisFixtures.reviewPath(
         analysis.report().analysisId())));

      String plain = "x".repeat(ReviewRequest.MAX_COMMENTS_LENGTH);
      ReviewRecord review = AnalysisFixtures.reviews().review(
         ReviewFixtures.withCommentsAndSource(analysis.report().analysisId(),
            analysis.report().reportDigest(), plain, "cli"));
      assertTrue(review.comments().length() <= ReviewRequest.MAX_COMMENTS_LENGTH);
      assertEquals("reviewed",
         AnalysisFixtures.reviews().status(review.analysisId()).reviewStatus());
   }

   @Test
   public void reviewNeverChangesFlowStateOrWritesApprovalsRunsOrBugs() throws Exception {
      Workspace workspace = Workspace.open(projectRoot, analysis.flowId());
      FlowStore store = new FlowStore(workspace);
      TestFlowSnapshot before = store.load();
      List<String> filesBefore = regularFiles(workspace.root());

      AnalysisFixtures.reviews().review(ReviewFixtures.valid());

      TestFlowSnapshot after = store.load();
      assertEquals(before.state(), after.state());
      assertEquals(before.version(), after.version());
      assertEquals(TestFlowState.REPORTING, after.state());
      List<String> filesAfter = regularFiles(workspace.root());
      List<String> added = new ArrayList<>(filesAfter);
      added.removeAll(filesBefore);
      assertEquals(List.of("analyses/" + analysis.report().analysisId() + "/review.json"), added);
      assertEquals(0, fileCount(workspace.resolve("approvals")));
      assertEquals(0, fileCount(workspace.resolve("runs")));
      assertEquals(0, fileCount(workspace.resolve("bugs")));
   }

   @Test
   public void staleExpectedDigestIsRejectedWithoutRecordingAReview() {
      String analysisId = analysis.report().analysisId();

      assertThrows(AnalysisReviewStaleException.class, () -> AnalysisFixtures.reviews().review(
         ReviewFixtures.forAnalysis(analysisId, ReviewFixtures.staleDigest())));

      assertEquals("unreviewed",
         AnalysisFixtures.reviews().status(analysisId).reviewStatus());
      assertFalse(Files.exists(AnalysisFixtures.reviewPath(analysisId)));
   }

   @Test
   public void internalActorsCannotBeRecordedAsHumanReviewers() {
      String analysisId = analysis.report().analysisId();
      String digest = AnalysisFixtures.reviews().status(analysisId).reportDigest();

      assertThrows(IllegalArgumentException.class, () -> AnalysisFixtures.reviews().review(
         ReviewFixtures.withReviewer(analysisId, "model", digest)));
      assertThrows(IllegalArgumentException.class, () -> AnalysisFixtures.reviews().review(
         ReviewFixtures.withReviewer(analysisId, "stage", digest)));
      assertEquals("unreviewed",
         AnalysisFixtures.reviews().status(analysisId).reviewStatus());
   }

   @Test
   public void aValidReReviewAfterAnAuthoritativeRewriteUsesTheCurrentDigest() {
      String analysisId = analysis.report().analysisId();
      ReviewRecord first = AnalysisFixtures.reviews().review(ReviewFixtures.valid());
      assertEquals("reviewed", first.reviewStatus());

      AnalysisFixtures.rewriteReportAuthoritatively(analysisId);
      ReviewRecord stale = AnalysisFixtures.reviews().status(analysisId);
      assertEquals("unreviewed", stale.reviewStatus());
      assertNull(stale.reviewerRef());
      assertNull(stale.reviewedAt());

      ReviewRecord second = AnalysisFixtures.reviews().review(
         ReviewFixtures.forAnalysis(analysisId, stale.reportDigest()));
      assertEquals("reviewed", second.reviewStatus());
      assertEquals(ReviewFixtures.REVIEWER, second.reviewerRef());
      assertEquals("reviewed",
         AnalysisFixtures.reviews().status(analysisId).reviewStatus());
   }

   @Test
   public void pointerDigestAndPathMismatchesNeverBind() {
      String analysisId = analysis.report().analysisId();
      AnalysisFixtures.reviews().review(ReviewFixtures.valid());

      AnalysisFixtures.mutateFlowPointer(analysisId, pointer ->
         pointer.put("reportDigest", ReviewFixtures.staleDigest()));
      assertEquals("unreviewed",
         AnalysisFixtures.reviews().status(analysisId).reviewStatus());
      assertThrows(AnalysisReviewStaleException.class,
         () -> AnalysisFixtures.reviews().review(ReviewFixtures.valid()));

      AnalysisFixtures.mutateFlowPointer(analysisId, pointer -> {
         pointer.put("reportDigest", analysis.report().reportDigest());
         pointer.put("jsonPath", "analyses/" + analysisId + "/other.json");
      });
      assertEquals("unreviewed",
         AnalysisFixtures.reviews().status(analysisId).reviewStatus());

      AnalysisFixtures.mutateFlowPointer(analysisId, pointer -> {
         pointer.put("jsonPath", "analyses/" + analysisId + "/report.json");
         pointer.put("markdownPath", "analyses/" + analysisId + "/other.md");
      });
      assertEquals("unreviewed",
         AnalysisFixtures.reviews().status(analysisId).reviewStatus());
   }

   @Test
   public void aSchemaInvalidButConsistentlyHashedReportIsNotReviewable() {
      String analysisId = analysis.report().analysisId();
      AnalysisFixtures.tamperReportSchemaConsistently(analysisId);
      String currentDigest = Sha256.a(readBytes(AnalysisFixtures.reportPath(analysisId)));

      assertEquals("unreviewed",
         AnalysisFixtures.reviews().status(analysisId).reviewStatus());
      assertThrows(AnalysisReviewStaleException.class,
         () -> AnalysisFixtures.reviews().review(new ReviewRequest(analysisId,
            ReviewFixtures.REVIEWER, currentDigest, ReviewFixtures.COMMENTS,
            ReviewFixtures.SOURCE)));
   }

   @Test
   public void storedCommentsAndReviewerRemainValidOnRead() {
      ReviewRecord review = AnalysisFixtures.reviews().review(ReviewFixtures.valid());
      String analysisId = review.analysisId();

      AnalysisFixtures.mutateReviewRecord(analysisId, value -> value.put("comments", "  "));
      assertEquals("unreviewed", AnalysisFixtures.reviews().status(analysisId).reviewStatus());

      AnalysisFixtures.mutateReviewRecord(analysisId, value -> value.put("comments",
         "x".repeat(4001)));
      assertEquals("unreviewed", AnalysisFixtures.reviews().status(analysisId).reviewStatus());

      AnalysisFixtures.mutateReviewRecord(analysisId, value -> value.put("reviewerRef", "model"));
      assertEquals("unreviewed", AnalysisFixtures.reviews().status(analysisId).reviewStatus());
   }

   @Test
   public void unknownAnalysisIsRejected() {
      assertThrows(IllegalArgumentException.class,
         () -> AnalysisFixtures.reviews().status("missing-analysis"));
      assertThrows(IllegalArgumentException.class, () -> AnalysisFixtures.reviews().review(
         new ReviewRequest("missing-analysis", "reviewer-1", ReviewFixtures.staleDigest(),
            ReviewFixtures.COMMENTS, ReviewFixtures.SOURCE)));
   }

   @Test
   public void unreviewedStatusExposesTheCurrentDigestAndNoPermissions() {
      ReviewRecord status = AnalysisFixtures.reviews().status(analysis.report().analysisId());
      assertEquals("unreviewed", status.reviewStatus());
      assertNull(status.reviewerRef());
      assertNull(status.reviewedAt());
      assertNull(status.comments());
      assertNull(status.source());
      assertTrue(status.reportDigest().matches("[0-9a-f]{64}"));
      assertFalse(status.permissions().canExecute());
      assertFalse(status.permissions().canPublish());
   }

   @Test
   public void statusDigestEqualsThePersistedReportJsonDigest() {
      ReviewRecord status = AnalysisFixtures.reviews().status(analysis.report().analysisId());
      assertEquals(Sha256.a(readBytes(AnalysisFixtures.reportPath(
         analysis.report().analysisId()))), status.reportDigest());
   }

   private static long fileCount(Path directory) {
      if (!Files.isDirectory(directory)) {
         return 0;
      }
      try (Stream<Path> stream = Files.list(directory)) {
         return stream.filter(Files::isRegularFile).count();
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static List<String> regularFiles(Path root) {
      List<String> files = new ArrayList<>();
      try (Stream<Path> stream = Files.walk(root)) {
         stream.filter(Files::isRegularFile)
            .forEach(path -> files.add(root.relativize(path).toString().replace('\\', '/')));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
      return files;
   }

   private static String read(Path path) {
      return new String(readBytes(path), StandardCharsets.UTF_8);
   }

   private static byte[] readBytes(Path path) {
      try {
         return Files.readAllBytes(path);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }
}
