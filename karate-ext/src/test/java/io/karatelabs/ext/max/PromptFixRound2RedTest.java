package io.karatelabs.ext.max;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.prompt.FreshContextException;
import io.karatelabs.ext.testflow.analysis.prompt.PromptFixtures;
import io.karatelabs.ext.testflow.analysis.prompt.PromptReviewRecord;
import io.karatelabs.ext.testflow.analysis.prompt.PromptReviewRequest;
import io.karatelabs.ext.testflow.analysis.prompt.PromptReviewService;
import io.karatelabs.ext.testflow.analysis.prompt.PromptRunRecord;
import io.karatelabs.ext.testflow.analysis.prompt.PromptTestRequest;
import io.karatelabs.ext.testflow.core.ApprovalDigest;
import io.karatelabs.ext.testflow.core.ApprovalFixtures;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.PromptRequirementScope;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import io.karatelabs.ext.max.jsapi.TestFlow;
import io.karatelabs.js.JavaCallable;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Fix-round-2 behavioral discriminator. It compiles against both pre-fix and fixed contracts and
 * fails on the pre-fix implementation for the CLI/JS scoped approval gap, review actor/redaction,
 * stale-R mutation, INCOMPLETE+通过 over-claim, stale partial status, prior-report confirmation,
 * orphan retry and prompt-test-status reachability.
 */
public class PromptFixRound2RedTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path root;
   private ByteArrayOutputStream out;
   private ByteArrayOutputStream err;

   @Before
   public void setUp() throws Exception {
      root = temp.newFolder("prompt-red2-" + System.nanoTime()).toPath();
      out = new ByteArrayOutputStream();
      err = new ByteArrayOutputStream();
      PromptFixtures.install(root);
   }

   @Test
   public void cliPromptScopeFieldsExistAndJsScopedStatusReturnsTheScopedDigest() throws Exception {
      assertNotNull(TestFlowCommand.class.getDeclaredField("promptRScopeFile"));
      assertNotNull(TestFlowCommand.class.getDeclaredField("promptTScopeFile"));
      ApprovalFixtures.install(root);
      PromptRequirementScope scope = requirementScope();
      ApprovalFixtures.validRWithDesignEvidenceAndPromptScope(
         DesignFixtures.generalDesignEvidence(), scope);
      TestFlow api = new TestFlow(new TestFlowService(root));
      JavaCallable status = (JavaCallable) api.jsGet("status");

      Map<String, Object> result = asMap(status.call(null, ApprovalFixtures.FLOW_ID,
         Map.of("promptRequirementScope", scope.toMap())));

      String expected = ApprovalDigest.requirements(Workspace.open(root,
         ApprovalFixtures.FLOW_ID), scope).digest();
      assertEquals(expected, result.get("requirementsDigest"));
   }

   @Test
   public void internalReviewerIsRejected() {
      assertThrows(IllegalArgumentException.class, () -> new PromptReviewRequest(
         PromptFixtures.MAIN_FLOW_ID, "analysis-1", "a".repeat(64), "model", "comments",
         "通过", "cli"));
   }

   @Test
   public void reviewCommentsAreRedactedBeforePersistence() throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AnalysisReport report = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).test(request);
      PromptReviewService reviews = new PromptReviewService(root);
      reviews.confirm(new PromptReviewRequest(PromptFixtures.MAIN_FLOW_ID,
         report.analysisId(), report.reportDigest(), "reviewer-1",
         "password=secret123", "通过", "cli"));
      Path sidecar = root.resolve("test-flows").resolve(PromptFixtures.MAIN_FLOW_ID)
         .resolve("analyses/prompt-test/reviews/review-" + report.analysisId() + ".json");

      assertFalse(Files.readString(sidecar, StandardCharsets.UTF_8).contains("secret123"));
   }

   @Test
   public void staleRBlockIsReadOnlyForTheMainFlow() throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      Workspace workspace = Workspace.open(PromptFixtures.projectRoot(),
         PromptFixtures.MAIN_FLOW_ID);
      Path record = workspace.resolve("approvals/requirements-"
         + PromptFixtures.REQUIREMENT_APPROVAL_ID + ".json");
      byte[] before = Files.readAllBytes(record);
      ApprovalFixtures.changeAcceptedRequirementText();

      PromptFixtures.service(new PromptFixtures.ScriptedRunner()).test(request);

      assertEquals(TestFlowState.STATIC_VERIFYING, PromptFixtures.mainFlowState());
      assertArrayEquals(before, Files.readAllBytes(record));
      assertNotNull(PromptFixtures.flowData().get("requirementsApproval"));
   }

   @Test
   public void incompleteReportCannotClaimPassOnRead() {
      PromptTestRequest request = PromptFixtures.withOneUnknownGoal();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AnalysisReport report = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).test(request);
      assertEquals("INCOMPLETE", report.status());
      assertTrue(report.missingDimensions().isEmpty());
      Map<String, Object> document = PromptFixtures.reportDocument(report);
      @SuppressWarnings("unchecked")
      Map<String, Object> prompt = new LinkedHashMap<>((Map<String, Object>)
         document.get("prompt"));
      prompt.put("conclusion", "通过");
      document.put("prompt", prompt);

      assertThrows(IllegalStateException.class, () -> AnalysisReport.validateDocument(document));
   }

   @Test
   public void laterSuccessClearsThePriorPartialStatus() {
      PromptTestRequest request = PromptFixtures.withBudget(900);
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      final PromptTestRequest approved = request;
      AtomicInteger overCounter = new AtomicInteger();
      PromptFixtures.ScriptedRunner overrun = new PromptFixtures.ScriptedRunner(Map.of(),
         req -> PromptFixtures.recordWithBudget(req, overCounter.incrementAndGet(), 500));
      assertThrows(FreshContextException.class,
         () -> PromptFixtures.service(overrun).test(approved));
      assertNotNull(PromptFixtures.flowData().get("promptTestPartial"));

      AtomicInteger okCounter = new AtomicInteger();
      PromptFixtures.ScriptedRunner successful = new PromptFixtures.ScriptedRunner(Map.of(),
         req -> PromptFixtures.recordWithBudget(req, okCounter.incrementAndGet(), 100));
      AnalysisReport report = PromptFixtures.service(successful).test(approved);

      assertEquals("COMPLETE", report.status());
      assertNull(PromptFixtures.flowData().get("promptTestPartial"));
      assertNull(PromptFixtures.flowData().get("promptTestError"));
   }

   @Test
   public void priorCompleteReportRemainsConfirmableAfterALaterAttempt() throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();
      AnalysisReport complete = PromptFixtures.service(runner).test(request);
      PromptFixtures.service(runner).test(PromptFixtures.withProvider("other-provider"));
      PromptReviewService reviews = new PromptReviewService(root);

      PromptReviewRecord record = reviews.confirm(new PromptReviewRequest(
         PromptFixtures.MAIN_FLOW_ID, complete.analysisId(), complete.reportDigest(),
         "reviewer-1", "confirm the prior report", "通过", "cli"));

      assertEquals(complete.analysisId(), record.analysisId());
      Object priorStatus = PromptReviewService.class
         .getMethod("status", String.class, String.class)
         .invoke(reviews, PromptFixtures.MAIN_FLOW_ID, complete.analysisId());
      Object priorMap = priorStatus.getClass().getMethod("toMap").invoke(priorStatus);
      assertEquals("confirmed", asMap(priorMap).get("reviewStatus"));
   }

   @Test
   public void anOrphanConfirmationSidecarIsRetryable() throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AnalysisReport report = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).test(request);
      PromptReviewService reviews = new PromptReviewService(root);
      PromptReviewRequest confirmation = new PromptReviewRequest(PromptFixtures.MAIN_FLOW_ID,
         report.analysisId(), report.reportDigest(), "reviewer-1", "valid review", "通过",
         "cli");
      PromptReviewRecord first = reviews.confirm(confirmation);
      Workspace workspace = Workspace.open(PromptFixtures.projectRoot(),
         PromptFixtures.MAIN_FLOW_ID);
      FlowStore store = new FlowStore(workspace);
      store.update(current -> {
         Map<String, Object> data = new LinkedHashMap<>(current.data());
         data.remove("promptTestReview");
         return current.withData(data);
      });

      PromptReviewRecord retried = reviews.confirm(confirmation);

      assertEquals(first.reviewId(), retried.reviewId());
   }

   @Test
   public void promptTestStatusAndCliRouteExist() throws Exception {
      TestFlowService.class.getMethod("promptTestStatus", String.class);
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.service(new PromptFixtures.ScriptedRunner()).test(request);
      TestFlowService service = new TestFlowService(root,
         new PromptFixtures.ScriptedRunner());
      TestFlowCommand command = new TestFlowCommand();
      command.root = root.toString();
      command.out = new PrintStream(out, true, StandardCharsets.UTF_8);
      command.err = new PrintStream(err, true, StandardCharsets.UTF_8);
      command.env = name -> null;
      command.serviceFactory = path -> service;
      command.operation = "prompt-test-status";
      command.flowId = PromptFixtures.MAIN_FLOW_ID;

      assertEquals(TestFlowCommand.EXIT_OK, command.run());
      assertNotNull(json(out).get("pointer"));
   }

   private static PromptRequirementScope requirementScope() {
      List<PromptRequirementScope.PromptSample> samples = new ArrayList<>();
      for (PromptTestRequest.Sample sample : PromptFixtures.samples()) {
         samples.add(new PromptRequirementScope.PromptSample(sample.sampleId(), sample.input(),
            sample.dimensions(), sample.required()));
      }
      return new PromptRequirementScope(PromptFixtures.PROMPT,
         PromptFixtures.PROMPT_VERSION, PromptFixtures.completeGoals().answers(), samples);
   }

   private static Map<String, Object> json(ByteArrayOutputStream stream) {
      return asMap(Json.parseStrict(stream.toString(StandardCharsets.UTF_8)));
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> asMap(Object value) {
      assertTrue("expected a map but was " + value, value instanceof Map);
      return (Map<String, Object>) value;
   }
}
