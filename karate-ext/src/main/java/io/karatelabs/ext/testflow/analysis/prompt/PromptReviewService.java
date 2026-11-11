package io.karatelabs.ext.testflow.analysis.prompt;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.bug.BugDraftService;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * External human review/confirmation of a persisted main-flow Prompt report.
 *
 * <p>Both the generation-time report and the confirmation sidecar are anchored in flow-owned,
 * per-analysisId indexes containing exact paths, digests and sizes. Status/confirmation verify the
 * actual bytes against those indexes, recheck the reviewer/conclusion rank rule and never trust the
 * sidecar file alone. The report itself is immutable; confirmation lives only in the sidecar/index
 * and grants no execution/publish/tracker/SQL/Bug/business-verdict permission. Explicit prior
 * analysisIds resolve only flow-committed reports.</p>
 */
public final class PromptReviewService {

   public static final String REVIEW_DIR = "analyses/prompt-test/reviews";
   public static final String DATA_KEY = "promptTestReview";
   public static final String REVIEWS_KEY = "promptTestReviews";

   private final Path projectRoot;

   public PromptReviewService(Path projectRoot) {
      Objects.requireNonNull(projectRoot, "projectRoot");
      Path absolute = projectRoot.toAbsolutePath().normalize();
      if (!Files.isDirectory(absolute)) {
         throw new IllegalStateException("project root is not a directory: " + absolute);
      }
      this.projectRoot = absolute;
   }

   public PromptReviewRecord confirm(PromptReviewRequest request) {
      Objects.requireNonNull(request, "request");
      Workspace workspace = Workspace.open(projectRoot, request.flowId());
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> confirmLocked(workspace, store, request));
      } catch (PromptReviewStaleException e) {
         throw e;
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("Prompt review failed", e);
      }
   }

   private PromptReviewRecord confirmLocked(Workspace workspace, FlowStore store,
                                              PromptReviewRequest request) {
      TestFlowSnapshot flow = store.load();
      if (flow.mode() != TestFlowMode.REQUIREMENT_TO_AUTOMATION) {
         throw new PromptReviewStaleException(
            "Prompt report review requires a main requirement-to-automation flow");
      }
      String analysisId = request.analysisId();
      Map<String, Object> reportIndex = reportIndex(flow, analysisId);
      if (reportIndex == null) {
         throw new PromptReviewStaleException(
            "the requested analysisId is not a flow-committed Prompt report");
      }
      BoundReport report = indexedReport(workspace, analysisId, reportIndex);
      if (!request.reportDigest().equals(report.digest())) {
         throw new PromptReviewStaleException(
            "the expected report digest does not match the committed Prompt report bytes");
      }
      AnalysisReport analysis = report.report();
      if (analysis.prompt() == null) {
         throw new PromptReviewStaleException(
            "the persisted report is not a typed Prompt report");
      }
      String proposed = analysis.conclusion();
      if (proposed == null
         || (!"COMPLETE".equals(analysis.status())
            && !"INCOMPLETE".equals(analysis.status()))) {
         throw new PromptReviewStaleException(
            "only an executed Prompt report with a proposed conclusion can be confirmed");
      }
      if (rank(request.confirmedConclusion()) < rank(proposed)) {
         throw new PromptReviewStaleException(
            "the confirmed conclusion cannot be stronger than the report's proposed conclusion");
      }
      String reviewer = redact(request.reviewerRef());
      String comments = redact(request.comments());
      if (!validReviewer(reviewer) || !validComments(comments)) {
         throw new IllegalArgumentException(
            "the redacted reviewer/comments violate the bounded human-review contract");
      }
      Path sidecar = workspace.resolve(recordPath(analysisId));
      if (Files.exists(sidecar)) {
         byte[] existing = readBytes(sidecar);
         PromptReviewRecord stored;
         try {
            stored = PromptReviewRecord.fromMap(parseObject(existing));
         } catch (RuntimeException e) {
            throw new PromptReviewStaleException(
               "the existing Prompt confirmation sidecar is malformed", e);
         }
         if (!matchesRequest(stored, request, report, reviewer, comments)) {
            throw new PromptReviewStaleException(
               "this exact Prompt report already has a different or unsafe confirmation sidecar");
         }
         Map<String, Object> index = reviewIndex(flow, analysisId);
         if (index != null && (!bytesMatchIndex(existing, index)
            || !reviewIndexMatchesRecord(index, stored, analysisId, existing))) {
            throw new PromptReviewStaleException(
               "the existing Prompt confirmation sidecar does not match its flow-owned index");
         }
         persistReview(store, stored, existing);
         return redactRecord(stored);
      }
      String reviewId = UUID.randomUUID().toString();
      String reviewedAt = Instant.now().toString();
      PromptReviewRecord record = new PromptReviewRecord(reviewId, request.flowId(),
         analysisId, report.digest(), report.jsonPath(), report.markdownPath(),
         report.markdownSha256(), reviewer, comments, reviewedAt, request.source(), proposed,
         request.confirmedConclusion(), PromptReviewRecord.STATUS_CONFIRMED);
      byte[] bytes = pretty(record.toMap());
      workspace.writeNew(recordPath(analysisId), bytes);
      persistReview(store, record, bytes);
      return record;
   }

   private void persistReview(FlowStore store, PromptReviewRecord record, byte[] sidecarBytes) {
      Map<String, Object> data = new LinkedHashMap<>();
      data.put(DATA_KEY, pointer(record, sidecarBytes));
      store.update(current -> {
         Map<String, Object> values = new LinkedHashMap<>(current.data());
         Map<String, Object> reviews = object(values.get(REVIEWS_KEY));
         if (reviews == null) {
            reviews = new LinkedHashMap<>();
         }
         reviews.put(record.analysisId(), reviewIndex(record, sidecarBytes));
         values.put(REVIEWS_KEY, reviews);
         values.putAll(data);
         return current.withData(values);
      });
   }

   public PromptReviewStatus status(String flowId) {
      return status(flowId, null);
   }

   /** Explicit analysisId resolves only a flow-committed Prompt report. */
   public PromptReviewStatus status(String flowId, String analysisId) {
      Objects.requireNonNull(flowId, "flowId");
      Workspace workspace = Workspace.open(projectRoot, flowId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> statusLocked(workspace, analysisId));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("Prompt review status failed", e);
      }
   }

   private PromptReviewStatus statusLocked(Workspace workspace, String explicitAnalysisId) {
      TestFlowSnapshot flow = new FlowStore(workspace).load();
      Map<String, Object> pointer = object(flow.data().get(PromptTestService.DATA_KEY));
      String analysisId = explicitAnalysisId;
      if (analysisId == null) {
         analysisId = pointer == null ? null : string(pointer.get("analysisId"));
      }
      if (analysisId == null) {
         return PromptReviewStatus.unreviewed(workspace.flowId());
      }
      Map<String, Object> reportIndex = reportIndex(flow, analysisId);
      if (reportIndex == null) {
         return new PromptReviewStatus(workspace.flowId(), analysisId,
            string(reportIndex == null ? null : reportIndex.get("reportDigest")),
            PromptReviewRecord.STATUS_UNREVIEWED, null, null, null, null, null, null);
      }
      BoundReport report;
      try {
         report = indexedReport(workspace, analysisId, reportIndex);
      } catch (RuntimeException e) {
         return new PromptReviewStatus(workspace.flowId(), analysisId,
            string(reportIndex.get("reportDigest")), PromptReviewRecord.STATUS_UNREVIEWED,
            null, null, null, null, null, null);
      }
      String proposed = report.report().conclusion();
      Map<String, Object> reviewIndex = reviewIndex(flow, analysisId);
      if (reviewIndex == null) {
         return new PromptReviewStatus(workspace.flowId(), analysisId, report.digest(),
            PromptReviewRecord.STATUS_UNREVIEWED, proposed, null, null, null, null, null);
      }
      String path = string(reviewIndex.get("path"));
      if (path == null || !path.equals(recordPath(analysisId))) {
         return unreviewed(workspace, analysisId, report, proposed);
      }
      Path sidecar = workspace.resolve(path);
      if (Files.isSymbolicLink(sidecar)
         || !Files.isRegularFile(sidecar, LinkOption.NOFOLLOW_LINKS)) {
         return unreviewed(workspace, analysisId, report, proposed);
      }
      byte[] bytes = readBytes(sidecar);
      if (!bytesMatchIndex(bytes, reviewIndex)) {
         return unreviewed(workspace, analysisId, report, proposed);
      }
      PromptReviewRecord record;
      try {
         record = PromptReviewRecord.fromMap(parseObject(bytes));
      } catch (RuntimeException e) {
         return unreviewed(workspace, analysisId, report, proposed);
      }
      if (!reviewIndexMatchesRecord(reviewIndex, record, analysisId, bytes)
         || !validRecord(record, report, flow.flowId(), analysisId, proposed)) {
         return unreviewed(workspace, analysisId, report, proposed);
      }
      PromptReviewRecord redacted = redactRecord(record);
      return new PromptReviewStatus(workspace.flowId(), analysisId, report.digest(),
         redacted.reviewStatus(), proposed, redacted.confirmedConclusion(), redacted.reviewerRef(),
         redacted.reviewedAt(), redacted.source(), redacted);
   }

   private static PromptReviewStatus unreviewed(Workspace workspace, String analysisId,
                                                BoundReport report, String proposed) {
      return new PromptReviewStatus(workspace.flowId(), analysisId, report.digest(),
         PromptReviewRecord.STATUS_UNREVIEWED, proposed, null, null, null, null, null);
   }

   private Map<String, Object> reportIndex(TestFlowSnapshot flow, String analysisId) {
      Map<String, Object> reports = object(flow.data().get(PromptTestService.REPORTS_KEY));
      return reports == null ? null : object(reports.get(analysisId));
   }

   private Map<String, Object> reviewIndex(TestFlowSnapshot flow, String analysisId) {
      Map<String, Object> reviews = object(flow.data().get(REVIEWS_KEY));
      return reviews == null ? null : object(reviews.get(analysisId));
   }

   private BoundReport indexedReport(Workspace workspace, String analysisId,
                                     Map<String, Object> index) {
      String jsonPath = string(index.get("jsonPath"));
      String markdownPath = string(index.get("markdownPath"));
      String reportDigest = string(index.get("reportDigest"));
      String markdownSha = string(index.get("markdownSha256"));
      Object reportSize = index.get("reportSize");
      Object markdownSize = index.get("markdownSize");
      if (jsonPath == null || markdownPath == null || reportDigest == null
         || markdownSha == null || !(reportSize instanceof Number expectedJsonSize)
         || !(markdownSize instanceof Number expectedMarkdownSize)
         || !jsonPath.equals(PromptTestService.reportJsonPath(analysisId))
         || !markdownPath.equals(PromptTestService.reportMarkdownPath(analysisId))
         || !Objects.equals(analysisId, string(index.get("analysisId")))) {
         throw new PromptReviewStaleException(
            "the flow-committed Prompt report index is incomplete or mismatched");
      }
      Path json = workspace.resolve(jsonPath);
      Path markdown = workspace.resolve(markdownPath);
      if (Files.isSymbolicLink(json) || !Files.isRegularFile(json, LinkOption.NOFOLLOW_LINKS)
         || Files.isSymbolicLink(markdown)
         || !Files.isRegularFile(markdown, LinkOption.NOFOLLOW_LINKS)) {
         throw new PromptReviewStaleException("the committed Prompt report artifact is unsafe");
      }
      byte[] bytes = readBytes(json);
      if (!reportDigest.equals(Sha256.a(bytes))
         || expectedJsonSize.longValue() != bytes.length) {
         throw new PromptReviewStaleException(
            "the Prompt report bytes do not match the flow-committed index");
      }
      Map<String, Object> document;
      AnalysisReport report;
      try {
         document = parseObject(bytes);
         report = AnalysisReport.fromDocument(document, reportDigest);
      } catch (RuntimeException e) {
         throw new PromptReviewStaleException("the Prompt report is not schema-valid", e);
      }
      if (!analysisId.equals(report.analysisId())
         || !jsonPath.equals(report.jsonPath())
         || !markdownPath.equals(report.markdownPath())
         || !Objects.equals(string(index.get("status")), report.status())
         || !Objects.equals(string(index.get("conclusion")), report.conclusion())) {
         throw new PromptReviewStaleException(
            "the Prompt report identity/status does not match the flow-committed index");
      }
      byte[] markdownBytes = readBytes(markdown);
      if (!markdownSha.equals(Sha256.a(markdownBytes))
         || expectedMarkdownSize.longValue() != markdownBytes.length) {
         throw new PromptReviewStaleException(
            "the Prompt Markdown bytes do not match the flow-committed index");
      }
      return new BoundReport(report, reportDigest, markdownSha);
   }

   private static boolean matchesRequest(PromptReviewRecord stored, PromptReviewRequest request,
                                         BoundReport report, String reviewer, String comments) {
      return validRecord(stored, report, request.flowId(), request.analysisId(),
         report.report().conclusion())
         && reviewer.equals(stored.reviewerRef())
         && comments.equals(stored.comments())
         && request.confirmedConclusion().equals(stored.confirmedConclusion())
         && request.source().equals(stored.source());
   }

   private static boolean validRecord(PromptReviewRecord record, BoundReport report,
                                      String flowId, String analysisId, String proposed) {
      return record != null
         && PromptReviewRecord.STATUS_CONFIRMED.equals(record.reviewStatus())
         && flowId.equals(record.flowId())
         && analysisId.equals(record.analysisId())
         && report.digest().equals(record.reportDigest())
         && report.markdownSha256().equals(record.markdownSha256())
         && report.jsonPath().equals(record.jsonPath())
         && report.markdownPath().equals(record.markdownPath())
         && proposed != null && proposed.equals(record.proposedConclusion())
         && PromptProjection.CONCLUSIONS.contains(record.confirmedConclusion())
         && rank(record.confirmedConclusion()) >= rank(record.proposedConclusion())
         && validReviewer(record.reviewerRef())
         && validComments(record.comments())
         && record.reviewedAt() != null && !record.reviewedAt().isBlank()
         && ("cli".equals(record.source()) || "jsapi".equals(record.source()));
   }

   private static boolean reviewIndexMatchesRecord(Map<String, Object> index,
                                                    PromptReviewRecord record,
                                                    String analysisId, byte[] bytes) {
      return index != null
         && recordPath(analysisId).equals(string(index.get("path")))
         && Sha256.a(bytes).equals(string(index.get("sha256")))
         && index.get("size") instanceof Number number
         && number.longValue() == bytes.length
         && record.reviewId().equals(string(index.get("reviewId")))
         && analysisId.equals(string(index.get("analysisId")))
         && record.reportDigest().equals(string(index.get("reportDigest")))
         && record.proposedConclusion().equals(string(index.get("proposedConclusion")))
         && record.confirmedConclusion().equals(string(index.get("confirmedConclusion")))
         && record.reviewerRef().equals(string(index.get("reviewerRef")))
         && record.comments().equals(string(index.get("comments")))
         && record.reviewedAt().equals(string(index.get("reviewedAt")))
         && record.source().equals(string(index.get("source")))
         && record.reviewStatus().equals(string(index.get("reviewStatus")));
   }

   private static boolean bytesMatchIndex(byte[] bytes, Map<String, Object> index) {
      return Sha256.a(bytes).equals(string(index.get("sha256")))
         && index.get("size") instanceof Number number
         && number.longValue() == bytes.length;
   }

   private static boolean validReviewer(String reviewer) {
      if (reviewer == null || reviewer.isBlank()) {
         return false;
      }
      return !PromptReviewRequest.INTERNAL_ACTORS.contains(
         reviewer.trim().toLowerCase(Locale.ROOT));
   }

   private static boolean validComments(String comments) {
      return comments != null && !comments.isBlank()
         && comments.length() <= PromptReviewRequest.MAX_COMMENTS_LENGTH;
   }

   private static PromptReviewRecord redactRecord(PromptReviewRecord record) {
      return new PromptReviewRecord(record.reviewId(), record.flowId(), record.analysisId(),
         record.reportDigest(), record.jsonPath(), record.markdownPath(),
         record.markdownSha256(), redact(record.reviewerRef()), redact(record.comments()),
         record.reviewedAt(), record.source(), record.proposedConclusion(),
         record.confirmedConclusion(), record.reviewStatus());
   }

   private static int rank(String conclusion) {
      return switch (conclusion) {
         case "通过" -> 0;
         case "基本可用" -> 1;
         default -> 2;
      };
   }

   private static Map<String, Object> pointer(PromptReviewRecord record, byte[] bytes) {
      Map<String, Object> pointer = new LinkedHashMap<>();
      pointer.put("reviewId", record.reviewId());
      pointer.put("analysisId", record.analysisId());
      pointer.put("reportDigest", record.reportDigest());
      pointer.put("path", recordPath(record.analysisId()));
      pointer.put("sha256", Sha256.a(bytes));
      pointer.put("size", bytes.length);
      pointer.put("reviewStatus", record.reviewStatus());
      pointer.put("proposedConclusion", record.proposedConclusion());
      pointer.put("confirmedConclusion", record.confirmedConclusion());
      pointer.put("reviewerRef", record.reviewerRef());
      pointer.put("comments", record.comments());
      pointer.put("reviewedAt", record.reviewedAt());
      pointer.put("source", record.source());
      return pointer;
   }

   private static Map<String, Object> reviewIndex(PromptReviewRecord record, byte[] bytes) {
      Map<String, Object> index = new LinkedHashMap<>(pointer(record, bytes));
      index.put("path", recordPath(record.analysisId()));
      return index;
   }

   private static String recordPath(String analysisId) {
      return REVIEW_DIR + "/review-" + analysisId + ".json";
   }

   private static byte[] readBytes(Path path) {
      try {
         return Files.readAllBytes(path);
      } catch (IOException e) {
         throw new PromptReviewStaleException("the Prompt review artifact is unreadable", e);
      }
   }

   private static String redact(String value) {
      return value == null ? null : BugDraftService.redact(value);
   }

   private static Map<String, Object> parseObject(byte[] bytes) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      Map<String, Object> value = object(parsed);
      if (value == null) {
         throw new IllegalArgumentException("artifact must contain a JSON object");
      }
      return value;
   }

   private static Map<String, Object> object(Object raw) {
      if (!(raw instanceof Map<?, ?> map)) {
         return null;
      }
      Map<String, Object> value = new LinkedHashMap<>();
      map.forEach((key, item) -> value.put(String.valueOf(key), item));
      return value;
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static byte[] pretty(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private record BoundReport(AnalysisReport report, String digest, String markdownSha256) {
      String jsonPath() {
         return report.jsonPath();
      }

      String markdownPath() {
         return report.markdownPath();
      }
   }
}
