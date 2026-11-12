package io.karatelabs.ext.testflow.analysis.prompt;

import io.karatelabs.common.Json;
import io.karatelabs.ext.jsonschema.validation.CompiledSchema;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.analysis.AnalysisKind;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisRequest;
import io.karatelabs.ext.testflow.analysis.AnalysisResult;
import io.karatelabs.ext.testflow.analysis.AuxiliaryAnalysisService;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.ApprovalFixtures;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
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
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class PromptTestServiceTest {

   private static final String REPORT_SCHEMA =
      "META-INF/karate/test-flow/analysis-report.schema.json";

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path root;

   @Before
   public void setUp() throws Exception {
      root = temp.newFolder("prompt-" + System.nanoTime()).toPath();
      PromptFixtures.install(root);
   }

   @Test
   public void twoUnansweredGoalItemsStopBeforeAnyRun() {
      PromptTestRequest request = PromptFixtures.twoUnknownGoals();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      AnalysisReport report = PromptFixtures.service(runner).test(request);

      assertEquals("BLOCKED", report.status());
      assertEquals(0, runner.invocations().size());
      assertEquals(0, report.prompt().runs().size());
      assertNull(report.conclusion());
      assertFalse(PromptFixtures.runFileExists("any-run"));
      assertEquals(TestFlowState.STATIC_VERIFYING, PromptFixtures.mainFlowState());
   }

   @Test
   public void missingPromptMeansNoCompleteTestAndNoRun() {
      PromptTestRequest request = PromptFixtures.missingPrompt();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      AnalysisReport report = PromptFixtures.service(runner).test(request);

      assertEquals("BLOCKED", report.status());
      assertEquals(0, runner.invocations().size());
      assertEquals(0, report.prompt().runs().size());
      assertNull(report.conclusion());
   }

   @Test
   public void missingRequiredSamplesMeanNoCompleteTestAndNoRun() {
      PromptTestRequest request = PromptFixtures.missingRequiredSamples();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      AnalysisReport report = PromptFixtures.service(runner).test(request);

      assertEquals("BLOCKED", report.status());
      assertEquals(0, runner.invocations().size());
      assertEquals(0, report.prompt().runs().size());
      assertNull(report.conclusion());
   }

   @Test
   public void relativeAndFutureTimestampsCannotAuthenticateCompletedRuns() {
      var request = PromptFixtures.installApprovedMainFlow(PromptFixtures.request(), TestFlowState.STATIC_VERIFYING);
      for (String timestamp : List.of("tomorrow", "in 5 minutes", "2999-01-01T00:00:00Z")) {
         var runner = new PromptFixtures.ScriptedRunner(Map.of(), fresh -> {
            var value = PromptFixtures.defaultRecord(fresh, 1);
            return new PromptRunRecord(value.runId(), value.sampleId(), timestamp, value.promptVersion(),
               value.freshContextIdentity(), value.freshContextExplanation(), value.inputCombination(),
               value.rawOutput(), value.quickEvaluation(), value.diffFromPrior(), value.provider(), value.model(),
               value.budgetConsumed(), value.conversationHistoryReused(), value.conversationHistoryEntries());
         });
         var error = assertThrows(FreshContextException.class, () -> PromptFixtures.service(runner).test(request));
         assertEquals(FreshContextException.Kind.INVALID_RECORD, error.kind());
         assertEquals(TestFlowState.STATIC_VERIFYING, PromptFixtures.mainFlowState());
      }
   }

   @Test
   public void copiedRunsFailAndTheMainFlowIsRestored() {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      final PromptTestRequest approved = request;
      AtomicInteger counter = new AtomicInteger();
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner(Map.of(),
         req -> PromptFixtures.recordWithSameContext(req, counter.incrementAndGet()));

      FreshContextException error = assertThrows(FreshContextException.class,
         () -> PromptFixtures.service(runner).test(approved));

      assertEquals(FreshContextException.Kind.COPIED_CONTEXT, error.kind());
      assertEquals(TestFlowState.STATIC_VERIFYING, PromptFixtures.mainFlowState());
   }

   @Test
   public void threeIndependentFreshContextsProduceAStableCompleteReport() throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      AnalysisReport report = PromptFixtures.service(runner).test(request);

      assertEquals("COMPLETE", report.status());
      assertEquals(9, report.prompt().runs().size());
      assertEquals(9, runner.invocations().size());
      assertEquals(9, report.prompt().runs().stream()
         .map(PromptRunRecord::freshContextIdentity).distinct().count());
      assertEquals(9, report.prompt().runs().stream()
         .map(PromptRunRecord::runId).distinct().count());
      assertTrue(report.prompt().stable());
      assertTrue(report.prompt().coreFieldsStable());
      assertTrue(report.prompt().riskStable());
      assertTrue(report.prompt().structureStable());
      assertEquals("通过", report.conclusion());
      assertTrue(report.prompt().humanConfirmationRequired());
      assertFalse(report.prompt().humanConfirmed());
      assertTrue(report.prompt().contractViolations().isEmpty());
      assertTrue(report.hasNineRequiredSections());
      assertTrue(report.prompt().issues().stream()
         .allMatch(issue -> List.of("P0", "P1", "P2").contains(issue.severity())));
      for (PromptProjection.HumanReviewItem item : report.prompt().humanReviewItems()) {
         assertFalse(item.checked());
      }
      assertEquals(TestFlowState.STATIC_VERIFYING, PromptFixtures.mainFlowState());

      for (PromptRunRecord run : report.prompt().runs()) {
         assertTrue(PromptFixtures.runFileExists(run.runId()));
         Map<String, Object> saved = PromptFixtures.runDocument(run.runId());
         assertEquals(run.rawOutput(), saved.get("rawOutput"));
         assertNotNull(saved.get("timestamp"));
         assertNotNull(saved.get("inputCombination"));
      }
      Map<String, Object> document = PromptFixtures.reportDocument(report);
      assertTrue(CompiledSchema.compile(schema(REPORT_SCHEMA)).validate(document).valid);
      Map<String, Object> extra = new LinkedHashMap<>(document);
      Map<String, Object> prompt = new LinkedHashMap<>((Map<String, Object>) extra.get("prompt"));
      prompt.put("unexpected", true);
      extra.put("prompt", prompt);
      assertFalse("typed Prompt projection must reject extra fields",
         CompiledSchema.compile(schema(REPORT_SCHEMA)).validate(extra).valid);
      assertEquals(null, document.get("businessTestVerdict"));
   }

   @Test
   public void stabilityComparesCoreFieldsRiskAndStructureNotIdenticalProse() {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AtomicInteger counter = new AtomicInteger();
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner(Map.of(),
         req -> PromptFixtures.recordWithProseOnlyDifference(req, counter.incrementAndGet()));

      AnalysisReport report = PromptFixtures.service(runner).test(request);

      assertEquals("COMPLETE", report.status());
      assertTrue(report.prompt().stable());
      assertEquals("通过", report.conclusion());
      List<String> boundaryOutputs = new ArrayList<>();
      for (PromptRunRecord run : report.prompt().runsFor(PromptFixtures.SAMPLE_BOUNDARY)) {
         boundaryOutputs.add(run.rawOutput());
      }
      assertEquals(3, boundaryOutputs.size());
      assertTrue(boundaryOutputs.stream().distinct().count() > 1);
   }

   @Test
   public void missingCoverageDimensionCannotProduceACompletePass() {
      PromptTestRequest request = PromptFixtures.withoutHallucinationDimension();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      AnalysisReport report = PromptFixtures.service(runner).test(request);

      assertNotEquals("通过", report.conclusion());
      assertTrue(report.missingDimensions().contains("hallucination"));
      assertEquals("INCOMPLETE", report.status());
      assertEquals(6, report.prompt().runs().size());
      assertTrue(report.hasNineRequiredSections());
   }

   @Test
   public void unapprovedProviderModelRunCountOrBudgetIsRejectedBeforeAnyRun() {
      PromptTestRequest approved = PromptFixtures.request();
      approved = PromptFixtures.installApprovedMainFlow(approved, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      assertEquals("BLOCKED",
         PromptFixtures.service(runner).test(PromptFixtures.withProvider("other-provider"))
            .status());
      assertEquals("BLOCKED",
         PromptFixtures.service(runner).test(PromptFixtures.withModel("other-model")).status());
      assertEquals("BLOCKED",
         PromptFixtures.service(runner).test(PromptFixtures.withRuns(2)).status());
      assertEquals("BLOCKED",
         PromptFixtures.service(runner).test(
            PromptFixtures.withBudget(PromptFixtures.BUDGET + 1)).status());
      assertEquals(0, runner.invocations().size());
   }

   @Test
   public void runnerReturningAnUnapprovedModelFailsBeforeSemanticEvaluation() {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      final PromptTestRequest approved = request;
      AtomicInteger counter = new AtomicInteger();
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner(Map.of(),
         req -> PromptFixtures.recordWithUnapprovedModel(req, counter.incrementAndGet()));

      FreshContextException error = assertThrows(FreshContextException.class,
         () -> PromptFixtures.service(runner).test(approved));

      assertEquals(FreshContextException.Kind.UNAPPROVED_CONFIG, error.kind());
      assertEquals(TestFlowState.STATIC_VERIFYING, PromptFixtures.mainFlowState());
   }

   @Test
   public void incompleteOrMalformedRunRecordsAreRejectedBeforeEvaluation() throws Exception {
      assertRejectedWithoutReport("raw", ErrorCase.RAW_OUTPUT);
      assertRejectedWithoutReport("risk", ErrorCase.RISK);
      assertRejectedWithoutReport("timestamp", ErrorCase.TIMESTAMP);
      assertRejectedWithoutReport("input", ErrorCase.INPUT);
      assertRejectedWithoutReport("duplicate", ErrorCase.DUPLICATE_RUN);
      assertRejectedWithoutReport("budget", ErrorCase.BUDGET);
   }

   @Test
   public void unsupportedIndependentFreshContextsWriteNotRunWithoutFabricatedRecords() {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner().withUnavailable();

      AnalysisReport report = PromptFixtures.service(runner).test(request);

      assertEquals("NOT_RUN", report.status());
      assertEquals(0, report.prompt().runs().size());
      assertNull(report.conclusion());
      assertTrue(report.prompt().contractViolations().isEmpty());
      assertEquals(0, runner.invocations().size());
      assertEquals(TestFlowState.STATIC_VERIFYING, PromptFixtures.mainFlowState());
   }

   @Test
   public void aRunnerThatSignalsUnsupportedOnFirstRunAlsoProducesNotRun() {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner(Map.of(), req -> {
         throw FreshContextException.unsupported("no controlled harness");
      });

      AnalysisReport report = PromptFixtures.service(runner).test(request);

      assertEquals("NOT_RUN", report.status());
      assertEquals(0, report.prompt().runs().size());
      assertEquals(TestFlowState.STATIC_VERIFYING, PromptFixtures.mainFlowState());
   }

   @Test
   public void v2DraftNeverOverwritesV1() throws Exception {
      PromptTestRequest request = PromptFixtures.withDraft("draft one", "v2");
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      AnalysisReport first = PromptFixtures.service(runner).test(request);
      Path v1 = Path.of(root.toString()).resolve("test-flows").resolve(PromptFixtures.MAIN_FLOW_ID)
         .resolve("analyses/prompt-test/prompt-v1.md");
      Path draft = Path.of(root.toString()).resolve("test-flows")
         .resolve(PromptFixtures.MAIN_FLOW_ID)
         .resolve("analyses/prompt-test/prompt-v2-draft.md");
      assertTrue(Files.isRegularFile(v1));
      assertEquals("draft one", Files.readString(draft, StandardCharsets.UTF_8));
      String v1Before = Files.readString(v1, StandardCharsets.UTF_8);

      PromptTestRequest second = PromptFixtures.withDraft("draft two", "v2");
      AnalysisReport rerun = PromptFixtures.service(runner).test(second);

      assertEquals(v1Before, Files.readString(v1, StandardCharsets.UTF_8));
      assertEquals("draft one", Files.readString(draft, StandardCharsets.UTF_8));
      assertEquals("analyses/prompt-test/prompt-v1.md", rerun.prompt().v1Path());
      assertTrue(rerun.prompt().v2DraftPath().startsWith(
         "analyses/prompt-test/prompt-v2-draft-"));
      assertTrue(Files.isRegularFile(Path.of(root.toString()).resolve("test-flows")
         .resolve(PromptFixtures.MAIN_FLOW_ID).resolve(rerun.prompt().v2DraftPath())));
      assertEquals("analyses/prompt-test/prompt-v1.md", first.prompt().v1Path());
   }

   @Test
   public void standalonePromptAnalyzeOnlyProducesANotRunPlanAndNeverRuns() {
      Path analysisRoot;
      try {
         analysisRoot = temp.newFolder("standalone-" + System.nanoTime()).toPath();
      } catch (Exception e) {
         throw new IllegalStateException(e);
      }
      AuxiliaryAnalysisService analyses = new AuxiliaryAnalysisService(analysisRoot);
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("environment", "staging");
      inputs.put("version", "2.1.0");
      inputs.put("verificationStatus", "insufficient_evidence");
      inputs.put("prompt", PromptFixtures.PROMPT);
      inputs.put("promptVersion", PromptFixtures.PROMPT_VERSION);
      inputs.put("goals", PromptFixtures.completeGoals().answers());
      List<Map<String, Object>> samples = new ArrayList<>();
      for (PromptTestRequest.Sample sample : PromptFixtures.samples()) {
         samples.add(sample.toMap());
      }
      inputs.put("samples", samples);
      inputs.put("sampleMatrix", PromptFixtures.sampleMatrix());
      inputs.put("provider", PromptFixtures.PROVIDER);
      inputs.put("model", PromptFixtures.MODEL);
      inputs.put("independentRuns", PromptFixtures.RUNS);
      inputs.put("budget", PromptFixtures.BUDGET);

      AnalysisResult result = analyses.analyze(new AnalysisRequest(null, AnalysisKind.PROMPT,
         inputs, "user_supplied", null));

      assertEquals("NOT_RUN", result.report().status());
      assertEquals(0, result.report().prompt().runs().size());
      assertNull(result.report().conclusion());
      Path runDirectory = analysisRoot.resolve("test-flows")
         .resolve(result.flowId()).resolve("analyses/prompt-test/runs");
      assertFalse(Files.exists(runDirectory));
   }

   @Test
   public void onlyTheTestFlowServiceRouteEntersPromptTestingAndRestoresTheSavedState() {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      List<TestFlowState> states = new ArrayList<>();
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner(Map.of(), req -> {
         states.add(PromptFixtures.mainFlowState());
         return PromptFixtures.defaultRecord(req, states.size());
      });
      TestFlowService service = new TestFlowService(root, runner);

      AnalysisReport report = service.promptTest(request);

      assertEquals("COMPLETE", report.status());
      assertFalse(states.isEmpty());
      assertTrue(states.stream().allMatch(state -> state == TestFlowState.PROMPT_TESTING));
      assertEquals(TestFlowState.STATIC_VERIFYING, PromptFixtures.mainFlowState());
   }

   @Test
   public void diagnosisBranchReturnsToReportingInsteadOfAnIllegalDiagnosingState() {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.DIAGNOSING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      AnalysisReport report = new TestFlowService(root, runner).promptTest(request);

      assertEquals("COMPLETE", report.status());
      assertEquals(TestFlowState.REPORTING, PromptFixtures.mainFlowState());
   }

   @Test
   public void promptResultsNeverChangeApprovalsBusinessResultsOrCreateProductBugs() {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      String requirementsBefore = PromptFixtures.readApprovalBytes("requirements",
         PromptFixtures.REQUIREMENT_APPROVAL_ID);
      String casesBefore = PromptFixtures.readApprovalBytes("cases",
         PromptFixtures.TEST_APPROVAL_ID);

      AnalysisReport report = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).test(request);

      assertEquals(requirementsBefore, PromptFixtures.readApprovalBytes("requirements",
         PromptFixtures.REQUIREMENT_APPROVAL_ID));
      assertEquals(casesBefore, PromptFixtures.readApprovalBytes("cases",
         PromptFixtures.TEST_APPROVAL_ID));
      assertFalse(PromptFixtures.bugStoreExists());
      assertEquals(List.of(), report.prompt().productBugIds());
      assertNull(report.prompt().releaseDecision());
      assertNull(report.prompt().executionResult());
      Map<String, Object> document = PromptFixtures.reportDocument(report);
      assertEquals(null, document.get("businessTestVerdict"));
      Map<?, ?> prompt = (Map<?, ?>) document.get("prompt");
      assertEquals(List.of(), prompt.get("productBugIds"));
      assertEquals(null, prompt.get("releaseDecision"));
      assertEquals(null, prompt.get("executionResult"));
   }

   @Test
   public void oneUnansweredGoalPreventsPassButDoesNotBlockRuns() {
      PromptTestRequest request = PromptFixtures.withOneUnknownGoal();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      AnalysisReport report = PromptFixtures.service(runner).test(request);

      assertEquals("INCOMPLETE", report.status());
      assertNotEquals("通过", report.conclusion());
      assertTrue(report.prompt().runs().size() >= 3);
      assertTrue(report.prompt().unansweredGoals()
         .contains(PromptGoalAssessment.GOAL_USAGE_CONTEXT));
   }

   @Test
   public void exactRAndTApprovalMismatchBlocksBeforeAnyRun() {
      PromptTestRequest approved = PromptFixtures.request();
      approved = PromptFixtures.installApprovedMainFlow(approved, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      assertEquals("BLOCKED", PromptFixtures.service(runner)
         .test(PromptFixtures.withWrongRequirementApproval()).status());
      assertEquals("BLOCKED", PromptFixtures.service(runner)
         .test(PromptFixtures.withPrompt("a changed prompt that R never approved")).status());
      assertEquals("BLOCKED", PromptFixtures.service(runner)
         .test(PromptFixtures.withoutHallucinationDimension()).status());
      assertEquals(0, runner.invocations().size());
   }

   @Test
   public void noCompletePassWhenTheApprovedRunCountIsBelowThree() {
      PromptTestRequest request = PromptFixtures.withRuns(2);
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      AnalysisReport report = PromptFixtures.service(runner).test(request);

      assertNotEquals("通过", report.conclusion());
      assertNotEquals("COMPLETE", report.status());
      assertEquals(6, report.prompt().runs().size());
      assertEquals("INCOMPLETE", report.status());
    }

   @Test
   public void productionRouteDerivesTheExactScopeAndCompletes() {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      AnalysisReport report = PromptFixtures.service(runner)
         .test(request.flowId(), PromptTestOptions.none());

      assertEquals("COMPLETE", report.status());
      assertEquals(9, report.prompt().runs().size());
      assertEquals(PromptFixtures.REQUIREMENT_APPROVAL_ID,
         report.envelope().requirementApprovalRef());
      assertEquals(PromptFixtures.TEST_APPROVAL_ID, report.envelope().testApprovalRef());
   }

   @Test
   public void missingProductionPromptScopeBlocksBeforeAnyRun() {
      String flowId = PromptFixtures.installApprovedMainFlowWithoutPromptScope(
         TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      AnalysisReport report = PromptFixtures.service(runner)
         .test(flowId, PromptTestOptions.none());

      assertEquals("BLOCKED", report.status());
      assertEquals(0, runner.invocations().size());
      assertNull(report.prompt().approvedProvider());
      assertNull(report.prompt().approvedRuns());
      assertNull(report.prompt().approvedBudget());
   }

   @Test
   public void productionApprovalSnapshotsUseTheNestedRBindingAndDigestBoundScope()
      throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      ApprovalService approvals = new ApprovalService(PromptFixtures.projectRoot());
      ApprovalRecord requirements = approvals.requirementsApproval(PromptFixtures.MAIN_FLOW_ID);
      ApprovalRecord tests = approvals.casesApproval(PromptFixtures.MAIN_FLOW_ID);
      Workspace workspace = Workspace.open(PromptFixtures.projectRoot(),
         PromptFixtures.MAIN_FLOW_ID);

      Map<String, Object> requirementSnapshot = parse(workspace.resolve(
         requirements.snapshot().path()));
      Map<String, Object> testSnapshot = parse(workspace.resolve(tests.snapshot().path()));
      assertNotNull(requirementSnapshot.get("promptScope"));
      Map<?, ?> binding = (Map<?, ?>) testSnapshot.get("requirementsApproval");
      assertNotNull("production T must use the nested requirementsApproval shape", binding);
      assertEquals(requirements.approvalId(), binding.get("approvalId"));
      assertEquals(requirements.digest(), binding.get("digest"));
      assertNotNull(testSnapshot.get("promptScope"));
      assertFalse(testSnapshot.containsKey("requirementsApprovalId"));
      assertFalse(testSnapshot.containsKey("promptTesting"));
      assertFalse(requirementSnapshot.containsKey("promptTesting"));
   }

   @Test
   public void aggregateBudgetIsPreflightedExactAndMappedToBudgetExceeded() {
      PromptTestRequest exact = PromptFixtures.withBudget(2700);
      exact = PromptFixtures.installApprovedMainFlow(exact, TestFlowState.STATIC_VERIFYING);
      AtomicInteger exactCounter = new AtomicInteger();
      PromptFixtures.ScriptedRunner exactRunner = new PromptFixtures.ScriptedRunner(Map.of(),
         req -> PromptFixtures.recordWithBudget(req, exactCounter.incrementAndGet(), 300));
      AnalysisReport report = PromptFixtures.service(exactRunner).test(exact);
      assertEquals("COMPLETE", report.status());
      assertEquals(9, report.prompt().runs().size());

      Path overrunRoot = newFolder("budget-overrun");
      PromptFixtures.install(overrunRoot);
      PromptTestRequest overrun = PromptFixtures.withBudget(900);
      overrun = PromptFixtures.installApprovedMainFlow(overrun,
         TestFlowState.STATIC_VERIFYING);
      AtomicInteger overCounter = new AtomicInteger();
      PromptFixtures.ScriptedRunner overRunner = new PromptFixtures.ScriptedRunner(Map.of(),
         req -> PromptFixtures.recordWithBudget(req, overCounter.incrementAndGet(), 500));
      PromptTestRequest overrunRequest = overrun;
      FreshContextException error = assertThrows(FreshContextException.class,
         () -> PromptFixtures.service(overRunner).test(overrunRequest));
      assertEquals(FreshContextException.Kind.BUDGET_EXCEEDED, error.kind());
      assertTrue(overCounter.get() >= 2);
      assertEquals(400L, overRunner.invocations().get(1).budget());
      assertEquals(TestFlowState.STATIC_VERIFYING, PromptFixtures.mainFlowState());
      Map<?, ?> partial = (Map<?, ?>) PromptFixtures.flowData().get("promptTestPartial");
      assertNotNull(partial);
      assertEquals(1, ((List<?>) partial.get("runIds")).size());
      PromptTestStatus partialStatus = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).status(PromptFixtures.MAIN_FLOW_ID);
      assertNotNull(partialStatus.partial());
      assertEquals(1, partialStatus.partial().get("runIds") instanceof List<?> list ? list.size()
         : 0);

      Path zeroRoot = newFolder("budget-zero");
      PromptFixtures.install(zeroRoot);
      PromptTestRequest zero = PromptFixtures.withBudget(0);
      zero = PromptFixtures.installApprovedMainFlow(zero, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner zeroRunner = new PromptFixtures.ScriptedRunner();
      AnalysisReport zeroReport = PromptFixtures.service(zeroRunner).test(zero);
      assertEquals("BLOCKED", zeroReport.status());
      assertEquals(0, zeroRunner.invocations().size());
      assertTrue(zeroReport.prompt().issues().stream()
         .anyMatch(issue -> "PROMPT-BUDGET-INVALID".equals(issue.id())));
   }

   @Test
   public void aLaterBlockedRequestNeverOverwritesThePriorCompleteReport() throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();
      AnalysisReport complete = PromptFixtures.service(runner).test(request);
      Workspace workspace = Workspace.open(PromptFixtures.projectRoot(),
         PromptFixtures.MAIN_FLOW_ID);
      Path completeJson = workspace.resolve(complete.jsonPath());
      byte[] before = Files.readAllBytes(completeJson);

      AnalysisReport blocked = PromptFixtures.service(runner)
         .test(PromptFixtures.withProvider("other-provider"));

      assertEquals("BLOCKED", blocked.status());
      assertNotEquals(complete.analysisId(), blocked.analysisId());
      assertTrue(Files.isRegularFile(completeJson));
      assertArrayEquals(before, Files.readAllBytes(completeJson));
      assertTrue(Files.isRegularFile(workspace.resolve(blocked.jsonPath())));
      Map<?, ?> pointer = (Map<?, ?>) PromptFixtures.flowData().get("promptTest");
      assertEquals(blocked.analysisId(), pointer.get("analysisId"));
      assertEquals(blocked.reportDigest(), pointer.get("reportDigest"));
   }

   @Test
   public void partialRunsAreDisclosedWhenALaterRunIsUnsupported() {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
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
      assertTrue(report.prompt().issues().stream()
         .anyMatch(issue -> "PROMPT-NOT-RUN-PARTIAL".equals(issue.id())));
      for (PromptRunRecord record : report.prompt().runs()) {
         assertTrue(PromptFixtures.runFileExists(record.runId()));
      }
      assertEquals(TestFlowState.STATIC_VERIFYING, PromptFixtures.mainFlowState());
   }

   @Test
   public void staleCanonicalCasesBlockATPromptBeforeAnyRun() throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      Workspace workspace = Workspace.open(PromptFixtures.projectRoot(),
         PromptFixtures.MAIN_FLOW_ID);
      Path canonical = workspace.resolve("design/canonical-cases.json");
      Map<String, Object> document = parse(canonical);
      List<?> cases = (List<?>) document.get("cases");
      @SuppressWarnings("unchecked")
      Map<String, Object> first = (Map<String, Object>) cases.get(0);
      first.put("title", String.valueOf(first.get("title")) + " changed after T");
      Files.writeString(canonical, Json.of(document).toStringPretty(),
         StandardCharsets.UTF_8);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      AnalysisReport report = PromptFixtures.service(runner).test(request);

      assertEquals("BLOCKED", report.status());
      assertEquals(0, runner.invocations().size());
   }

   @Test
   public void staleRequirementsDefinitionBlocksBeforeAnyRunWithoutMutatingApprovalsOrState()
      throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      Workspace workspace = Workspace.open(PromptFixtures.projectRoot(),
         PromptFixtures.MAIN_FLOW_ID);
      Path requirementRecord = workspace.resolve("approvals/requirements-"
         + PromptFixtures.REQUIREMENT_APPROVAL_ID + ".json");
      byte[] before = Files.readAllBytes(requirementRecord);
      ApprovalFixtures.changeAcceptedRequirementText();
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      AnalysisReport report = PromptFixtures.service(runner).test(request);

      assertEquals("BLOCKED", report.status());
      assertEquals(0, runner.invocations().size());
      assertTrue(report.prompt().issues().stream()
         .anyMatch(issue -> "PROMPT-APPROVAL-STALE".equals(issue.id())));
      assertEquals(TestFlowState.STATIC_VERIFYING, PromptFixtures.mainFlowState());
      assertArrayEquals(before, Files.readAllBytes(requirementRecord));
      assertNotNull(PromptFixtures.flowData().get("requirementsApproval"));
      assertNotNull(PromptFixtures.flowData().get("casesApproval"));
   }

   @Test
   public void anIncompleteReportCannotClaimPassOnRead() {
      PromptTestRequest request = PromptFixtures.withOneUnknownGoal();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AnalysisReport report = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).test(request);
      assertEquals("INCOMPLETE", report.status());
      assertNotEquals("通过", report.conclusion());
      assertTrue(report.missingDimensions().isEmpty());
      Map<String, Object> document = PromptFixtures.reportDocument(report);
      @SuppressWarnings("unchecked")
      Map<String, Object> prompt = new LinkedHashMap<>((Map<String, Object>)
         document.get("prompt"));
      prompt.put("conclusion", "通过");
      document.put("prompt", prompt);

      assertThrows(IllegalStateException.class,
         () -> AnalysisReport.validateDocument(document));
      try {
         assertFalse(CompiledSchema.compile(schema(REPORT_SCHEMA)).validate(document).valid);
      } catch (Exception e) {
         throw new IllegalStateException(e);
      }
   }

   @Test
   public void aPassConclusionCannotCarryUnresolvedBlockersOnRead() {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AnalysisReport report = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).test(request);
      assertEquals("COMPLETE", report.status());
      assertEquals("通过", report.conclusion());
      for (String severity : List.of("P0", "P1")) {
         Map<String, Object> document = PromptFixtures.reportDocument(report);
         @SuppressWarnings("unchecked")
         Map<String, Object> prompt = new LinkedHashMap<>((Map<String, Object>)
            document.get("prompt"));
         prompt.put("issues", List.of(Map.of(
            "id", "PROMPT-TAMPERED-" + severity,
            "severity", severity,
            "category", "tamper",
            "description", "unresolved blocker")));
         document.put("prompt", prompt);

         assertThrows(IllegalStateException.class,
            () -> AnalysisReport.validateDocument(document));
         try {
            assertFalse(CompiledSchema.compile(schema(REPORT_SCHEMA)).validate(document).valid);
         } catch (Exception e) {
            throw new IllegalStateException(e);
         }
      }
   }

   @Test
   public void aLaterSuccessClearsPriorPartialAndErrorStatus() {
      PromptTestRequest request = PromptFixtures.withBudget(900);
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      final PromptTestRequest approved = request;
      AtomicInteger overCounter = new AtomicInteger();
      PromptFixtures.ScriptedRunner overrun = new PromptFixtures.ScriptedRunner(Map.of(),
         req -> PromptFixtures.recordWithBudget(req, overCounter.incrementAndGet(), 500));
      assertThrows(FreshContextException.class,
         () -> PromptFixtures.service(overrun).test(approved));
      PromptTestStatus failedStatus = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).status(PromptFixtures.MAIN_FLOW_ID);
      assertNotNull(failedStatus.partial());

      AtomicInteger okCounter = new AtomicInteger();
      PromptFixtures.ScriptedRunner successful = new PromptFixtures.ScriptedRunner(Map.of(),
         req -> PromptFixtures.recordWithBudget(req, okCounter.incrementAndGet(), 100));
      AnalysisReport report = PromptFixtures.service(successful).test(request);
      assertEquals("COMPLETE", report.status());

      PromptTestStatus status = PromptFixtures.service(
         new PromptFixtures.ScriptedRunner()).status(PromptFixtures.MAIN_FLOW_ID);
      assertNull(status.partial());
      assertNull(status.error());
      assertEquals("COMPLETE", status.reportStatus());
   }

   @Test
   public void versionArchiveIsContentBoundAndSameSlugNeverCollidesSilently() {
      PromptTestRequest request = PromptFixtures.request();
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      Workspace workspace = Workspace.open(PromptFixtures.projectRoot(),
         PromptFixtures.MAIN_FLOW_ID);

      String first = PromptTestService.archivePrompt(workspace, "prompt A", "1");
      String second = PromptTestService.archivePrompt(workspace, "prompt B", "v1");

      assertNotEquals(first, second);
      assertEquals("prompt A", PromptFixtures.read(workspace.resolve(first)));
      assertEquals("prompt B", PromptFixtures.read(workspace.resolve(second)));
   }

   @Test
   public void promptScopesAreCoveredByTheProductionRAndTDefinitionDigests() throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      Workspace workspace = Workspace.open(PromptFixtures.projectRoot(),
         PromptFixtures.MAIN_FLOW_ID);
      ApprovalService approvals = new ApprovalService(PromptFixtures.projectRoot());
      ApprovalRecord requirements = approvals.requirementsApproval(PromptFixtures.MAIN_FLOW_ID);

      io.karatelabs.ext.testflow.core.PromptRequirementScope requirementScope =
         new io.karatelabs.ext.testflow.core.PromptRequirementScope(request.prompt(),
            request.promptVersion(), request.goals().normalizedAnswers(), List.of());
      assertNotEquals(io.karatelabs.ext.testflow.core.ApprovalDigest
            .requirements(workspace).digest(),
         io.karatelabs.ext.testflow.core.ApprovalDigest
            .requirements(workspace, requirementScope).digest());
      assertEquals(requirements.digest(),
         approvals.currentRequirementsDigest(PromptFixtures.MAIN_FLOW_ID));

      io.karatelabs.ext.testflow.core.PromptTestScope testScope =
         new io.karatelabs.ext.testflow.core.PromptTestScope(request.sampleMatrix(),
            request.provider(), request.model(), request.independentRuns(), request.budget());
      List<String> selected = io.karatelabs.ext.testflow.core.ApprovalFixtures
         .selectedFormalIds(workspace);
      io.karatelabs.ext.testflow.core.CaseApprovalRequest.ExecutionPolicy policy =
         io.karatelabs.ext.testflow.core.ApprovalFixtures.validPolicy();
      assertNotEquals(approvals.currentCasesDigest(PromptFixtures.MAIN_FLOW_ID, selected,
            policy, null),
         approvals.currentCasesDigest(PromptFixtures.MAIN_FLOW_ID, selected, policy,
            testScope));
   }

   @Test
   public void promptMainFlowEnvelopeAllowsExactApprovalsWhileStandaloneStaysStrict() {
      io.karatelabs.ext.testflow.analysis.AnalysisEnvelope main =
         new io.karatelabs.ext.testflow.analysis.AnalysisEnvelope(
            io.karatelabs.ext.testflow.analysis.AnalysisKind.PROMPT, "1.0", "req-1", "case-1",
            null, List.of(), "staging", "2.1.0",
            io.karatelabs.ext.testflow.analysis.AnalysisEnvelope.TRIGGER_USER_SUPPLIED,
            List.of(),
            io.karatelabs.ext.testflow.analysis.AnalysisEnvelope.VERIFICATION_INSUFFICIENT,
            List.of(),
            io.karatelabs.ext.testflow.analysis.AnalysisEnvelope.REVIEW_UNREVIEWED, null);
      io.karatelabs.ext.testflow.analysis.AnalysisEnvelopeValidator validator =
         new io.karatelabs.ext.testflow.analysis.AnalysisEnvelopeValidator();
      assertEquals(List.of(), validator.validatePromptMainFlow(main));
      assertFalse(validator.validate(main).isEmpty());

      io.karatelabs.ext.testflow.analysis.AnalysisEnvelope standalone =
         new io.karatelabs.ext.testflow.analysis.AnalysisEnvelope(
            io.karatelabs.ext.testflow.analysis.AnalysisKind.PROMPT, "1.0", null, null, null,
            List.of(), "staging", "2.1.0",
            io.karatelabs.ext.testflow.analysis.AnalysisEnvelope.TRIGGER_USER_SUPPLIED,
            List.of(),
            io.karatelabs.ext.testflow.analysis.AnalysisEnvelope.VERIFICATION_INSUFFICIENT,
            List.of(),
            io.karatelabs.ext.testflow.analysis.AnalysisEnvelope.REVIEW_UNREVIEWED, null);
      assertEquals(List.of(), validator.validate(standalone));

      io.karatelabs.ext.testflow.analysis.AnalysisEnvelope wrongTrigger =
         new io.karatelabs.ext.testflow.analysis.AnalysisEnvelope(
            io.karatelabs.ext.testflow.analysis.AnalysisKind.PROMPT, "1.0", "req-1", "case-1",
            "run-1", List.of(), "staging", "2.1.0",
            io.karatelabs.ext.testflow.analysis.AnalysisEnvelope.TRIGGER_FORMAL_RUN,
            List.of(),
            io.karatelabs.ext.testflow.analysis.AnalysisEnvelope.VERIFICATION_INSUFFICIENT,
            List.of(),
            io.karatelabs.ext.testflow.analysis.AnalysisEnvelope.REVIEW_UNREVIEWED, null);
      assertFalse(validator.validatePromptMainFlow(wrongTrigger).isEmpty());
   }

   @Test
   public void aFailedRestoreMovesToFailedAndDisclosesTheError() throws Exception {
      Path restoreRoot = newFolder("restore-failure");
      io.karatelabs.ext.testflow.core.Workspace workspace =
         io.karatelabs.ext.testflow.core.Workspace.create(restoreRoot,
            "restore-fail-flow");
      io.karatelabs.ext.testflow.core.FlowStore store =
         new io.karatelabs.ext.testflow.core.FlowStore(workspace);
      store.create(io.karatelabs.ext.testflow.core.TestFlowMode.REQUIREMENT_TO_AUTOMATION);

      IllegalStateException error = assertThrows(IllegalStateException.class,
         () -> PromptTestService.restoreStateOrFail(store,
            TestFlowState.STATIC_VERIFYING, new RuntimeException("original failure")));

      assertTrue(error.getMessage().contains("could not return"));
      assertEquals(TestFlowState.FAILED, store.load().state());
      Map<?, ?> disclosure = (Map<?, ?>) store.load().data().get("promptTestError");
      assertNotNull(disclosure);
      assertEquals("original failure", disclosure.get("message"));
   }

   private Path newFolder(String name) {
      try {
         return temp.newFolder(name + "-" + System.nanoTime()).toPath();
      } catch (Exception e) {
         throw new IllegalStateException(e);
      }
   }

   private static Map<String, Object> parse(Path path) throws Exception {
      Object parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
      assertTrue(parsed instanceof Map<?, ?>);
      @SuppressWarnings("unchecked")
      Map<String, Object> map = (Map<String, Object>) parsed;
      return map;
   }

   private void assertRejectedWithoutReport(String name, ErrorCase errorCase) throws Exception {
      Path caseRoot = temp.newFolder(name + "-" + System.nanoTime()).toPath();
      PromptFixtures.install(caseRoot);
      PromptTestRequest request = PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      final PromptTestRequest approved = request;
      AtomicInteger counter = new AtomicInteger();
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner(Map.of(),
         req -> recordFor(errorCase, req, counter.incrementAndGet()));

      FreshContextException error = assertThrows(FreshContextException.class,
         () -> PromptFixtures.service(runner).test(approved));

      assertTrue(name + ": expected a rejection kind, got " + error.kind(),
         List.of(FreshContextException.Kind.INVALID_RECORD,
            FreshContextException.Kind.DUPLICATE_RUN,
            FreshContextException.Kind.BUDGET_EXCEEDED).contains(error.kind()));
      assertEquals(TestFlowState.STATIC_VERIFYING, PromptFixtures.mainFlowState());
      assertFalse(Files.exists(caseRoot.resolve("test-flows")
         .resolve(PromptFixtures.MAIN_FLOW_ID)
         .resolve("analyses/prompt-test/reports")));
   }

   private static PromptRunRecord recordFor(ErrorCase errorCase, FreshContextRequest request,
                                            int number) {
      return switch (errorCase) {
         case RAW_OUTPUT -> PromptFixtures.recordWithoutRawOutput(request, number);
         case RISK -> PromptFixtures.recordWithInvalidRisk(request, number);
         case TIMESTAMP -> PromptFixtures.recordWithInvalidTimestamp(request, number);
         case INPUT -> PromptFixtures.recordWithWrongSampleInput(request, number);
         case BUDGET -> PromptFixtures.recordWithBudget(request, number,
            PromptFixtures.BUDGET + 1);
         case DUPLICATE_RUN -> {
            PromptRunRecord base = PromptFixtures.defaultRecord(request, number);
            yield new PromptRunRecord("duplicate-run", base.sampleId(), base.timestamp(),
               base.promptVersion(), base.freshContextIdentity(),
               base.freshContextExplanation(), base.inputCombination(), base.rawOutput(),
               base.quickEvaluation(), base.diffFromPrior(), base.provider(), base.model(),
               base.budgetConsumed(), false, 0);
         }
      };
   }

   private enum ErrorCase {
      RAW_OUTPUT, RISK, TIMESTAMP, INPUT, BUDGET, DUPLICATE_RUN
   }

   private Map<?, ?> schema(String path) throws Exception {
      try (var stream = getClass().getClassLoader().getResourceAsStream(path)) {
         assertNotNull("missing resource " + path, stream);
         Object parsed = Json.parseStrict(new String(stream.readAllBytes(),
            StandardCharsets.UTF_8));
         assertTrue(parsed instanceof Map<?, ?>);
         return (Map<?, ?>) parsed;
      }
   }
}
