package io.karatelabs.ext.testflow.design;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.core.ApprovalFixtures;
import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.stage.StageContext;
import io.karatelabs.ext.testflow.stage.StageResult;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class DesignReadinessApprovalGuardTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private int designCalls;

   @Test
   public void readyDefinitionEntersDesignOnlyAfterExternalDigestApproval() throws Exception {
      Path project = temp.newFolder("project").toPath();
      ApprovalFixtures.install(project);
      var request = ApprovalFixtures.validRWithDesignEvidence(DesignFixtures.generalDesignEvidence());
      Workspace workspace = ApprovalFixtures.workspace();
      String flowId = workspace.flowId();
      var service = new TestFlowService(project, this::writeDesignCandidate);
      var report = Json.of(Files.readString(workspace.resolve("clarification/clarification-report.json")));
      assertEquals(Boolean.TRUE, report.get("$.admission.can_generate_test_cases"));
      assertNull(service.approvals().requirementsApproval(flowId));

      assertThrows(ApprovalRequiredException.class, () -> service.resume(flowId));
      assertEquals(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL, service.status(flowId).state());
      assertNull(service.approvals().requirementsApproval(flowId));
      assertEquals(0, designCalls);
      assertFalse(Files.exists(workspace.resolve(TestCaseDesigner.CANONICAL_PATH)));
      assertFalse(DesignBinding.exists(workspace));

      var approval = service.approvals().approveRequirements(flowId, request);
      assertTrue(service.approvals().isCurrent(approval));
      assertEquals(TestFlowState.DESIGNING, service.resume(flowId).state());
      assertEquals(TestFlowState.AUDITING, service.resume(flowId).state());
      assertEquals(1, designCalls);
      assertTrue(Files.isRegularFile(workspace.resolve(TestCaseDesigner.CANONICAL_PATH)));
      assertTrue(DesignBinding.read(workspace).matches(approval));
   }

   private StageResult writeDesignCandidate(StageContext context) {
      assertEquals("design", context.policy().stage());
      designCalls++;
      String candidate = DesignFixtures.candidateJson("L2",
         DesignFixtures.generalFormalCases(DesignFixtures.MODULE_ORDER));
      Path path = context.stageOutputDir().resolve(TestCaseDesigner.CANDIDATE_OUTPUT);
      Workspace workspace = context.workspace();
      var artifact = workspace.writeNew(workspace.root().relativize(path).toString(),
         candidate.getBytes(StandardCharsets.UTF_8));
      return new StageResult(context.flowId(), context.stageRunId(), StageResult.Status.COMPLETED,
         "design", "fixture", null, List.of(artifact), null, context.stageOutputDir(), List.of(), List.of());
   }
}
