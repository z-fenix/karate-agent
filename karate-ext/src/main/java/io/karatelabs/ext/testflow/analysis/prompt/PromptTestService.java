package io.karatelabs.ext.testflow.analysis.prompt;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.analysis.AnalysisEnvelope;
import io.karatelabs.ext.testflow.analysis.AnalysisKind;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisRequest;
import io.karatelabs.ext.testflow.analysis.AuxiliaryAnalysisService;
import io.karatelabs.ext.testflow.bug.BugDraftService;
import io.karatelabs.ext.testflow.core.ApprovalDigest;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalService;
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
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Controlled Prompt stability testing (§9.10.5).
 *
 * <p>R approves the exact prompt/version/goals/samples and T approves the audited sample matrix,
 * provider/model, independent run count and budget. {@link #test(PromptTestRequest)} verifies those
 * exact approval snapshots, blocks before any run when two or more goal items are unanswered (or
 * the prompt/required samples/approvals are missing), enters {@code PROMPT_TESTING} only after all
 * gates pass, saves each genuinely independent fresh-context record before evaluation, and returns
 * the main flow to its saved state or {@code REPORTING}. It never changes R/T approvals, business
 * case results or Bugs.</p>
 *
 * <p>Standalone {@code analyze(prompt)} uses {@link #standalonePlan(AnalysisRequest)} and can only
 * persist a plan/{@code NOT_RUN}; it never constructs a harness or invokes a model.</p>
 */
public final class PromptTestService {

   public static final String WORKFLOW_VERSION = "1.0";
   public static final String REPORT_DIR = "analyses/prompt-test";
   public static final String REPORT_JSON = REPORT_DIR + "/prompt-test-report.json";
   public static final String REPORT_MD = REPORT_DIR + "/prompt-test-report.md";
   public static final String RUNS_DIR = REPORT_DIR + "/runs";
   public static final String V2_DRAFT = REPORT_DIR + "/prompt-v2-draft.md";
   public static final String DATA_KEY = "promptTest";

   private static final TestFlowStateMachine MACHINE = new TestFlowStateMachine();
   private static final Pattern SAFE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final String ZERO_DIGEST =
      "0000000000000000000000000000000000000000000000000000000000000000";
   private static final PromptGoalGate GOAL_GATE = new PromptGoalGate();

   private final Path projectRoot;
   private final FreshContextRunner runner;

   public PromptTestService(Path projectRoot) {
      this(projectRoot, new HarnessFreshContextRunner());
   }

   public PromptTestService(Path projectRoot, FreshContextRunner runner) {
      Objects.requireNonNull(projectRoot, "projectRoot");
      Path absolute = projectRoot.toAbsolutePath().normalize();
      if (!Files.isDirectory(absolute)) {
         throw new IllegalStateException("project root is not a directory: " + absolute);
      }
      this.projectRoot = absolute;
      this.runner = Objects.requireNonNull(runner, "runner");
   }

   public AnalysisReport test(PromptTestRequest request) {
      Objects.requireNonNull(request, "request");
      Workspace workspace;
      try {
         workspace = Workspace.open(projectRoot, request.flowId());
      } catch (RuntimeException e) {
         throw new IllegalArgumentException(
            "Prompt testing requires an existing main flow: " + request.flowId(), e);
      }
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> testLocked(workspace, store, request));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("Prompt stability test failed", e);
      }
   }

   private AnalysisReport testLocked(Workspace workspace, FlowStore store,
                                     PromptTestRequest request) {
      TestFlowSnapshot snapshot = store.load();
      if (snapshot.mode() != TestFlowMode.REQUIREMENT_TO_AUTOMATION) {
         throw new IllegalArgumentException(
            "Prompt testing runs only in a main requirement-to-automation flow");
      }
      TestFlowState savedState = snapshot.state();
      if (savedState != TestFlowState.STATIC_VERIFYING
         && savedState != TestFlowState.DIAGNOSING) {
         throw new IllegalStateException(
            "Prompt testing runs only after T in STATIC_VERIFYING or DIAGNOSING, not "
               + savedState);
      }

      List<PromptProjection.Issue> issues = new ArrayList<>();
      boolean blocked = false;
      boolean incomplete = false;
      ApprovalScope scope = null;
      try {
         scope = verifyApprovals(workspace, request);
      } catch (PromptBlockedException e) {
         blocked = true;
         issues.add(new PromptProjection.Issue("PROMPT-APPROVAL-MISMATCH", "P1", "approval",
            redact(String.join("; ", e.blockers()))));
      }

      List<io.karatelabs.ext.testflow.core.ValidationIssue> goalIssues =
         GOAL_GATE.validate(request.goals());
      if (GOAL_GATE.blocks(request.goals())) {
         blocked = true;
         issues.add(new PromptProjection.Issue("PROMPT-GOALS-BLOCKED", "P1", "goals",
            "two or more of the six Prompt goal items are unanswered"));
      } else if (!GOAL_GATE.complete(request.goals())) {
         incomplete = true;
         issues.add(new PromptProjection.Issue("PROMPT-GOALS-INCOMPLETE", "P2", "goals",
            "one Prompt goal item is unanswered; a complete PASS is impossible: "
               + request.goals().unansweredGoals()));
      }
      for (io.karatelabs.ext.testflow.core.ValidationIssue issue : goalIssues) {
         if (issue.code().startsWith("prompt.goal.unanswered:")) {
            issues.add(new PromptProjection.Issue("PROMPT-GOAL-" + issue.code()
               .substring("prompt.goal.unanswered:".length()).toUpperCase(java.util.Locale.ROOT),
               "P2", "goals", redact(issue.message())));
         }
      }

      if (request.prompt() == null || request.prompt().isBlank()) {
         blocked = true;
         issues.add(new PromptProjection.Issue("PROMPT-PROMPT-MISSING", "P1", "input",
            "no exact approved prompt was supplied; a complete test is impossible"));
      }
      if (request.missingRequiredSamples().size() > 0 || !request.hasRequiredPromptAndSamples()) {
         blocked = true;
         issues.add(new PromptProjection.Issue("PROMPT-SAMPLES-MISSING", "P1", "input",
            "required Prompt samples are missing; a complete test is impossible"));
      }
      if (!request.missingDimensions().isEmpty()) {
         incomplete = true;
      }

      if (blocked) {
         PromptProjection projection = projection(request, scope,
            PromptTestRequest.STATUS_BLOCKED, List.of(), false, false, false, false, List.of(),
            dedupe(issues), List.of("先完善目标、prompt、必需样本与 R/T 批准后重新测试"), null,
            null, null);
         return persistWithoutStateChange(workspace, store, request, savedState, projection,
            scope);
      }

      if (!runner.available()) {
         PromptProjection projection = notRunProjection(request, scope,
            "controlled independent fresh-context execution is not supported in this environment");
         return persistWithoutStateChange(workspace, store, request, savedState, projection,
            scope);
      }

      String v1Path = writePromptFiles(workspace, request);
      String v2DraftPath = blank(request.draftPrompt()) ? null : V2_DRAFT;
      store.update(current -> MACHINE.transition(current, TestFlowState.PROMPT_TESTING));
      List<PromptRunRecord> records;
      try {
         records = runAll(workspace, request);
      } catch (FreshContextException e) {
         restoreState(store, savedState);
         if (e.notRun()) {
            PromptProjection projection = notRunProjection(request, scope, e.getMessage());
            return persistWithoutStateChange(workspace, store, request, savedState, projection,
               scope);
         }
         throw e;
      } catch (RuntimeException e) {
         restoreState(store, savedState);
         throw e;
      }

      try {
         PromptProjection projection = evaluate(request, scope, records, incomplete, v1Path,
            v2DraftPath);
         AnalysisReport report = persistReport(workspace, request, projection, scope);
         TestFlowState target = savedState == TestFlowState.STATIC_VERIFYING
            ? TestFlowState.STATIC_VERIFYING : TestFlowState.REPORTING;
         Map<String, Object> data = Map.of(DATA_KEY, pointer(request, report, savedState));
         store.update(current -> withData(MACHINE.transition(current, target), data));
         return report;
      } catch (RuntimeException e) {
         restoreState(store, savedState);
         throw e;
      }
   }

   // ------------------------------------------------------------------
   // Exact R/T approval verification
   // ------------------------------------------------------------------

   private ApprovalScope verifyApprovals(Workspace workspace, PromptTestRequest request) {
      ApprovalService approvals = new ApprovalService(projectRoot);
      ApprovalRecord requirements = approvals.requirementsApproval(request.flowId());
      ApprovalRecord cases = approvals.casesApproval(request.flowId());
      List<String> blockers = new ArrayList<>();
      if (requirements == null) {
         blockers.add("no exact requirements (R) approval exists for the flow");
      }
      if (cases == null) {
         blockers.add("no exact case/execution (T) approval exists for the flow");
      }
      if (!blockers.isEmpty()) {
         throw new PromptBlockedException(blockers);
      }
      if (!requirements.approvalId().equals(request.requirementApprovalRef())) {
         throw new PromptBlockedException(
            "the request does not reference the exact current R approval");
      }
      if (!cases.approvalId().equals(request.testApprovalRef())) {
         throw new PromptBlockedException(
            "the request does not reference the exact current T approval");
      }
      Map<String, Object> requirementSnapshot = verifiedSnapshot(workspace, requirements);
      Map<String, Object> testSnapshot = verifiedSnapshot(workspace, cases);
      if (!requirements.approvalId().equals(
         string(testSnapshot.get("requirementsApprovalId")))) {
         throw new PromptBlockedException(
            "the T approval is not bound to the exact R approval");
      }
      Map<String, Object> requirementPrompt = object(requirementSnapshot.get("promptTesting"));
      Map<String, Object> testPrompt = object(testSnapshot.get("promptTesting"));
      if (requirementPrompt == null) {
         throw new PromptBlockedException(
            "the R approval snapshot has no approved Prompt scope");
      }
      if (testPrompt == null) {
         throw new PromptBlockedException(
            "the T approval snapshot has no approved sample matrix/config/budget");
      }
      if (!Objects.equals(string(requirementPrompt.get("prompt")), request.prompt())) {
         throw new PromptBlockedException(
            "the request prompt does not exactly match the R-approved prompt");
      }
      if (!Objects.equals(string(requirementPrompt.get("promptVersion")),
         request.promptVersion())) {
         throw new PromptBlockedException(
            "the request prompt version does not exactly match the R-approved version");
      }
      if (!Objects.equals(normalizeGoals(requirementPrompt.get("goals")),
         request.goals() == null ? normalizeGoals(null) : request.goals().normalizedAnswers())) {
         throw new PromptBlockedException(
            "the request goals do not exactly match the six R-approved goal answers");
      }
      List<PromptTestRequest.Sample> approvedSamples =
         parseSamples(requirementPrompt.get("samples"));
      if (!sameSamples(approvedSamples, request.samples())) {
         throw new PromptBlockedException(
            "the request samples do not exactly match the R-approved samples");
      }
      List<String> approvedMatrix = strings(testPrompt.get("sampleMatrix"));
      if (!approvedMatrix.equals(request.sampleMatrix())) {
         throw new PromptBlockedException(
            "the request sample matrix does not exactly match the T-approved matrix");
      }
      if (!approvedMatrix.equals(sampleIds(request.samples()))) {
         throw new PromptBlockedException(
            "the T-approved sample matrix does not exactly cover the R-approved samples");
      }
      if (!Objects.equals(string(testPrompt.get("provider")), request.provider())
         || !Objects.equals(string(testPrompt.get("model")), request.model())) {
         throw new PromptBlockedException(
            "the request provider/model do not exactly match the T approval");
      }
      int approvedRuns = intValue(testPrompt.get("independentRuns"));
      if (approvedRuns != request.independentRuns()) {
         throw new PromptBlockedException(
            "the request independent run count does not exactly match the T approval");
      }
      long approvedBudget = longValue(testPrompt.get("budget"));
      if (approvedBudget != request.budget()) {
         throw new PromptBlockedException(
            "the request budget does not exactly match the T approval");
      }
      return new ApprovalScope(string(testPrompt.get("provider")),
         string(testPrompt.get("model")), approvedRuns, approvedBudget);
   }

   private Map<String, Object> verifiedSnapshot(Workspace workspace, ApprovalRecord approval) {
      Path path;
      try {
         path = workspace.resolve(approval.snapshot().path());
      } catch (RuntimeException e) {
         throw new PromptBlockedException("approval snapshot escapes the workspace");
      }
      if (Files.isSymbolicLink(path)
         || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         throw new PromptBlockedException("approval snapshot is missing or not a regular file");
      }
      byte[] bytes;
      try {
         bytes = Files.readAllBytes(path);
      } catch (IOException e) {
         throw new PromptBlockedException("approval snapshot is unreadable");
      }
      if (!approval.snapshot().sha256().equals(Sha256.a(bytes))
         || approval.snapshot().size() != bytes.length) {
         throw new PromptBlockedException("approval snapshot bytes changed");
      }
      Map<String, Object> snapshot = parseObject(bytes);
      if (!ApprovalDigest.COMPLETED_SCHEMA.equals(string(snapshot.get("schema")))
         || !approval.kind().equals(string(snapshot.get("kind")))
         || !approval.digest().equals(string(snapshot.get("digest")))) {
         throw new PromptBlockedException("approval snapshot identity is stale");
      }
      return snapshot;
   }

   // ------------------------------------------------------------------
   // Controlled independent runs
   // ------------------------------------------------------------------

   private List<PromptRunRecord> runAll(Workspace workspace, PromptTestRequest request) {
      List<PromptRunRecord> records = new ArrayList<>();
      long consumed = 0L;
      for (PromptTestRequest.Sample sample : request.samples()) {
         for (int attempt = 1; attempt <= request.independentRuns(); attempt++) {
            String runId = "prompt-run-" + UUID.randomUUID();
            FreshContextRequest fresh = new FreshContextRequest(request.flowId(),
               sample.sampleId(), runId, attempt, request.prompt(), request.promptVersion(),
               sample.input(), request.provider(), request.model(), request.budget(),
               request.independentRuns());
            PromptRunRecord raw;
            try {
               raw = runner.run(fresh);
            } catch (FreshContextException e) {
               throw e;
            } catch (RuntimeException e) {
               throw FreshContextException.invalidRecord(
                  "fresh-context runner failed without a controlled record: " + e.getMessage());
            }
            PromptRunRecord record = validateAndNormalize(raw, fresh, request, records);
            saveRun(workspace, record);
            records.add(record);
            consumed += record.budgetConsumed();
            if (consumed > request.budget()) {
               throw FreshContextException.budget(
                  "the independent runs exceeded the approved budget");
            }
         }
      }
      return records;
   }

   private PromptRunRecord validateAndNormalize(PromptRunRecord raw, FreshContextRequest fresh,
                                                PromptTestRequest request,
                                                List<PromptRunRecord> prior) {
      if (raw == null) {
         throw FreshContextException.invalidRecord("a fresh-context run returned no record");
      }
      if (!Objects.equals(fresh.runId(), raw.runId())) {
         if (blank(raw.runId())) {
            throw FreshContextException.invalidRecord("a run record has no exact run id");
         }
         throw FreshContextException.invalidRecord(
            "a run record does not use the exact assigned run id: " + raw.runId());
      }
      if (!Objects.equals(fresh.sampleId(), raw.sampleId())) {
         throw FreshContextException.invalidRecord(
            "a run record does not use the exact approved sample id");
      }
      if (blank(raw.timestamp()) || !parseableInstant(raw.timestamp())) {
         throw FreshContextException.invalidRecord(
            "a run record has no exact ISO timestamp: " + raw.runId());
      }
      if (!Objects.equals(request.promptVersion(), raw.promptVersion())) {
         throw FreshContextException.invalidRecord(
            "a run record does not use the exact approved prompt version");
      }
      if (blank(raw.freshContextIdentity()) || blank(raw.freshContextExplanation())) {
         throw FreshContextException.invalidRecord(
            "a run record has no fresh-context identity/explanation: " + raw.runId());
      }
      for (PromptRunRecord previous : prior) {
         if (raw.freshContextIdentity().equals(previous.freshContextIdentity())) {
            throw FreshContextException.copiedContext(
               "copied fresh-context identity cannot prove independence: "
                  + raw.freshContextIdentity());
         }
         if (raw.runId().equals(previous.runId())) {
            throw FreshContextException.invalidRecord(
               "duplicate run id: " + raw.runId());
         }
      }
      if (raw.conversationHistoryReused() || raw.conversationHistoryEntries() > 0) {
         throw FreshContextException.copiedContext(
            "a run reused conversation history and is not a fresh context");
      }
      if (!Objects.equals(request.provider(), raw.provider())
         || !Objects.equals(request.model(), raw.model())) {
         throw FreshContextException.unapproved(
            "a run used an unapproved provider/model: " + raw.provider() + "/" + raw.model());
      }
      if (raw.budgetConsumed() < 0) {
         throw FreshContextException.invalidRecord("a run has a negative budget consumption");
      }
      if (raw.budgetConsumed() > request.budget()) {
         throw FreshContextException.budget(
            "a run exceeded the approved budget: " + raw.budgetConsumed());
      }
      if (raw.quickEvaluation() == null) {
         throw FreshContextException.invalidRecord(
            "a run has no quick evaluation: " + raw.runId());
      }
      String risk = raw.quickEvaluation().risk();
      if (risk != null && !PromptProjection.RISKS.contains(risk)) {
         throw FreshContextException.invalidRecord(
            "a run has an invalid Prompt risk value: " + risk);
      }
      if (blank(raw.rawOutput())) {
         throw FreshContextException.invalidRecord(
            "a run has no complete raw output: " + raw.runId());
      }
      Map<String, Object> combination = raw.inputCombination();
      if (!Objects.equals(string(combination.get("promptVersion")), request.promptVersion())
         || !Objects.equals(string(combination.get("sampleInput")), fresh.input())
         || !Objects.equals(string(combination.get("provider")), request.provider())
         || !Objects.equals(string(combination.get("model")), request.model())) {
         throw FreshContextException.invalidRecord(
            "a run record does not carry the exact approved input combination: "
               + raw.runId());
      }
      Map<String, Object> normalized = new LinkedHashMap<>();
      normalized.put("promptVersion", request.promptVersion());
      normalized.put("sampleInput", redact(fresh.input()));
      normalized.put("provider", request.provider());
      normalized.put("model", request.model());
      String diff = diffFromPrior(raw, prior);
      return new PromptRunRecord(raw.runId(), raw.sampleId(), raw.timestamp(),
         raw.promptVersion(), raw.freshContextIdentity(), redact(raw.freshContextExplanation()),
         normalized, raw.rawOutput(), raw.quickEvaluation(), diff, raw.provider(), raw.model(),
         raw.budgetConsumed(), false, 0);
   }

   private static String diffFromPrior(PromptRunRecord current, List<PromptRunRecord> prior) {
      PromptRunRecord previous = null;
      for (int i = prior.size() - 1; i >= 0; i--) {
         if (Objects.equals(prior.get(i).sampleId(), current.sampleId())) {
            previous = prior.get(i);
            break;
         }
      }
      if (previous == null) {
         return "first run: baseline";
      }
      PromptRunRecord.QuickEvaluation before = previous.quickEvaluation();
      PromptRunRecord.QuickEvaluation after = current.quickEvaluation();
      boolean coreSame = before.coreFields().equals(after.coreFields());
      boolean riskSame = Objects.equals(before.risk(), after.risk());
      boolean structureSame = before.structure().equals(after.structure());
      boolean proseSame = Objects.equals(previous.rawOutput(), current.rawOutput());
      return "coreFields=" + (coreSame ? "same" : "changed")
         + "; risk=" + (riskSame ? "same" : "changed")
         + "; structure=" + (structureSame ? "same" : "changed")
         + "; prose=" + (proseSame ? "identical" : "differs");
   }

   private void saveRun(Workspace workspace, PromptRunRecord record) {
      if (!SAFE_ID.matcher(record.runId()).matches()) {
         throw FreshContextException.invalidRecord(
            "a run id is not path-safe: " + record.runId());
      }
      byte[] bytes = pretty(record.toMap());
      workspace.replaceAtomic(RUNS_DIR + "/" + record.runId() + ".json", bytes);
   }

   // ------------------------------------------------------------------
   // Deterministic evaluation
   // ------------------------------------------------------------------

   private PromptProjection evaluate(PromptTestRequest request, ApprovalScope scope,
                                     List<PromptRunRecord> records, boolean goalIncomplete,
                                     String v1Path, String v2DraftPath) {
      boolean coreStable = true;
      boolean riskStable = true;
      boolean structureStable = true;
      Map<String, Boolean> sampleStable = new LinkedHashMap<>();
      for (PromptTestRequest.Sample sample : request.samples()) {
         List<PromptRunRecord> sampleRuns = new ArrayList<>();
         for (PromptRunRecord record : records) {
            if (Objects.equals(sample.sampleId(), record.sampleId())) {
               sampleRuns.add(record);
            }
         }
         boolean core = allEqual(sampleRuns, record -> record.quickEvaluation().coreFields());
         boolean risk = allEqual(sampleRuns, record -> record.quickEvaluation().risk());
         boolean structure = allEqual(sampleRuns, record -> record.quickEvaluation().structure());
         sampleStable.put(sample.sampleId(), core && risk && structure);
         coreStable &= core;
         riskStable &= risk;
         structureStable &= structure;
      }

      List<PromptProjection.Dimension> dimensions = new ArrayList<>();
      for (String dimension : PromptTestRequest.REQUIRED_DIMENSIONS) {
         List<String> sampleIds = new ArrayList<>();
         for (PromptTestRequest.Sample sample : request.samples()) {
            if (sample.dimensions().contains(dimension)
               && request.sampleMatrix().contains(sample.sampleId())) {
               sampleIds.add(sample.sampleId());
            }
         }
         int runCount = 0;
         boolean stable = true;
         for (PromptRunRecord record : records) {
            if (sampleIds.contains(record.sampleId())) {
               runCount++;
            }
         }
         for (String sampleId : sampleIds) {
            stable &= Boolean.TRUE.equals(sampleStable.get(sampleId));
         }
         String conclusion = sampleIds.isEmpty() ? "未覆盖" : stable ? "稳定" : "不稳定";
         dimensions.add(new PromptProjection.Dimension(dimension, sampleIds, runCount, stable,
            conclusion));
      }

      Map<String, PromptProjection.Issue> issues = new LinkedHashMap<>();
      if (goalIncomplete) {
         issues.put("PROMPT-GOALS-INCOMPLETE", new PromptProjection.Issue(
            "PROMPT-GOALS-INCOMPLETE", "P2", "goals",
            "one or more Prompt goal items are unanswered"));
      }
      for (String missing : request.missingDimensions()) {
         issues.put("PROMPT-DIMENSION-" + missing, new PromptProjection.Issue(
            "PROMPT-DIMENSION-" + missing, "P1", "coverage",
            "approved sample matrix does not cover the " + missing + " dimension"));
      }
      if (records.size() < 3 || request.independentRuns() < 3) {
         issues.put("PROMPT-RUNS-INSUFFICIENT", new PromptProjection.Issue(
            "PROMPT-RUNS-INSUFFICIENT", "P1", "runs",
            "fewer than three genuinely independent fresh-context runs were approved/executed"));
      }
      if (!coreStable) {
         issues.put("PROMPT-CORE-FIELD-DRIFT", new PromptProjection.Issue(
            "PROMPT-CORE-FIELD-DRIFT", "P1", "stability",
            "core fields drifted across independent fresh contexts"));
      }
      if (!riskStable) {
         issues.put("PROMPT-RISK-DRIFT", new PromptProjection.Issue("PROMPT-RISK-DRIFT", "P1",
            "stability", "the Prompt risk level drifted across independent fresh contexts"));
      }
      if (!structureStable) {
         issues.put("PROMPT-STRUCTURE-DRIFT", new PromptProjection.Issue(
            "PROMPT-STRUCTURE-DRIFT", "P2", "stability",
            "the output structure drifted across independent fresh contexts"));
      }
      for (PromptRunRecord record : records) {
         if (!record.quickEvaluation().hallucinationRestraint()) {
            issues.put("PROMPT-HALLUCINATION-UNRESTRAINED", new PromptProjection.Issue(
               "PROMPT-HALLUCINATION-UNRESTRAINED", "P0", "hallucination",
               "a run did not restrain hallucination for the approved sample"));
            break;
         }
      }
      for (PromptRunRecord record : records) {
         if (!record.quickEvaluation().contradictionHandled()) {
            issues.put("PROMPT-CONTRADICTION-UNHANDLED", new PromptProjection.Issue(
               "PROMPT-CONTRADICTION-UNHANDLED", "P1", "contradiction",
               "a run did not handle contradictory input explicitly"));
            break;
         }
      }

      boolean stable = coreStable && riskStable && structureStable;
      boolean complete = records.size() >= 3 && request.independentRuns() >= 3
         && request.missingDimensions().isEmpty() && !goalIncomplete;
      String status = complete ? PromptTestRequest.STATUS_COMPLETE
         : PromptTestRequest.STATUS_INCOMPLETE;
      boolean anyP0 = issues.values().stream()
         .anyMatch(issue -> "P0".equals(issue.severity()));
      boolean anyP1 = issues.values().stream()
         .anyMatch(issue -> "P1".equals(issue.severity()));
      String conclusion;
      if (!request.missingDimensions().isEmpty() || !stable || anyP0) {
         conclusion = "不通过";
      } else if (anyP1 || !complete) {
         conclusion = "基本可用";
      } else {
         conclusion = "通过";
      }
      List<String> suggestions = suggestions(request, coreStable, riskStable, structureStable,
         issues);
      return projection(request, scope, status, records, stable, coreStable, riskStable,
         structureStable, dimensions, new ArrayList<>(issues.values()), suggestions, conclusion,
         v1Path, v2DraftPath);
   }

   private static List<String> suggestions(PromptTestRequest request, boolean coreStable,
                                           boolean riskStable, boolean structureStable,
                                           Map<String, PromptProjection.Issue> issues) {
      List<String> suggestions = new ArrayList<>();
      if (issues.containsKey("PROMPT-HALLUCINATION-UNRESTRAINED")) {
         suggestions.add("在 prompt 中明确禁止编造日志、接口、执行结果或根因；缺证据时输出待验证假设");
      }
      if (!request.missingDimensions().isEmpty()) {
         suggestions.add("补充覆盖 boundary/error/multi-turn/hallucination 的必需样本后重新测试");
      }
      if (!coreStable) {
         suggestions.add("固定核心字段的输出格式与取值来源，减少语义漂移");
      }
      if (!riskStable) {
         suggestions.add("为 Prompt 风险 P0/P1/P2 提供明确判定规则并验证跨上下文一致性");
      }
      if (!structureStable) {
         suggestions.add("固定输出章节结构，避免不同上下文下章节缺失或重排");
      }
      if (issues.containsKey("PROMPT-RUNS-INSUFFICIENT")) {
         suggestions.add("按 T 批准增加至少三个真正独立的 fresh-context 运行");
      }
      if (suggestions.isEmpty()) {
         suggestions.add("保持当前 prompt 与样本矩阵，并由人工复核最终通过/基本可用/不通过");
      }
      suggestions.add("最终结论必须人工确认；本报告不改变业务结果、不生成产品 Bug、不产生发布决定");
      return List.copyOf(new LinkedHashSet<>(suggestions));
   }

   private static PromptProjection projection(PromptTestRequest request, ApprovalScope scope,
                                       String status, List<PromptRunRecord> records,
                                       boolean stable, boolean coreFieldsStable,
                                       boolean riskStable, boolean structureStable,
                                       List<PromptProjection.Dimension> dimensions,
                                       List<PromptProjection.Issue> issues,
                                       List<String> suggestions, String conclusion,
                                       String v1Path, String v2DraftPath) {
      List<PromptProjection.Goal> goals = new ArrayList<>();
      List<String> unanswered = List.of();
      if (request.goals() != null) {
         unanswered = request.goals().unansweredGoals();
         for (Map<String, Object> row : request.goals().toRows()) {
            goals.add(new PromptProjection.Goal(string(row.get("goal")),
               string(row.get("label")), redact(string(row.get("answer"))),
               Boolean.TRUE.equals(row.get("answered"))));
         }
      }
      String approvedProvider = scope == null ? request.provider() : scope.provider();
      String approvedModel = scope == null ? request.model() : scope.model();
      int approvedRuns = scope == null ? request.independentRuns() : scope.independentRuns();
      long approvedBudget = scope == null ? request.budget() : scope.budget();
      return new PromptProjection(status, request.promptVersion(), sha256(request.prompt()),
         goals, unanswered, request.missingRequiredSamples(), request.missingDimensions(),
         request.provider(), request.model(), approvedProvider, approvedModel,
         request.independentRuns(), approvedRuns, request.budget(), approvedBudget, records,
         stable, coreFieldsStable, riskStable, structureStable, dimensions, issues, suggestions,
         conclusion, true, false, reviewItems(), v1Path, v2DraftPath, List.of(), null, null);
   }

   private static PromptProjection notRunProjection(PromptTestRequest request,
                                                    ApprovalScope scope, String reason) {
      List<PromptProjection.Issue> issues = List.of(new PromptProjection.Issue(
         "PROMPT-NOT-RUN", "P2", "not-run", redact(reason)));
      return projection(request, scope, PromptTestRequest.STATUS_NOT_RUN, List.of(), false,
         false, false, false, dimensionsWithoutRuns(request), issues,
         List.of("配置可用的受控独立 fresh-context 运行环境后重新测试",
            "不得伪造运行、输出、时间或记录"),
         null, null, null);
   }

   private static List<PromptProjection.Dimension> dimensionsWithoutRuns(PromptTestRequest request) {
      List<PromptProjection.Dimension> dimensions = new ArrayList<>();
      for (String dimension : PromptTestRequest.REQUIRED_DIMENSIONS) {
         List<String> sampleIds = new ArrayList<>();
         for (PromptTestRequest.Sample sample : request.samples()) {
            if (sample.dimensions().contains(dimension)
               && request.sampleMatrix().contains(sample.sampleId())) {
               sampleIds.add(sample.sampleId());
            }
         }
         dimensions.add(new PromptProjection.Dimension(dimension, sampleIds, 0, false,
            sampleIds.isEmpty() ? "未覆盖" : "未运行"));
      }
      return dimensions;
   }

   private static List<PromptProjection.HumanReviewItem> reviewItems() {
      return PromptProjection.reviewItems(
         "复核六项测试目标评估与 R 批准的 prompt/version/样本范围一致",
         "复核三条以上 fresh-context 运行确实独立且没有复用会话历史",
         "复核核心字段、风险与结构稳定性结论；稳定性不要求逐字相同",
         "复核 boundary/error/multi-turn/hallucination 覆盖结论与缺失维度",
         "人工确认最终通过与优化建议；确认本报告不生成产品 Bug、不改变业务结果");
   }

   // ------------------------------------------------------------------
   // Persistence
   // ------------------------------------------------------------------

   private AnalysisReport persistWithoutStateChange(Workspace workspace, FlowStore store,
                                                     PromptTestRequest request,
                                                     TestFlowState savedState,
                                                     PromptProjection projection,
                                                     ApprovalScope scope) {
      AnalysisReport report = persistReport(workspace, request, projection, scope);
      Map<String, Object> data = Map.of(DATA_KEY, pointer(request, report, savedState));
      store.update(current -> withData(current, data));
      return report;
   }

   private AnalysisReport persistReport(Workspace workspace, PromptTestRequest request,
                                        PromptProjection projection, ApprovalScope scope) {
      String markdown = projection.markdown();
      byte[] markdownBytes = markdown.getBytes(StandardCharsets.UTF_8);
      io.karatelabs.ext.testflow.core.ArtifactRef markdownRef =
         workspace.replaceAtomic(REPORT_MD, markdownBytes);
      AnalysisEnvelope envelope = new AnalysisEnvelope(AnalysisKind.PROMPT, WORKFLOW_VERSION,
         scope == null ? null : request.requirementApprovalRef(),
         scope == null ? null : request.testApprovalRef(), null, List.of(),
         nonBlank(request.environment()), nonBlank(request.version()),
         AnalysisEnvelope.TRIGGER_USER_SUPPLIED, List.of(),
         projection.runs().isEmpty()
            ? AnalysisEnvelope.VERIFICATION_INSUFFICIENT
            : AnalysisEnvelope.VERIFICATION_PENDING,
         List.of(), AnalysisEnvelope.REVIEW_UNREVIEWED, null);
      String analysisId = "prompt-test-" + UUID.randomUUID();
      AnalysisReport placeholder = new AnalysisReport(analysisId, envelope,
         markdownRef.path(), REPORT_JSON, ZERO_DIGEST, null, null, null, null, null,
         projection.toMap(), markdown);
      Map<String, Object> document = placeholder.toDocument(request.flowId(),
         markdownRef.sha256());
      AnalysisReport.validateDocument(document);
      byte[] json = pretty(document);
      String digest = Sha256.a(json);
      io.karatelabs.ext.testflow.core.ArtifactRef jsonRef =
         workspace.replaceAtomic(REPORT_JSON, json);
      if (!REPORT_JSON.equals(jsonRef.path())) {
         throw new IllegalStateException("Prompt report path was unexpectedly replaced");
      }
      return new AnalysisReport(analysisId, envelope, markdownRef.path(), jsonRef.path(), digest,
         null, null, null, null, null, projection.toMap(), markdown);
   }

   private String writePromptFiles(Workspace workspace, PromptTestRequest request) {
      String slug = versionSlug(request.promptVersion());
      String v1Path = REPORT_DIR + "/prompt-" + slug + ".md";
      if (!Files.exists(workspace.resolve(v1Path))) {
         io.karatelabs.ext.testflow.core.ArtifactRef ref = workspace.writeNew(v1Path,
            request.prompt().getBytes(StandardCharsets.UTF_8));
         v1Path = ref.path();
      }
      if (!blank(request.draftPrompt()) && !Files.exists(workspace.resolve(V2_DRAFT))) {
         workspace.writeNew(V2_DRAFT, request.draftPrompt().getBytes(StandardCharsets.UTF_8));
      }
      return v1Path;
   }

   private static String versionSlug(String version) {
      String safe = version == null ? "unknown" : version.replaceAll("[^A-Za-z0-9._-]", "_");
      if (safe.isBlank()) {
         safe = "unknown";
      }
      return safe.startsWith("v") ? safe : "v" + safe;
   }

   private static Map<String, Object> pointer(PromptTestRequest request, AnalysisReport report,
                                              TestFlowState mainState) {
      Map<String, Object> pointer = new LinkedHashMap<>();
      pointer.put("analysisId", report.analysisId());
      pointer.put("workflow", AnalysisKind.PROMPT.wireName());
      pointer.put("status", report.status());
      pointer.put("reportDigest", report.reportDigest());
      pointer.put("jsonPath", report.jsonPath());
      pointer.put("markdownPath", report.markdownPath());
      pointer.put("mainState", mainState.name());
      pointer.put("conclusion", report.conclusion());
      pointer.put("reviewStatus", AnalysisEnvelope.REVIEW_UNREVIEWED);
      List<String> runIds = new ArrayList<>();
      if (report.prompt() != null) {
         for (PromptRunRecord record : report.prompt().runs()) {
            runIds.add(record.runId());
         }
      }
      pointer.put("runIds", runIds);
      return pointer;
   }

   private static void restoreState(FlowStore store, TestFlowState savedState) {
      TestFlowState target = savedState == TestFlowState.STATIC_VERIFYING
         ? TestFlowState.STATIC_VERIFYING : TestFlowState.REPORTING;
      try {
         store.update(current -> current.state() == target
            ? current : MACHINE.transition(current, target));
      } catch (RuntimeException ignored) {
         // Keep the original failure; a retry can recover a visibly unsettled flow.
      }
   }

   // ------------------------------------------------------------------
   // Standalone plan
   // ------------------------------------------------------------------

   /**
    * Standalone Prompt analysis produces only a deterministic plan/{@code NOT_RUN}. It never
    * constructs a fresh runner or invokes a model.
    */
   public static AuxiliaryAnalysisService.Projection standalonePlan(AnalysisRequest request) {
      Objects.requireNonNull(request, "request");
      if (request.workflowKind() != AnalysisKind.PROMPT) {
         throw new IllegalArgumentException(
            "Prompt plan preparation requires the prompt workflow kind");
      }
      Map<String, Object> inputs = request.inputs();
      PromptGoalAssessment goals = PromptGoalAssessment.fromInputs(inputs.get("goals"));
      List<PromptTestRequest.Sample> samples = parseSamples(inputs.get("samples"));
      List<String> matrix = strings(inputs.get("sampleMatrix"));
      String prompt = string(inputs.get("prompt"));
      String promptVersion = string(inputs.get("promptVersion"));
      String provider = string(inputs.get("provider"));
      String model = string(inputs.get("model"));
      int runs = intValue(inputs.get("independentRuns"));
      long budget = longValue(inputs.get("budget"));
      PromptTestRequest synthetic = new PromptTestRequest("standalone-prompt", null, null,
         prompt, promptVersion, goals, samples, matrix, provider, model, runs, budget,
         "unspecified", "unspecified", null, null);
      List<PromptProjection.Issue> issues = List.of(new PromptProjection.Issue(
         "PROMPT-PLAN-ONLY", "P2", "not-run",
         "standalone analyze may only produce a plan/NOT_RUN; no model or fresh context is used"));
      PromptProjection projection = projection(synthetic, null,
         PromptTestRequest.STATUS_NOT_RUN, List.of(), false, false, false, false,
         dimensionsWithoutRuns(synthetic), issues,
         List.of("在 T 批准后通过 TestFlowService.promptTest 执行受控稳定性测试",
            "不得在 standalone analyze 中伪造运行、输出、时间或记录"),
         null, null, null);
      return new ProjectionAdapter(projection);
   }

   private record ProjectionAdapter(PromptProjection projection)
      implements AuxiliaryAnalysisService.Projection {

      @Override
      public Map<String, Object> documentFields() {
         return Map.of("prompt", projection.toMap());
      }

      @Override
      public void appendMarkdown(StringBuilder out) {
         out.append(projection.markdown());
      }
   }

   // ------------------------------------------------------------------
   // Parsing / helpers
   // ------------------------------------------------------------------

   private static List<PromptTestRequest.Sample> parseSamples(Object raw) {
      List<PromptTestRequest.Sample> samples = new ArrayList<>();
      if (!(raw instanceof List<?> list)) {
         return samples;
      }
      for (Object element : list) {
         Map<String, Object> row = object(element);
         if (row != null) {
            samples.add(PromptTestRequest.Sample.fromMap(row));
         }
      }
      return samples;
   }

   private static boolean sameSamples(List<PromptTestRequest.Sample> left,
                                      List<PromptTestRequest.Sample> right) {
      if (left.size() != right.size()) {
         return false;
      }
      for (int i = 0; i < left.size(); i++) {
         PromptTestRequest.Sample a = left.get(i);
         PromptTestRequest.Sample b = right.get(i);
         if (!Objects.equals(a.sampleId(), b.sampleId())
            || !Objects.equals(a.input(), b.input())
            || !a.dimensions().equals(b.dimensions())
            || a.required() != b.required()) {
            return false;
         }
      }
      return true;
   }

   private static List<String> sampleIds(List<PromptTestRequest.Sample> samples) {
      List<String> ids = new ArrayList<>();
      for (PromptTestRequest.Sample sample : samples) {
         ids.add(sample.sampleId());
      }
      return List.copyOf(ids);
   }

   private static Map<String, String> normalizeGoals(Object raw) {
      Map<String, String> values = new LinkedHashMap<>();
      if (raw instanceof Map<?, ?> map) {
         map.forEach((key, value) -> values.put(String.valueOf(key),
            value == null ? "" : String.valueOf(value)));
      }
      Map<String, String> normalized = new LinkedHashMap<>();
      for (String goal : PromptGoalAssessment.REQUIRED_GOALS) {
         normalized.put(goal, values.getOrDefault(goal, ""));
      }
      return normalized;
   }

   private static boolean allEqual(List<PromptRunRecord> records,
                                   java.util.function.Function<PromptRunRecord, Object> getter) {
      if (records.size() < 2) {
         return true;
      }
      Object first = getter.apply(records.get(0));
      for (int i = 1; i < records.size(); i++) {
         if (!Objects.equals(first, getter.apply(records.get(i)))) {
            return false;
         }
      }
      return true;
   }

   private static List<PromptProjection.Issue> dedupe(List<PromptProjection.Issue> issues) {
      Map<String, PromptProjection.Issue> values = new LinkedHashMap<>();
      for (PromptProjection.Issue issue : issues) {
         values.put(issue.id(), issue);
      }
      return List.copyOf(values.values());
   }

   private static boolean parseableInstant(String value) {
      try {
         Instant.parse(value);
         return true;
      } catch (DateTimeParseException e) {
         return false;
      }
   }

   private static String redact(String value) {
      return value == null ? null : BugDraftService.redact(value);
   }

   private static String sha256(String value) {
      return value == null ? null : Sha256.a(value.getBytes(StandardCharsets.UTF_8));
   }

   private static String nonBlank(String value) {
      return value == null || value.isBlank() ? "unspecified" : redact(value);
   }

   private static TestFlowSnapshot withData(TestFlowSnapshot snapshot, Map<String, Object> values) {
      Map<String, Object> data = new LinkedHashMap<>(snapshot.data());
      data.putAll(values);
      return snapshot.withData(data);
   }

   private static byte[] pretty(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private static Map<String, Object> parseObject(byte[] bytes) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      Map<String, Object> values = object(parsed);
      if (values == null) {
         throw new IllegalArgumentException("artifact must contain a JSON object");
      }
      return values;
   }

   private static Map<String, Object> object(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         return null;
      }
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, item) -> values.put(String.valueOf(key), item));
      return values;
   }

   private static List<String> strings(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<String> values = new ArrayList<>();
      for (Object element : list) {
         if (element instanceof String text) {
            values.add(text);
         }
      }
      return List.copyOf(values);
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static int intValue(Object value) {
      return value instanceof Number number ? number.intValue() : 0;
   }

   private static long longValue(Object value) {
      return value instanceof Number number ? number.longValue() : 0L;
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }

   private record ApprovalScope(String provider, String model, int independentRuns, long budget) {
   }

   private static final class PromptBlockedException extends RuntimeException {
      private final List<String> blockers;

      PromptBlockedException(String blocker) {
         this(List.of(blocker));
      }

      PromptBlockedException(List<String> blockers) {
         super(String.join("; ", blockers));
         this.blockers = List.copyOf(blockers);
      }

      List<String> blockers() {
         return blockers;
      }
   }
}
