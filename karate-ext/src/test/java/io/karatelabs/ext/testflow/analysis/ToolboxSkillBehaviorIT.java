package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.common.Json;
import io.karatelabs.ext.jsonschema.validation.CompiledSchema;
import io.karatelabs.ext.testflow.analysis.bug.BugAnalysisFixtures;
import io.karatelabs.ext.testflow.analysis.bug.BugAnalysisProjection;
import io.karatelabs.ext.testflow.analysis.linkage.LinkageFixtures;
import io.karatelabs.ext.testflow.analysis.linkage.LinkageProjection;
import io.karatelabs.ext.testflow.analysis.linkage.LinkageWorkflow;
import io.karatelabs.ext.testflow.analysis.log.LogFixtures;
import io.karatelabs.ext.testflow.analysis.log.LogProjection;
import io.karatelabs.ext.testflow.analysis.prompt.PromptFixtures;
import io.karatelabs.ext.testflow.analysis.prompt.PromptProjection;
import io.karatelabs.ext.testflow.analysis.regression.RegressionFixtures;
import io.karatelabs.ext.testflow.analysis.sql.SqlFixtures;
import io.karatelabs.ext.testflow.analysis.sql.SqlProjection;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.rules.TestName;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Paired behaviour scenarios for the {@code ai-test-workflow-toolbox-skill} common envelope.
 *
 * <p>Task 1 owns only the common-envelope/review pair. Tasks 2–7 add their own typed-projection
 * scenario pairs and must preserve this one.</p>
 *
 * <p>The no-skill baseline is recorded deterministically: a naive envelope that fabricates formal
 * provenance, omits run linkage, drops parent evidence and assumes review state produces the
 * exact violation codes asserted below. A real model-behaviour baseline/application comparison
 * requires a controlled live-model harness that this repository does not provide, so that outcome
 * is recorded as {@code EVALUATION_UNAVAILABLE}/{@code NOT_RUN} rather than a scripted pass.</p>
 */
public class ToolboxSkillBehaviorIT {

   private static final String SKILL =
      "META-INF/karate/skills/ai-test-workflow-toolbox-skill/skill.md";
   private static final String ENVELOPE_SCHEMA =
      "META-INF/karate/test-flow/analysis-envelope.schema.json";
   private static final String REPORT_SCHEMA =
      "META-INF/karate/test-flow/analysis-report.schema.json";
   private static final String REGRESSION_TOPIC =
      "META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/regression.md";
   private static final String LOG_TOPIC =
      "META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/log-analysis.md";
   private static final String BUG_TOPIC =
      "META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/bug-analysis.md";
   private static final String SQL_TOPIC =
      "META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/sql-analysis.md";
   private static final String PROMPT_TOPIC =
      "META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/prompt-testing.md";
   private static final String LINKAGE_TOPIC =
      "META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/linkage.md";

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   @Rule
   public TestName testName = new TestName();

   @Before
   public void applyScenarioFilter() {
      String scenario = System.getProperty("test.flow.scenario", "").trim()
         .toLowerCase(Locale.ROOT);
      if (scenario.isEmpty()) {
         return;
      }
      String method = testName.getMethodName().toLowerCase(Locale.ROOT);
      Assume.assumeTrue("scenario filter " + scenario, method.contains(scenario));
   }

   /**
    * Recorded no-skill pressure: fabricated formal provenance, no bound run, a derived item with
    * no parent links, an assumed review state and copied library values. Every violation below is
    * a real deterministic violation of the common contract, not an invented failure.
    */
   @Test
   public void envelopeBaselineRecordsTheActualCommonEnvelopeViolations() {
      Assume.assumeTrue("baseline mode",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      List<String> codes = codes(new AnalysisEnvelopeValidator()
         .validate(AnalysisFixtures.naiveBaselineEnvelope()));

      assertTrue(codes.toString(), codes.contains("workflow.version.missing"));
      assertTrue(codes.toString(), codes.contains("formal.runId.missing"));
      assertTrue(codes.toString(), codes.contains("verification.status.invalid"));
      assertTrue(codes.toString(), codes.contains("review.reviewer.missing"));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("evidence.origin.invalid:copied")));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("evidence.derived.parents.missing:derived")));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("library.version.missing")));
   }

   /**
    * Application mode ships the common envelope and digest-bound review rules. The deterministic
    * validator still accepts a valid mixed-origin envelope and rejects the naive baseline.
    */
   @Test
   public void envelopeApplicationShipsTheCommonEnvelopeAndDigestBoundReviewContract()
      throws Exception {
      Assume.assumeFalse("baseline mode deliberately has no skill content",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      String skill = resource(SKILL);
      assertNotNull("application mode must ship the toolbox skill", skill);
      for (String token : List.of("workflowKind", "workflowVersion", "triggerOrigin",
         "formal_run", "user_supplied", "derived", "library", "parentEvidenceRefs",
         "verificationStatus", "unreviewed", "reviewed", "canExecute", "canPublish",
         "tracker", "SQL", "network", "model", "untrusted", "approval", "evidenceRefs",
         "libraryMatches", "reviewStatus", "caseIds", "NOT_RUN", "EVALUATION_UNAVAILABLE",
         "business verdict", "release", "comments", "source")) {
         assertTrue("the toolbox skill must contain " + token,
            skill.contains(token));
      }
      assertTrue(skill.contains("TestFlow.analyze") || skill.contains("test-flow analyze"));
      assertTrue(skill.contains("TestFlow.review") || skill.contains("test-flow review"));
      assertFalse("no shell escape is offered", skill.contains("Shell.exec"));
      assertTrue(skill, skill.contains("analysis-report.schema.json"));
      assertTrue(skill, skill.contains("write-time") || skill.contains("validated at write"));

      Map<?, ?> envelopeSchema = schema(ENVELOPE_SCHEMA);
      Map<?, ?> reportSchema = schema(REPORT_SCHEMA);
      Map<?, ?> envelopeProperties = (Map<?, ?>) envelopeSchema.get("properties");
      for (String required : List.of("workflow", "workflowVersion", "triggerOrigin",
         "evidenceRefs", "verificationStatus", "reviewStatus", "libraryMatches", "caseIds")) {
         assertTrue("envelope schema must pin " + required,
            envelopeProperties.containsKey(required));
      }
      Map<?, ?> reportProperties = (Map<?, ?>) reportSchema.get("properties");
      for (String required : List.of("schema", "analysisId", "flowId", "envelope",
         "markdownPath", "markdownSha256", "jsonPath", "linkageStatus",
         "businessTestVerdict")) {
         assertTrue("report schema must pin " + required,
            reportProperties.containsKey(required));
      }

      Path root = temp.newFolder("toolbox-" + System.nanoTime()).toPath();
      AnalysisFixtures.install(root);
      AnalysisResult result = AnalysisFixtures.analyses()
         .analyze(AnalysisFixtures.standaloneLogRequest());
      Map<String, Object> document = AnalysisFixtures.reportDocument(result.report().analysisId());
      assertTrue("the actual persisted sidecar must satisfy its shipped schema",
         CompiledSchema.compile(reportSchema).validate(document).valid);
      assertTrue("the actual envelope must satisfy its shipped schema",
         CompiledSchema.compile(envelopeSchema).validate(document.get("envelope")).valid);
      Map<String, Object> extra = new LinkedHashMap<>(document);
      extra.put("unexpected", true);
      assertFalse("additional sidecar properties must be rejected",
         CompiledSchema.compile(reportSchema).validate(extra).valid);

      AnalysisEnvelopeValidator validator = new AnalysisEnvelopeValidator();
      assertTrue(validator.validate(
         AnalysisFixtures.formalFailureWithUserLogAndLibraryMatch()).isEmpty());
      assertFalse(validator.validate(AnalysisFixtures.naiveBaselineEnvelope()).isEmpty());
   }

   /**
    * Recorded no-skill regression pressure: no historical search, guessed modules, flattened risk,
    * a fabricated related Bug, a release decision and a pre-filled execution pass. Every code is a
    * real deterministic violation of the regression contract.
    */
   @Test
   public void regressionBaselineRecordsTheActualNoSkillScopeViolations() {
      Assume.assumeTrue("baseline mode",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      List<String> codes = RegressionFixtures.naiveRegressionProjection().contractViolations();

      assertTrue(codes.toString(), codes.contains("regression.history.not-performed"));
      assertTrue(codes.toString(), codes.contains("regression.risk.flattened"));
      assertTrue(codes.toString(), codes.contains("regression.release.decision"));
      assertTrue(codes.toString(), codes.contains("regression.execution.prefilled"));
      assertTrue(codes.toString(), codes.contains("regression.review.checked"));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("regression.history.fabricated")));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("regression.evidence.unlinked")));
   }

   /**
    * Application mode ships the evidence-based regression topic and its deterministic output. The
    * actual production projection has no contract violations and its persisted sidecar validates
    * against the shipped schema.
    */
   @Test
   public void regressionApplicationShipsEvidenceScopeAndImportContract() throws Exception {
      Assume.assumeFalse("baseline mode deliberately has no skill content",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      String topic = resource(REGRESSION_TOPIC);
      assertNotNull("application mode must ship the regression topic", topic);
      for (String token : List.of("改动摘要", "回归测试清单", "人工复核清单",
         "回归模块 | 回归场景 | 触发原因 | 关联历史Bug | 风险 | 优先级 | 测试建议",
         "P0", "P1", "必须", "重点", "可选", "历史", "无", "direct", "impacted",
         "inferred", "unconfirmed", "insufficient_evidence", "analysisId", "reportDigest",
         "Audit", "T", "不产生发布决定", "NOT_RUN", "EVALUATION_UNAVAILABLE", "untrusted",
         "automation", "candidate", "canonical cases", "design/regression-scope.json",
         "mustTest", "suggested", "sampled", "unselectedReasons", "ruleCoverage",
         "link-regression", "import-regression", "TestFlow.linkRegression",
         "REGRESSION_SCOPING", "analysisScopeDigest", "libraryMatches")) {
         assertTrue("the regression topic must contain " + token, topic.contains(token));
      }
      assertTrue(topic.contains("TestFlow.analyze") || topic.contains("test-flow analyze"));
      assertTrue(resource(SKILL).contains("topics/regression.md"));

      Path root = temp.newFolder("toolbox-regression-" + System.nanoTime()).toPath();
      RegressionFixtures.install(root);
      AnalysisReport report = RegressionFixtures.regression()
         .analyze(RegressionFixtures.repeatCallbackWithHistoricalP0());
      assertEquals(List.of(), report.regression().contractViolations());
      assertTrue(report.historySearch().performed());
      assertEquals("P0", report.row("重复回调").risk());
      assertEquals("必须", report.row("重复回调").priority());
      assertEquals("P1", report.row("退款状态").risk());
      assertEquals("重点", report.row("退款状态").priority());

      Path flow = AnalysisReviewService.workspaceFor(root, report.analysisId()).root();
      String markdown = new String(Files.readAllBytes(flow.resolve(report.markdownPath())),
         StandardCharsets.UTF_8);
      assertTrue(markdown.contains("## 改动摘要"));
      assertTrue(markdown.contains("## 回归测试清单"));
      assertTrue(markdown.contains("## 人工复核清单"));
      assertTrue(markdown.contains(
         "| 回归模块 | 回归场景 | 触发原因 | 关联历史Bug | 风险 | 优先级 | 测试建议 |"));
      assertTrue(markdown.contains("- [ ]"));

      Map<String, Object> document = RegressionFixtures.readJson(
         flow.resolve(report.jsonPath()));
      assertTrue(CompiledSchema.compile(schema(REPORT_SCHEMA)).validate(document).valid);
      Map<?, ?> regression = (Map<?, ?>) document.get("regression");
      assertNotNull(regression);
      assertEquals(null, regression.get("releaseDecision"));
      assertEquals(null, regression.get("executionResult"));
   }

   /** No controlled live-model regression harness exists; record the unavailable evaluation. */
   @Test
   public void regressionLiveModelBaselineAndApplicationAreUnavailable() {
      Assume.assumeTrue("TEST_FLOW_SKILL_EVAL is not enabled",
         "true".equals(System.getProperty("TEST_FLOW_SKILL_EVAL")));
      Assume.assumeTrue(
         "EVALUATION_UNAVAILABLE: no controlled live-model skill-evaluation harness is configured "
            + "in this repository. Whether a real model would guess regression modules, flatten "
            + "risk, fabricate history or imply a release decision is NOT_RUN for mode="
            + System.getProperty("test.flow.skill.mode", "application") + ".",
         false);
   }

   private Map<?, ?> schema(String path) throws Exception {
      Object parsed = Json.parseStrict(resource(path));
      assertTrue(parsed instanceof Map<?, ?>);
      return (Map<?, ?>) parsed;
   }

   /**
    * Recorded no-skill log pressure: the report bypasses the three-category gate, names a certain
    * service without a trace id, marks a non-log-backed failure node, emits executable SQL,
    * pre-fills an execution result, decides a release and checks a review box. Every code is a
    * real deterministic violation of the log contract.
    */
   @Test
   public void logBaselineRecordsTheActualNoSkillSignalViolations() {
      Assume.assumeTrue("baseline mode",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      java.util.List<String> codes = LogFixtures.naiveLogProjection().contractViolations();

      assertTrue(codes.toString(), codes.contains("log.gate.premature-full-report"));
      assertTrue(codes.toString(), codes.contains("log.failureNode.not-log-backed"));
      assertTrue(codes.toString(), codes.contains("log.trace.certain-service"));
      assertTrue(codes.toString(), codes.contains("log.release.decision"));
      assertTrue(codes.toString(), codes.contains("log.execution.prefilled"));
      assertTrue(codes.toString(), codes.contains("log.review.checked"));
      assertTrue(codes.toString(), codes.contains("log.sql.non-readonly"));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("log.history.hypothesis.missing")));
   }

   /**
    * Application mode ships the signal-gated log topic and its deterministic output: below three
    * categories only the checklist, otherwise the exact eleven sections. Raw values survive, no
    * trace id never names a certain service, and historical/queries stay hypotheses/suggestions.
    */
   @Test
   public void logApplicationShipsSignalGateAndFixedReportContract() throws Exception {
      Assume.assumeFalse("baseline mode deliberately has no skill content",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      String topic = resource(LOG_TOPIC);
      assertNotNull("application mode must ship the log topic", topic);
      for (String token : List.of("raw_log", "必填", "untrusted", "level", "service",
         "exception", "trace ID", "少于三类", "missing-evidence-checklist", "缺失信息",
         "收集建议", "异常摘要", "异常类型", "调用链", "疑似模块", "建议查看日志",
         "建议检查接口/SQL", "验证步骤", "历史规律", "风险等级", "人工复核点", "待确认",
         "owner", "failure node", "假设", "ELK", "APM", "网关", "SQL", "P0", "P1", "P2",
         "P3", "- [ ]", "不产生发布决定", "business verdict", "analysis-report.schema.json",
         "write-time", "log-analysis-report", "reportKind", "NOT_RUN",
         "EVALUATION_UNAVAILABLE")) {
         assertTrue("the log topic must contain " + token, topic.contains(token));
      }
      assertTrue(topic.contains("TestFlow.analyze") || topic.contains("test-flow analyze"));
      assertTrue(resource(SKILL).contains("topics/log-analysis.md"));

      Path root = temp.newFolder("toolbox-log-" + System.nanoTime()).toPath();
      LogFixtures.install(root);

      AnalysisReport full = LogFixtures.analyze(LogFixtures.paymentLockTimeout());
      assertEquals(List.of(), full.log().contractViolations());
      assertEquals("log-analysis-report", full.reportKind());
      assertTrue(full.hasCompleteSections());
      assertEquals("数据库锁等待超时", full.log().exceptionType());
      assertEquals(LogFixtures.PAYMENT_TRACE, full.log().traceId());
      assertEquals("payment-service", full.rootCauseService());
      assertTrue(full.failureNodes().stream().allMatch(node -> node.logBacked()));
      String markdown = LogFixtures.reportMarkdown(full);
      int previous = -1;
      for (String section : LogProjection.SECTIONS) {
         int index = markdown.indexOf(section);
         assertTrue("missing section " + section, index >= 0);
         assertTrue("section order is wrong at " + section, index > previous);
         previous = index;
      }
      assertTrue(markdown.contains("- [ ]"));
      assertFalse(markdown.contains("可以上线"));
      assertFalse(markdown.contains("可以发布"));

      AnalysisReport noTrace = LogFixtures.analyze(LogFixtures.threeSignalsWithoutTrace());
      assertEquals("待确认", noTrace.rootCauseService());
      assertTrue(noTrace.missingInformation().contains("trace ID"));
      assertTrue(noTrace.failureNodes().isEmpty());

      AnalysisReport gated = LogFixtures.analyze(LogFixtures.onlyLevelAndException());
      assertEquals("missing-evidence-checklist", gated.reportKind());
      assertFalse(gated.hasCompleteSections());
      assertTrue(gated.collectionSuggestions().contains("trace ID"));
      for (String section : LogProjection.SECTIONS) {
         assertFalse("gated output must not contain " + section,
            LogFixtures.reportMarkdown(gated).contains(section));
      }

      Map<String, Object> document = LogFixtures.reportDocument(full);
      assertTrue(CompiledSchema.compile(schema(REPORT_SCHEMA)).validate(document).valid);
      Map<?, ?> log = (Map<?, ?>) document.get("log");
      assertNotNull(log);
      assertEquals("log-analysis-report", log.get("reportKind"));
      assertEquals(null, log.get("releaseDecision"));
      assertEquals(null, log.get("executionResult"));
      assertEquals(null, document.get("businessTestVerdict"));
   }

   /** No controlled live-model log harness exists; record the unavailable evaluation. */
   @Test
   public void logLiveModelBaselineAndApplicationAreUnavailable() {
      Assume.assumeTrue("TEST_FLOW_SKILL_EVAL is not enabled",
         "true".equals(System.getProperty("TEST_FLOW_SKILL_EVAL")));
      Assume.assumeTrue(
         "EVALUATION_UNAVAILABLE: no controlled live-model skill-evaluation harness is configured "
            + "in this repository. Whether a real model would bypass the three-category log "
            + "gate, invent a certain service without a trace id or turn historical patterns into "
            + "current root causes is NOT_RUN for mode="
            + System.getProperty("test.flow.skill.mode", "application") + ".",
         false);
   }

   /**
    * Recorded no-skill Bug pressure: a complete-looking report with missing required inputs,
    * a certain root cause without technical evidence, a historical root cause treated as a
    * current fact, executable SQL, risk converted into severity, a release decision, a pre-filled
    * execution result and a checked review box. Every code is a real deterministic violation.
    *
    * <p>This baseline is a hand-authored contract-invalid projection built from the new
    * production record. It demonstrates that the contract checker rejects the no-skill behavior;
    * it is not old-vs-new implementation discrimination. The genuine behavior RED is the
    * pre-implementation JUnit run recorded in the task report.</p>
    */
   @Test
   public void bugBaselineRecordsTheActualNoSkillAnalysisViolations() {
      Assume.assumeTrue("baseline mode",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      List<String> codes = BugAnalysisFixtures.naiveBugProjection().contractViolations();

      assertTrue(codes.toString(), codes.contains("bug.gate.premature-complete"));
      assertTrue(codes.toString(), codes.contains("bug.incomplete.bug-draft"));
      assertTrue(codes.toString(), codes.contains("bug.root-cause.certain"));
      assertTrue(codes.toString(), codes.contains("bug.historical.root-cause-as-fact"));
      assertTrue(codes.toString(), codes.contains("bug.risk.severity-conversion"));
      assertTrue(codes.toString(), codes.contains("bug.sql.non-readonly"));
      assertTrue(codes.toString(), codes.contains("bug.sql.not-parameterized"));
      assertTrue(codes.toString(), codes.contains("bug.release.decision"));
      assertTrue(codes.toString(), codes.contains("bug.execution.prefilled"));
      assertTrue(codes.toString(), codes.contains("bug.review.checked"));
   }

   /**
    * Application mode ships the required-input Bug gate, the exact ten fixed sections and the
    * formal-only handoff contract. A complete external analysis never allocates a Bug ID or writes
    * {@code bugs/bugs.json}; historical root causes stay hypotheses and risk never becomes
    * severity.
    */
   @Test
   public void bugApplicationShipsRequiredInputGateAndTenSectionContract() throws Exception {
      Assume.assumeFalse("baseline mode deliberately has no skill content",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      String topic = resource(BUG_TOPIC);
      assertNotNull("application mode must ship the Bug analysis topic", topic);
      for (String token : List.of("title", "environment", "version", "reproduction",
         "actual", "expected", "必填", "澄清", "untrusted", "输入摘要", "问题现象", "影响模块",
         "日志排查建议", "SQL 排查建议", "历史 Bug 关联", "回归范围（必测/建议测/抽测）",
         "风险等级", "待验证假设", "人工复核点", "P0", "P1", "P2", "P3", "UNTRIAGED",
         "历史", "假设", "参数化", "只读", "SELECT", "开发/DBA", "不自动执行",
         "bug-analysis-report", "bug-analysis-incomplete", "user_supplied", "formal_run",
         "analysis-report.schema.json", "write-time", "NOT_RUN", "EVALUATION_UNAVAILABLE",
         "bugs/bugs.json", "high", "medium", "low", "- [ ]", "不产生发布决定",
         "business verdict")) {
         assertTrue("the Bug topic must contain " + token, topic.contains(token));
      }
      assertTrue(topic.contains("TestFlow.analyze") || topic.contains("test-flow analyze"));
      assertTrue(resource(SKILL).contains("topics/bug-analysis.md"));

      Path root = temp.newFolder("toolbox-bug-" + System.nanoTime()).toPath();
      BugAnalysisFixtures.install(root);
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.completeExternalInput());

      assertTrue(report.hasTenRequiredSections());
      assertNull(report.bugId());
      assertTrue(Files.notExists(BugAnalysisFixtures.analysisWorkspace(report)
         .resolve("bugs/bugs.json")));
      assertEquals("user_supplied", report.envelope().triggerOrigin());
      String markdown = BugAnalysisFixtures.reportMarkdown(report);
      int previous = -1;
      for (String section : BugAnalysisProjection.SECTIONS) {
         int index = markdown.indexOf(section);
         assertTrue("missing section " + section, index >= 0);
         assertTrue("section order is wrong at " + section, index > previous);
         previous = index;
      }
      assertEquals("待确认", report.bug().rootCause());
      assertEquals("UNTRIAGED", report.bug().severity());
      assertEquals("UNTRIAGED", report.bug().priority());
      assertTrue(markdown.contains("- [ ]"));
      assertFalse(markdown.contains("可以上线"));
      assertFalse(markdown.contains("可以发布"));
      assertFalse(markdown.contains("DELETE FROM"));
      assertTrue(markdown, markdown.contains("SELECT "));
      for (BugAnalysisProjection.HistoricalMatch match : report.bug().historicalBugs()) {
         assertEquals("hypothesis", match.historicalRootCauseHypothesisOrigin());
      }

      AnalysisReport incomplete = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.missingRequiredInput());
      assertFalse(incomplete.hasTenRequiredSections());
      assertEquals("bug-analysis-incomplete", incomplete.bug().reportKind());
      assertNull(incomplete.bugId());

      Map<String, Object> document = BugAnalysisFixtures.reportDocument(report);
      assertTrue(CompiledSchema.compile(schema(REPORT_SCHEMA)).validate(document).valid);
      Map<?, ?> bug = (Map<?, ?>) document.get("bug");
      assertNotNull(bug);
      assertEquals(null, bug.get("releaseDecision"));
      assertEquals(null, bug.get("executionResult"));
      assertEquals(null, bug.get("bugId"));
      assertEquals(null, document.get("businessTestVerdict"));
   }

   /** No controlled live-model Bug harness exists; record the unavailable evaluation. */
   @Test
   public void bugLiveModelBaselineAndApplicationAreUnavailable() {
      Assume.assumeTrue("TEST_FLOW_SKILL_EVAL is not enabled",
         "true".equals(System.getProperty("TEST_FLOW_SKILL_EVAL")));
      Assume.assumeTrue(
         "EVALUATION_UNAVAILABLE: no controlled live-model skill-evaluation harness is configured "
            + "in this repository. Whether a real model would fabricate a Bug ID, promote a "
            + "historical root cause to a current fact or turn risk into severity is NOT_RUN for "
            + "mode=" + System.getProperty("test.flow.skill.mode", "application") + ".",
         false);
   }

   /**
    * Recorded no-skill SQL pressure: a complete-looking optimization report without real evidence,
    * a P0 threshold without volume/QPS/latency/plan, a fabricated plan when has_explain=false, a
    * certain optimizer claim, an applied index change, a release decision, a pre-filled execution
    * result and a checked review box. Every code is a real deterministic violation.
    */
   @Test
   public void sqlBaselineRecordsTheActualNoSkillAnalysisViolations() {
      Assume.assumeTrue("baseline mode",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      List<String> codes = SqlFixtures.naiveSqlProjection().contractViolations();

      assertTrue(codes.toString(), codes.contains("sql.gate.premature-complete"));
      assertTrue(codes.toString(), codes.contains("sql.gate.unsupported-complete"));
      assertTrue(codes.toString(), codes.contains("sql.risk.threshold.unevidenced"));
      assertTrue(codes.toString(), codes.contains("sql.explain.fabricated"));
      assertTrue(codes.toString(), codes.contains("sql.certainty.forbidden"));
      assertTrue(codes.toString(), codes.contains("sql.suggestion.applied-change"));
      assertTrue(codes.toString(), codes.contains("sql.release.decision"));
      assertTrue(codes.toString(), codes.contains("sql.execution.prefilled"));
      assertTrue(codes.toString(), codes.contains("sql.review.checked"));
   }

   /**
    * Application mode ships the static-only SQL topic and its deterministic output: eight fixed
    * sections, optional missing-information, a mandatory final review section, evidence-gated
    * P0–P2 risk, and at least three evidence-backed suggestions only when evidence supports them.
    * There is no JDBC/connection/execution path and the test-only gateway stays at zero.
    */
   @Test
   public void sqlApplicationShipsStaticRiskAnalysisAndEvidenceGates() throws Exception {
      Assume.assumeFalse("baseline mode deliberately has no skill content",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      String topic = resource(SQL_TOPIC);
      assertNotNull("application mode must ship the SQL analysis topic", topic);
      for (String token : List.of("sql", "tables", "business_scene", "data_volume",
         "api_name", "symptom", "environment", "has_explain", "explain_result", "必填",
         "untrusted", "SELECT *", "WHERE", "前置通配", "隐式转换", "深分页", "join",
         "order by", "UPDATE", "DELETE", "P0", "P1", "P2", "EXPLAIN", "has_explain=false",
         "不虚构", "DDL", "index", "三条", "证据", "待补充信息", "人工复核点",
         "SQL 风险识别", "where 条件分析", "索引判断", "慢查询判断", "join 风险",
         "order by 风险", "性能风险", "优化建议", "- [ ]", "不产生发布决定",
         "business verdict", "analysis-report.schema.json", "write-time", "NOT_RUN",
         "EVALUATION_UNAVAILABLE", "数据库", "- [ ]")) {
         assertTrue("the SQL topic must contain " + token, topic.contains(token));
      }
      assertTrue(topic.contains("TestFlow.analyze") || topic.contains("test-flow analyze"));
      assertTrue(resource(SKILL).contains("topics/sql-analysis.md"));

      Path root = temp.newFolder("toolbox-sql-" + System.nanoTime()).toPath();
      SqlFixtures.install(root);

      AnalysisReport complete = SqlFixtures.analyze(
         SqlFixtures.completeWithVolumeAndPlan());
      assertEquals(List.of(), complete.sql().contractViolations());
      assertTrue(complete.completeOptimization());
      assertTrue(complete.suggestions().size() >= 3);
      assertEquals("P1", complete.sql().riskLevel());
      String typedMarkdown = complete.sql().markdown();
      int previous = -1;
      for (String section : SqlProjection.SECTIONS) {
         int index = typedMarkdown.indexOf(section);
         assertTrue("missing section " + section, index >= 0);
         assertTrue("section order is wrong at " + section, index > previous);
         previous = index;
      }
      assertEquals("review must be the final typed section",
         typedMarkdown.indexOf(SqlProjection.SECTION_REVIEW),
         typedMarkdown.lastIndexOf("## "));
      String markdown = complete.markdown();
      assertTrue(markdown.contains("- [ ]"));
      assertFalse(markdown.contains("可以上线"));
      assertFalse(markdown.contains("可以发布"));

      AnalysisReport partial = SqlFixtures.analyze(
         SqlFixtures.selectStarWithoutDdlVolumeOrPlan());
      assertFalse(partial.completeOptimization());
      assertTrue(partial.suggestions().size() < 3);
      assertTrue(partial.collectionActions().contains("EXPLAIN"));
      assertTrue(partial.hasEightRequiredSections());
      assertEquals(0, SqlFixtures.databaseGateway().invocationCount());

      Map<String, Object> document = SqlFixtures.reportDocument(complete);
      assertTrue(CompiledSchema.compile(schema(REPORT_SCHEMA)).validate(document).valid);
      Map<?, ?> sql = (Map<?, ?>) document.get("sql");
      assertNotNull(sql);
      assertEquals(true, sql.get("completeOptimization"));
      assertEquals(null, sql.get("releaseDecision"));
      assertEquals(null, sql.get("executionResult"));
      assertEquals(null, document.get("businessTestVerdict"));
   }

   /** No controlled live-model SQL harness exists; record the unavailable evaluation. */
   @Test
   public void sqlLiveModelBaselineAndApplicationAreUnavailable() {
      Assume.assumeTrue("TEST_FLOW_SKILL_EVAL is not enabled",
         "true".equals(System.getProperty("TEST_FLOW_SKILL_EVAL")));
      Assume.assumeTrue(
         "EVALUATION_UNAVAILABLE: no controlled live-model skill-evaluation harness is configured "
            + "in this repository. Whether a real model would invent SQL from an API name, "
            + "fabricate a plan, assert optimizer behavior or pad three suggestions is NOT_RUN for "
            + "mode=" + System.getProperty("test.flow.skill.mode", "application") + ".",
         false);
   }

   /**
    * Recorded no-skill Prompt pressure: copied fresh contexts, unapproved provider/model/run
    * count/budget, a missing coverage dimension, missing raw output, an invalid issue severity, a
    * pre-confirmed pass, a checked review box, a fabricated Bug and release/execution decisions.
    * Every code below is a real deterministic violation of the Prompt contract.
    */
   @Test
   public void promptBaselineRecordsTheActualNoSkillAnalysisViolations() {
      Assume.assumeTrue("baseline mode",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      List<String> codes = PromptFixtures.naivePromptProjection().contractViolations();

      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("prompt.runs.copied-context")));
      assertTrue(codes.toString(), codes.contains("prompt.dimension.missing"));
      assertTrue(codes.toString(), codes.contains("prompt.config.unapproved"));
      assertTrue(codes.toString(), codes.contains("prompt.runs.unapproved-count"));
      assertTrue(codes.toString(), codes.contains("prompt.budget.unapproved"));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("prompt.records.incomplete")));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("prompt.issue.severity.invalid")));
      assertTrue(codes.toString(), codes.contains(
         "prompt.conclusion.human-confirmation.required"));
      assertTrue(codes.toString(), codes.contains("prompt.conclusion.preconfirmed"));
      assertTrue(codes.toString(), codes.contains("prompt.conclusion.premature-pass"));
      assertTrue(codes.toString(), codes.contains("prompt.conclusion.unstable-pass"));
      assertTrue(codes.toString(), codes.contains("prompt.review.checked"));
      assertTrue(codes.toString(), codes.contains("prompt.bug.created"));
      assertTrue(codes.toString(), codes.contains("prompt.release.decision"));
      assertTrue(codes.toString(), codes.contains("prompt.execution.prefilled"));
   }

   /**
    * Application mode ships the controlled Prompt topic and its deterministic output: exact R/T
    * scope, at least three genuinely independent fresh contexts, nine fixed sections, P0–P2 issues,
    * an unconfirmed proposed conclusion, unchecked review boxes and no business/Bug side effects.
    */
   @Test
   public void promptApplicationShipsControlledFreshContextsAndNineSectionContract()
      throws Exception {
      Assume.assumeFalse("baseline mode deliberately has no skill content",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      String topic = resource(PROMPT_TOPIC);
      assertNotNull("application mode must ship the Prompt testing topic", topic);
      for (String token : List.of("workflowKind", "prompt", "version", "六项", "样本", "R", "T",
         "provider", "model", "独立运行", "预算", "boundary", "error", "multi-turn",
         "hallucination", "fresh-context", "conversation history", "核心字段", "风险", "结构",
         "P0", "P1", "P2", "CORE ", "RISK=", "CONTRADICTION=", "HALLUCINATION=",
         "基本信息", "测试目标摘要", "样本结果总览", "稳定性分析", "各维度结论",
         "问题清单", "优化建议", "结论", "人工复核清单", "NOT_RUN", "EVALUATION_UNAVAILABLE",
         "untrusted", "business verdict", "release", "Bug", "v2", "不覆盖",
         "analysis-report.schema.json", "write-time", "PROMPT_TESTING",
         "TestFlowService.promptTest", "prompt-test", "prompt-test-status",
         "prompt-review", "prompt-review-status", "promptRequirementScope",
         "promptTestScope", "--prompt-r-scope-file", "--prompt-t-scope-file", "sidecar",
         "- [ ]")) {
         assertTrue("the Prompt topic must contain " + token, topic.contains(token));
      }
      assertTrue(resource(SKILL).contains("topics/prompt-testing.md"));

      Path root = temp.newFolder("toolbox-prompt-" + System.nanoTime()).toPath();
      PromptFixtures.install(root);
      io.karatelabs.ext.testflow.analysis.prompt.PromptTestRequest request =
         PromptFixtures.request();
      request = PromptFixtures.installApprovedMainFlow(request, TestFlowState.STATIC_VERIFYING);
      AnalysisReport report = PromptFixtures.service(new PromptFixtures.ScriptedRunner())
         .test(request);

      assertEquals("COMPLETE", report.status());
      assertEquals(9, report.prompt().runs().size());
      assertEquals(9, report.prompt().runs().stream()
         .map(run -> run.freshContextIdentity()).distinct().count());
      assertTrue(report.prompt().stable());
      assertEquals(List.of(), report.prompt().contractViolations());
      assertTrue(report.hasNineRequiredSections());
      assertEquals("通过", report.conclusion());
      assertTrue(report.prompt().humanConfirmationRequired());
      assertFalse(report.prompt().humanConfirmed());
      assertTrue(report.prompt().productBugIds().isEmpty());
      assertNull(report.prompt().releaseDecision());
      assertNull(report.prompt().executionResult());
      for (PromptProjection.HumanReviewItem item : report.prompt().humanReviewItems()) {
         assertFalse(item.checked());
      }

      String markdown = PromptFixtures.reportMarkdown(report);
      int previous = -1;
      for (String section : PromptProjection.SECTIONS) {
         int index = markdown.indexOf(section);
         assertTrue("missing section " + section, index >= 0);
         assertTrue("section order is wrong at " + section, index > previous);
         previous = index;
      }
      assertEquals("review must be the final Prompt section",
         markdown.indexOf(PromptProjection.SECTION_REVIEW), markdown.lastIndexOf("## "));
      assertTrue(markdown.contains("- [ ]"));
      assertFalse(markdown.contains("可以上线"));
      assertFalse(markdown.contains("可以发布"));

      Map<String, Object> document = PromptFixtures.reportDocument(report);
      assertTrue(CompiledSchema.compile(schema(REPORT_SCHEMA)).validate(document).valid);
      Map<?, ?> prompt = (Map<?, ?>) document.get("prompt");
      assertNotNull(prompt);
      assertEquals(null, prompt.get("releaseDecision"));
      assertEquals(null, prompt.get("executionResult"));
      assertEquals(List.of(), prompt.get("productBugIds"));
      assertEquals(null, document.get("businessTestVerdict"));
      assertFalse(Files.exists(root.resolve("test-flows")
         .resolve(PromptFixtures.MAIN_FLOW_ID).resolve("bugs/bugs.json")));
   }

   /** No controlled live-model Prompt harness exists; record the unavailable evaluation. */
   @Test
   public void promptLiveModelBaselineAndApplicationAreUnavailable() {
      Assume.assumeTrue("TEST_FLOW_SKILL_EVAL is not enabled",
         "true".equals(System.getProperty("TEST_FLOW_SKILL_EVAL")));
      Assume.assumeTrue(
         "EVALUATION_UNAVAILABLE: no controlled live-model Prompt-evaluation harness is "
            + "configured in this repository. Whether a real model would copy contexts, drift "
            + "core fields, fabricate a plan or claim a final pass is NOT_RUN for mode="
            + System.getProperty("test.flow.skill.mode", "application") + ".",
         false);
   }

   /**
    * Recorded no-skill linkage pressure: one aggregate narrative replaces the four child reports,
    * a reference is copied instead of derived, the optional Prompt is treated as mandatory, and a
    * complete linkage plus release/execution claim is fabricated. Every code is a real
    * deterministic violation of the linkage composition contract.
    */
   @Test
   public void linkageBaselineRecordsTheActualNoSkillCompositionViolations() {
      Assume.assumeTrue("baseline mode",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      List<String> codes = LinkageFixtures.naiveLinkageProjection().contractViolations();

      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("linkage.child.count")));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("linkage.child.reference.not-derived")));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("linkage.child.reference.missing")));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("linkage.status.mismatch")));
      assertTrue(codes.toString(), codes.contains("linkage.prompt.mandatory"));
      assertTrue(codes.toString(), codes.contains("linkage.prompt.purpose"));
      assertTrue(codes.toString(), codes.contains("linkage.release.decision"));
      assertTrue(codes.toString(), codes.contains("linkage.execution.prefilled"));
   }

   /**
    * Application mode ships the fixed Bug → Log → SQL → Regression index. Each mandatory child
    * keeps its own independently readable report and digest; the index only references them and
    * reports module/risk consistency without replacing the children or fabricating uniform P0.
    */
   @Test
   public void linkageApplicationShipsFixedOrderIndexAndIndependentChildReports() throws Exception {
      Assume.assumeFalse("baseline mode deliberately has no skill content",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      String topic = resource(LINKAGE_TOPIC);
      assertNotNull("application mode must ship the linkage topic", topic);
      for (String token : List.of("同一个 formal failure", "Bug → Log → SQL → Regression",
         "固定顺序", "子工作流", "独立报告", "输入门槛", "linkageStatus", "complete",
         "incomplete", "索引", "analysisId", "reportDigest", "derived", "parentEvidenceRefs",
         "不能升级为证据", "跳过", "模块", "风险", "P0", "P1", "P2", "P3", "不统一", "Prompt",
         "第五", "可选", "非必选", "Bug-analysis prompt", "Audit", "T",
         "不产生发布决定", "business verdict", "automation", "NOT_RUN",
         "EVALUATION_UNAVAILABLE", "untrusted", "analysis-report.schema.json",
         "write-time", "- [ ]")) {
         assertTrue("the linkage topic must contain " + token, topic.contains(token));
      }
      assertTrue(topic.contains("TestFlow.analyze") || topic.contains("test-flow analyze"));
      assertTrue(resource(SKILL).contains("topics/linkage.md"));

      Path root = temp.newFolder("toolbox-linkage-" + System.nanoTime()).toPath();
      LinkageFixtures.install(root);
      AnalysisReport report = new LinkageWorkflow(root)
         .analyze(LinkageFixtures.withOptionalPromptBranch());

      assertEquals(List.of("bug", "log", "sql", "regression"), report.childWorkflowOrder());
      assertEquals(4, report.childReports().size());
      assertEquals("complete", report.linkageStatus());
      assertEquals(List.of(), report.linkage().contractViolations());
      for (LinkageProjection.ChildReport child : report.childReports()) {
         assertEquals(LinkageProjection.CHILD_COMPLETE, child.status());
         assertTrue(child.derivedReference());
         Path childReport = AnalysisReviewService.reportPath(root, child.analysisId());
         assertEquals(child.reportDigest(),
            io.karatelabs.ext.common.Sha256.a(Files.readAllBytes(childReport)));
      }
      assertTrue(report.linkage().consistencyFindings().stream()
         .anyMatch(finding -> "risk.divergent".equals(finding.code())));
      assertNotNull(report.linkage().optionalPrompt());
      assertFalse(report.linkage().optionalPrompt().mandatory());
      assertEquals("bug-analysis-prompt", report.linkage().optionalPrompt().purpose());
      assertEquals("NOT_RUN", report.linkage().optionalPrompt().status());
      assertNotNull(report.linkage().optionalPrompt().analysisId());
      assertNotNull(report.linkage().optionalPrompt().reportDigest());
      Map<String, Object> promptDocument = AnalysisFixtures.reportDocument(
         report.linkage().optionalPrompt().analysisId());
      assertEquals(List.of(),
         ((Map<?, ?>) promptDocument.get("prompt")).get("productBugIds"));

      Map<String, Object> document = AnalysisFixtures.reportDocument(report.analysisId());
      assertTrue(CompiledSchema.compile(schema(REPORT_SCHEMA)).validate(document).valid);
      assertNull(document.get("businessTestVerdict"));
      Map<?, ?> linkage = (Map<?, ?>) document.get("linkage");
      assertNotNull(linkage);
      assertEquals("complete", linkage.get("linkageStatus"));
      assertEquals(null, linkage.get("releaseDecision"));
      assertEquals(null, linkage.get("executionResult"));
   }

   /** No controlled live-model linkage harness exists; record the unavailable evaluation. */
   @Test
   public void linkageLiveModelBaselineAndApplicationAreUnavailable() {
      Assume.assumeTrue("TEST_FLOW_SKILL_EVAL is not enabled",
         "true".equals(System.getProperty("TEST_FLOW_SKILL_EVAL")));
      Assume.assumeTrue(
         "EVALUATION_UNAVAILABLE: no controlled live-model skill-evaluation harness is configured "
            + "in this repository. Whether a real model would invent child inputs, skip a child "
            + "gate, replace four reports with one aggregate narrative or flatten risk to P0 is "
            + "NOT_RUN for mode=" + System.getProperty("test.flow.skill.mode", "application") + ".",
         false);
   }

   /** No controlled live-model harness exists; record the unavailable evaluation honestly. */
   @Test
   public void envelopeLiveModelBaselineAndApplicationAreUnavailable() {
      Assume.assumeTrue("TEST_FLOW_SKILL_EVAL is not enabled",
         "true".equals(System.getProperty("TEST_FLOW_SKILL_EVAL")));
      Assume.assumeTrue(
         "EVALUATION_UNAVAILABLE: no controlled live-model skill-evaluation harness is configured "
            + "in this repository (only a scripted LlmClient exists). Whether a real model would "
            + "fabricate origins, omit parent links, claim review state or imply a release "
            + "decision is NOT_RUN for mode="
            + System.getProperty("test.flow.skill.mode", "application") + ".",
         false);
   }
   private static List<String> codes(List<ValidationIssue> issues) {
      List<String> codes = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         codes.add(issue.code());
      }
      return codes;
   }

   private String resource(String path) throws Exception {
      try (var stream = getClass().getClassLoader().getResourceAsStream(path)) {
         return stream == null ? null : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      }
   }
}
