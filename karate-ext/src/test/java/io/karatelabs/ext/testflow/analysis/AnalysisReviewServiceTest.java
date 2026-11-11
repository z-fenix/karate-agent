package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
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
      assertEquals(0, Files.list(workspace.resolve("approvals")).count());
      assertEquals(0, Files.list(workspace.resolve("runs")).count());
      assertEquals(0, Files.list(workspace.resolve("bugs")).count());
   }

   @Test
   public void staleExpectedDigestIsRejectedWithoutRecordingAReview() {
      String analysisId = analysis.report().analysisId();

      assertThrows(IllegalStateException.class, () -> AnalysisFixtures.reviews().review(
         ReviewFixtures.forAnalysis(analysisId, ReviewFixtures.staleDigest())));

      assertEquals("unreviewed",
         AnalysisFixtures.reviews().status(analysisId).reviewStatus());
      assertFalse(Files.exists(AnalysisFixtures.reportPath(analysisId).getParent()
         .resolve("review.json")));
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
   public void aValidReReviewAfterContentChangeUsesTheCurrentDigest() {
      String analysisId = analysis.report().analysisId();
      ReviewRecord first = AnalysisFixtures.reviews().review(ReviewFixtures.valid());
      assertEquals("reviewed", first.reviewStatus());

      AnalysisFixtures.changeReportBody(analysisId);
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
   public void unknownAnalysisIsRejected() {
      assertThrows(IllegalArgumentException.class,
         () -> AnalysisFixtures.reviews().status("missing-analysis"));
      assertThrows(IllegalArgumentException.class, () -> AnalysisFixtures.reviews().review(
         new ReviewRequest("missing-analysis", "reviewer-1", ReviewFixtures.staleDigest())));
   }

   @Test
   public void unreviewedStatusExposesTheCurrentDigestAndNoPermissions() {
      ReviewRecord status = AnalysisFixtures.reviews().status(analysis.report().analysisId());
      assertEquals("unreviewed", status.reviewStatus());
      assertNull(status.reviewerRef());
      assertNull(status.reviewedAt());
      assertTrue(status.reportDigest().matches("[0-9a-f]{64}"));
      assertFalse(status.permissions().canExecute());
      assertFalse(status.permissions().canPublish());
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
}
