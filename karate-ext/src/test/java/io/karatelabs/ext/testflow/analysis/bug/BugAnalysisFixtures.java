package io.karatelabs.ext.testflow.analysis.bug;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisReviewService;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.ApprovalFixtures;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import io.karatelabs.ext.testflow.design.CaseAudit;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex;
import io.karatelabs.ext.testflow.execution.ExecutionEvidenceLinker;
import io.karatelabs.ext.testflow.execution.FormalRunBatch;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.ext.testflow.execution.RunFixtures;
import io.karatelabs.ext.testflow.execution.RunRecord;
import io.karatelabs.ext.testflow.execution.SuiteRequest;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/**
 * Deterministic Bug-analysis fixtures.
 *
 * <p>Every value is explicit test data. The formal-handoff fixture builds the real production
 * chain (R/T approvals, canonical case, approved manifest, settled failed formal run, exact
 * receipt, canonical failure and flow-bound formal batch history) so the analysis workflow is
 * exercised against the same evidence the Plan 03 gate verifies. No fixture runs a test, browser,
 * model, network socket, tracker or database.</p>
 */
public final class BugAnalysisFixtures {

   public static final String ANALYSIS_FLOW = "bug-analysis-1";
   public static final String HIGH_BUG = "HIST-HIGH-001";
   public static final String MEDIUM_BUG = "HIST-MEDIUM-001";
   public static final String LOW_BUG = "HIST-LOW-001";
   public static final String NO_MATCH_BUG = "HIST-NONE-001";
   public static final String HISTORICAL_BUG_PREFIXED_ID = "BUG-HIST-001";
   public static final String ROOT_CAUSE_HYPOTHESIS = "数据库连接池耗尽";
   public static final String TITLE = "支付回调返回 500 且订单状态未更新";
   public static final String ACTUAL = "回调返回 500 INTERNAL_ERROR，订单仍为待支付";
   public static final String EXPECTED = "回调返回 200，订单状态更新为已支付";
   public static final String LOG_SIGNATURE = "lock wait timeout";
   public static final String TRACE_ID = "TRACE-B";

   public static final String FORMAL_RUN_ID = "formal-bug-analysis-1";
   public static final String FORMAL_FAILURE_REF_SUFFIX = "failures/" + FORMAL_RUN_ID + ".json";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private static Path projectRoot;
   private static BugAnalysisWorkflow workflow;
   private static Workspace formalSource;

   private BugAnalysisFixtures() {
   }

   public static void install(Path root) {
      projectRoot = root.toAbsolutePath().normalize();
      workflow = new BugAnalysisWorkflow(projectRoot);
   }

   public static Path projectRoot() {
      return projectRoot;
   }

   public static BugAnalysisWorkflow workflow() {
      return workflow;
   }

   /** Complete external input with a high/medium/low historical library. */
   public static BugAnalysisInput completeExternalInput() {
      return new BugAnalysisInput(ANALYSIS_FLOW, TITLE, "staging", "2.1.0",
         List.of("1. 创建订单", "2. 触发支付回调", "3. 查询订单状态"),
         ACTUAL, EXPECTED, null,
         List.of("用户反馈支付回调后订单状态未变化"),
         List.of("超时", "500"), List.of("支付", "订单"),
         "2026-11-11T10:00:00Z ERROR payment-service traceId=" + TRACE_ID
            + " java.sql.SQLException: Lock wait timeout exceeded",
         "POST /api/payment/callback -> 500 INTERNAL_ERROR", null, TRACE_ID,
         LOG_SIGNATURE, List.of(), historicalBugs(), "user_supplied", null, List.of());
   }

   /** Complete required inputs but no logs, API response or SQL evidence. */
   public static BugAnalysisInput completeExternalWithoutTechnicalEvidence() {
      return new BugAnalysisInput("bug-analysis-no-tech", TITLE, "staging", "2.1.0",
         List.of("1. 创建订单", "2. 触发支付回调"),
         ACTUAL, EXPECTED, null, List.of(),
         List.of("超时", "500"), List.of("支付", "订单"),
         null, null, null, null, null, List.of(), historicalBugs(),
         "user_supplied", null, List.of());
   }

   /** Reproduction steps and actual result are missing: only extracted facts/clarifications. */
   public static BugAnalysisInput missingRequiredInput() {
      return new BugAnalysisInput("bug-analysis-missing", TITLE, "staging", "2.1.0",
         List.of(), null, EXPECTED, null,
         List.of("用户提供了一部分现象描述"),
         List.of("超时"), List.of("支付"), null, null, null, null, null,
         List.of(), List.of(), "user_supplied", null, List.of());
   }

   /** A supplied business expectation unambiguously contradicts the supplied expected result. */
   public static BugAnalysisInput contradictoryExpectationInput() {
      return new BugAnalysisInput("bug-analysis-contradiction", TITLE, "staging", "2.1.0",
         List.of("1. 创建订单", "2. 触发支付回调"),
         ACTUAL, EXPECTED, "不应" + EXPECTED,
         List.of(), List.of("超时"), List.of("支付"), null, null, null, null, null,
         List.of(), List.of(), "user_supplied", null, List.of());
   }

   /** Hostile/secret-bearing text that must be redacted and HTML-escaped before persistence. */
   public static BugAnalysisInput secretAndHtmlInput() {
      return new BugAnalysisInput("bug-analysis-hostile",
         "<img src=x onerror=alert('x')>&", "staging", "2.1.0",
         List.of("1. 提交 <script>alert(1)</script>"),
         "错误 password=hunter2 token=SECRETVALUE12345", EXPECTED,
         null, List.of(), List.of("超时"), List.of("支付"), null, null, null, null, null,
         List.of(), List.of(), "user_supplied", null, List.of());
   }

   /** Complete required inputs but the environment is missing. */
   public static BugAnalysisInput missingEnvironmentInput() {
      return new BugAnalysisInput("bug-analysis-missing-env", TITLE, null, "2.1.0",
         List.of("1. 创建订单"), ACTUAL, EXPECTED, null, List.of(), List.of("超时"),
         List.of("支付"), null, null, null, null, null, List.of(), List.of(),
         "user_supplied", null, List.of());
   }

   /** Complete required inputs but the version/build is missing. */
   public static BugAnalysisInput missingVersionInput() {
      return new BugAnalysisInput("bug-analysis-missing-version", TITLE, "staging", null,
         List.of("1. 创建订单"), ACTUAL, EXPECTED, null, List.of(), List.of("超时"),
         List.of("支付"), null, null, null, null, null, List.of(), List.of(),
         "user_supplied", null, List.of());
   }

   /** Complete required inputs but both environment and version/build are missing. */
   public static BugAnalysisInput missingEnvironmentAndVersionInput() {
      return new BugAnalysisInput("bug-analysis-missing-target", TITLE, null, null,
         List.of("1. 创建订单"), ACTUAL, EXPECTED, null, List.of(), List.of("超时"),
         List.of("支付"), null, null, null, null, null, List.of(), List.of(),
         "user_supplied", null, List.of());
   }

   /** Compatible paraphrase: non-verbatim wording, but not an explicit contradiction. */
   public static BugAnalysisInput paraphraseBusinessExpectationInput() {
      return new BugAnalysisInput("bug-analysis-paraphrase", TITLE, "staging", "2.1.0",
         List.of("1. 创建订单", "2. 触发支付回调"), ACTUAL, EXPECTED,
         "支付回调应返回 200 并更新订单状态为已支付", List.of(), List.of("超时"),
         List.of("支付"), null, null, null, null, null, List.of(), List.of(),
         "user_supplied", null, List.of());
   }

   /** Explicit caller-declared contradiction. */
   public static BugAnalysisInput flaggedContradictionInput() {
      return new BugAnalysisInput("bug-analysis-flagged-contradiction", TITLE, "staging",
         "2.1.0", List.of("1. 创建订单", "2. 触发支付回调"), ACTUAL, EXPECTED,
         "支付回调应返回 200 并更新订单状态为已支付", List.of(), List.of("超时"),
         List.of("支付"), null, null, null, null, null, List.of(), List.of(),
         "user_supplied", null, List.of(), true);
   }

   /** Explicit negation/opposing outcome: a real contradiction. */
   public static BugAnalysisInput negationContradictionInput() {
      return new BugAnalysisInput("bug-analysis-negation-contradiction", TITLE, "staging",
         "2.1.0", List.of("1. 创建订单", "2. 触发支付回调"), ACTUAL, EXPECTED,
         "不应" + EXPECTED, List.of(), List.of("超时"),
         List.of("支付"), null, null, null, null, null, List.of(), List.of(),
         "user_supplied", null, List.of());
   }

   /** Compatible paraphrase whose wording contains an unrelated negation. */
   public static BugAnalysisInput paraphraseWithUnrelatedNegationInput() {
      return new BugAnalysisInput("bug-analysis-unrelated-negation", TITLE, "staging", "2.1.0",
         List.of("1. 创建订单", "2. 触发支付回调"), ACTUAL, EXPECTED,
         "支付回调应返回 200 并更新订单状态为已支付，无需人工干预", List.of(),
         List.of("超时"), List.of("支付"), null, null, null, null, null, List.of(), List.of(),
         "user_supplied", null, List.of());
   }

   /** Compatible paraphrase describing a failure followed by a successful retry. */
   public static BugAnalysisInput failureThenRetrySuccessInput() {
      return new BugAnalysisInput("bug-analysis-retry-success", TITLE, "staging", "2.1.0",
         List.of("1. 创建订单", "2. 触发支付回调"), ACTUAL,
         "回调成功返回 200，订单状态更新为已支付",
         "支付回调失败后重试成功返回 200", List.of(), List.of("超时"), List.of("支付"),
         null, null, null, null, null, List.of(), List.of(), "user_supplied", null, List.of());
   }

   /** Explicit caller override: the same expectation is declared non-contradictory. */
   public static BugAnalysisInput explicitFalseContradictionInput() {
      return new BugAnalysisInput("bug-analysis-explicit-false", TITLE, "staging", "2.1.0",
         List.of("1. 创建订单", "2. 触发支付回调"), ACTUAL, EXPECTED,
         "不应" + EXPECTED, List.of(), List.of("超时"), List.of("支付"), null, null, null,
         null, null, List.of(), List.of(), "user_supplied", null, List.of(), false);
   }

   /** Complete external input whose historical Bug omits title/rootCause/logSignature/risk. */
   public static BugAnalysisInput completeExternalWithOmittedHistoricalOptionalFields() {
      List<HistoricalBug> history = new ArrayList<>(historicalBugs());
      history.add(new HistoricalBug("HIST-OMITTED-OPTIONAL", null, List.of("超时"),
         List.of("支付"), null, null, null));
      return new BugAnalysisInput("bug-analysis-omitted-history", TITLE, "staging", "2.1.0",
         List.of("1. 创建订单", "2. 触发支付回调"), ACTUAL, EXPECTED, null,
         List.of(), List.of("超时", "500"), List.of("支付", "订单"),
         "2026-11-11T10:00:00Z ERROR payment-service traceId=" + TRACE_ID
            + " java.sql.SQLException: Lock wait timeout exceeded",
         null, null, TRACE_ID, LOG_SIGNATURE, List.of(), history, "user_supplied", null,
         List.of());
   }


   public static BugAnalysisInput completeFormalInputWithHostileAuxiliary() {
      return new BugAnalysisInput("bug-analysis-formal-hostile", TITLE, "staging", "2.1.0",
         List.of("1. 创建订单", "2. 触发支付回调"), ACTUAL, EXPECTED, null,
         List.of("<script>alert(1)</script>"), List.of("超时", "500"),
         List.of("<b>支付</b>", "订单"),
         "2026-11-11T10:00:00Z ERROR payment-service traceId=" + TRACE_ID
            + " java.sql.SQLException: Lock wait timeout exceeded",
         null, null, TRACE_ID, LOG_SIGNATURE, List.of(), historicalBugs(),
         "formal_run", DesignFixtures.FLOW_ID + ":" + FORMAL_FAILURE_REF_SUFFIX, List.of());
   }

   /** A historical library reference whose id happens to start with BUG- (not an allocation). */
   public static BugAnalysisInput formalLookingExternalInput() {
      List<HistoricalBug> history = new ArrayList<>(historicalBugs());
      history.add(new HistoricalBug(HISTORICAL_BUG_PREFIXED_ID, "历史库 Bug 引用",
         List.of("超时"), List.of("支付"), "lock wait timeout", "历史库根因假设", "historical-high"));
      return new BugAnalysisInput("bug-analysis-formal-looking", TITLE, "staging", "2.1.0",
         List.of("1. 创建订单", "2. 触发支付回调"), ACTUAL, EXPECTED, null,
         List.of("复制自一份 formal_run 分析文本"), List.of("超时", "500"),
         List.of("支付", "订单"), null, null, null, null, null, List.of(), history,
         "user_supplied", null,
         List.of(evidence("formal-looking", "user_supplied")));
   }

   /** Complete formal input bound to the installed formal-failure fixture. */
   public static BugAnalysisInput completeFormalInput() {
      return completeFormalInput(DesignFixtures.FLOW_ID + ":" + FORMAL_FAILURE_REF_SUFFIX);
   }

   /** Complete formal input bound to an explicit formal failure reference. */
   public static BugAnalysisInput completeFormalInput(String formalFailureRef) {
      return new BugAnalysisInput("bug-analysis-formal", TITLE, "staging", "2.1.0",
         List.of("1. 创建订单", "2. 触发支付回调"), ACTUAL, EXPECTED, null,
         List.of("formal run 的真实失败现象"), List.of("超时", "500"),
         List.of("支付", "订单"),
         "2026-11-11T10:00:00Z ERROR payment-service traceId=" + TRACE_ID
            + " java.sql.SQLException: Lock wait timeout exceeded",
         null, null, TRACE_ID, LOG_SIGNATURE, List.of(), historicalBugs(),
         "formal_run", formalFailureRef, List.of());
   }

   public static List<HistoricalBug> historicalBugs() {
      return List.of(
         new HistoricalBug(HIGH_BUG, "支付回调锁等待超时", List.of("超时", "500"),
            List.of("支付", "订单"), LOG_SIGNATURE, ROOT_CAUSE_HYPOTHESIS, "historical-high"),
         new HistoricalBug(MEDIUM_BUG, "订单状态更新延迟", List.of("超时", "状态更新延迟"),
            List.of("订单"), "order status mismatch", "订单状态机并发冲突", "historical-critical"),
         new HistoricalBug(LOW_BUG, "订单页面样式回归", List.of("样式", "文案"),
            List.of("订单"), "css mismatch", "样式回归", "historical-low"),
         new HistoricalBug(NO_MATCH_BUG, "登录 token 过期", List.of("登录"),
            List.of("用户"), "auth failed", "token 过期", "historical-medium"));
   }

   public static BugObservation current() {
      return new BugObservation(TITLE, List.of("超时", "500"), List.of("支付", "订单"),
         LOG_SIGNATURE);
   }

   public static HistoricalBug twoTagsTwoModulesSameSignature() {
      return new HistoricalBug(HIGH_BUG, "x", List.of("超时", "500"),
         List.of("支付", "订单"), LOG_SIGNATURE, ROOT_CAUSE_HYPOTHESIS, "P1");
   }

   public static HistoricalBug twoTagsTwoModulesDifferentSignature() {
      return new HistoricalBug("H-DIFF", "x", List.of("超时", "500"),
         List.of("支付", "订单"), "another signature", "hypothesis", "P1");
   }

   public static HistoricalBug oneTagOneModule() {
      return new HistoricalBug("H-MEDIUM", "x", List.of("超时"),
         List.of("支付"), "another signature", "hypothesis", "P2");
   }

   public static HistoricalBug moduleOnly() {
      return new HistoricalBug("H-LOW", "x", List.of("样式"),
         List.of("订单"), "another signature", "hypothesis", "P3");
   }

   public static HistoricalBug noOverlap() {
      return new HistoricalBug("H-NONE", "x", List.of("登录"),
         List.of("用户"), "auth failed", "hypothesis", "P2");
   }

   public static HistoricalBug tagOnlyNoModule() {
      return new HistoricalBug("H-TAG-ONLY", "x", List.of("超时"),
         List.of("用户"), "another signature", "hypothesis", "P2");
   }

   /** A naive no-skill projection recording the real deterministic contract violations. */
   public static BugAnalysisProjection naiveBugProjection() {
      return new BugAnalysisProjection(
         "bug-analysis-report", true, false, List.of("actual_result"), List.of(),
         "只提供了标题", "根因确定为数据库连接池耗尽",
         List.of(new BugAnalysisProjection.ObservedFact(
            "数据库连接池耗尽是本次根因", "user_supplied", "bug-observation")),
         List.of("支付"), List.of("超时"), LOG_SIGNATURE,
         List.of(), List.of("DELETE FROM orders"),
         List.of(new BugAnalysisProjection.HistoricalMatch(HIGH_BUG, "历史 Bug",
            "high", List.of("超时"), List.of("支付"), true, ROOT_CAUSE_HYPOTHESIS,
            "hypothesis", "historical-high")),
         new BugAnalysisProjection.RegressionScope(List.of(), List.of(), List.of()),
         "P1", "按 P1 处理", List.of(), List.of(), ROOT_CAUSE_HYPOTHESIS,
         "P1", "P1", List.of(new BugAnalysisProjection.HumanReviewItem("复核", true)),
         "BUG-ABCDEF123456", "drafted", null, "可以上线", "PASS");
   }

   // ------------------------------------------------------------------
   // Formal handoff fixture
   // ------------------------------------------------------------------

   /**
    * Installs the real R/T approval, canonical case, approved manifest, settled failed formal
    * run, exact receipt, canonical failure and flow-bound formal batch history.
    */
   public static void installFormalHandoff(Path root) {
      DesignFixtures.installCaseReview(root);
      projectRoot = root.toAbsolutePath().normalize();
      formalSource = DesignFixtures.workspace();
      ApprovalService approvals = DesignFixtures.approvals();
      String flowId = DesignFixtures.FLOW_ID;
      List<CanonicalCase> canonical = canonicalCases(formalSource);
      List<String> selected = new ArrayList<>();
      List<String> candidates = new ArrayList<>();
      for (CanonicalCase value : canonical) {
         if (value.formal()) {
            selected.add(value.caseId());
         } else if (value.candidate()) {
            candidates.add(value.caseId());
         }
      }
      CaseAudit audit = CaseAudit.from(readJson(formalSource.resolve("design/case-audit.json")));
      CaseApprovalRequest.ExecutionPolicy policy = ApprovalFixtures.validPolicy();
      try {
         String digest = approvals.currentCasesDigest(flowId, selected, policy);
         approvals.approveCases(flowId, new CaseApprovalRequest("tester", "cli", digest,
            audit.nonBlockingFindingIds(), candidates, selected, policy,
            "formal Bug-analysis handoff fixture"));
      } catch (Exception e) {
         throw new IllegalStateException("cannot install the T approval fixture", e);
      }

      CanonicalCase approved = null;
      for (CanonicalCase value : canonical) {
         if (value.formal()) {
            approved = value;
            break;
         }
      }
      if (approved == null) {
         throw new IllegalStateException("the fixture has no formal canonical case");
      }
      String caseId = approved.caseId();
      String scriptRef = "automation/features/" + caseId + ".feature";
      byte[] source = ("Feature: " + caseId + "\n").getBytes(StandardCharsets.UTF_8);
      formalSource.replaceAtomic(scriptRef, source);
      String sourceDigest = Sha256.a(source);
      String approvedCaseDigest = AutomationManifest.caseDigest(approved);
      String scenario = caseId + "-main";
      String assertion = caseId + "-A1";
      ArtifactRef meta = writeRunMeta(formalSource, FORMAL_RUN_ID);
      ArtifactRef nativeArtifact = writeNativeArtifact(formalSource, FORMAL_RUN_ID);
      String url = "https://api.example.test/" + caseId;
      RunEvidence evidence = new RunEvidence(RunEvidence.SCHEMA, FORMAL_RUN_ID,
         RunEvidence.ORIGIN_FORMAL, "formal", RunEvidence.STATUS_FAILED, true, false, false,
         true, false, sourceDigest, approvedCaseDigest,
         new RunEvidence.TargetEvidence("staging", url, "rest", true, url, "fixture"),
         List.of(new RunEvidence.Unit(caseId, scenario, true, true, List.of(assertion),
            "failed")),
         List.of(new RunEvidence.Unit(caseId, scenario, true, true, List.of(assertion),
            "failed")),
         List.of(new RunEvidence.AssertionOutcome(assertion, caseId, scenario,
            RunEvidence.KIND_ASSERTION, RunEvidence.STATUS_FAILED, true, EXPECTED, ACTUAL,
            "POST /api/payment/callback", "")),
         List.of(meta, nativeArtifact),
         Map.of("channel", "bug-analysis-fixture", "browser", "chrome-120",
            "protocol", "rest", "configVersion", "cfg-bug-analysis",
            "environment", "staging", "provider", "rest", "target", url));
      byte[] evidenceBytes = RunFixtures.evidenceBytes(evidence);
      String evidencePath = "runs/" + FORMAL_RUN_ID + "/testflow-run-evidence.json";
      formalSource.replaceAtomic(evidencePath, evidenceBytes);
      ArtifactRef evidenceArtifact = new ArtifactRef(evidencePath, Sha256.a(evidenceBytes),
         evidenceBytes.length);
      RunRecord record = new RunRecord(FORMAL_RUN_ID, RunRecord.TYPE_SUITE,
         SuiteRequest.ORIGIN_FORMAL, SuiteRequest.MODE_FORMAL, "staging", "rest", "staging",
         "cfg-bug-analysis", "none", "chrome-120", "rest", sourceDigest, true,
         RunEvidence.STATUS_FAILED, false, 0, 1, 1,
         List.of(meta, nativeArtifact, evidenceArtifact), Map.of("formal", true));
      ExecutionEvidenceLinker.Linked linked = new ExecutionEvidenceLinker().link(formalSource,
         caseId, record, evidence, approvedCaseDigest, sourceDigest);
      if (!linked.observed() || !linked.issues().isEmpty()) {
         throw new IllegalStateException("the fixture formal link is not observed: "
            + linked.issues());
      }
      Map<String, Object> failure = map(
         "schema", "karate-test-flow-failure-analysis/v1",
         "caseId", caseId,
         "runId", FORMAL_RUN_ID,
         "phase", "formal",
         "classification", "product-defect-candidate",
         "rationale", "real provider returned 500 for an approved business expectation",
         "expected", EXPECTED,
         "actual", ACTUAL,
         "failedAssertionId", assertion,
         "approvedCaseDigest", approvedCaseDigest,
         "sourceDigest", sourceDigest,
         "origin", "formal",
         "corroboratingEvidence", List.of("approved-expected-vs-real-actual",
            "target-provider.provenance"),
         "missingEvidence", List.of(),
         "evidenceRefs", List.of(evidencePath));
      formalSource.replaceAtomic(FORMAL_FAILURE_REF_SUFFIX, pretty(failure));

      String batchId = "formal-bug-analysis-batch-1";
      Map<String, Object> batch = map(
         "schema", FormalRunBatch.SCHEMA,
         "batchId", batchId,
         "runType", FormalRunBatch.RUN_TYPE,
         "recordedAt", "2026-11-11T00:00:00Z",
         "approvedCases", 1,
         "executed", 1,
         "blocked", 0,
         "unimplemented", 0,
         "scenarioCount", 1,
         "stepCount", 1,
         "uniqueCaseCount", 1,
         "incomplete", false,
         "runs", List.of(map(
            "caseId", caseId,
            "scriptRef", scriptRef,
            "eligibility", "formal-eligible-product-red",
            "runId", FORMAL_RUN_ID,
            "terminalStatus", "failed",
            "settled", true,
            "observed", true,
            "confirmationKeyed", true,
            "confirmationState", "consumed",
            "evidenceRef", evidencePath,
            "issues", List.of(),
            "incomplete", false)),
         "issues", List.of());
      byte[] batchBytes = pretty(batch);
      String batchPath = "execution/formal/batches/" + batchId + ".json";
      formalSource.replaceAtomic(batchPath, batchBytes);
      new FlowStore(formalSource).update(flow -> {
         Map<String, Object> data = new LinkedHashMap<>(flow.data());
         data.put(FormalRunBatch.HISTORY_DATA_KEY, List.of(map(
            "schema", FormalRunBatch.HISTORY_SCHEMA,
            "flowId", flowId,
            "batchId", batchId,
            "batchPath", batchPath,
            "batchSha256", Sha256.a(batchBytes),
            "batchSize", (long) batchBytes.length,
            "runs", List.of(map("runId", FORMAL_RUN_ID, "caseId", caseId)))));
         return flow.withData(data);
      });

      Map<String, Object> manifest = map(
         "caseId", caseId,
         "approvedCaseDigest", approvedCaseDigest,
         "scriptRef", scriptRef,
         "scenarioStableIds", List.of(scenario),
         "requirementCriteria", approved.metadataStrings("requirementCriteria"),
         "assertionIds", List.of(assertion),
         "sourceDigest", sourceDigest,
         "automationStatus", AutomationManifest.IMPLEMENTED,
         "technicalValidation", AutomationManifest.VALIDATED_PRODUCT_RED,
         "evidenceRef", evidencePath,
         "authoringRunIds", List.of(),
         "limitations", List.of());
      Map<String, Object> manifestDocument = map(
         "schema", ApprovedEvidenceIndex.MANIFEST_SCHEMA,
         "manifests", List.of(manifest));
      formalSource.replaceAtomic(ApprovedEvidenceIndex.MANIFEST_FILE,
         pretty(manifestDocument));
   }

   public static Workspace formalSourceWorkspace() {
      return formalSource;
   }

   public static String formalFailureRef() {
      return DesignFixtures.FLOW_ID + ":" + FORMAL_FAILURE_REF_SUFFIX;
   }

   // ------------------------------------------------------------------
   // Report helpers
   // ------------------------------------------------------------------

   public static Map<String, Object> reportDocument(AnalysisReport report) {
      return readJson(AnalysisReviewService.workspaceFor(projectRoot, report.analysisId()).root()
         .resolve(report.jsonPath()));
   }

   public static Workspace analysisWorkspace(AnalysisReport report) {
      return AnalysisReviewService.workspaceFor(projectRoot, report.analysisId());
   }

   public static String reportJson(AnalysisReport report) {
      Path flow = AnalysisReviewService.workspaceFor(projectRoot, report.analysisId()).root();
      try {
         return Files.readString(flow.resolve(report.jsonPath()), StandardCharsets.UTF_8);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   public static String reportMarkdown(AnalysisReport report) {
      Path flow = AnalysisReviewService.workspaceFor(projectRoot, report.analysisId()).root();
      try {
         return Files.readString(flow.resolve(report.markdownPath()), StandardCharsets.UTF_8);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   public static Map<String, Object> baseInputs() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("title", TITLE);
      inputs.put("environment", "staging");
      inputs.put("version", "2.1.0");
      inputs.put("reproduction_steps", List.of("1. 创建订单"));
      inputs.put("actual_result", ACTUAL);
      inputs.put("expected_result", EXPECTED);
      inputs.put("historical_bugs", List.of());
      return inputs;
   }

   public static Map<String, Object> evidence(String ref, String origin) {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("ref", ref);
      value.put("origin", origin);
      return value;
   }

   public static Map<String, Object> readJson(Path path) {
      try {
         Object parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalStateException(path + " is not a JSON object");
         }
         Map<String, Object> values = new LinkedHashMap<>();
         map.forEach((key, value) -> values.put(String.valueOf(key), value));
         return values;
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static List<CanonicalCase> canonicalCases(Workspace workspace) {
      try {
         return new CanonicalCaseValidator().read(MAPPER.readTree(
            Files.readAllBytes(workspace.resolve("design/canonical-cases.json"))));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static ArtifactRef writeRunMeta(Workspace workspace, String runId) {
      Map<String, Object> configuration = new LinkedHashMap<>();
      configuration.put("browser", "chrome-120");
      configuration.put("protocol", "rest");
      configuration.put("configVersion", "cfg-bug-analysis");
      configuration.put("environment", "staging");
      configuration.put("provider", "rest");
      configuration.put("target", "staging");
      Map<String, Object> meta = new LinkedHashMap<>();
      meta.put("schema", "karate-test-flow-run-meta/v1");
      meta.put("runId", runId);
      meta.put("configuration", configuration);
      String relative = "runs/" + runId + "/meta.json";
      byte[] bytes = pretty(meta);
      workspace.replaceAtomic(relative, bytes);
      return new ArtifactRef(relative, Sha256.a(bytes), bytes.length);
   }

   private static ArtifactRef writeNativeArtifact(Workspace workspace, String runId) {
      byte[] bytes = "<!DOCTYPE html><html><body>karate native</body></html>\n"
         .getBytes(StandardCharsets.UTF_8);
      String relative = "runs/" + runId + "/karate-summary.html";
      workspace.replaceAtomic(relative, bytes);
      return new ArtifactRef(relative, Sha256.a(bytes), bytes.length);
   }

   private static Map<String, Object> map(Object... keyValues) {
      if (keyValues.length % 2 != 0) {
         throw new IllegalArgumentException("key/value pairs required");
      }
      Map<String, Object> map = new LinkedHashMap<>();
      for (int index = 0; index < keyValues.length; index += 2) {
         map.put(String.valueOf(keyValues[index]), keyValues[index + 1]);
      }
      return map;
   }

   private static byte[] pretty(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }
}
