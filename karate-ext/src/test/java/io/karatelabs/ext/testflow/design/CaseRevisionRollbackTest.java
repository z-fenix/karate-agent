package io.karatelabs.ext.testflow.design;

import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Revision rollback and revision/archive interaction. The rollback must preserve the original
 * failure, attempt every restore and attach secondary failures as suppressed rather than replacing
 * the original exception.
 */
public class CaseRevisionRollbackTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   @Test
   public void rollbackPreservesOriginalExceptionAndAttemptsEveryRestore() throws Exception {
      DesignFixtures.installCaseReview(temp.newFolder("revision-rollback").toPath());
      Workspace workspace = DesignFixtures.workspace();
      FlowStore store = new FlowStore(workspace);
      TestFlowSnapshot flow = store.load();
      CaseRevisionService.RestorePoint restorePoint =
         CaseRevisionService.RestorePoint.capture(workspace, flow);
      byte[] binding = Files.readAllBytes(workspace.resolve(DesignBinding.PATH));
      byte[] canonical = Files.readAllBytes(workspace.resolve("design/canonical-cases.json"));
      byte[] audit = Files.readAllBytes(workspace.resolve("design/case-audit.json"));
      Map<String, Object> data = new LinkedHashMap<>(flow.data());
      TestFlowState state = flow.state();

      workspace.replaceAtomic("design/canonical-cases.json",
         "changed".getBytes(StandardCharsets.UTF_8));
      workspace.replaceAtomic("design/case-audit.json",
         "changed".getBytes(StandardCharsets.UTF_8));
      Files.delete(workspace.resolve("design/case-audit.md"));
      Files.createDirectory(workspace.resolve("design/case-audit.md"));
      RuntimeException original = new RuntimeException("original revision failure");

      restorePoint.rollback(workspace, store, original);

      assertArrayEquals(canonical,
         Files.readAllBytes(workspace.resolve("design/canonical-cases.json")));
      assertArrayEquals(audit,
         Files.readAllBytes(workspace.resolve("design/case-audit.json")));
      assertArrayEquals(binding,
         Files.readAllBytes(workspace.resolve(DesignBinding.PATH)));
      TestFlowSnapshot restored = store.load();
      assertEquals(state, restored.state());
      assertEquals(data, restored.data());
      assertTrue("a failed restore must be visible as a suppressed failure",
         original.getSuppressed().length >= 1);
   }

   @Test
   public void authorizedRevisionQuarantinesReportsAndSupersedesTheBinding() throws Exception {
      DesignFixtures.installCaseReviewForReview(
         temp.newFolder("revision-archive").toPath());
      Workspace workspace = DesignFixtures.workspace();
      Path staleReport = workspace.resolve("reports/design/test-cases.html");
      Files.createDirectories(staleReport.getParent());
      Files.writeString(staleReport, "stale report", StandardCharsets.UTF_8);

      RevisionResult result = new CaseRevisionService().revise(DesignFixtures.validRenameRequest());

      assertEquals(TestFlowState.AUDITING, result.state());
      assertTrue(Files.isRegularFile(workspace.resolve("design/design-binding.json")));
      DesignBinding binding = DesignBinding.read(workspace);
      assertEquals(CaseRevisionService.definitionDigest(workspace),
         binding.canonicalDefinitionDigest());
      assertEquals(result.canonicalDigest(), binding.canonicalDefinitionDigest());
      assertFalse(Files.exists(workspace.resolve("reports/design")));
      Path archived;
      try (var stream = Files.walk(workspace.resolve("reports/history"))) {
         archived = stream.filter(path -> path.getFileName().toString()
            .equals("test-cases.html")).findFirst().orElseThrow();
      }
      assertEquals("stale report", Files.readString(archived, StandardCharsets.UTF_8));
      Map<String, Object> flowData = new FlowStore(workspace).load().data();
      assertEquals(binding.toMap(), flowData.get("designBinding"));
      assertFalse(flowData.containsKey("designExport"));
      assertFalse(flowData.containsKey("designAudit"));
   }
}
