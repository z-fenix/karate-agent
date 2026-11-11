package io.karatelabs.ext.testflow.analysis.prompt;

import io.karatelabs.common.Json;
import io.karatelabs.ext.jsonschema.validation.CompiledSchema;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.analysis.AnalysisKind;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisRequest;
import io.karatelabs.ext.testflow.analysis.AnalysisResult;
import io.karatelabs.ext.testflow.analysis.AuxiliaryAnalysisService;
import io.karatelabs.ext.testflow.core.TestFlowState;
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
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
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
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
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
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      AnalysisReport report = PromptFixtures.service(runner).test(request);

      assertEquals("BLOCKED", report.status());
      assertEquals(0, runner.invocations().size());
      assertEquals(0, report.prompt().runs().size());
      assertNull(report.conclusion());
   }

   @Test
   public void copiedRunsFailAndTheMainFlowIsRestored() {
      PromptTestRequest request = PromptFixtures.request();
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AtomicInteger counter = new AtomicInteger();
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner(Map.of(),
         req -> PromptFixtures.recordWithSameContext(req, counter.incrementAndGet()));

      FreshContextException error = assertThrows(FreshContextException.class,
         () -> PromptFixtures.service(runner).test(request));

      assertEquals(FreshContextException.Kind.COPIED_CONTEXT, error.kind());
      assertEquals(TestFlowState.STATIC_VERIFYING, PromptFixtures.mainFlowState());
   }

   @Test
   public void threeIndependentFreshContextsProduceAStableCompleteReport() throws Exception {
      PromptTestRequest request = PromptFixtures.request();
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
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
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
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
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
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
      PromptFixtures.installApprovedMainFlow(approved, TestFlowState.STATIC_VERIFYING);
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
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AtomicInteger counter = new AtomicInteger();
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner(Map.of(),
         req -> PromptFixtures.recordWithUnapprovedModel(req, counter.incrementAndGet()));

      FreshContextException error = assertThrows(FreshContextException.class,
         () -> PromptFixtures.service(runner).test(request));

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
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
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
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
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
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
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
      assertEquals("analyses/prompt-test/prompt-v2-draft.md", rerun.prompt().v2DraftPath());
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
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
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
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.DIAGNOSING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      AnalysisReport report = new TestFlowService(root, runner).promptTest(request);

      assertEquals("COMPLETE", report.status());
      assertEquals(TestFlowState.REPORTING, PromptFixtures.mainFlowState());
   }

   @Test
   public void promptResultsNeverChangeApprovalsBusinessResultsOrCreateProductBugs() {
      PromptTestRequest request = PromptFixtures.request();
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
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
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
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
      PromptFixtures.installApprovedMainFlow(approved, TestFlowState.STATIC_VERIFYING);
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
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner();

      AnalysisReport report = PromptFixtures.service(runner).test(request);

      assertNotEquals("通过", report.conclusion());
      assertNotEquals("COMPLETE", report.status());
      assertEquals(6, report.prompt().runs().size());
      assertEquals("INCOMPLETE", report.status());
    }

   private void assertRejectedWithoutReport(String name, ErrorCase errorCase) throws Exception {
      Path caseRoot = temp.newFolder(name + "-" + System.nanoTime()).toPath();
      PromptFixtures.install(caseRoot);
      PromptTestRequest request = PromptFixtures.request();
      PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AtomicInteger counter = new AtomicInteger();
      PromptFixtures.ScriptedRunner runner = new PromptFixtures.ScriptedRunner(Map.of(),
         req -> recordFor(errorCase, req, counter.incrementAndGet()));

      FreshContextException error = assertThrows(FreshContextException.class,
         () -> PromptFixtures.service(runner).test(request));

      assertTrue(name + ": expected a rejection kind, got " + error.kind(),
         List.of(FreshContextException.Kind.INVALID_RECORD,
            FreshContextException.Kind.DUPLICATE_RUN,
            FreshContextException.Kind.BUDGET_EXCEEDED).contains(error.kind()));
      assertEquals(TestFlowState.STATIC_VERIFYING, PromptFixtures.mainFlowState());
      assertFalse(Files.exists(caseRoot.resolve("test-flows")
         .resolve(PromptFixtures.MAIN_FLOW_ID)
         .resolve("analyses/prompt-test/prompt-test-report.json")));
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
