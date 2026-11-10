package io.karatelabs.ext.testflow.design;

import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Transactional current-attempt archive: rollback, incomplete-attempt recovery, idempotence and
 * report-only quarantine. These tests drive the real fixture workspace and binding contracts.
 */
public class DesignAttemptArchiveTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   @Test
   public void fullArchiveIsTransactionalAndRollsBackEveryMoveOnInProcessFailure()
      throws Exception {
      DesignFixtures.installCaseReview(temp.newFolder("archive-rollback").toPath());
      Workspace workspace = DesignFixtures.workspace();
      FlowStore store = new FlowStore(workspace);
      DesignBinding binding = DesignBinding.read(workspace);
      String attemptId = binding.attemptId();
      byte[] canonical = Files.readAllBytes(workspace.resolve("design/canonical-cases.json"));
      byte[] audit = Files.readAllBytes(workspace.resolve("design/case-audit.json"));
      byte[] bindingBytes = Files.readAllBytes(workspace.resolve(DesignBinding.PATH));
      Map<String, Object> data = new LinkedHashMap<>(store.load().data());
      Object designExport = data.get("designExport");
      assertNotNull(designExport);

      Path attemptDir = workspace.resolve("design/attempts/" + attemptId);

      DesignAttemptArchive.TEST_MOVE_OBSERVER = (index, source, target) -> {
         if (index == 3) {
            throw new IllegalStateException("forced in-process archive failure");
         }
      };
      try {
         assertThrows(IllegalStateException.class,
            () -> DesignAttemptArchive.archive(workspace, store,
               DesignAttemptArchive.Scope.FULL));
      } finally {
         DesignAttemptArchive.TEST_MOVE_OBSERVER = null;
      }

      assertArrayEquals(canonical,
         Files.readAllBytes(workspace.resolve("design/canonical-cases.json")));
      assertArrayEquals(audit,
         Files.readAllBytes(workspace.resolve("design/case-audit.json")));
      assertArrayEquals(bindingBytes,
         Files.readAllBytes(workspace.resolve(DesignBinding.PATH)));
      TestFlowSnapshot restored = store.load();
      assertEquals(binding.toMap(), restored.data().get("designBinding"));
      assertEquals(designExport, restored.data().get("designExport"));
      assertFalse("a failed archive must not leave a commit marker",
         Files.exists(attemptDir.resolve("attempt.json")));
   }

   @Test
   public void incompleteAttemptIsRecoveredWithoutDuplicateHistory() throws Exception {
      DesignFixtures.installCaseReview(temp.newFolder("archive-incomplete").toPath());
      Workspace workspace = DesignFixtures.workspace();
      FlowStore store = new FlowStore(workspace);
      String attemptId = DesignBinding.read(workspace).attemptId();
      Path attemptDir = workspace.resolve("design/attempts/" + attemptId);
      Files.createDirectories(attemptDir);
      Files.move(workspace.resolve("design/canonical-cases.json"),
         attemptDir.resolve("canonical-cases.json"));
      Files.writeString(attemptDir.resolve("orphan.txt"), "partial",
         StandardCharsets.UTF_8);

      DesignAttemptArchive.archive(workspace, store, DesignAttemptArchive.Scope.FULL);

      List<Path> attempts;
      try (var stream = Files.list(workspace.resolve("design/attempts"))) {
         attempts = stream.toList();
      }
      assertEquals("no duplicate -N history may be created", 1, attempts.size());
      assertEquals(attemptId, attempts.get(0).getFileName().toString());
      assertTrue(Files.isRegularFile(attemptDir.resolve("attempt.json")));
      assertTrue(Files.isRegularFile(attemptDir.resolve("canonical-cases.json")));
      assertFalse(Files.exists(workspace.resolve("design/canonical-cases.json")));
      assertFalse(Files.exists(workspace.resolve("design/design-binding.json")));
   }

   @Test
   public void repeatedArchiveIsIdempotentAndDoesNotDuplicateHistory() throws Exception {
      DesignFixtures.installCaseReview(temp.newFolder("archive-idempotent").toPath());
      Workspace workspace = DesignFixtures.workspace();
      FlowStore store = new FlowStore(workspace);
      String attemptId = DesignBinding.read(workspace).attemptId();

      DesignAttemptArchive.archive(workspace, store, DesignAttemptArchive.Scope.FULL);
      long version = store.load().version();
      DesignAttemptArchive.archive(workspace, store, DesignAttemptArchive.Scope.FULL);

      assertEquals("a repeated archive is a no-op", version, store.load().version());
      try (var stream = Files.list(workspace.resolve("design/attempts"))) {
         assertEquals(1, stream.count());
      }
      assertTrue(Files.isRegularFile(
         workspace.resolve("design/attempts/" + attemptId + "/attempt.json")));
   }

   @Test
   public void reportsOnlyQuarantineKeepsTheCurrentBindingAndPreventsStaleSummaries()
      throws Exception {
      DesignFixtures.installCaseReview(temp.newFolder("archive-reports").toPath());
      Workspace workspace = DesignFixtures.workspace();
      FlowStore store = new FlowStore(workspace);
      DesignBinding binding = DesignBinding.read(workspace);
      assertTrue(Files.isRegularFile(workspace.resolve("reports/design/test-cases.html")));

      DesignAttemptArchive.archive(workspace, store, DesignAttemptArchive.Scope.REPORTS_ONLY);

      assertFalse(Files.exists(workspace.resolve("reports/design")));
      assertTrue(Files.isRegularFile(workspace.resolve("design/canonical-cases.json")));
      assertEquals(binding.toMap(), store.load().data().get("designBinding"));
      assertFalse(store.load().data().containsKey("designExport"));
      assertFalse(store.load().data().containsKey("designAudit"));
      Path archived;
      try (var stream = Files.walk(workspace.resolve("reports/history"))) {
         archived = stream.filter(path -> path.getFileName().toString()
            .equals("test-cases.html")).findFirst().orElseThrow();
      }
      assertTrue(archived.toString(), Files.isRegularFile(archived));

      long version = store.load().version();
      DesignAttemptArchive.archive(workspace, store, DesignAttemptArchive.Scope.REPORTS_ONLY);
      assertEquals(version, store.load().version());
   }

   @Test
   public void reportsOnlyQuarantineDoesNotLeaveAnEmptyAttemptDirectory() throws Exception {
      DesignFixtures.installCaseReview(temp.newFolder("archive-reports-clean").toPath());
      Workspace workspace = DesignFixtures.workspace();
      FlowStore store = new FlowStore(workspace);
      String attemptId = DesignBinding.read(workspace).attemptId();

      DesignAttemptArchive.archive(workspace, store, DesignAttemptArchive.Scope.REPORTS_ONLY);

      assertFalse("report-only quarantine must not create an attempt directory",
         Files.exists(workspace.resolve("design/attempts/" + attemptId)));
      Path attempts = workspace.resolve("design/attempts");
      if (Files.isDirectory(attempts)) {
         try (var stream = Files.list(attempts)) {
            assertEquals(0, stream.count());
         }
      }
   }
}
