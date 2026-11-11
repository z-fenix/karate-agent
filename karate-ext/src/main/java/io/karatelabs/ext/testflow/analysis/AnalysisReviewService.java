package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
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
 * <p>Review is read/validate/write only: it never changes the flow state, never writes an
 * approval, a run, a Bug or a tracker key, and grants no execution, publish, database, SQL or
 * rule-library permission. A review record binds the exact report digest the human saw; if the
 * report content changes afterwards, {@link #status(String)} reports it as unreviewed again.</p>
 */
public final class AnalysisReviewService {

   private static final Pattern ANALYSIS_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Pattern FLOW_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Set<String> INTERNAL_ACTORS = Set.of(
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

   private ReviewRecord reviewLocked(Workspace workspace, ReviewRequest request) {
      Path report = reportPath(workspace, request.analysisId());
      String digest = Sha256.a(read(report));
      if (!digest.equals(request.expectedReportDigest())) {
         throw new IllegalStateException(
            "stale analysis report digest: the report changed after the reviewer read it");
      }
      validateReviewer(request.reviewerRef());
      ReviewRecord record = new ReviewRecord(request.analysisId(), digest,
         AnalysisEnvelope.REVIEW_REVIEWED, request.reviewerRef(), Instant.now().toString(),
         ReviewRecord.Permissions.NONE);
      workspace.replaceAtomic(reviewPath(request.analysisId()), pretty(record.toMap()));
      return record;
   }

   private ReviewRecord statusLocked(Workspace workspace, String analysisId) {
      String digest = Sha256.a(read(reportPath(workspace, analysisId)));
      Path record = workspace.resolve(reviewPath(analysisId));
      if (Files.isSymbolicLink(record)
         || !Files.isRegularFile(record, LinkOption.NOFOLLOW_LINKS)) {
         return ReviewRecord.unreviewed(analysisId, digest);
      }
      try {
         ReviewRecord stored = ReviewRecord.fromMap(parseObject(read(record)));
         if (stored.reviewed() && digest.equals(stored.reportDigest())
            && !blank(stored.reviewerRef())) {
            return stored;
         }
      } catch (RuntimeException ignored) {
         // A tampered or unreadable review never counts as reviewed.
      }
      return ReviewRecord.unreviewed(analysisId, digest);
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

   /**
    * Locates the one analysis-only flow workspace that owns the persisted report. Scanning is
    * read-only and each opened workspace is confined to the project root by {@link Workspace}.
    */
   static Workspace workspaceFor(Path projectRoot, String analysisId) {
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

   static Path reportPath(Path projectRoot, String analysisId) {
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

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }
}
