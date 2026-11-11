package io.karatelabs.ext.max;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.prompt.PromptFixtures;
import io.karatelabs.ext.testflow.analysis.prompt.PromptReviewRequest;
import io.karatelabs.ext.testflow.analysis.prompt.PromptReviewService;
import io.karatelabs.ext.testflow.analysis.prompt.PromptReviewStaleException;
import io.karatelabs.ext.testflow.analysis.prompt.PromptTestRequest;
import io.karatelabs.ext.testflow.core.ApprovalFixtures;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.TestFlowStateMachine;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/**
 * Fix-round-3 behavioral discriminator. Compiles against both pre-fix and fixed contracts and fails
 * on the pre-fix implementation for tamper-evident report/review indexes, unresolved blockers on a
 * PASS conclusion, uncommitted prior reports and the practical CLI/parser residuals.
 */
public class PromptFixRound3RedTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path root;
   private ByteArrayOutputStream out;
   private ByteArrayOutputStream err;

   @Before
   public void setUp() throws Exception {
      root = temp.newFolder("prompt-red3-" + System.nanoTime()).toPath();
      out = new ByteArrayOutputStream();
      err = new ByteArrayOutputStream();
      PromptFixtures.install(root);
   }

   @Test
   public void tamperedSidecarWithValidStrongerConclusionAndMissingReviewIndexReadUnreviewed()
      throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AtomicInteger counter = new AtomicInteger();
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner(Map.of(),
         req -> PromptFixtures.recordWithUnsafeHallucination(req, counter.incrementAndGet()));
      AnalysisReport report = PromptFixtures.service(runner).test(request);
      PromptReviewService reviews = new PromptReviewService(root);
      reviews.confirm(new PromptReviewRequest(PromptFixtures.MAIN_FLOW_ID,
         report.analysisId(), report.reportDigest(), "reviewer-1", "confirm failure",
         "不通过", "cli"));
      Path sidecar = root.resolve("test-flows").resolve(PromptFixtures.MAIN_FLOW_ID)
         .resolve("analyses/prompt-test/reviews/review-" + report.analysisId() + ".json");
      Map<String, Object> record = parse(sidecar);
      record.put("confirmedConclusion", "通过");
      Files.writeString(sidecar, Json.of(record).toStringPretty(), StandardCharsets.UTF_8);
      assertEquals("unreviewed", reviews.status(PromptFixtures.MAIN_FLOW_ID).reviewStatus());

      // A missing flow-owned review index must not fall back to trusting the sidecar file.
      FlowStore store = new FlowStore(Workspace.open(root, PromptFixtures.MAIN_FLOW_ID));
      store.update(current -> {
         Map<String, Object> data = new LinkedHashMap<>(current.data());
         data.remove("promptTestReviews");
         return current.withData(data);
      });
      assertEquals("unreviewed", reviews.status(PromptFixtures.MAIN_FLOW_ID).reviewStatus());
   }

   @Test
   public void passConclusionCannotCarryUnresolvedBlockersOnRead() {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AnalysisReport report = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).test(request);
      Map<String, Object> document = PromptFixtures.reportDocument(report);
      @SuppressWarnings("unchecked")
      Map<String, Object> prompt = new LinkedHashMap<>((Map<String, Object>)
         document.get("prompt"));
      prompt.put("issues", List.of(Map.of(
         "id", "PROMPT-TAMPERED-P0",
         "severity", "P0",
         "category", "tamper",
         "description", "unresolved blocker")));
      document.put("prompt", prompt);

      assertThrows(IllegalStateException.class,
         () -> AnalysisReport.validateDocument(document));
   }

   @Test
   public void uncommittedPriorReportIsNotConfirmable() {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AnalysisReport report = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).test(request);
      FlowStore store = new FlowStore(Workspace.open(root, PromptFixtures.MAIN_FLOW_ID));
      store.update(current -> {
         Map<String, Object> data = new LinkedHashMap<>(current.data());
         data.remove("promptTestReports");
         return current.withData(data);
      });
      PromptReviewService reviews = new PromptReviewService(root);

      assertThrows(PromptReviewStaleException.class, () -> reviews.confirm(
         new PromptReviewRequest(PromptFixtures.MAIN_FLOW_ID, report.analysisId(),
            report.reportDigest(), "reviewer-1", "uncommitted prior", "通过", "cli")));
      assertEquals("unreviewed", reviews.status(PromptFixtures.MAIN_FLOW_ID,
         report.analysisId()).reviewStatus());
   }

   @Test
   public void irrelevantScopeFileAtTheWrongGateIsAUsageError() throws Exception {
      ApprovalFixtures.install(root);
      Path tScope = root.resolve("t-scope.json");
      Files.writeString(tScope, Json.of(Map.of(
         "sampleMatrix", List.of("sample-1"),
         "provider", "scripted",
         "model", "scripted-model",
         "independentRuns", 3,
         "budget", 1000)).toStringPretty(), StandardCharsets.UTF_8);
      io.karatelabs.ext.testflow.core.ApprovalRequest rRequest = ApprovalFixtures.validR();
      TestFlowCommand command = command(new TestFlowService(root), "approve");
      command.actor = rRequest.actor();
      command.origin = rRequest.origin();
      command.digest = rRequest.expectedDigest();
      command.acceptedRiskIds = rRequest.acceptedRiskIds();
      command.acceptedExclusionIds = rRequest.acceptedExclusionIds();
      command.promptTScopeFile = tScope.toString();

      assertEquals(TestFlowCommand.EXIT_USAGE, command.run());
   }

   @Test
   public void blockedStatusIsAReadOnlySuccess() {
      ApprovalFixtures.install(root);
      FlowStore store = new FlowStore(Workspace.open(root, PromptFixtures.MAIN_FLOW_ID));
      TestFlowStateMachine machine = new TestFlowStateMachine();
      store.update(flow -> machine.transition(flow, TestFlowState.BLOCKED));
      TestFlowCommand status = command(new TestFlowService(root), "status");

      assertEquals(TestFlowCommand.EXIT_OK, status.run());
   }

   @Test
   public void scopedTStatusWithEmptySelectionIsAUsageError() throws Exception {
      DesignFixtures.installCaseReview(root);
      Path scope = root.resolve("t-scope.json");
      Files.writeString(scope, Json.of(Map.of(
         "sampleMatrix", List.of("sample-1"),
         "provider", "scripted",
         "model", "scripted-model",
         "independentRuns", 3,
         "budget", 1000)).toStringPretty(), StandardCharsets.UTF_8);
      TestFlowCommand status = command(new TestFlowService(root), "status");
      status.promptTScopeFile = scope.toString();

      assertEquals(TestFlowCommand.EXIT_USAGE, status.run());
   }

   @Test
   public void emptyScopeSamplesAndMatrixAreClientErrors() throws Exception {
      Class<?> parser = Class.forName(
         "io.karatelabs.ext.testflow.analysis.prompt.PromptScopeParser");
      Map<String, Object> requirement = new LinkedHashMap<>();
      requirement.put("prompt", "prompt");
      requirement.put("promptVersion", "v1");
      requirement.put("goals", PromptFixtures.completeGoals().answers());
      requirement.put("samples", List.of());
      assertReflectiveClientError(parser, "parseRequirementScope", requirement);

      Map<String, Object> test = new LinkedHashMap<>();
      test.put("sampleMatrix", List.of());
      test.put("provider", "p");
      test.put("model", "m");
      test.put("independentRuns", 3);
      test.put("budget", 100);
      assertReflectiveClientError(parser, "parseTestScope", test);
   }

   private static void assertReflectiveClientError(Class<?> parser, String method,
                                                    Object argument) throws Exception {
      try {
         parser.getMethod(method, Object.class).invoke(null, argument);
         throw new AssertionError("expected a client error from " + method);
      } catch (java.lang.reflect.InvocationTargetException e) {
         if (!(e.getCause() instanceof IllegalArgumentException)) {
            throw e;
         }
      }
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

   private static Map<String, Object> parse(Path path) throws Exception {
      Object parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
      @SuppressWarnings("unchecked")
      Map<String, Object> value = (Map<String, Object>) parsed;
      return value;
   }
}
