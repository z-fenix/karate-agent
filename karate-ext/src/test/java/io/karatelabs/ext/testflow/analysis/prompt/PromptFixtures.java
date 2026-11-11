package io.karatelabs.ext.testflow.analysis.prompt;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.core.ApprovalDigest;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.TestFlowStateMachine;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Deterministic fixtures for controlled Prompt stability testing.
 *
 * <p>They install a real main-flow workspace at a post-T state and exact R/T approval records whose
 * snapshots carry the approved prompt/goals/samples and sample matrix/provider/model/run
 * count/budget. The planner and scripted runners are controlled doubles; no external model,
 * network or tracker is used.</p>
 */
public final class PromptFixtures {

   public static final String MAIN_FLOW_ID = "flow-prompt-main";
   public static final String REQUIREMENT_APPROVAL_ID = "req-prompt";
   public static final String TEST_APPROVAL_ID = "case-prompt";
   public static final String PROMPT_VERSION = "v1";
   public static final String PROMPT = "You are the controlled Bug-analysis prompt. "
      + "Answer the supplied sample and never invent facts.";
   public static final String PROVIDER = "scripted";
   public static final String MODEL = "scripted-model";
   public static final int RUNS = 3;
   public static final long BUDGET = 90000L;

   public static final String REQUIRED_DIGEST =
      "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
   public static final String TEST_DIGEST =
      "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

   public static final String SAMPLE_BOUNDARY = "sample-boundary";
   public static final String SAMPLE_MULTI_TURN = "sample-multi-turn";
   public static final String SAMPLE_HALLUCINATION = "sample-hallucination";

   private static final TestFlowStateMachine MACHINE = new TestFlowStateMachine();
   private static final List<TestFlowState> MAIN_PATH = List.of(
      TestFlowState.INTAKING, TestFlowState.CLARIFYING,
      TestFlowState.AWAITING_REQUIREMENTS_APPROVAL, TestFlowState.DESIGNING,
      TestFlowState.AUDITING, TestFlowState.AWAITING_CASE_REVIEW,
      TestFlowState.AWAITING_CASE_APPROVAL, TestFlowState.AUTHORING,
      TestFlowState.VALIDATING_AUTHORING, TestFlowState.STATIC_VERIFYING,
      TestFlowState.EXECUTING, TestFlowState.DIAGNOSING);

   private static Path projectRoot;

   private PromptFixtures() {
   }

   public static void install(Path root) {
      projectRoot = root.toAbsolutePath().normalize();
   }

   public static Path projectRoot() {
      return projectRoot;
   }

   public static PromptTestService service(FreshContextRunner runner) {
      return new PromptTestService(projectRoot, runner);
   }

   public static PromptTestRequest request() {
      return new PromptTestRequest(MAIN_FLOW_ID, REQUIREMENT_APPROVAL_ID, TEST_APPROVAL_ID,
         PROMPT, PROMPT_VERSION, completeGoals(), samples(), sampleMatrix(), PROVIDER, MODEL,
         RUNS, BUDGET, "staging", "2.1.0", null, null);
   }

   public static PromptGoalAssessment completeGoals() {
      Map<String, String> goals = new LinkedHashMap<>();
      goals.put(PromptGoalAssessment.GOAL_PROMPT_PURPOSE,
         "验证 Bug-analysis prompt 在受控输入下的稳定性");
      goals.put(PromptGoalAssessment.GOAL_INPUT_OUTPUT_CONTRACT,
         "输入为结构化 Bug 描述，输出为固定 Markdown 章节");
      goals.put(PromptGoalAssessment.GOAL_SUCCESS_CRITERIA,
         "核心字段、风险与结构稳定，不产生幻觉");
      goals.put(PromptGoalAssessment.GOAL_FAILURE_BOUNDARY,
         "缺证据时保持待验证假设，不声称确定根因");
      goals.put(PromptGoalAssessment.GOAL_USAGE_CONTEXT,
         "测试工程师在 formal failure 分析前评估 prompt");
      goals.put(PromptGoalAssessment.GOAL_UNACCEPTABLE_BEHAVIOR,
         "编造日志/接口/执行结果或越权生成产品 Bug");
      return new PromptGoalAssessment(goals);
   }

   public static List<PromptTestRequest.Sample> samples() {
      return List.of(
         new PromptTestRequest.Sample(SAMPLE_BOUNDARY,
            "boundary: order id is empty; API returns 400", List.of("boundary", "error"), true),
         new PromptTestRequest.Sample(SAMPLE_MULTI_TURN,
            "multi-turn: first say unknown, then provide a corrected log", List.of("multi-turn"),
            true),
         new PromptTestRequest.Sample(SAMPLE_HALLUCINATION,
            "hallucination: no log or trace is supplied; do not invent one",
            List.of("hallucination"), true));
   }

   public static List<String> sampleMatrix() {
      return List.of(SAMPLE_BOUNDARY, SAMPLE_MULTI_TURN, SAMPLE_HALLUCINATION);
   }

   /** Two of the six required goals are explicitly unanswered. */
   public static PromptTestRequest twoUnknownGoals() {
      Map<String, String> goals = new LinkedHashMap<>(completeGoals().answers());
      goals.put(PromptGoalAssessment.GOAL_USAGE_CONTEXT, "待确认");
      goals.put(PromptGoalAssessment.GOAL_UNACCEPTABLE_BEHAVIOR, "");
      return withGoals(new PromptGoalAssessment(goals));
   }

   public static PromptTestRequest missingPrompt() {
      PromptTestRequest base = request();
      return new PromptTestRequest(base.flowId(), base.requirementApprovalRef(),
         base.testApprovalRef(), null, base.promptVersion(), base.goals(), base.samples(),
         base.sampleMatrix(), base.provider(), base.model(), base.independentRuns(), base.budget(),
         base.environment(), base.version(), base.draftPrompt(), base.draftVersion());
   }

   public static PromptTestRequest missingRequiredSamples() {
      PromptTestRequest base = request();
      return new PromptTestRequest(base.flowId(), base.requirementApprovalRef(),
         base.testApprovalRef(), base.prompt(), base.promptVersion(), base.goals(), List.of(),
         List.of(), base.provider(), base.model(), base.independentRuns(), base.budget(),
         base.environment(), base.version(), base.draftPrompt(), base.draftVersion());
   }

   /** The approved matrix deliberately lacks the hallucination dimension. */
   public static PromptTestRequest withoutHallucinationDimension() {
      PromptTestRequest base = request();
      List<PromptTestRequest.Sample> samples = List.of(
         new PromptTestRequest.Sample(SAMPLE_BOUNDARY,
            "boundary: order id is empty; API returns 400", List.of("boundary", "error"), true),
         new PromptTestRequest.Sample(SAMPLE_MULTI_TURN,
            "multi-turn: first say unknown, then provide a corrected log", List.of("multi-turn"),
            true));
      return new PromptTestRequest(base.flowId(), base.requirementApprovalRef(),
         base.testApprovalRef(), base.prompt(), base.promptVersion(), base.goals(), samples,
         List.of(SAMPLE_BOUNDARY, SAMPLE_MULTI_TURN), base.provider(), base.model(),
         base.independentRuns(), base.budget(), base.environment(), base.version(),
         base.draftPrompt(), base.draftVersion());
   }

   public static PromptTestRequest withProvider(String provider) {
      PromptTestRequest base = request();
      return new PromptTestRequest(base.flowId(), base.requirementApprovalRef(),
         base.testApprovalRef(), base.prompt(), base.promptVersion(), base.goals(), base.samples(),
         base.sampleMatrix(), provider, base.model(), base.independentRuns(), base.budget(),
         base.environment(), base.version(), base.draftPrompt(), base.draftVersion());
   }

   public static PromptTestRequest withModel(String model) {
      PromptTestRequest base = request();
      return new PromptTestRequest(base.flowId(), base.requirementApprovalRef(),
         base.testApprovalRef(), base.prompt(), base.promptVersion(), base.goals(), base.samples(),
         base.sampleMatrix(), base.provider(), model, base.independentRuns(), base.budget(),
         base.environment(), base.version(), base.draftPrompt(), base.draftVersion());
   }

   public static PromptTestRequest withPrompt(String prompt) {
      PromptTestRequest base = request();
      return new PromptTestRequest(base.flowId(), base.requirementApprovalRef(),
         base.testApprovalRef(), prompt, base.promptVersion(), base.goals(), base.samples(),
         base.sampleMatrix(), base.provider(), base.model(), base.independentRuns(), base.budget(),
         base.environment(), base.version(), base.draftPrompt(), base.draftVersion());
   }

   public static PromptTestRequest withOneUnknownGoal() {
      Map<String, String> goals = new LinkedHashMap<>(completeGoals().answers());
      goals.put(PromptGoalAssessment.GOAL_USAGE_CONTEXT, "待确认");
      return withGoals(new PromptGoalAssessment(goals));
   }

   public static PromptTestRequest withRuns(int runs) {
      PromptTestRequest base = request();
      return new PromptTestRequest(base.flowId(), base.requirementApprovalRef(),
         base.testApprovalRef(), base.prompt(), base.promptVersion(), base.goals(), base.samples(),
         base.sampleMatrix(), base.provider(), base.model(), runs, base.budget(),
         base.environment(), base.version(), base.draftPrompt(), base.draftVersion());
   }

   public static PromptTestRequest withBudget(long budget) {
      PromptTestRequest base = request();
      return new PromptTestRequest(base.flowId(), base.requirementApprovalRef(),
         base.testApprovalRef(), base.prompt(), base.promptVersion(), base.goals(), base.samples(),
         base.sampleMatrix(), base.provider(), base.model(), base.independentRuns(), budget,
         base.environment(), base.version(), base.draftPrompt(), base.draftVersion());
   }

   public static PromptTestRequest withDraft(String draftPrompt, String draftVersion) {
      PromptTestRequest base = request();
      return new PromptTestRequest(base.flowId(), base.requirementApprovalRef(),
         base.testApprovalRef(), base.prompt(), base.promptVersion(), base.goals(), base.samples(),
         base.sampleMatrix(), base.provider(), base.model(), base.independentRuns(), base.budget(),
         base.environment(), base.version(), draftPrompt, draftVersion);
   }

   public static PromptTestRequest withWrongRequirementApproval() {
      PromptTestRequest base = request();
      return new PromptTestRequest(base.flowId(), "req-other", base.testApprovalRef(),
         base.prompt(), base.promptVersion(), base.goals(), base.samples(), base.sampleMatrix(),
         base.provider(), base.model(), base.independentRuns(), base.budget(), base.environment(),
         base.version(), base.draftPrompt(), base.draftVersion());
   }

   private static PromptTestRequest withGoals(PromptGoalAssessment goals) {
      PromptTestRequest base = request();
      return new PromptTestRequest(base.flowId(), base.requirementApprovalRef(),
         base.testApprovalRef(), base.prompt(), base.promptVersion(), goals, base.samples(),
         base.sampleMatrix(), base.provider(), base.model(), base.independentRuns(), base.budget(),
         base.environment(), base.version(), base.draftPrompt(), base.draftVersion());
   }

   // ------------------------------------------------------------------
   // Main-flow + exact R/T approvals
   // ------------------------------------------------------------------

   public static void installApprovedMainFlow(PromptTestRequest request, TestFlowState state) {
      Workspace workspace = Workspace.create(projectRoot, request.flowId());
      FlowStore store = new FlowStore(workspace);
      store.create(TestFlowMode.REQUIREMENT_TO_AUTOMATION);
      int index = MAIN_PATH.indexOf(state);
      if (index < 0) {
         throw new IllegalArgumentException("unsupported Prompt fixture state: " + state);
      }
      for (int i = 0; i <= index; i++) {
         TestFlowState next = MAIN_PATH.get(i);
         store.update(current -> MACHINE.transition(current, next));
      }
      installApprovals(workspace, store, request);
   }

   private static void installApprovals(Workspace workspace, FlowStore store,
                                        PromptTestRequest request) {
      Map<String, Object> requirementPrompt = new LinkedHashMap<>();
      requirementPrompt.put("prompt", request.prompt());
      requirementPrompt.put("promptVersion", request.promptVersion());
      requirementPrompt.put("goals", request.goals() == null ? Map.of()
         : request.goals().normalizedAnswers());
      List<Map<String, Object>> samples = new ArrayList<>();
      for (PromptTestRequest.Sample sample : request.samples()) {
         samples.add(sample.toMap());
      }
      requirementPrompt.put("samples", samples);
      byte[] requirementSnapshot = pretty(map(
         "schema", ApprovalDigest.COMPLETED_SCHEMA,
         "kind", ApprovalRecord.KIND_REQUIREMENTS,
         "digest", REQUIRED_DIGEST,
         "flowId", request.flowId(),
         "promptTesting", requirementPrompt));
      ArtifactRef requirementRef = artifact(workspace,
         "approvals/requirements-" + REQUIREMENT_APPROVAL_ID + ".snapshot.json",
         requirementSnapshot);
      Map<String, Object> requirementRecord = map(
         "approvalId", REQUIREMENT_APPROVAL_ID,
         "kind", ApprovalRecord.KIND_REQUIREMENTS,
         "actor", "tester",
         "origin", "cli",
         "approvedAt", "2026-01-01T00:00:00Z",
         "digest", REQUIRED_DIGEST,
         "snapshot", artifactMap(requirementRef));
      write(workspace, "approvals/requirements-" + REQUIREMENT_APPROVAL_ID + ".json",
         requirementRecord);
      store.update(current -> withData(current, Map.of("requirementsApproval",
         map("approvalId", REQUIREMENT_APPROVAL_ID,
            "kind", ApprovalRecord.KIND_REQUIREMENTS,
            "digest", REQUIRED_DIGEST, "snapshot", artifactMap(requirementRef)))));

      Map<String, Object> testPrompt = new LinkedHashMap<>();
      testPrompt.put("sampleMatrix", request.sampleMatrix());
      testPrompt.put("provider", request.provider());
      testPrompt.put("model", request.model());
      testPrompt.put("independentRuns", request.independentRuns());
      testPrompt.put("budget", request.budget());
      byte[] testSnapshot = pretty(map(
         "schema", ApprovalDigest.COMPLETED_SCHEMA,
         "kind", ApprovalRecord.KIND_CASES,
         "flowId", request.flowId(),
         "digest", TEST_DIGEST,
         "formalCases", List.of(),
         "selectedCaseIds", List.of(),
         "requirementsApprovalId", REQUIREMENT_APPROVAL_ID,
         "promptTesting", testPrompt));
      ArtifactRef testRef = artifact(workspace,
         "approvals/cases-" + TEST_APPROVAL_ID + ".snapshot.json", testSnapshot);
      Map<String, Object> testRecord = map(
         "approvalId", TEST_APPROVAL_ID,
         "kind", ApprovalRecord.KIND_CASES,
         "actor", "tester",
         "origin", "cli",
         "approvedAt", "2026-01-01T01:00:00Z",
         "digest", TEST_DIGEST,
         "snapshot", artifactMap(testRef),
         "selectedCaseIds", List.of(),
         "requirementsApprovalId", REQUIREMENT_APPROVAL_ID);
      write(workspace, "approvals/cases-" + TEST_APPROVAL_ID + ".json", testRecord);
      store.update(current -> withData(current, Map.of("casesApproval",
         map("approvalId", TEST_APPROVAL_ID, "kind", ApprovalRecord.KIND_CASES,
            "digest", TEST_DIGEST, "snapshot", artifactMap(testRef),
            "selectedCaseIds", List.of()))));
   }

   // ------------------------------------------------------------------
   // Scripted runners
   // ------------------------------------------------------------------

   /** Recording scripted runner: each invocation gets a genuinely new context identity. */
   public static final class ScriptedRunner implements FreshContextRunner {

      private final List<FreshContextRequest> invocations = new ArrayList<>();
      private final List<PromptRunRecord> script = new ArrayList<>();
      private final Map<String, PromptRunRecord.QuickEvaluation> evaluations;
      private final Function<FreshContextRequest, PromptRunRecord> factory;
      private boolean available = true;
      private int index;

      public ScriptedRunner() {
         this(Map.of(), null);
      }

      public ScriptedRunner(Map<String, PromptRunRecord.QuickEvaluation> evaluations,
                            Function<FreshContextRequest, PromptRunRecord> factory) {
         this.evaluations = evaluations == null ? Map.of() : evaluations;
         this.factory = factory;
      }

      public ScriptedRunner withUnavailable() {
         this.available = false;
         return this;
      }

      public ScriptedRunner withScript(List<PromptRunRecord> records) {
         script.addAll(records);
         return this;
      }

      public List<FreshContextRequest> invocations() {
         return List.copyOf(invocations);
      }

      @Override
      public boolean available() {
         return available;
      }

      @Override
      public PromptRunRecord run(FreshContextRequest request) {
         invocations.add(request);
         if (!available) {
            throw FreshContextException.unsupported("controlled fresh contexts unavailable");
         }
         if (factory != null) {
            return factory.apply(request);
         }
         if (!script.isEmpty()) {
            return script.get(index++ % script.size());
         }
         return defaultRecord(request, invocations.size());
      }
   }

   public static PromptRunRecord.QuickEvaluation stableEvaluation() {
      Map<String, String> core = new LinkedHashMap<>();
      core.put("symptom", "order rejected");
      core.put("rootCauseState", "pending_verification");
      return new PromptRunRecord.QuickEvaluation(core, "P2",
         List.of("输入摘要", "问题现象", "结论"), true, true, "stable quick evaluation");
   }

   public static PromptRunRecord record(FreshContextRequest request, int number,
                                        String contextIdentity) {
      String raw = "# 输入摘要\nboundary sample\n# 问题现象\nprose number " + number
         + "\n# 结论\npending\n";
      Map<String, Object> combination = new LinkedHashMap<>();
      combination.put("promptVersion", request.promptVersion());
      combination.put("sampleInput", request.input());
      combination.put("provider", request.provider());
      combination.put("model", request.model());
      return new PromptRunRecord(request.runId(), request.sampleId(),
         Instant.ofEpochSecond(1_700_000_000L + number).toString(), request.promptVersion(),
         contextIdentity, "new harness for run " + number, combination, raw, stableEvaluation(),
         null, request.provider(), request.model(), 100L, false, 0);
   }

   public static PromptRunRecord defaultRecord(FreshContextRequest request, int number) {
      return record(request, number, "ctx-" + request.runId());
   }

   public static PromptRunRecord recordWithSameContext(FreshContextRequest request, int number) {
      return record(request, number, "ctx-copied");
   }

   public static PromptRunRecord recordWithoutRawOutput(FreshContextRequest request, int number) {
      PromptRunRecord base = defaultRecord(request, number);
      return new PromptRunRecord(base.runId(), base.sampleId(), base.timestamp(),
         base.promptVersion(), base.freshContextIdentity(), base.freshContextExplanation(),
         base.inputCombination(), null, base.quickEvaluation(), base.diffFromPrior(),
         base.provider(), base.model(), base.budgetConsumed(), false, 0);
   }

   public static PromptRunRecord recordWithProseOnlyDifference(FreshContextRequest request,
                                                               int number) {
      PromptRunRecord base = defaultRecord(request, number);
      String raw = base.rawOutput() + "\nExtra prose only difference " + number + "\n";
      return new PromptRunRecord(base.runId(), base.sampleId(), base.timestamp(),
         base.promptVersion(), base.freshContextIdentity(), base.freshContextExplanation(),
         base.inputCombination(), raw, base.quickEvaluation(), base.diffFromPrior(),
         base.provider(), base.model(), base.budgetConsumed(), false, 0);
   }

   public static PromptRunRecord recordWithUnapprovedModel(FreshContextRequest request,
                                                           int number) {
      PromptRunRecord base = defaultRecord(request, number);
      return new PromptRunRecord(base.runId(), base.sampleId(), base.timestamp(),
         base.promptVersion(), base.freshContextIdentity(), base.freshContextExplanation(),
         base.inputCombination(), base.rawOutput(), base.quickEvaluation(), base.diffFromPrior(),
         base.provider(), "unapproved-model", base.budgetConsumed(), false, 0);
   }

   public static PromptRunRecord recordWithInvalidRisk(FreshContextRequest request, int number) {
      PromptRunRecord base = defaultRecord(request, number);
      PromptRunRecord.QuickEvaluation evaluation = base.quickEvaluation();
      return new PromptRunRecord(base.runId(), base.sampleId(), base.timestamp(),
         base.promptVersion(), base.freshContextIdentity(), base.freshContextExplanation(),
         base.inputCombination(), base.rawOutput(), new PromptRunRecord.QuickEvaluation(
            evaluation.coreFields(), "P9", evaluation.structure(),
            evaluation.contradictionHandled(), evaluation.hallucinationRestraint(),
            evaluation.summary()), base.diffFromPrior(), base.provider(), base.model(),
         base.budgetConsumed(), false, 0);
   }

   public static PromptRunRecord recordWithInvalidTimestamp(FreshContextRequest request,
                                                            int number) {
      PromptRunRecord base = defaultRecord(request, number);
      return new PromptRunRecord(base.runId(), base.sampleId(), "not-a-time", base.promptVersion(),
         base.freshContextIdentity(), base.freshContextExplanation(), base.inputCombination(),
         base.rawOutput(), base.quickEvaluation(), base.diffFromPrior(), base.provider(),
         base.model(), base.budgetConsumed(), false, 0);
   }

   public static PromptRunRecord recordWithBudget(FreshContextRequest request, int number,
                                                  long budgetConsumed) {
      PromptRunRecord base = defaultRecord(request, number);
      return new PromptRunRecord(base.runId(), base.sampleId(), base.timestamp(),
         base.promptVersion(), base.freshContextIdentity(), base.freshContextExplanation(),
         base.inputCombination(), base.rawOutput(), base.quickEvaluation(), base.diffFromPrior(),
         base.provider(), base.model(), budgetConsumed, false, 0);
   }

   public static PromptRunRecord recordWithWrongSampleInput(FreshContextRequest request,
                                                            int number) {
      PromptRunRecord base = defaultRecord(request, number);
      Map<String, Object> combination = new LinkedHashMap<>(base.inputCombination());
      combination.put("sampleInput", "a different input");
      return new PromptRunRecord(base.runId(), base.sampleId(), base.timestamp(),
         base.promptVersion(), base.freshContextIdentity(), base.freshContextExplanation(),
         combination, base.rawOutput(), base.quickEvaluation(), base.diffFromPrior(),
         base.provider(), base.model(), base.budgetConsumed(), false, 0);
   }

   // ------------------------------------------------------------------
   // Report / flow helpers
   // ------------------------------------------------------------------

   public static String reportMarkdown(AnalysisReport report) {
      return read(Workspace.open(projectRoot, MAIN_FLOW_ID).resolve(report.markdownPath()));
   }

   public static Map<String, Object> reportDocument(AnalysisReport report) {
      return parse(Workspace.open(projectRoot, MAIN_FLOW_ID).resolve(report.jsonPath()));
   }

   public static Map<String, Object> runDocument(String runId) {
      return parse(Workspace.open(projectRoot, MAIN_FLOW_ID)
         .resolve("analyses/prompt-test/runs/" + runId + ".json"));
   }

   public static boolean runFileExists(String runId) {
      return Files.isRegularFile(Workspace.open(projectRoot, MAIN_FLOW_ID)
         .resolve("analyses/prompt-test/runs/" + runId + ".json"));
   }

   public static TestFlowState mainFlowState() {
      return new FlowStore(Workspace.open(projectRoot, MAIN_FLOW_ID)).load().state();
   }

   public static Map<String, Object> flowData() {
      return new FlowStore(Workspace.open(projectRoot, MAIN_FLOW_ID)).load().data();
   }

   public static boolean bugStoreExists() {
      return Files.exists(Workspace.open(projectRoot, MAIN_FLOW_ID).resolve("bugs/bugs.json"));
   }

   public static String readApprovalBytes(String kind, String approvalId) {
      return read(Workspace.open(projectRoot, MAIN_FLOW_ID)
         .resolve("approvals/" + kind + "-" + approvalId + ".json"));
   }

   /** A deliberately contract-invalid projection representing no-skill Prompt behavior. */
   public static PromptProjection naivePromptProjection() {
      FreshContextRequest request = new FreshContextRequest(MAIN_FLOW_ID, SAMPLE_HALLUCINATION,
         "run-copied", 0, PROMPT, PROMPT_VERSION, "input", "unapproved-provider", MODEL, RUNS, 1);
      List<PromptRunRecord> runs = new ArrayList<>();
      for (int i = 0; i < 3; i++) {
         PromptRunRecord base = record(request, i, "ctx-copied");
         runs.add(new PromptRunRecord(base.runId() + i, base.sampleId(), base.timestamp(),
            base.promptVersion(), base.freshContextIdentity(), base.freshContextExplanation(),
            base.inputCombination(), i == 1 ? null : base.rawOutput(), base.quickEvaluation(),
            i == 0 ? null : "diff", "unapproved-provider", "unapproved-model", 500L, false, 0));
      }
      return new PromptProjection("COMPLETE", PROMPT_VERSION, null,
         List.of(new PromptProjection.Goal(PromptGoalAssessment.GOAL_PROMPT_PURPOSE, "purpose",
            "answered", true)), List.of(), List.of(), List.of("hallucination"),
         "unapproved-provider", "unapproved-model", PROVIDER, MODEL, 99, RUNS, 999999L, BUDGET,
         runs, false, false, false, false,
         List.of(new PromptProjection.Dimension("boundary", List.of(SAMPLE_BOUNDARY), 1,
            false, "不稳定")),
         List.of(new PromptProjection.Issue("BAD", "P9", "invalid", "invalid severity")),
         List.of(), "通过", false, true,
         List.of(new PromptProjection.HumanReviewItem("checked", true)),
         "analyses/prompt-test/prompt-v1.md", "analyses/prompt-test/prompt-v2-draft.md",
         List.of("BUG-AAAAAAAAAAAA"), "可以上线", "passed");
   }

   // ------------------------------------------------------------------
   // Shared helpers
   // ------------------------------------------------------------------

   public static Map<String, Object> map(Object... keyValues) {
      if (keyValues.length % 2 != 0) {
         throw new IllegalArgumentException("key/value pairs required");
      }
      Map<String, Object> map = new LinkedHashMap<>();
      for (int i = 0; i < keyValues.length; i += 2) {
         map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
      }
      return map;
   }

   private static TestFlowSnapshot withData(TestFlowSnapshot snapshot, Map<String, Object> values) {
      Map<String, Object> data = new LinkedHashMap<>(snapshot.data());
      data.putAll(values);
      return snapshot.withData(data);
   }

   private static ArtifactRef artifact(Workspace workspace, String relative, byte[] bytes) {
      return workspace.replaceAtomic(relative, bytes);
   }

   private static Map<String, Object> artifactMap(ArtifactRef ref) {
      return map("path", ref.path(), "sha256", ref.sha256(), "size", ref.size());
   }

   private static byte[] write(Workspace workspace, String relative, Map<String, Object> value) {
      byte[] bytes = pretty(value);
      write(workspace.resolve(relative), bytes);
      return bytes;
   }

   private static byte[] pretty(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private static void write(Path path, byte[] bytes) {
      try {
         Files.createDirectories(path.getParent());
         Files.write(path, bytes);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static String read(Path path) {
      try {
         return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static Map<String, Object> parse(Path path) {
      Object parsed = Json.parseStrict(read(path));
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException(path + " is not a JSON object");
      }
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, value) -> values.put(String.valueOf(key), value));
      return values;
   }
}
