package io.karatelabs.ext.testflow.analysis.log;

import io.karatelabs.ext.jsonschema.validation.CompiledSchema;
import io.karatelabs.ext.testflow.analysis.AnalysisFixtures;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic signal-gated log analysis.
 *
 * <p>The gate is evaluated before any wording: fewer than three effective signal categories
 * produce only the missing-evidence checklist. Full reports preserve the raw level/service/
 * exception/id/path/timestamp strings, never infer a certain service without a trace id, and keep
 * historical patterns and ELK/APM/SQL queries as hypotheses/suggestions only.</p>
 */
public class LogAnalysisWorkflowTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path projectRoot;

   @Before
   public void setUp() throws Exception {
      projectRoot = temp.newFolder("log-" + System.nanoTime()).toPath();
      LogFixtures.install(projectRoot);
   }

   @Test
   public void fewerThanThreeSignalCategoriesOnlyProducesMissingEvidenceChecklist() {
      AnalysisReport report = LogFixtures.analyze(LogFixtures.onlyLevelAndException());

      assertEquals("missing-evidence-checklist", report.reportKind());
      assertFalse(report.markdown().contains("确定根因"));
      assertFalse(report.hasCompleteSections());
      assertTrue(report.collectionSuggestions().contains("trace ID"));

      assertTrue(report.missingInformation().contains("trace ID"));
      assertNull("a gated report must not name a root-cause service",
         report.rootCauseService());
      assertTrue(report.failureNodes().isEmpty());
      for (String section : LogProjection.SECTIONS) {
         assertFalse("gated output must not contain a full-report section: " + section,
            report.markdown().contains(section));
      }
      assertTrue(report.markdown(), report.markdown().contains("证据不足"));
      assertEquals(2, report.log().effectiveCategoryCount());
      assertEquals(List.of("level", "exception"), report.log().signalCategories());
   }

   @Test
   public void noTraceIdCannotIdentifyCertainFailureService() {
      AnalysisReport report = LogFixtures.analyze(LogFixtures.threeSignalsWithoutTrace());

      assertTrue(report.missingInformation().contains("trace ID"));
      assertEquals("待确认", report.rootCauseService());
      assertTrue(report.failureNodes().stream().allMatch(node -> node.logBacked()));
      assertTrue("without a trace id no failure node may be asserted",
         report.failureNodes().isEmpty());
      for (LogProjection.CallChainNode node : report.log().callChain()) {
         assertFalse("without a trace id no chain node may be called the failure node",
            "异常节点".equals(node.role()));
      }
      assertTrue(report.hasCompleteSections());
      assertFalse(report.markdown().contains("确定是 payment-service"));
   }

   @Test
   public void signalCategoriesAreCountedDeterministicallyBeforeWording() {
      LogSignals full = LogFixtures.extractor().extract(LogFixtures.paymentRawLog());

      assertEquals(4, full.effectiveCategoryCount());
      assertEquals(List.of("level", "service", "exception", "trace"),
         full.signalCategories());
      assertEquals("ERROR", full.highestLevel());
      assertTrue(full.levels().contains("INFO"));
      assertTrue(full.services().contains("payment-service"));
      assertTrue(full.exceptionTerms().contains("java.sql.SQLException"));
      assertTrue(full.exceptionTerms().contains("lock wait timeout exceeded"));
      assertEquals(LogFixtures.PAYMENT_TRACE, full.traceId());
      assertTrue(full.paths().contains(LogFixtures.PAYMENT_PATH));
      assertTrue(full.timestamps().contains("2026-11-11T10:00:00Z"));
      assertTrue(full.timestamps().contains("2026-11-11T10:00:02Z"));
      assertEquals("payment-service", full.errorService());
      assertEquals("数据库锁等待超时", full.exceptionType());

      LogSignals two = LogFixtures.extractor()
         .extract(LogFixtures.onlyLevelAndException().rawLog());
      assertEquals(2, two.effectiveCategoryCount());
      assertEquals(List.of("level", "exception"), two.signalCategories());
      assertEquals("待确认", two.exceptionType());

      LogSignals three = LogFixtures.extractor()
         .extract(LogFixtures.threeSignalsWithoutTrace().rawLog());
      assertEquals(3, three.effectiveCategoryCount());
      assertEquals(List.of("level", "service", "exception"), three.signalCategories());
      assertNull(three.traceId());
   }

   @Test
   public void completeReportHasExactlyTheElevenFixedSectionsInOrder() {
      AnalysisReport report = LogFixtures.analyze(LogFixtures.paymentLockTimeout());

      assertTrue(report.hasCompleteSections());
      assertEquals("log-analysis-report", report.reportKind());
      assertEquals(4, report.log().effectiveCategoryCount());

      String markdown = report.markdown();
      int previous = -1;
      for (String section : LogProjection.SECTIONS) {
         int index = markdown.indexOf(section);
         assertTrue("missing section " + section + " in " + markdown, index >= 0);
         assertTrue("section order is wrong at " + section, index > previous);
         previous = index;
      }
      assertEquals(LogProjection.SECTIONS, List.of(
         "## 异常摘要", "## 异常类型", "## 调用链", "## 疑似模块", "## 建议查看日志",
         "## 建议检查接口/SQL", "## 验证步骤", "## 历史规律", "## 风险等级", "## 缺失信息",
         "## 人工复核点"));
   }

   @Test
   public void unknownExceptionTypeStaysPendingConfirmation() {
      AnalysisReport report = LogFixtures.analyze(LogFixtures.unknownExceptionType());

      assertEquals("待确认", report.log().exceptionType());
      assertTrue(report.hasCompleteSections());
      String markdown = report.markdown();
      int type = markdown.indexOf("## 异常类型");
      assertTrue(type >= 0);
      assertTrue(markdown.substring(type).contains("待确认"));
      assertEquals("billing-service", report.rootCauseService());
   }

   @Test
   public void blankOwnerStaysBlankWithoutAnOwnerMap() {
      AnalysisReport withoutMap = LogFixtures.analyze(LogFixtures.paymentLockTimeout());
      assertFalse(withoutMap.log().suspectedModules().isEmpty());
      for (LogProjection.SuspectModule module : withoutMap.log().suspectedModules()) {
         assertNull("no owner may be invented without an owner map", module.owner());
      }

      AnalysisReport withMap = LogFixtures.analyze(
         LogFixtures.paymentLockTimeoutWithOwnerMap());
      Map<String, String> owners = new java.util.LinkedHashMap<>();
      for (LogProjection.SuspectModule module : withMap.log().suspectedModules()) {
         owners.put(module.module(), module.owner());
      }
      assertEquals("张三", owners.get("payment-service"));
      assertEquals("李四", owners.get("支付回调"));
   }

   @Test
   public void historicalPatternsAndQueriesAreHypothesesAndSuggestionsOnly() {
      AnalysisReport report = LogFixtures.analyze(LogFixtures.paymentLockTimeout());

      assertFalse(report.log().historicalPatterns().isEmpty());
      for (LogProjection.HistoricalHypothesis hypothesis : report.log().historicalPatterns()) {
         assertFalse(hypothesis.pattern().isBlank());
         assertFalse("a historical pattern must stay a hypothesis",
            hypothesis.hypothesis().isBlank());
         assertTrue(hypothesis.hypothesis(),
            hypothesis.hypothesis().contains("假设") || hypothesis.hypothesis().contains("可能"));
      }
      String markdown = report.markdown();
      int history = markdown.indexOf("## 历史规律");
      assertTrue(history >= 0);
      String historySection = markdown.substring(history,
         markdown.indexOf("## 风险等级"));
      assertTrue(historySection, historySection.contains("假设"));
      assertFalse(historySection, historySection.contains("根因是"));

      assertFalse(report.log().suggestedLogChecks().isEmpty());
      assertTrue(report.log().suggestedLogChecks().toString(),
         report.log().suggestedLogChecks().stream().anyMatch(value ->
            value.contains("ELK") || value.contains("APM")));
      assertFalse(report.log().suggestedSqlChecks().isEmpty());
      for (String sql : report.log().suggestedSqlChecks()) {
         String upper = sql.toUpperCase(java.util.Locale.ROOT);
         assertTrue("SQL advice is a read-only suggestion only: " + sql,
            sql.contains("建议") && !upper.contains("DELETE") && !upper.contains("UPDATE")
               && !upper.contains("INSERT") && !upper.contains("DROP"));
      }
      assertFalse(markdown.contains("已执行 SQL"));
      assertFalse(markdown.contains("执行通过"));
   }

   @Test
   public void reportHasNoReleaseDecisionOrPrefilledExecutionAndUncheckedReviews() {
      AnalysisReport report = LogFixtures.analyze(LogFixtures.paymentLockTimeout());

      assertEquals(List.of(), report.log().contractViolations());
      assertNull(report.log().releaseDecision());
      assertNull(report.log().executionResult());
      assertFalse(report.log().humanReviewItems().isEmpty());
      for (LogProjection.HumanReviewItem item : report.log().humanReviewItems()) {
         assertFalse(item.checked());
      }
      String markdown = report.markdown();
      assertTrue(markdown.contains("- [ ]"));
      assertFalse(markdown.contains("可以上线"));
      assertFalse(markdown.contains("可以发布"));
      assertTrue(markdown.contains("不产生发布决定"));
   }

   @Test
   public void naiveProjectionRecordsTheActualNoSkillViolations() {
      List<String> codes = LogFixtures.naiveLogProjection().contractViolations();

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

   @Test
   public void rawLogIsRequiredAndInert() throws Exception {
      assertThrows(IllegalArgumentException.class, LogFixtures::missingRawLog);

      Path wouldBePwned = projectRoot.resolve("PWNED-BY-LOG");
      assertFalse(Files.exists(wouldBePwned));
      AnalysisReport report = LogFixtures.analyze(
         LogFixtures.suspiciousRawLog(wouldBePwned));
      assertFalse("raw log text must never be executed", Files.exists(wouldBePwned));
      assertFalse(LogFixtures.reportJson(report).contains("PWNED-BY-LOG"));
   }

   @Test
   public void rawLogSecretsAreNotPersistedVerbatim() {
      AnalysisReport report = LogFixtures.analyze(LogFixtures.rawLogWithSecret());

      String json = LogFixtures.reportJson(report);
      String markdown = report.markdown();
      assertFalse(json, json.contains("hunter2"));
      assertFalse(markdown, markdown.contains("hunter2"));
      assertEquals("数据库锁等待超时", report.log().exceptionType());
   }

   @Test
   public void onlyLogBackedNodesCanBeMarkedFailureNodes() {
      AnalysisReport report = LogFixtures.analyze(LogFixtures.paymentLockTimeout());

      assertFalse(report.log().callChain().isEmpty());
      for (LogProjection.CallChainNode node : report.log().callChain()) {
         assertTrue("production chain nodes must be log backed", node.logBacked());
      }
      assertFalse(report.failureNodes().isEmpty());
      for (LogProjection.CallChainNode node : report.failureNodes()) {
         assertTrue(node.logBacked());
         assertTrue(node.failureNode());
         assertNotNull(node.service());
      }
      assertEquals(LogFixtures.PAYMENT_TRACE, report.log().traceId());
      assertEquals("payment-service", report.rootCauseService());
   }

   @Test
   public void persistedLogSidecarValidatesAndExposesTheTypedProjection() throws Exception {
      AnalysisReport report = LogFixtures.analyze(LogFixtures.paymentLockTimeout());
      Map<String, Object> document = LogFixtures.reportDocument(report);

      Object schema = io.karatelabs.common.Json.parseStrict(resource(
         "META-INF/karate/test-flow/analysis-report.schema.json"));
      assertTrue("the persisted log sidecar must satisfy its shipped schema",
         CompiledSchema.compile(schema).validate(document).valid);
      assertNotNull(document.get("log"));
      assertNull(document.get("regression"));
      assertNull(document.get("businessTestVerdict"));

      Map<?, ?> log = (Map<?, ?>) document.get("log");
      assertEquals("log-analysis-report", log.get("reportKind"));
      assertEquals(4, log.get("effectiveCategoryCount"));
      assertEquals("数据库锁等待超时", log.get("exceptionType"));
      assertEquals(LogFixtures.PAYMENT_TRACE, log.get("traceId"));
      assertEquals(null, log.get("releaseDecision"));
      assertEquals(null, log.get("executionResult"));
      assertEquals("unreviewed",
         ((Map<?, ?>) document.get("envelope")).get("reviewStatus"));
      assertEquals(document.get("log"), report.logDocument());
   }

   @Test
   public void formalFailureLogAnalysisPreservesTheBoundEnvelope() {
      AnalysisFixtures.install(projectRoot);
      AnalysisFixtures.installMainFlowWithFormalFailure();

      LogInput input = new LogInput(null, LogFixtures.paymentRawLog(), null, null,
         "staging", "2.1.0", "支付回调", Map.of(), "formal_run",
         AnalysisFixtures.MAIN_FLOW_ID + ":" + AnalysisFixtures.FAILURE_PATH, List.of());
      AnalysisReport report = new LogAnalysisWorkflow(projectRoot).analyze(input);

      assertEquals("formal_run", report.envelope().triggerOrigin());
      assertEquals(AnalysisFixtures.RUN_ID, report.envelope().runId());
      assertEquals("formal_run", report.envelope().evidence("run").origin());
      assertEquals(LogFixtures.PAYMENT_TRACE, report.log().traceId());
      assertEquals("log-analysis-report", report.reportKind());
   }

   private String resource(String path) throws Exception {
      try (var stream = getClass().getClassLoader().getResourceAsStream(path)) {
         return stream == null ? null : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      }
   }
}
