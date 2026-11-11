package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.bug.BugDraftService;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Digest-bound external review of a persisted analysis report.
 *
 * <p>The review binding covers both persisted artifacts: the exact {@code report.json} bytes and
 * the exact {@code report.md} bytes, whose SHA-256 must match {@code report.json.markdownSha256}.
 * The report must also carry the committed analysis pointer. A Markdown-only or JSON-only edit
 * therefore invalidates the review. Review is read/validate/write only: it never changes the flow
 * state, never writes an approval, run, Bug or tracker key, and grants no execution, publish,
 * database, SQL or rule-library permission.</p>
 */
public final class AnalysisReviewService {

   private static final Pattern ANALYSIS_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Pattern FLOW_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   public static final Set<String> INTERNAL_ACTORS = Set.of(
      "stage", "model", "llm", "agent", "system", "document", "flow");

   private final Path projectRoot;

   public AnalysisReviewService(Path projectRoot) {
      Objects.requireNonNull(projectRoot, "projectRoot");
      Path absolute = projectRoot.toAbsolutePath().normalize();
      if (!Files.isDirectory(absolute)) {
         throw new IllegalStateException("project root is not a directory: " + absolute);
      }
      this.projectRoot = absolute;
   }

   public ReviewRecord review(ReviewRequest request) {
      Objects.requireNonNull(request, "request");
      Workspace workspace = workspaceFor(projectRoot, request.analysisId());
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> reviewLocked(workspace, request));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("analysis review failed", e);
      }
   }

   public ReviewRecord status(String analysisId) {
      Workspace workspace = workspaceFor(projectRoot, analysisId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> statusLocked(workspace, analysisId));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("analysis review status failed", e);
      }
   }

   /**
    * Strict committed-report read. Unlike {@link #status(String)}, a stale flow pointer, changed
    * Markdown, replaced JSON or path mismatch fails closed with
    * {@link AnalysisReviewStaleException}; it never returns the current file digest as if it were
    * the committed report. Main-flow regression linking/importing uses this binding.
    */
   public CommittedAnalysis committed(String analysisId, String expectedReportDigest) {
      Objects.requireNonNull(expectedReportDigest, "expectedReportDigest");
      Workspace workspace = workspaceFor(projectRoot, analysisId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() ->
            committedLocked(workspace, analysisId, expectedReportDigest));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("analysis committed-report read failed", e);
      }
   }

   /**
    * Strict committed read keyed by the analysis flow's own pointer digest. It verifies that the
    * pointer digest equals the exact persisted JSON bytes and that the Markdown binding is intact;
    * callers that carry a child report reference (linkage) can then verify that child independently
    * with {@link #committed(String, String)}.
    */
   public CommittedAnalysis committed(String analysisId) {
      Workspace workspace = workspaceFor(projectRoot, analysisId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> committedPointerLocked(workspace, analysisId));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("analysis committed-report read failed", e);
      }
   }

   private CommittedAnalysis committedPointerLocked(Workspace workspace, String analysisId) {
      TestFlowSnapshot flow = new FlowStore(workspace).load();
      Object rawPointer = flow.data().get("analysis");
      if (!(rawPointer instanceof Map<?, ?> pointer)
         || !analysisId.equals(string(pointer.get("analysisId")))
         || !(pointer.get("reportDigest") instanceof String digest)) {
         throw new AnalysisReviewStaleException(analysisId,
            "the analysis flow pointer does not commit an exact report");
      }
      return committedLocked(workspace, analysisId, digest);
   }

   private CommittedAnalysis committedLocked(Workspace workspace, String analysisId,
                                             String expectedReportDigest) {
      TestFlowSnapshot flow = new FlowStore(workspace).load();
      if (flow.mode() != TestFlowMode.ANALYSIS) {
         throw new AnalysisReviewStaleException(analysisId,
            "the analysis id does not belong to an analysis-only flow");
      }
      Path report = reportPath(workspace, analysisId);
      byte[] json = read(report);
      String digest = Sha256.a(json);
      if (!expectedReportDigest.equals(digest)) {
         throw new AnalysisReviewStaleException(analysisId,
            "the expected report digest does not match the persisted report bytes");
      }
      Map<String, Object> document;
      AnalysisReport reportValue;
      try {
         document = parseObject(json);
         AnalysisReport.validateDocument(document);
         reportValue = AnalysisReport.fromDocument(document, digest);
      } catch (RuntimeException e) {
         throw new AnalysisReviewStaleException(analysisId,
            "the persisted report is not schema-valid", e);
      }
      String expectedJson = "analyses/" + analysisId + "/report.json";
      String expectedMarkdown = "analyses/" + analysisId + "/report.md";
      if (!analysisId.equals(reportValue.analysisId())) {
         throw new AnalysisReviewStaleException(analysisId,
            "the persisted report document analysisId does not match the requested analysis");
      }
      if (!expectedJson.equals(string(document.get("jsonPath")))
         || !expectedMarkdown.equals(string(document.get("markdownPath")))) {
         throw new AnalysisReviewStaleException(analysisId,
            "the report paths are not the committed analysis paths");
      }
      Object rawMarkdownDigest = document.get("markdownSha256");
      if (!(rawMarkdownDigest instanceof String markdownSha)
         || !markdownSha.matches("[0-9a-f]{64}")) {
         throw new AnalysisReviewStaleException(analysisId,
            "the report has no valid Markdown digest");
      }
      Path markdown = workspace.resolve(expectedMarkdown);
      if (Files.isSymbolicLink(markdown)
         || !Files.isRegularFile(markdown, LinkOption.NOFOLLOW_LINKS)) {
         throw new AnalysisReviewStaleException(analysisId,
            "the committed analysis Markdown is missing or not a regular file");
      }
      if (!markdownSha.equals(Sha256.a(read(markdown)))) {
         throw new AnalysisReviewStaleException(analysisId,
            "the committed analysis Markdown bytes changed");
      }
      Object rawPointer = flow.data().get("analysis");
      if (!(rawPointer instanceof Map<?, ?> pointer)
         || !analysisId.equals(string(pointer.get("analysisId")))
         || !expectedReportDigest.equals(string(pointer.get("reportDigest")))
         || !expectedJson.equals(string(pointer.get("jsonPath")))
         || !expectedMarkdown.equals(string(pointer.get("markdownPath")))) {
         throw new AnalysisReviewStaleException(analysisId,
            "the analysis flow pointer does not commit this exact report");
      }
      ReviewRecord review = statusLocked(workspace, analysisId);
      return new CommittedAnalysis(analysisId, expectedReportDigest, expectedJson,
         expectedMarkdown, markdownSha, reportValue, review);
   }

   /** Strict result of reading the exact committed JSON+Markdown report pair. */
   public record CommittedAnalysis(
      String analysisId,
      String reportDigest,
      String jsonPath,
      String markdownPath,
      String markdownSha256,
      AnalysisReport report,
      ReviewRecord review
   ) {
   }

   private ReviewRecord reviewLocked(Workspace workspace, ReviewRequest request) {
      Binding binding = currentBinding(workspace, request.analysisId());
      if (!binding.reportDigest().equals(request.expectedReportDigest())) {
         throw new AnalysisReviewStaleException(request.analysisId(),
            "stale analysis report digest: the report changed after the reviewer read it");
      }
      validateReviewer(request.reviewerRef());
      String comments = redact(request.comments());
      if (comments.length() > ReviewRequest.MAX_COMMENTS_LENGTH) {
         throw new IllegalArgumentException(
            "redacted review comments must not exceed "
               + ReviewRequest.MAX_COMMENTS_LENGTH + " characters");
      }
      ReviewRecord record = new ReviewRecord(request.analysisId(), binding.reportDigest(),
         AnalysisEnvelope.REVIEW_REVIEWED, redact(request.reviewerRef()),
         Instant.now().toString(), comments, request.source(),
         ReviewRecord.Permissions.NONE);
      workspace.replaceAtomic(reviewPath(request.analysisId()), pretty(record.toMap()));
      return record;
   }

   private ReviewRecord statusLocked(Workspace workspace, String analysisId) {
      String digest = Sha256.a(read(reportPath(workspace, analysisId)));
      Binding binding;
      try {
         binding = currentBinding(workspace, analysisId);
         digest = binding.reportDigest();
      } catch (AnalysisReviewStaleException e) {
         return ReviewRecord.unreviewed(analysisId, digest);
      }
      Path record = workspace.resolve(reviewPath(analysisId));
      if (Files.isSymbolicLink(record)
         || !Files.isRegularFile(record, LinkOption.NOFOLLOW_LINKS)) {
         return ReviewRecord.unreviewed(analysisId, digest);
      }
      try {
         ReviewRecord stored = ReviewRecord.fromMap(parseObject(read(record)));
         if (stored.reviewed() && digest.equals(stored.reportDigest())
            && !blank(stored.reviewerRef()) && !blank(stored.reviewedAt())
            && stored.comments() != null && !blank(stored.source())) {
            return new ReviewRecord(stored.analysisId(), stored.reportDigest(),
               stored.reviewStatus(), redact(stored.reviewerRef()), stored.reviewedAt(),
               redact(stored.comments()), stored.source(), ReviewRecord.Permissions.NONE);
         }
      } catch (RuntimeException ignored) {
         // A tampered, truncated or malformed review never counts as reviewed.
      }
      return ReviewRecord.unreviewed(analysisId, digest);
   }

   /**
    * Verifies the committed report binding: report JSON digest, exact Markdown path and digest,
    * and the flow's committed analysis pointer identity.
    */
   private Binding currentBinding(Workspace workspace, String analysisId) {
      Path report = reportPath(workspace, analysisId);
      byte[] json = read(report);
      String digest = Sha256.a(json);
      Map<String, Object> document;
      try {
         document = parseObject(json);
         AnalysisReport.validateDocument(document);
      } catch (RuntimeException e) {
         throw new AnalysisReviewStaleException(analysisId,
            "analysis report is not a schema-valid persisted report", e);
      }
      if (!analysisId.equals(string(document.get("analysisId")))) {
         throw new AnalysisReviewStaleException(analysisId,
            "analysis report identity does not match the requested analysis");
      }
      String expectedJson = "analyses/" + analysisId + "/report.json";
      String expectedMarkdown = "analyses/" + analysisId + "/report.md";
      if (!expectedJson.equals(string(document.get("jsonPath")))
         || !expectedMarkdown.equals(string(document.get("markdownPath")))) {
         throw new AnalysisReviewStaleException(analysisId,
            "analysis report paths are not the committed artifact paths");
      }
      Object recordedMarkdownDigest = document.get("markdownSha256");
      if (!(recordedMarkdownDigest instanceof String expected)
         || !expected.matches("[0-9a-f]{64}")) {
         throw new AnalysisReviewStaleException(analysisId,
            "analysis report has no valid Markdown digest");
      }
      Path markdown = workspace.resolve(expectedMarkdown);
      if (Files.isSymbolicLink(markdown)
         || !Files.isRegularFile(markdown, LinkOption.NOFOLLOW_LINKS)) {
         throw new AnalysisReviewStaleException(analysisId,
            "analysis report Markdown is missing or not a regular file");
      }
      if (!expected.equals(Sha256.a(read(markdown)))) {
         throw new AnalysisReviewStaleException(analysisId,
            "analysis report Markdown bytes changed after the report was written");
      }
      TestFlowSnapshot flow = new FlowStore(workspace).load();
      Object rawPointer = flow.data().get("analysis");
      if (!(rawPointer instanceof Map<?, ?> pointer)
         || !analysisId.equals(string(pointer.get("analysisId")))
         || !digest.equals(string(pointer.get("reportDigest")))
         || !expectedJson.equals(string(pointer.get("jsonPath")))
         || !expectedMarkdown.equals(string(pointer.get("markdownPath")))) {
         throw new AnalysisReviewStaleException(analysisId,
            "analysis report is not committed by the exact flow pointer digest and paths");
      }
      return new Binding(digest);
   }

   private static void validateReviewer(String reviewerRef) {
      if (blank(reviewerRef)) {
         throw new IllegalArgumentException("a human reviewer reference is required");
      }
      if (INTERNAL_ACTORS.contains(reviewerRef.trim().toLowerCase(Locale.ROOT))) {
         throw new IllegalArgumentException(
            "stage/model text cannot be recorded as a human reviewer: " + reviewerRef);
      }
   }

   private static String redact(String value) {
      return BugDraftService.redact(value);
   }

   /**
    * Locates the one analysis-only flow workspace that owns the persisted report.
    */
   public static Workspace workspaceFor(Path projectRoot, String analysisId) {
      validateAnalysisId(analysisId);
      Path flows = projectRoot.resolve(Workspace.TEST_FLOWS_DIR);
      if (!Files.isDirectory(flows)) {
         throw new IllegalArgumentException("unknown analysis: " + analysisId);
      }
      List<String> matches = new ArrayList<>();
      try (var stream = Files.list(flows)) {
         for (Path directory : stream.filter(Files::isDirectory).sorted().toList()) {
            String flowId = directory.getFileName().toString();
            if (!FLOW_ID.matcher(flowId).matches()
               || !Files.isRegularFile(directory.resolve(FlowStore.FLOW_FILE))) {
               continue;
            }
            if (Files.isRegularFile(directory.resolve("analyses/" + analysisId + "/report.json"),
               LinkOption.NOFOLLOW_LINKS)) {
               matches.add(flowId);
            }
         }
      } catch (IOException e) {
         throw new UncheckedIOException("cannot list test-flow workspaces", e);
      }
      if (matches.isEmpty()) {
         throw new IllegalArgumentException("unknown analysis: " + analysisId);
      }
      if (matches.size() > 1) {
         throw new IllegalStateException("analysis id is ambiguous across flows: " + analysisId);
      }
      Workspace workspace = Workspace.open(projectRoot, matches.get(0));
      TestFlowSnapshot flow = new FlowStore(workspace).load();
      if (flow.mode() != TestFlowMode.ANALYSIS) {
         throw new IllegalArgumentException(
            "analysis id does not belong to an analysis-only flow: " + analysisId);
      }
      return workspace;
   }

   public static Path reportPath(Path projectRoot, String analysisId) {
      Workspace workspace = workspaceFor(projectRoot, analysisId);
      return reportPath(workspace, analysisId);
   }

   private static Path reportPath(Workspace workspace, String analysisId) {
      Path path = workspace.resolve("analyses/" + analysisId + "/report.json");
      if (Files.isSymbolicLink(path)
         || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         throw new IllegalArgumentException("analysis report is missing: " + analysisId);
      }
      return path;
   }

   private static String reviewPath(String analysisId) {
      return "analyses/" + analysisId + "/review.json";
   }

   private static void validateAnalysisId(String analysisId) {
      if (analysisId == null || !ANALYSIS_ID.matcher(analysisId).matches()) {
         throw new IllegalArgumentException("invalid analysis id: " + analysisId);
      }
   }

   private static byte[] read(Path path) {
      try {
         return Files.readAllBytes(path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read analysis artifact: " + path, e);
      }
   }

   private static Map<String, Object> parseObject(byte[] bytes) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException("analysis review record is not a JSON object");
      }
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, value) -> values.put(String.valueOf(key), value));
      return values;
   }

   private static byte[] pretty(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }

   private record Binding(String reportDigest) {
   }
}
