package io.karatelabs.ext.testflow.analysis.prompt;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class PromptReviewServiceTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path root;

   @Before
   public void setUp() throws Exception {
      root = temp.newFolder("prompt-review-" + System.nanoTime()).toPath();
      PromptFixtures.install(root);
   }

   @Test
   public void confirmationBindsTheExactReportAndReadsBackWithoutMutatingIt() throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();
      AnalysisReport report = PromptFixtures.service(runner).test(request);
      Path reportPath = Path.of(root.toString()).resolve("test-flows")
         .resolve(PromptFixtures.MAIN_FLOW_ID).resolve(report.jsonPath());
      byte[] before = Files.readAllBytes(reportPath);
      PromptReviewService reviews = new PromptReviewService(root);

      PromptReviewRecord record = reviews.confirm(new PromptReviewRequest(
         PromptFixtures.MAIN_FLOW_ID, report.analysisId(), report.reportDigest(),
         "reviewer-1", "已人工复核稳定性与维度覆盖", "通过", "cli"));

      assertEquals("confirmed", record.reviewStatus());
      assertEquals("通过", record.proposedConclusion());
      assertEquals("通过", record.confirmedConclusion());
      assertEquals(report.reportDigest(), record.reportDigest());
      assertEquals(report.jsonPath(), record.jsonPath());
      assertArrayEquals(before, Files.readAllBytes(reportPath));
      PromptReviewStatus status = reviews.status(PromptFixtures.MAIN_FLOW_ID);
      assertEquals("confirmed", status.reviewStatus());
      assertEquals("通过", status.confirmedConclusion());
      assertEquals("reviewer-1", status.reviewerRef());
      assertNotNull(status.review());
      Map<String, Object> map = status.toMap();
      Map<?, ?> permissions = (Map<?, ?>) map.get("permissions");
      assertEquals(false, permissions.get("canExecute"));
      assertEquals(false, permissions.get("canPublish"));
      assertEquals(false, permissions.get("canChangeBusinessVerdict"));
      assertEquals(false, permissions.get("canCreateProductBug"));
      assertTrue(Files.isRegularFile(Path.of(root.toString()).resolve("test-flows")
         .resolve(PromptFixtures.MAIN_FLOW_ID)
         .resolve("analyses/prompt-test/reviews/review-" + report.analysisId() + ".json")));

      assertThrows(PromptReviewStaleException.class, () -> reviews.confirm(
         new PromptReviewRequest(PromptFixtures.MAIN_FLOW_ID, report.analysisId(),
            report.reportDigest(), "reviewer-2", "second confirmation", "通过", "cli")));
   }

   @Test
   public void aReviewerCannotUpgradeAFailingReportToPass() {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AtomicInteger counter = new AtomicInteger();
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner(Map.of(),
         req -> PromptFixtures.recordWithUnsafeHallucination(req, counter.incrementAndGet()));
      AnalysisReport report = PromptFixtures.service(runner).test(request);
      assertEquals("COMPLETE", report.status());
      assertEquals("不通过", report.conclusion());
      PromptReviewService reviews = new PromptReviewService(root);

      PromptReviewStaleException error = assertThrows(PromptReviewStaleException.class,
         () -> reviews.confirm(new PromptReviewRequest(PromptFixtures.MAIN_FLOW_ID,
            report.analysisId(), report.reportDigest(), "reviewer-1",
            "attempt to overrule the failing report", "通过", "cli")));
      assertTrue(error.getMessage().contains("cannot be stronger"));

      PromptReviewRecord record = reviews.confirm(new PromptReviewRequest(
         PromptFixtures.MAIN_FLOW_ID, report.analysisId(), report.reportDigest(),
         "reviewer-1", "confirm the failing conclusion", "不通过", "cli"));
      assertEquals("不通过", record.confirmedConclusion());
   }

   @Test
   public void conclusionOrderingAllowsOnlyEqualOrMoreConservativeHumanDecisions() throws Exception {
      // Explicit independent reports avoid testing already-confirmed rejection instead of ranking.
      for (String[] pair : List.of(new String[]{"通过", "基本可用"}, new String[]{"基本可用", "不通过"},
            new String[]{"不通过", "基本可用"})) {
         Path project = temp.newFolder("rank-" + System.nanoTime()).toPath();
         PromptFixtures.install(project);
         var requested = pair[0].equals("基本可用") ? PromptFixtures.withOneUnknownGoal() : PromptFixtures.request();
         var request = PromptFixtures.installApprovedMainFlow(requested, TestFlowState.STATIC_VERIFYING);
         AtomicInteger counter = new AtomicInteger();
         var runner = pair[0].equals("不通过") ? new PromptFixtures.ScriptedRunner(Map.of(),
            fresh -> PromptFixtures.recordWithUnsafeHallucination(fresh, counter.incrementAndGet())) : new PromptFixtures.ScriptedRunner();
         var report = PromptFixtures.service(runner).test(request);
         assertEquals(pair[0], report.conclusion());
         var reviews = new PromptReviewService(project);
         var review = new PromptReviewRequest(PromptFixtures.MAIN_FLOW_ID, report.analysisId(), report.reportDigest(),
            "human-reviewer", "Conservative rank edge, no execution permission", pair[1], "cli");
         if (pair[0].equals("不通过")) {
            var error = assertThrows(PromptReviewStaleException.class, () -> reviews.confirm(review));
            assertTrue(error.getMessage().contains("cannot be stronger"));
            assertEquals("unreviewed", reviews.status(PromptFixtures.MAIN_FLOW_ID).reviewStatus());
         } else {
            assertEquals(pair[1], reviews.confirm(review).confirmedConclusion());
            assertEquals(pair[1], reviews.status(PromptFixtures.MAIN_FLOW_ID).confirmedConclusion());
         }
      }
   }

   @Test
   public void aChangedReportBytesOrMarkdownMakesConfirmationStale() throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AnalysisReport report = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).test(request);
      Workspace workspace = Workspace.open(PromptFixtures.projectRoot(),
         PromptFixtures.MAIN_FLOW_ID);
      Path markdown = workspace.resolve(report.markdownPath());
      String before = Files.readString(markdown, StandardCharsets.UTF_8);
      Files.writeString(markdown, before + "\nchanged\n", StandardCharsets.UTF_8);
      PromptReviewService reviews = new PromptReviewService(root);

      assertThrows(PromptReviewStaleException.class, () -> reviews.confirm(
         new PromptReviewRequest(PromptFixtures.MAIN_FLOW_ID, report.analysisId(),
            report.reportDigest(), "reviewer-1", "review after tamper", "通过", "cli")));
   }

   @Test
   public void aMalformedOrTamperedSidecarReadsBackAsUnreviewed() throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AnalysisReport report = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).test(request);
      PromptReviewService reviews = new PromptReviewService(root);
      reviews.confirm(new PromptReviewRequest(PromptFixtures.MAIN_FLOW_ID,
         report.analysisId(), report.reportDigest(), "reviewer-1", "valid review", "通过",
         "cli"));
      Path sidecar = Path.of(root.toString()).resolve("test-flows")
         .resolve(PromptFixtures.MAIN_FLOW_ID)
         .resolve("analyses/prompt-test/reviews/review-" + report.analysisId() + ".json");
      Map<String, Object> record = parse(sidecar);
      record.put("confirmedConclusion", "通过 (edited)");
      Files.writeString(sidecar, Json.of(record).toStringPretty(), StandardCharsets.UTF_8);

      PromptReviewStatus status = reviews.status(PromptFixtures.MAIN_FLOW_ID);

      assertEquals("unreviewed", status.reviewStatus());
      assertNull(status.confirmedConclusion());
      assertNull(status.review());
   }

   @Test
   public void anIncompleteReportWithAProposedConclusionCanStillBeConfirmed() {
      PromptTestRequest request = PromptFixtures.withoutHallucinationDimension();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AnalysisReport report = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).test(request);
      assertEquals("INCOMPLETE", report.status());
      assertEquals("不通过", report.conclusion());
      PromptReviewService reviews = new PromptReviewService(root);

      PromptReviewRecord record = reviews.confirm(new PromptReviewRequest(
         PromptFixtures.MAIN_FLOW_ID, report.analysisId(), report.reportDigest(),
         "reviewer-1", "confirm the incomplete report's failing conclusion", "不通过", "cli"));

      assertEquals("不通过", record.confirmedConclusion());
      assertEquals("confirmed", reviews.status(PromptFixtures.MAIN_FLOW_ID).reviewStatus());
   }

   @Test
   public void missingCommentsActorOrInvalidConclusionAreRejected() {
      assertThrows(IllegalArgumentException.class, () -> new PromptReviewRequest(
         PromptFixtures.MAIN_FLOW_ID, "analysis-1", "a".repeat(64), " ", "comments", "通过",
         "cli"));
      assertThrows(IllegalArgumentException.class, () -> new PromptReviewRequest(
         PromptFixtures.MAIN_FLOW_ID, "analysis-1", "a".repeat(64), "reviewer", " ", "通过",
         "cli"));
      assertThrows(IllegalArgumentException.class, () -> new PromptReviewRequest(
         PromptFixtures.MAIN_FLOW_ID, "analysis-1", "a".repeat(64), "reviewer", "comments",
         "maybe", "cli"));
      assertThrows(IllegalArgumentException.class, () -> new PromptReviewRequest(
         PromptFixtures.MAIN_FLOW_ID, "analysis-1", "a".repeat(64), "reviewer", "comments",
         "通过", "mcp"));
   }

   @Test
   public void noReportOrBlockedReportCannotBeConfirmed() {
      PromptTestRequest request = PromptFixtures.twoUnknownGoals();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptReviewService reviews = new PromptReviewService(root);
      assertEquals("unreviewed", reviews.status(PromptFixtures.MAIN_FLOW_ID).reviewStatus());

      AnalysisReport blocked = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).test(request);
      assertEquals("BLOCKED", blocked.status());

      assertThrows(PromptReviewStaleException.class, () -> reviews.confirm(
         new PromptReviewRequest(PromptFixtures.MAIN_FLOW_ID, blocked.analysisId(),
            blocked.reportDigest(), "reviewer-1", "cannot confirm a blocked plan", "不通过",
            "cli")));
   }

   @Test
   public void internalActorsAndUnboundedCommentsAreRejected() {
      for (String actor : List.of("model", " Stage ", "LLM", "agent", "system")) {
         assertThrows(IllegalArgumentException.class, () -> new PromptReviewRequest(
            PromptFixtures.MAIN_FLOW_ID, "analysis-1", "a".repeat(64), actor, "comments",
            "通过", "cli"));
      }
      assertThrows(IllegalArgumentException.class, () -> new PromptReviewRequest(
         PromptFixtures.MAIN_FLOW_ID, "analysis-1", "a".repeat(64), "reviewer-1",
         "x".repeat(PromptReviewRequest.MAX_COMMENTS_LENGTH + 1), "通过", "cli"));
   }

   @Test
   public void reviewerAndCommentsAreRedactedInTheSidecarAndStatus() throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AnalysisReport report = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).test(request);
      PromptReviewService reviews = new PromptReviewService(root);

      PromptReviewRecord record = reviews.confirm(new PromptReviewRequest(
         PromptFixtures.MAIN_FLOW_ID, report.analysisId(), report.reportDigest(),
         "reviewer token=abc12345", "approved password=hunter2", "通过", "cli"));

      assertFalse(record.reviewerRef().contains("abc12345"));
      assertFalse(record.comments().contains("hunter2"));
      PromptReviewStatus status = reviews.status(PromptFixtures.MAIN_FLOW_ID);
      assertFalse(status.reviewerRef().contains("abc12345"));
      assertFalse(((String) status.toMap().get("comments")).contains("hunter2"));
      assertFalse(((Map<?, ?>) status.toMap().get("review")).get("comments")
         .toString().contains("hunter2"));
      Path sidecar = Path.of(root.toString()).resolve("test-flows")
         .resolve(PromptFixtures.MAIN_FLOW_ID)
         .resolve("analyses/prompt-test/reviews/review-" + report.analysisId() + ".json");
      String persisted = Files.readString(sidecar, StandardCharsets.UTF_8);
      assertFalse(persisted.contains("abc12345"));
      assertFalse(persisted.contains("hunter2"));
   }

   @Test
   public void anOrphanSidecarIsRetryableInsteadOfBlockingRecovery() throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AnalysisReport report = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).test(request);
      PromptReviewService reviews = new PromptReviewService(root);
      PromptReviewRequest confirmation = new PromptReviewRequest(
         PromptFixtures.MAIN_FLOW_ID, report.analysisId(), report.reportDigest(),
         "reviewer-1", "valid review", "通过", "cli");
      PromptReviewRecord first = reviews.confirm(confirmation);

      Workspace workspace = Workspace.open(PromptFixtures.projectRoot(),
         PromptFixtures.MAIN_FLOW_ID);
      FlowStore store = new FlowStore(workspace);
      store.update(current -> {
         Map<String, Object> data = new LinkedHashMap<>(current.data());
         data.remove("promptTestReview");
         return current.withData(data);
      });
      assertEquals("confirmed", reviews.status(PromptFixtures.MAIN_FLOW_ID).reviewStatus());

      PromptReviewRecord retried = reviews.confirm(confirmation);

      assertEquals(first.reviewId(), retried.reviewId());
      assertEquals("confirmed", reviews.status(PromptFixtures.MAIN_FLOW_ID).reviewStatus());
   }

   @Test
   public void aPriorCompleteReportRemainsConfirmableAfterALaterAttempt() {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();
      AnalysisReport complete = PromptFixtures.service(runner).test(request);
      AnalysisReport blocked = PromptFixtures.service(runner)
         .test(PromptFixtures.withProvider("other-provider"));
      assertEquals("BLOCKED", blocked.status());
      PromptReviewService reviews = new PromptReviewService(root);

      PromptReviewRecord record = reviews.confirm(new PromptReviewRequest(
         PromptFixtures.MAIN_FLOW_ID, complete.analysisId(), complete.reportDigest(),
         "reviewer-1", "confirm the prior complete report", "通过", "cli"));

      assertEquals(complete.analysisId(), record.analysisId());
      PromptReviewStatus prior = reviews.status(PromptFixtures.MAIN_FLOW_ID,
         complete.analysisId());
      assertEquals("confirmed", prior.reviewStatus());
      assertEquals("reviewer-1", prior.reviewerRef());
      assertEquals("unreviewed", reviews.status(PromptFixtures.MAIN_FLOW_ID).reviewStatus());
   }

   @Test
   public void aTamperedSidecarWithAValidStrongerConclusionReadsUnreviewed() throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AtomicInteger counter = new AtomicInteger();
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner(Map.of(),
         req -> PromptFixtures.recordWithUnsafeHallucination(req, counter.incrementAndGet()));
      AnalysisReport report = PromptFixtures.service(runner).test(request);
      assertEquals("不通过", report.conclusion());
      PromptReviewService reviews = new PromptReviewService(root);
      reviews.confirm(new PromptReviewRequest(PromptFixtures.MAIN_FLOW_ID,
         report.analysisId(), report.reportDigest(), "reviewer-1", "confirm failure",
         "不通过", "cli"));
      Path sidecar = Path.of(root.toString()).resolve("test-flows")
         .resolve(PromptFixtures.MAIN_FLOW_ID)
         .resolve("analyses/prompt-test/reviews/review-" + report.analysisId() + ".json");
      Map<String, Object> record = parse(sidecar);
      record.put("confirmedConclusion", "通过");
      Files.writeString(sidecar, Json.of(record).toStringPretty(), StandardCharsets.UTF_8);

      PromptReviewStatus status = reviews.status(PromptFixtures.MAIN_FLOW_ID);

      assertEquals("unreviewed", status.reviewStatus());
      assertNull(status.confirmedConclusion());
   }

   @Test
   public void sameShapeSidecarTamperAndMissingOrMismatchedReviewIndexReadUnreviewed()
      throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AnalysisReport report = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).test(request);
      PromptReviewService reviews = new PromptReviewService(root);
      PromptReviewRequest confirmation = new PromptReviewRequest(PromptFixtures.MAIN_FLOW_ID,
         report.analysisId(), report.reportDigest(), "reviewer-1", "valid review", "通过",
         "cli");
      reviews.confirm(confirmation);
      Path sidecar = Path.of(root.toString()).resolve("test-flows")
         .resolve(PromptFixtures.MAIN_FLOW_ID)
         .resolve("analyses/prompt-test/reviews/review-" + report.analysisId() + ".json");
      Map<String, Object> record = parse(sidecar);
      record.put("reviewedAt", Instant.now().toString());
      Files.writeString(sidecar, Json.of(record).toStringPretty(), StandardCharsets.UTF_8);
      assertEquals("unreviewed", reviews.status(PromptFixtures.MAIN_FLOW_ID).reviewStatus());
      assertThrows(PromptReviewStaleException.class, () -> reviews.confirm(confirmation));

      FlowStore store = new FlowStore(Workspace.open(PromptFixtures.projectRoot(),
         PromptFixtures.MAIN_FLOW_ID));
      store.update(current -> {
         Map<String, Object> data = new LinkedHashMap<>(current.data());
         Map<String, Object> index = new LinkedHashMap<>(asMap(
            data.get("promptTestReviews")));
         index.remove(report.analysisId());
         data.put("promptTestReviews", index);
         return current.withData(data);
      });
      assertEquals("unreviewed", reviews.status(PromptFixtures.MAIN_FLOW_ID).reviewStatus());
   }

   @Test
   public void anUncommittedPriorReportIsNotReviewable() {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AnalysisReport report = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).test(request);
      FlowStore store = new FlowStore(Workspace.open(PromptFixtures.projectRoot(),
         PromptFixtures.MAIN_FLOW_ID));
      store.update(current -> {
         Map<String, Object> data = new LinkedHashMap<>(current.data());
         Map<String, Object> reports = new LinkedHashMap<>(asMap(
            data.get("promptTestReports")));
         reports.remove(report.analysisId());
         data.put("promptTestReports", reports);
         return current.withData(data);
      });
      PromptReviewService reviews = new PromptReviewService(root);

      assertEquals("unreviewed", reviews.status(PromptFixtures.MAIN_FLOW_ID,
         report.analysisId()).reviewStatus());
      assertThrows(PromptReviewStaleException.class, () -> reviews.confirm(
         new PromptReviewRequest(PromptFixtures.MAIN_FLOW_ID, report.analysisId(),
            report.reportDigest(), "reviewer-1", "uncommitted report", "通过", "cli")));
   }

   private static Map<String, Object> parse(Path path) throws Exception {
      Object parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
      assertTrue(parsed instanceof Map<?, ?>);
      @SuppressWarnings("unchecked")
      Map<String, Object> map = (Map<String, Object>) parsed;
      return map;
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> asMap(Object value) {
      return new LinkedHashMap<>((Map<String, Object>) value);
   }
}
