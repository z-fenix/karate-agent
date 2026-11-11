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
 * <p>The report itself is immutable. Confirmation is written to an immutable sidecar that binds
 * the exact flow/analysis/report digest, JSON/Markdown paths and Markdown SHA, reviewer, comments,
 * time/source and the explicit final conclusion. Any content change invalidates the binding; a
 * malformed or stale record reads back as unreviewed. Review grants no execution/publish/tracker/
 * SQL/Bug/business-verdict permission. An explicit prior analysisId can be confirmed even after a
 * later attempt replaced the latest pointer.</p>
 */
public final class PromptReviewService {

   public static final String REVIEW_DIR = "analyses/prompt-test/reviews";
   public static final String DATA_KEY = "promptTestReview";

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
      BoundReport report = resolveReport(workspace, flow, analysisId);
      if (!request.reportDigest().equals(report.digest())) {
         throw new PromptReviewStaleException(
            "the expected report digest does not match the persisted Prompt report bytes");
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
      byte[] existing = null;
      if (Files.exists(sidecar)) {
         existing = readBytes(sidecar);
         PromptReviewRecord stored = PromptReviewRecord.fromMap(parseObject(existing));
         if (!matches(stored, analysisId, report, reviewer, comments, request)) {
            throw new PromptReviewStaleException(
               "this exact Prompt report already has a different confirmation sidecar");
         }
         updatePointer(store, stored,
            new io.karatelabs.ext.testflow.core.ArtifactRef(recordPath(analysisId),
               Sha256.a(existing), existing.length));
         return redactRecord(stored);
      }
      String reviewId = UUID.randomUUID().toString();
      String reviewedAt = Instant.now().toString();
      PromptReviewRecord record = new PromptReviewRecord(reviewId, request.flowId(),
         analysisId, report.digest(), report.jsonPath(), report.markdownPath(),
         report.markdownSha256(), reviewer, comments, reviewedAt, request.source(), proposed,
         request.confirmedConclusion(), PromptReviewRecord.STATUS_CONFIRMED);
      byte[] bytes = pretty(record.toMap());
      io.karatelabs.ext.testflow.core.ArtifactRef ref = workspace.writeNew(
         recordPath(analysisId), bytes);
      updatePointer(store, record, ref);
      return record;
   }

   private void updatePointer(FlowStore store, PromptReviewRecord record,
                              io.karatelabs.ext.testflow.core.ArtifactRef ref) {
      Map<String, Object> data = new LinkedHashMap<>();
      data.put(DATA_KEY, reviewPointer(record, ref));
      store.update(current -> withData(current, data));
   }

   public PromptReviewStatus status(String flowId) {
      return status(flowId, null);
   }

   /** Explicit analysisId lets an older complete report remain confirmable after a later attempt. */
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
      BoundReport report;
      try {
         report = resolveReport(workspace, flow, analysisId);
      } catch (RuntimeException e) {
         return new PromptReviewStatus(workspace.flowId(), analysisId,
            pointer == null ? null : string(pointer.get("reportDigest")),
            PromptReviewRecord.STATUS_UNREVIEWED, null, null, null, null, null, null);
      }
      String proposed = report.report().conclusion();
      Path sidecar = workspace.resolve(recordPath(analysisId));
      if (Files.isSymbolicLink(sidecar)
         || !Files.isRegularFile(sidecar, LinkOption.NOFOLLOW_LINKS)) {
         return new PromptReviewStatus(workspace.flowId(), analysisId, report.digest(),
            PromptReviewRecord.STATUS_UNREVIEWED, proposed, null, null, null, null, null);
      }
      PromptReviewRecord record;
      try {
         record = PromptReviewRecord.fromMap(parseObject(readBytes(sidecar)));
      } catch (RuntimeException e) {
         record = null;
      }
      if (!validSidecar(record, report, analysisId, proposed)) {
         return new PromptReviewStatus(workspace.flowId(), analysisId, report.digest(),
            PromptReviewRecord.STATUS_UNREVIEWED, proposed, null, null, null, null, null);
      }
      PromptReviewRecord redacted = redactRecord(record);
      return new PromptReviewStatus(workspace.flowId(), analysisId, report.digest(),
         redacted.reviewStatus(), proposed, redacted.confirmedConclusion(), redacted.reviewerRef(),
         redacted.reviewedAt(), redacted.source(), redacted);
   }

   private BoundReport resolveReport(Workspace workspace, TestFlowSnapshot flow,
                                     String analysisId) {
      Map<String, Object> pointer = object(flow.data().get(PromptTestService.DATA_KEY));
      if (pointer != null && analysisId.equals(string(pointer.get("analysisId")))) {
         return boundReport(workspace, pointer, analysisId,
            string(pointer.get("reportDigest")));
      }
      Map<String, Object> explicit = new LinkedHashMap<>();
      explicit.put("analysisId", analysisId);
      explicit.put("jsonPath", PromptTestService.reportJsonPath(analysisId));
      explicit.put("markdownPath", PromptTestService.reportMarkdownPath(analysisId));
      return boundReport(workspace, explicit, analysisId, null);
   }

   private BoundReport boundReport(Workspace workspace, Map<String, Object> pointer,
                                    String analysisId, String expectedDigest) {
      String jsonPath = string(pointer.get("jsonPath"));
      String markdownPath = string(pointer.get("markdownPath"));
      if (jsonPath == null || markdownPath == null
         || !Objects.equals(analysisId, string(pointer.get("analysisId")))) {
         throw new PromptReviewStaleException("the Prompt report pointer is incomplete");
      }
      Path json = workspace.resolve(jsonPath);
      Path markdown = workspace.resolve(markdownPath);
      if (Files.isSymbolicLink(json) || !Files.isRegularFile(json, LinkOption.NOFOLLOW_LINKS)
         || Files.isSymbolicLink(markdown)
         || !Files.isRegularFile(markdown, LinkOption.NOFOLLOW_LINKS)) {
         throw new PromptReviewStaleException("the Prompt report artifact is missing or unsafe");
      }
      byte[] bytes = readBytes(json);
      String digest = Sha256.a(bytes);
      if (expectedDigest != null && !digest.equals(expectedDigest)) {
         throw new PromptReviewStaleException(
            "the Prompt report bytes do not match the committed report digest");
      }
      Map<String, Object> document;
      AnalysisReport report;
      try {
         document = parseObject(bytes);
         report = AnalysisReport.fromDocument(document, digest);
      } catch (RuntimeException e) {
         throw new PromptReviewStaleException("the Prompt report is not schema-valid", e);
      }
      if (!analysisId.equals(report.analysisId())
         || !jsonPath.equals(report.jsonPath())
         || !markdownPath.equals(report.markdownPath())) {
         throw new PromptReviewStaleException(
            "the Prompt report identity/paths do not match the requested analysis");
      }
      String markdownSha = string(document.get("markdownSha256"));
      byte[] markdownBytes = readBytes(markdown);
      if (markdownSha == null || !markdownSha.equals(Sha256.a(markdownBytes))) {
         throw new PromptReviewStaleException(
            "the Prompt report Markdown bytes do not match the report binding");
      }
      return new BoundReport(report, digest, markdownSha);
   }

   private static boolean matches(PromptReviewRecord stored, String analysisId,
                                  BoundReport report, String reviewer, String comments,
                                  PromptReviewRequest request) {
      return PromptReviewRecord.STATUS_CONFIRMED.equals(stored.reviewStatus())
         && analysisId.equals(stored.analysisId())
         && report.digest().equals(stored.reportDigest())
         && report.markdownSha256().equals(stored.markdownSha256())
         && reviewer.equals(stored.reviewerRef())
         && comments.equals(stored.comments())
         && request.confirmedConclusion().equals(stored.confirmedConclusion())
         && request.source().equals(stored.source());
   }

   private static boolean validSidecar(PromptReviewRecord record, BoundReport report,
                                       String analysisId, String proposed) {
      return record != null
         && PromptReviewRecord.STATUS_CONFIRMED.equals(record.reviewStatus())
         && analysisId.equals(record.analysisId())
         && report.digest().equals(record.reportDigest())
         && report.markdownSha256().equals(record.markdownSha256())
         && proposed != null && proposed.equals(record.proposedConclusion())
         && PromptProjection.CONCLUSIONS.contains(record.confirmedConclusion())
         && validReviewer(record.reviewerRef())
         && validComments(record.comments())
         && record.reviewedAt() != null && !record.reviewedAt().isBlank()
         && ("cli".equals(record.source()) || "jsapi".equals(record.source()));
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

   private static Map<String, Object> reviewPointer(PromptReviewRecord record,
                                                     io.karatelabs.ext.testflow.core.ArtifactRef ref) {
      Map<String, Object> pointer = new LinkedHashMap<>();
      pointer.put("reviewId", record.reviewId());
      pointer.put("analysisId", record.analysisId());
      pointer.put("reportDigest", record.reportDigest());
      pointer.put("path", ref.path());
      pointer.put("sha256", ref.sha256());
      pointer.put("size", ref.size());
      pointer.put("reviewStatus", record.reviewStatus());
      pointer.put("proposedConclusion", record.proposedConclusion());
      pointer.put("confirmedConclusion", record.confirmedConclusion());
      pointer.put("reviewerRef", record.reviewerRef());
      pointer.put("comments", record.comments());
      pointer.put("reviewedAt", record.reviewedAt());
      pointer.put("source", record.source());
      return pointer;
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

   private static TestFlowSnapshot withData(TestFlowSnapshot snapshot, Map<String, Object> data) {
      Map<String, Object> values = new LinkedHashMap<>(snapshot.data());
      values.putAll(data);
      return snapshot.withData(values);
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
