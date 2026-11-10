package io.karatelabs.ext.testflow;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.clarification.ClarificationFixtures;
import io.karatelabs.ext.testflow.clarification.ResolutionRequest;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalRequest;
import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import io.karatelabs.ext.testflow.stage.StageContext;
import io.karatelabs.ext.testflow.stage.StageResult;
import io.karatelabs.ext.testflow.stage.TestFlowStageExecutor;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class TestFlowServiceTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path projectRoot;

   @Before
   public void setUp() throws Exception {
      projectRoot = temp.newFolder("project").toPath();
      writeDocument();
   }

   @Test
   public void startRunsExplicitIntakeAndControlledClarificationToTheRequirementsGate()
      throws Exception {
      ScriptedStageExecutor executor = new ScriptedStageExecutor(validReport());
      TestFlowService service = new TestFlowService(projectRoot, executor);

      TestFlowService.Status status = service.start(validRequest());

      assertEquals(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL, status.state());
      assertEquals(1, executor.executions());
      assertNotNull(status.requirementsDigest());
      assertEquals(status.requirementsDigest(),
         service.approvals().currentRequirementsDigest("flow-1"));
      Workspace workspace = Workspace.open(projectRoot, "flow-1");
      assertTrue(Files.isRegularFile(workspace.resolve("source/source-manifest.json")));
      assertTrue(Files.isRegularFile(workspace.resolve("source/evidence-manifest.json")));
      assertTrue(Files.isRegularFile(
         workspace.resolve("clarification/clarification-report.json")));
      assertTrue(Files.isRegularFile(workspace.resolve("requirements/ledger.md")));
      assertEquals(0, approvalFileCount(workspace));
      assertFalse(Files.exists(workspace.resolve("runs/formal")));

      // A second start does not silently re-run or overwrite a flow that already reached R.
      assertThrows(IllegalStateException.class, () -> service.start(validRequest()));
      assertEquals(1, executor.executions());
   }

   @Test
   public void startDeliversSelectedMarkdownContentToTheClarificationStage() throws Exception {
      Files.writeString(projectRoot.resolve("docs/decoy.md"),
         "# Decoy\n\nDECOY-SAMPLE-TEXT must never reach the stage.\n", StandardCharsets.UTF_8);
      ScriptedStageExecutor executor = new ScriptedStageExecutor(validReport());
      TestFlowService service = new TestFlowService(projectRoot, executor);

      service.start(validRequest());

      String task = executor.lastTask();
      byte[] markdown = Files.readAllBytes(projectRoot.resolve("docs/prd.md"));
      assertTrue(task.contains("THE SYSTEM SHALL allow supervisors to delete pending orders."));
      assertTrue("the delivered document was not bound to its intake hash",
         task.contains(Sha256.a(markdown)));
      assertTrue(task.contains("docs/prd.md"));
      assertEquals(1, occurrences(task, "<<<KARATE-SOURCE "));
      assertFalse("an unselected candidate sample leaked into the stage task",
         task.contains("DECOY-SAMPLE-TEXT"));
      assertFalse(task.contains("docs/decoy.md"));
   }

   @Test
   public void startWithoutExplicitDocumentsWaitsAndNeverSelectsASample() throws Exception {
      ScriptedStageExecutor executor = new ScriptedStageExecutor(validReport());
      TestFlowService service = new TestFlowService(projectRoot, executor);

      TestFlowService.Status status = service.start(
         new StartRequest("flow-1", List.of(), List.of(), null));

      assertEquals(TestFlowState.INTAKING, status.state());
      assertTrue(status.pendingInput().contains("docs/prd.md"));
      assertTrue(status.blockers().contains("input-required"));
      assertEquals(0, executor.executions());
      Workspace workspace = Workspace.open(projectRoot, "flow-1");
      assertFalse(Files.exists(workspace.resolve("source/source-manifest.json")));

      // Supplying explicit documents later continues the same waiting intake; no sample is used.
      TestFlowService.Status continued = service.start(validRequest());
      assertEquals(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL, continued.state());
      assertEquals(1, executor.executions());
   }

   @Test
   public void externalRequirementsApprovalUnlocksDesignAndResumeRunsTheDesignerAndAudit()
      throws Exception {
      ScriptedStageExecutor executor = new ScriptedStageExecutor(validReport());
      TestFlowService service = new TestFlowService(projectRoot, executor);
      TestFlowService.Status awaiting = service.start(validRequest());

      assertThrows(ApprovalRequiredException.class, () -> service.resume("flow-1"));
      assertEquals(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL,
         service.status("flow-1").state());

      ApprovalRecord approval = service.approvals().approveRequirements("flow-1",
         new ApprovalRequest("tester", "cli", awaiting.requirementsDigest(),
            List.of(), List.of(), ""));
      assertTrue(service.approvals().isCurrent(approval));

      TestFlowService.Status designing = service.resume("flow-1");
      assertEquals(TestFlowState.DESIGNING, designing.state());
      assertEquals(1, executor.executions());

      // The DESIGNING state must actually invoke the real designer; only a valid current
      // canonical document advances to AUDITING.
      assertEquals(TestFlowState.AUDITING, service.resume("flow-1").state());
      assertEquals(2, executor.executions());
      assertEquals(TestFlowState.AWAITING_CASE_REVIEW, service.resume("flow-1").state());

      assertEquals(TestFlowState.AWAITING_CASE_APPROVAL, service.resume("flow-1").state());
      Workspace workspace = Workspace.open(projectRoot, "flow-1");
      assertTrue(Files.isRegularFile(workspace.resolve("design/design-binding.json")));
      assertTrue(Files.isRegularFile(workspace.resolve("reports/design/test-cases.html")));
      assertFalse(Files.exists(workspace.resolve("runs/formal")));
      assertTrue(service.approvals().casesApproval("flow-1") == null);

      long settled = service.status("flow-1").version();
      assertThrows(ApprovalRequiredException.class, () -> service.resume("flow-1"));
      assertEquals(TestFlowState.AWAITING_CASE_APPROVAL, service.status("flow-1").state());
      assertEquals(settled, service.status("flow-1").version());
      assertEquals(2, executor.executions());
      assertFalse(Files.exists(workspace.resolve("runs/formal")));
   }

   @Test
   public void resolveRecordsRawAnswersRecomputesBlockersAndAppendsFollowUps() throws Exception {
      ScriptedStageExecutor executor = new ScriptedStageExecutor(openP0Report());
      TestFlowService service = new TestFlowService(projectRoot, executor);
      TestFlowService.Status started = service.start(validRequest());
      assertEquals(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL, started.state());
      assertTrue(started.blockers().contains("p0-unresolved:Q001"));

      assertThrows(ApprovalRequiredException.class,
         () -> service.approvals().approveRequirements("flow-1",
            new ApprovalRequest("tester", "cli", started.requirementsDigest(),
               List.of(), List.of(), "open P0")));

      service.resolve(ResolutionRequest.answer("Q001", "只有主管可以删除", "tester"));
      service.resolve(ResolutionRequest.confirm("Q001", "只有主管可以删除",
         "产品纪要 C-017", "tester"));

      TestFlowService.Status resolved = service.status("flow-1");
      assertFalse(resolved.blockers().contains("p0-unresolved:Q001"));

      service.resolve(ResolutionRequest.followUp("展示", "空状态文案是什么？", "订单列表",
         "P1", "tester"));
      TestFlowService.Status followed = service.status("flow-1");
      assertTrue(followed.blockers().contains("risk-pending:Q002"));
      assertThrows(ApprovalRequiredException.class,
         () -> service.approvals().approveRequirements("flow-1",
            new ApprovalRequest("tester", "cli", followed.requirementsDigest(),
               List.of(), List.of(), "does not accept the new P1 risk")));

      ApprovalRecord approval = service.approvals().approveRequirements("flow-1",
         new ApprovalRequest("tester", "cli", followed.requirementsDigest(),
            List.of("Q002"), List.of(), "accepted new P1 risk"));
      assertTrue(service.approvals().isCurrent(approval));
   }

   @Test
   public void failedClarificationStageBlocksAndResumeRestoresThePersistedResumeState()
      throws Exception {
      ScriptedStageExecutor executor = new ScriptedStageExecutor(validReport());
      executor.failNext();
      TestFlowService service = new TestFlowService(projectRoot, executor);

      TestFlowService.Status status = service.start(validRequest());

      assertEquals(TestFlowState.BLOCKED, status.state());
      Workspace workspace = Workspace.open(projectRoot, "flow-1");
      FlowStore store = new FlowStore(workspace);
      assertEquals("CLARIFYING", store.load().data().get("resumeState"));
      assertEquals(1, executor.executions());
      assertFalse(Files.exists(workspace.resolve("clarification/clarification-report.json")));

      TestFlowService.Status resumed = service.resume("flow-1");
      assertEquals(TestFlowState.CLARIFYING, resumed.state());
      // BLOCKED resumes only to the persisted resume state; it does not rerun the stage in the
      // same call.
      assertEquals(1, executor.executions());
   }

   @Test
   public void concurrentStartsForTheSameFlowHaveExactlyOneWinner() throws Exception {
      ScriptedStageExecutor executor = new ScriptedStageExecutor(validReport());
      TestFlowService service = new TestFlowService(projectRoot, executor);
      ExecutorService pool = Executors.newFixedThreadPool(2);
      CountDownLatch gate = new CountDownLatch(1);
      try {
         List<Future<Boolean>> results = new ArrayList<>();
         for (int index = 0; index < 2; index++) {
            results.add(pool.submit(() -> {
               gate.await(5, TimeUnit.SECONDS);
               try {
                  service.start(validRequest());
                  return true;
               } catch (RuntimeException expected) {
                  return false;
               }
            }));
         }
         gate.countDown();
         int winners = 0;
         for (Future<Boolean> result : results) {
            if (result.get(30, TimeUnit.SECONDS)) {
               winners++;
            }
         }
         assertEquals(1, winners);
         assertEquals(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL,
            service.status("flow-1").state());
      } finally {
         pool.shutdownNow();
      }
   }

   private StartRequest validRequest() {
      return new StartRequest("flow-1", List.of(Path.of("docs/prd.md")), List.of(), null);
   }

   private Map<String, Object> validReport() {
      Map<String, Object> report = ClarificationFixtures.confirmedP0();
      @SuppressWarnings("unchecked")
      Map<String, Object> confirmed = (Map<String, Object>)
         ((List<?>) report.get("confirmed_items")).get(0);
      confirmed.put("source", "docs/prd.md#L7");
      return report;
   }

   private Map<String, Object> openP0Report() {
      Map<String, Object> report = ClarificationFixtures.openP0();
      @SuppressWarnings("unchecked")
      Map<String, Object> admission = (Map<String, Object>) report.get("admission");
      // ResolutionService upgrades 不建议开测 once the P0 closes; 不可开测 is deliberately never
      // auto-upgraded and would need an explicit human admission update.
      admission.put("result", "不建议开测");
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> confirmed = (List<Map<String, Object>>) report
         .get("confirmed_items");
      confirmed.add(ClarificationFixtures.confirmedItem("C001", "主管可以删除任何待处理订单",
         "docs/prd.md#L7", "订单管理", "P0 未回答"));
      return report;
   }

   private void writeDocument() throws IOException {
      Path document = projectRoot.resolve("docs/prd.md");
      Files.createDirectories(document.getParent());
      Files.writeString(document, String.join("\n",
         "# Orders",
         "",
         "## Delete",
         "",
         "Delete is restricted.",
         "",
         "THE SYSTEM SHALL allow supervisors to delete pending orders.",
         "",
         "Failure returns an error."), StandardCharsets.UTF_8);
   }

   private long approvalFileCount(Workspace workspace) {
      Path directory = workspace.resolve("approvals");
      if (!Files.isDirectory(directory)) {
         return 0;
      }
      try (var stream = Files.list(directory)) {
         return stream.filter(Files::isRegularFile).count();
      } catch (IOException e) {
         throw new UncheckedIOException("cannot list approvals", e);
      }
   }

   private static int occurrences(String text, String needle) {
      int count = 0;
      int index = 0;
      while ((index = text.indexOf(needle, index)) >= 0) {
         count++;
         index += needle.length();
      }
      return count;
   }

   /**
    * Scripted stage double used only to drive controlled stage mechanics. It writes the candidate
    * clarification report to the per-run output directory; the Java service still validates and
    * promotes it, and no live model or network call is made.
    */
   private static final class ScriptedStageExecutor implements TestFlowStageExecutor {
      private final byte[] report;
      private final byte[] designCandidate = DesignFixtures.candidateJson("L2",
            DesignFixtures.generalFormalCases("订单管理"))
         .getBytes(StandardCharsets.UTF_8);
      private final AtomicInteger executions = new AtomicInteger();
      private volatile boolean fail;
      private volatile String lastTask;

      private ScriptedStageExecutor(Map<String, Object> report) {
         this.report = (Json.of(report).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8);
      }

      void failNext() {
         this.fail = true;
      }

      int executions() {
         return executions.get();
      }

      String lastTask() {
         return lastTask;
      }

      @Override
      public StageResult execute(StageContext context) {
         executions.incrementAndGet();
         lastTask = context.policy().task();
         if (fail) {
            return new StageResult(context.flowId(), context.stageRunId(),
               StageResult.Status.FAILED, null, null, "scripted stage failure",
               List.of(), null, context.stageOutputDir(), List.of(), List.of());
         }
         try {
            if ("design".equals(context.policy().stage())) {
               Path output = context.stageOutputDir().resolve("design-candidate.json");
               Files.createDirectories(output.getParent());
               Files.write(output, designCandidate);
               return new StageResult(context.flowId(), context.stageRunId(),
                  StageResult.Status.COMPLETED, "design", "scripted", null,
                  List.of(new ArtifactRef("design-candidate.json", Sha256.a(designCandidate),
                     designCandidate.length)), null, context.stageOutputDir(), List.of(),
                  List.of());
            }
            Path output = context.stageOutputDir().resolve("clarification-report.json");
            Files.createDirectories(output.getParent());
            Files.write(output, report);
         } catch (IOException e) {
            throw new UncheckedIOException("cannot write scripted stage output", e);
         }
         return new StageResult(context.flowId(), context.stageRunId(),
            StageResult.Status.COMPLETED, "clarification", "scripted", null,
            List.of(new ArtifactRef("clarification-report.json", Sha256.a(report),
               report.length)), null, context.stageOutputDir(), List.of(), List.of());
      }
   }
}
