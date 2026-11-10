package io.karatelabs.ext.testflow.design;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * One transactional archive/quarantine path for current Design attempts and report sets.
 *
 * <p>All moves are planned first, the attempt manifest is written last as the commit marker, and
 * every completed move is reversed on any in-process failure. The original exception is always
 * rethrown; rollback failures are attached as suppressed. Incomplete attempt/report directories
 * (no commit marker) are recovered deterministically on the next archive so a retry never creates
 * duplicate {@code -N} history.</p>
 */
public final class DesignAttemptArchive {

   public enum Scope {
      /** Move binding, canonical cases, audit and reports for a superseded attempt. */
      FULL,
      /** Quarantine only the stale report set; the current binding/canonical remain authoritative. */
      REPORTS_ONLY
   }

   static final String ATTEMPTS = "design/attempts";
   static final String REPORTS = "reports/design";
   static final String HISTORY = "reports/history";
   static final String ATTEMPT_MANIFEST = "attempt.json";
   static final String REPORT_MANIFEST = "archive.json";

   private static final String BINDING_FILE = "design-binding.json";
   private static final String CANONICAL_FILE = "canonical-cases.json";
   private static final String AUDIT_FILE = "case-audit.json";
   private static final String AUDIT_MARKDOWN = "case-audit.md";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   /** Package-private deterministic in-process failure seam for rollback tests. */
   interface MoveObserver {
      void beforeMove(int index, Path source, Path target);
   }

   static MoveObserver TEST_MOVE_OBSERVER;

   private DesignAttemptArchive() {
   }

   public static void archive(Workspace workspace, FlowStore store, Scope scope) {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(store, "store");
      Objects.requireNonNull(scope, "scope");
      recoverIncomplete(workspace);
      TestFlowSnapshot flow = store.load();
      DesignBinding binding = bindingOf(workspace, flow);
      Path reports = workspace.resolve(REPORTS);
      if (Files.isSymbolicLink(reports)) {
         throw new IllegalStateException(
            "refusing to archive a symbolic-link report directory: " + reports);
      }
      boolean hasReports = Files.isDirectory(reports, LinkOption.NOFOLLOW_LINKS);
      String attemptId = attemptId(workspace, flow, binding);
      if (scope == Scope.REPORTS_ONLY && !hasReports) {
         clearDesignData(store, scope);
         return;
      }

      Path reportsTarget = scope == Scope.FULL
         ? workspace.resolve(ATTEMPTS + "/" + attemptId + "/reports")
         : reportHistoryTarget(workspace, attemptId, reports);
      List<Move> moves = new ArrayList<>();
      if (scope == Scope.FULL) {
         addMove(moves, workspace.resolve(DesignBinding.PATH),
            workspace.resolve(ATTEMPTS + "/" + attemptId + "/" + BINDING_FILE));
         addMove(moves, workspace.resolve("design/canonical-cases.json"),
            workspace.resolve(ATTEMPTS + "/" + attemptId + "/" + CANONICAL_FILE));
         addMove(moves, workspace.resolve("design/case-audit.json"),
            workspace.resolve(ATTEMPTS + "/" + attemptId + "/" + AUDIT_FILE));
         addMove(moves, workspace.resolve("design/case-audit.md"),
            workspace.resolve(ATTEMPTS + "/" + attemptId + "/" + AUDIT_MARKDOWN));
      }
      if (hasReports) {
         moves.add(new Move(reports, reportsTarget));
      }
      if (moves.isEmpty()) {
         clearDesignData(store, scope);
         return;
      }

      Path attemptDir = workspace.resolve(ATTEMPTS + "/" + attemptId);
      boolean attemptCommitted = Files.isRegularFile(attemptDir.resolve(ATTEMPT_MANIFEST));
      if (scope == Scope.FULL && attemptCommitted) {
         throw new IllegalStateException(
            "design attempt is already archived; refusing duplicate history: " + attemptId);
      }
      boolean reportsAlreadyArchived = scope == Scope.REPORTS_ONLY
         && Files.isRegularFile(reportsTarget.resolve(REPORT_MANIFEST));

      List<Move> applied = new ArrayList<>();
      try {
         if (reportsAlreadyArchived) {
            // The same deterministic report set is already committed; the current copy is a
            // retry, so remove it instead of creating duplicate history.
            deleteRecursively(reports);
            clearDesignData(store, scope);
            return;
         }
         if (scope == Scope.FULL) {
            Files.createDirectories(attemptDir);
         } else {
            Files.createDirectories(reportsTarget.getParent());
         }
         Map<String, Object> manifest = manifest(workspace, flow, scope, attemptId, binding,
            moves);
         for (int index = 0; index < moves.size(); index++) {
            Move move = moves.get(index);
            observe(index, move);
            move(move.source(), move.target());
            applied.add(move);
         }
         writeManifest(workspace, scope, attemptDir, reportsTarget, manifest);
         clearDesignData(store, scope);
      } catch (Throwable failure) {
         rollback(applied, attemptDir, reportsTarget, failure);
         throwUnchecked(failure);
      }
   }

   private static DesignBinding bindingOf(Workspace workspace, TestFlowSnapshot flow) {
      try {
         return DesignBinding.read(workspace);
      } catch (RuntimeException ignored) {
         Object raw = flow.data().get("designBinding");
         if (raw instanceof Map<?, ?> map) {
            try {
               Map<String, Object> values = new LinkedHashMap<>();
               map.forEach((key, value) -> values.put(String.valueOf(key), value));
               return DesignBinding.from(values);
            } catch (RuntimeException ignoredAgain) {
               return null;
            }
         }
         return null;
      }
   }

   private static String attemptId(Workspace workspace, TestFlowSnapshot flow,
                                   DesignBinding binding) {
      if (binding != null) {
         return binding.attemptId();
      }
      Path canonical = workspace.resolve("design/canonical-cases.json");
      if (Files.isRegularFile(canonical, LinkOption.NOFOLLOW_LINKS)) {
         return "attempt-" + hash(canonical).substring(0, 16);
      }
      Path reports = workspace.resolve(REPORTS);
      if (Files.isDirectory(reports, LinkOption.NOFOLLOW_LINKS)) {
         return "reports-" + reportSetDigest(reports).substring(0, 16);
      }
      return "attempt-orphan-" + UUID.randomUUID();
   }

   private static Path reportHistoryTarget(Workspace workspace, String attemptId, Path reports) {
      String setId = reportSetDigest(reports);
      return workspace.resolve(HISTORY + "/" + attemptId + "/" + setId.substring(0, 16));
   }

   private static Map<String, Object> manifest(Workspace workspace, TestFlowSnapshot flow,
                                               Scope scope, String attemptId,
                                               DesignBinding binding, List<Move> moves) {
      Map<String, Object> manifest = new LinkedHashMap<>();
      manifest.put("schema", "karate-test-flow-design-attempt/v1");
      manifest.put("attemptId", attemptId);
      manifest.put("scope", scope.name());
      if (binding != null) {
         manifest.put("requirementsApprovalId", binding.requirementsApprovalId());
         manifest.put("requirementsDigest", binding.requirementsDigest());
         manifest.put("canonicalSha256", binding.canonicalSha256());
         manifest.put("canonicalDefinitionDigest", binding.canonicalDefinitionDigest());
      }
      Path canonical = workspace.resolve("design/canonical-cases.json");
      if (scope == Scope.FULL
         && Files.isRegularFile(canonical, LinkOption.NOFOLLOW_LINKS)) {
         manifest.put("canonicalSha256", hash(canonical));
         try {
            JsonNode document = MAPPER.readTree(Files.readAllBytes(canonical));
            manifest.put("canonicalDefinitionDigest",
               CaseRevisionService.definitionDigest(document));
         } catch (IOException e) {
            throw new UncheckedIOException("cannot hash canonical cases for archive", e);
         } catch (RuntimeException e) {
            throw new IllegalStateException(
               "cannot archive an unreadable canonical document", e);
         }
      }
      Object oldExport = flow.data().get("designExport");
      if (oldExport != null) {
         manifest.put("designExport", oldExport);
      }
      List<Map<String, Object>> archived = new ArrayList<>();
      for (Move move : moves) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("source", workspace.root().relativize(move.source()).toString()
            .replace('\\', '/'));
         row.put("target", workspace.root().relativize(move.target()).toString()
            .replace('\\', '/'));
         archived.add(row);
      }
      manifest.put("moves", archived);
      return manifest;
   }

   private static void writeManifest(Workspace workspace, Scope scope, Path attemptDir,
                                     Path reportsTarget, Map<String, Object> manifest) {
      Path marker = scope == Scope.FULL
         ? attemptDir.resolve(ATTEMPT_MANIFEST)
         : reportsTarget.resolve(REPORT_MANIFEST);
      byte[] bytes = (Json.of(manifest).toStringPretty() + "\n")
         .getBytes(StandardCharsets.UTF_8);
      String relative = workspace.root().relativize(marker).toString().replace('\\', '/');
      workspace.replaceAtomic(relative, bytes);
   }

   private static void clearDesignData(FlowStore store, Scope scope) {
      TestFlowSnapshot flow = store.load();
      boolean changed = (scope == Scope.FULL && flow.data().containsKey("designBinding"))
         || flow.data().containsKey("designAudit")
         || flow.data().containsKey("designExport");
      if (!changed) {
         return;
      }
      store.update(current -> {
         Map<String, Object> data = new LinkedHashMap<>(current.data());
         if (scope == Scope.FULL) {
            data.remove("designBinding");
         }
         data.remove("designAudit");
         data.remove("designExport");
         return current.withData(data);
      });
   }

   private static void addMove(List<Move> moves, Path source, Path target) {
      if (Files.exists(source, LinkOption.NOFOLLOW_LINKS)) {
         moves.add(new Move(source, target));
      }
   }

   private static void observe(int index, Move move) {
      MoveObserver observer = TEST_MOVE_OBSERVER;
      if (observer != null) {
         observer.beforeMove(index, move.source(), move.target());
      }
   }

   private static void move(Path source, Path target) throws IOException {
      Files.createDirectories(target.getParent());
      try {
         Files.move(source, target, StandardCopyOption.ATOMIC_MOVE);
      } catch (AtomicMoveNotSupportedException e) {
         Files.move(source, target);
      }
   }

   private static void rollback(List<Move> applied, Path attemptDir, Path reportsTarget,
                                Throwable failure) {
      for (int index = applied.size() - 1; index >= 0; index--) {
         Move move = applied.get(index);
         try {
            if (Files.exists(move.source(), LinkOption.NOFOLLOW_LINKS)) {
               Files.move(move.target(), move.source(), StandardCopyOption.ATOMIC_MOVE);
            } else {
               Files.move(move.target(), move.source());
            }
         } catch (Throwable rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
         }
      }
      try {
         Files.deleteIfExists(attemptDir.resolve(ATTEMPT_MANIFEST));
      } catch (Throwable cleanupFailure) {
         failure.addSuppressed(cleanupFailure);
      }
      try {
         Files.deleteIfExists(reportsTarget.resolve(REPORT_MANIFEST));
      } catch (Throwable cleanupFailure) {
         failure.addSuppressed(cleanupFailure);
      }
      deleteEmpty(attemptDir, failure);
      deleteEmpty(reportsTarget, failure);
      deleteEmpty(reportsTarget.getParent(), failure);
   }

   private static void deleteEmpty(Path directory, Throwable failure) {
      try {
         if (Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            try (var stream = Files.list(directory)) {
               if (stream.findAny().isEmpty()) {
                  Files.delete(directory);
               }
            }
         }
      } catch (Throwable cleanupFailure) {
         failure.addSuppressed(cleanupFailure);
      }
   }

   /**
    * Deterministic recovery of in-process/crash leftovers without commit markers. A markerless
    * attempt/report directory is either restored to the current location or removed; committed
    * archives are never touched.
    */
   private static void recoverIncomplete(Workspace workspace) {
      Path attempts = workspace.resolve(ATTEMPTS);
      if (Files.isDirectory(attempts, LinkOption.NOFOLLOW_LINKS)) {
         try (var stream = Files.list(attempts)) {
            for (Path attemptDir : stream.filter(path -> Files.isDirectory(path,
               LinkOption.NOFOLLOW_LINKS)).toList()) {
               if (Files.isRegularFile(attemptDir.resolve(ATTEMPT_MANIFEST))) {
                  continue;
               }
               restoreIfMissing(attemptDir.resolve(BINDING_FILE),
                  workspace.resolve(DesignBinding.PATH));
               restoreIfMissing(attemptDir.resolve(CANONICAL_FILE),
                  workspace.resolve("design/canonical-cases.json"));
               restoreIfMissing(attemptDir.resolve(AUDIT_FILE),
                  workspace.resolve("design/case-audit.json"));
               restoreIfMissing(attemptDir.resolve(AUDIT_MARKDOWN),
                  workspace.resolve("design/case-audit.md"));
               Path reports = attemptDir.resolve("reports");
               if (Files.isDirectory(reports, LinkOption.NOFOLLOW_LINKS)
                  && !Files.exists(workspace.resolve(REPORTS), LinkOption.NOFOLLOW_LINKS)) {
                  try {
                     Files.move(reports, workspace.resolve(REPORTS));
                  } catch (IOException e) {
                     throw new UncheckedIOException(
                        "cannot recover an incomplete archived report set", e);
                  }
               }
               try {
                  deleteRecursively(attemptDir);
               } catch (IOException e) {
                  throw new UncheckedIOException(
                     "cannot remove an incomplete design attempt", e);
               }
            }
         } catch (IOException e) {
            throw new UncheckedIOException("cannot recover design attempt history", e);
         }
      }

      Path history = workspace.resolve(HISTORY);
      if (!Files.isDirectory(history, LinkOption.NOFOLLOW_LINKS)) {
         return;
      }
      try (var stream = Files.list(history)) {
         for (Path attemptHistory : stream.filter(path -> Files.isDirectory(path,
            LinkOption.NOFOLLOW_LINKS)).toList()) {
            try (var sets = Files.list(attemptHistory)) {
               for (Path set : sets.filter(path -> Files.isDirectory(path,
                  LinkOption.NOFOLLOW_LINKS)).toList()) {
                  if (Files.isRegularFile(set.resolve(REPORT_MANIFEST))) {
                     continue;
                  }
                  if (!Files.exists(workspace.resolve(REPORTS), LinkOption.NOFOLLOW_LINKS)) {
                     Files.createDirectories(workspace.resolve(REPORTS));
                     try (var files = Files.list(set)) {
                        for (Path file : files.toList()) {
                           Files.move(file, workspace.resolve(REPORTS)
                              .resolve(file.getFileName().toString()));
                        }
                     }
                  }
                  deleteRecursively(set);
               }
            }
            try (var remaining = Files.list(attemptHistory)) {
               if (remaining.findAny().isEmpty()) {
                  Files.delete(attemptHistory);
               }
            }
         }
      } catch (IOException e) {
         throw new UncheckedIOException("cannot recover quarantined report history", e);
      }
   }

   private static void restoreIfMissing(Path archived, Path current) {
      if (!Files.exists(archived, LinkOption.NOFOLLOW_LINKS)
         || Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
         return;
      }
      try {
         Files.createDirectories(current.getParent());
         Files.move(archived, current);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot restore an incomplete archive move: " + archived,
            e);
      }
   }

   private static String reportSetDigest(Path reports) {
      try {
         List<Path> files;
         try (var stream = Files.walk(reports)) {
            files = stream.filter(Files::isRegularFile).sorted().toList();
         }
         ByteArrayOutputStream digest = new ByteArrayOutputStream();
         for (Path file : files) {
            String relative = reports.relativize(file).toString().replace('\\', '/');
            digest.write((relative + "\u0000" + hash(file) + "\n")
               .getBytes(StandardCharsets.UTF_8));
         }
         return Sha256.a(digest.toByteArray());
      } catch (IOException e) {
         throw new UncheckedIOException("cannot hash the report set", e);
      }
   }

   private static String hash(Path file) {
      try {
         return Sha256.a(Files.readAllBytes(file));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot hash artifact: " + file, e);
      }
   }

   private static void deleteRecursively(Path directory) throws IOException {
      if (!Files.exists(directory, LinkOption.NOFOLLOW_LINKS)) {
         return;
      }
      try (var stream = Files.walk(directory)) {
         for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
            Files.deleteIfExists(path);
         }
      }
   }

   private record Move(Path source, Path target) {
   }

   private static void throwUnchecked(Throwable failure) {
      if (failure instanceof RuntimeException runtime) {
         throw runtime;
      }
      if (failure instanceof Error error) {
         throw error;
      }
      throw new IllegalStateException("design attempt archive failed", failure);
   }
}
