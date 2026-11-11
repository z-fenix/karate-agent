package io.karatelabs.ext.max;

import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.prompt.FreshContextException;
import io.karatelabs.ext.testflow.analysis.prompt.PromptFixtures;
import io.karatelabs.ext.testflow.analysis.prompt.PromptRunRecord;
import io.karatelabs.ext.testflow.analysis.prompt.PromptTestRequest;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.max.jsapi.TestFlow;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Fix-round regression discriminator. It compiles against both the pre-fix and fixed contracts and
 * fails behaviorally on the pre-fix implementation: no production CLI/JSAPI Prompt route, no
 * approval-bound report immutability, requested-as-approved BLOCKED values, undisclosed partial
 * runs, and over-budget records persisted before the aggregate check.
 */
public class PromptFixRound1RedTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path root;
   private ByteArrayOutputStream out;
   private ByteArrayOutputStream err;

   @Before
   public void setUp() throws Exception {
      root = temp.newFolder("prompt-red-" + System.nanoTime()).toPath();
      out = new ByteArrayOutputStream();
      err = new ByteArrayOutputStream();
      PromptFixtures.install(root);
   }

   @Test
   public void cliPromptTestRouteIsRecognized() {
      install(PromptFixtures.request(), TestFlowState.STATIC_VERIFYING);
      TestFlowService service = new TestFlowService(root,
         new PromptFixtures.ScriptedRunner());
      TestFlowCommand command = command(service, "prompt-test");

      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      assertEquals("prompt", json(out).get("workflow"));
      assertEquals("COMPLETE", json(out).get("status"));
   }

   @Test
   public void jsapiExposesTheProductionPromptRoutes() {
      install(PromptFixtures.request(), TestFlowState.STATIC_VERIFYING);
      TestFlow api = new TestFlow(new TestFlowService(root,
         new PromptFixtures.ScriptedRunner()));

      assertNotNull("missing TestFlow.promptTest", api.jsGet("promptTest"));
      assertNotNull("missing TestFlow.promptReview", api.jsGet("promptReview"));
      assertNotNull("missing TestFlow.promptReviewStatus", api.jsGet("promptReviewStatus"));
   }

   @Test
   public void blockedApprovalMismatchDoesNotClaimRequestedConfigWasApproved() {
      PromptTestRequest request = install(PromptFixtures.request(),
         TestFlowState.STATIC_VERIFYING);

      AnalysisReport blocked = PromptFixtures.service(new PromptFixtures.ScriptedRunner())
         .test(PromptFixtures.withProvider("other-provider"));

      assertEquals("BLOCKED", blocked.status());
      assertNull(blocked.prompt().approvedProvider());
      assertNull(blocked.prompt().approvedModel());
      assertNull(blocked.prompt().approvedRuns());
      assertNull(blocked.prompt().approvedBudget());
   }

   @Test
   public void laterBlockedRequestDoesNotOverwritePriorCompleteEvidence() throws Exception {
      PromptTestRequest request = install(PromptFixtures.request(),
         TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();
      AnalysisReport complete = PromptFixtures.service(runner).test(request);
      Path completePath = root.resolve("test-flows")
         .resolve(PromptFixtures.MAIN_FLOW_ID).resolve(complete.jsonPath());
      byte[] before = Files.readAllBytes(completePath);

      AnalysisReport blocked = PromptFixtures.service(runner)
         .test(PromptFixtures.withProvider("other-provider"));

      assertEquals("BLOCKED", blocked.status());
      assertTrue(Files.isRegularFile(completePath));
      assertArrayEquals(before, Files.readAllBytes(completePath));
   }

   @Test
   public void partialRunsAreDisclosedInsteadOfReportedAsZero() {
      PromptTestRequest request = install(PromptFixtures.request(),
         TestFlowState.STATIC_VERIFYING);
      AtomicInteger counter = new AtomicInteger();
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner(Map.of(), req -> {
         int value = counter.incrementAndGet();
         if (value > 2) {
            throw FreshContextException.unsupported("later run unavailable");
         }
         return PromptFixtures.defaultRecord(req, value);
      });

      AnalysisReport report = PromptFixtures.service(runner).test(request);

      assertEquals("NOT_RUN", report.status());
      assertEquals(2, report.prompt().runs().size());
   }

   @Test
   public void aggregateBudgetOverrunDoesNotPersistANonCompliantRecord() throws Exception {
      PromptTestRequest request = install(PromptFixtures.withBudget(900),
         TestFlowState.STATIC_VERIFYING);
      AtomicInteger counter = new AtomicInteger();
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner(Map.of(), req -> {
         PromptRunRecord base = PromptFixtures.defaultRecord(req, counter.incrementAndGet());
         return new PromptRunRecord(base.runId(), base.sampleId(), base.timestamp(),
            base.promptVersion(), base.freshContextIdentity(), base.freshContextExplanation(),
            base.inputCombination(), base.rawOutput(), base.quickEvaluation(),
            base.diffFromPrior(), base.provider(), base.model(), 500L, false, 0);
      });

      FreshContextException error = assertThrows(FreshContextException.class,
         () -> PromptFixtures.service(runner).test(request));

      assertEquals(FreshContextException.Kind.BUDGET_EXCEEDED, error.kind());
      Path runs = root.resolve("test-flows").resolve(PromptFixtures.MAIN_FLOW_ID)
         .resolve("analyses/prompt-test/runs");
      long persisted = Files.isDirectory(runs)
         ? Files.list(runs).filter(Files::isRegularFile).count() : 0L;
      assertEquals("an over-budget record must not be saved", 1L, persisted);
   }

   @Test
   public void productionApprovalScopeAndReviewContractsExist() throws Exception {
      for (String type : List.of(
         "io.karatelabs.ext.testflow.core.PromptRequirementScope",
         "io.karatelabs.ext.testflow.core.PromptTestScope",
         "io.karatelabs.ext.testflow.analysis.prompt.PromptReviewRequest",
         "io.karatelabs.ext.testflow.analysis.prompt.PromptReviewRecord",
         "io.karatelabs.ext.testflow.analysis.prompt.PromptReviewService")) {
         assertNotNull(type, Class.forName(type));
      }
      io.karatelabs.ext.testflow.core.ApprovalRequest.class.getMethod("promptScope");
      io.karatelabs.ext.testflow.core.CaseApprovalRequest.class.getMethod("promptScope");
      Class<?> options = Class.forName(
         "io.karatelabs.ext.testflow.analysis.prompt.PromptTestOptions");
      TestFlowService.class.getMethod("promptTest", String.class, options);
      TestFlowService.class.getMethod("confirmPrompt",
         Class.forName("io.karatelabs.ext.testflow.analysis.prompt.PromptReviewRequest"));
      TestFlowService.class.getMethod("promptReviewStatus", String.class);
   }

   private TestFlowCommand command(TestFlowService service, String operation) {
      TestFlowCommand command = new TestFlowCommand();
      command.root = root.toString();
      command.out = new PrintStream(out, true, StandardCharsets.UTF_8);
      command.err = new PrintStream(err, true, StandardCharsets.UTF_8);
      command.env = name -> null;
      command.serviceFactory = path -> service;
      command.operation = operation;
      command.flowId = PromptFixtures.MAIN_FLOW_ID;
      return command;
   }

   private static PromptTestRequest install(PromptTestRequest request, TestFlowState state) {
      try {
         Method method = PromptFixtures.class.getMethod("installApprovedMainFlow",
            PromptTestRequest.class, TestFlowState.class);
         Object resolved = method.invoke(null, request, state);
         return resolved instanceof PromptTestRequest value ? value : request;
      } catch (ReflectiveOperationException e) {
         throw new IllegalStateException("cannot install the Prompt fixture", e);
      }
   }

   private static Map<String, Object> json(ByteArrayOutputStream stream) {
      return asMap(io.karatelabs.common.Json.parseStrict(
         stream.toString(StandardCharsets.UTF_8)));
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> asMap(Object value) {
      assertTrue("expected a map but was " + value, value instanceof Map);
      return (Map<String, Object>) value;
   }
}
