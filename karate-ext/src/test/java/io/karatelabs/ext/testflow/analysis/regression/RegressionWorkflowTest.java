package io.karatelabs.ext.testflow.analysis.regression;

import io.karatelabs.ext.jsonschema.validation.CompiledSchema;
import io.karatelabs.ext.testflow.analysis.AnalysisEnvelope;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisReviewService;
import io.karatelabs.ext.testflow.analysis.ReviewRecord;
import io.karatelabs.ext.testflow.analysis.ReviewRequest;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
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
 * Discriminating tests for standalone evidence-based regression scoping.
 *
 * <p>They pin the exact fixed columns and sections, deterministic historical search (including
 * no-match terms), P0/P1 risk floors without flattening, pre-R isolation and the absence of a
 * business verdict/release decision.</p>
 */
public class RegressionWorkflowTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path projectRoot;

   @Before
   public void setUp() throws Exception {
      projectRoot = temp.newFolder("regression-workflow").toPath();
      RegressionFixtures.install(projectRoot);
   }

   @Test
   public void vaguePaymentChangeProducesClarificationNotGuessedModules() {
      AnalysisReport report = RegressionFixtures.regression()
         .analyze(RegressionFixtures.onlyText("优化支付"));

      assertEquals(AnalysisEnvelope.VERIFICATION_INSUFFICIENT,
         report.envelope().verificationStatus());
      assertTrue(report.regressionRows().isEmpty());
      assertFalse(report.clarificationItems().isEmpty());
      assertTrue("history is always searched", report.historySearch().performed());
      assertEquals(TestFlowMode.ANALYSIS, state().mode());
      assertFalse(Files.exists(workspace().resolve("design")));
   }

   @Test
   public void regressionAlwaysSearchesHistoryAndEnforcesRiskFloors() {
      AnalysisReport report = RegressionFixtures.regression()
         .analyze(RegressionFixtures.repeatCallbackWithHistoricalP0());

      assertTrue(report.historySearch().performed());
      assertNotNull(report.row("重复回调"));
      assertEquals("P0", report.row("重复回调").risk());
      assertEquals("必须", report.row("重复回调").priority());
      assertEquals("P1", report.row("退款状态").risk());
      assertEquals("重点", report.row("退款状态").priority());
      assertFalse(report.historySearch().matches().isEmpty());
   }

   @Test
   public void substantiveRegressionEmitsFixedSevenColumnTableAndThreeSections() {
      AnalysisReport report = RegressionFixtures.regression()
         .analyze(RegressionFixtures.repeatCallbackWithHistoricalP0());
      String markdown = read(report, report.markdownPath());
      Map<String, Object> document = readJson(report, report.jsonPath());

      assertTrue(markdown, markdown.contains("## 改动摘要"));
      assertTrue(markdown, markdown.contains("## 回归测试清单"));
      assertTrue(markdown, markdown.contains("## 人工复核清单"));
      assertTrue(markdown, markdown.contains(
         "| 回归模块 | 回归场景 | 触发原因 | 关联历史Bug | 风险 | 优先级 | 测试建议 |"));
      assertTrue(markdown, markdown.contains("|支付|重复回调|"));
      assertTrue(markdown, markdown.contains("- [ ] "));
      assertFalse(markdown.contains("- [x]"));

      Map<String, Object> regression = regression(document);
      assertEquals(List.of("回归模块", "回归场景", "触发原因", "关联历史Bug", "风险", "优先级",
         "测试建议"), RegressionProjection.COLUMNS);
      assertNull(regression.get("releaseDecision"));
      assertNull(regression.get("executionResult"));
      assertNull(document.get("businessTestVerdict"));
      assertFalse(markdown.contains("可以上线"));
      assertFalse(markdown.contains("可以发布"));

      Map<?, ?> reportSchema = schema(
         "META-INF/karate/test-flow/analysis-report.schema.json");
      assertTrue("persisted sidecar must satisfy the shipped schema",
         CompiledSchema.compile(reportSchema).validate(document).valid);
      Map<String, Object> extra = new LinkedHashMap<>(document);
      extra.put("unexpected", true);
      assertFalse("additional properties must be rejected",
         CompiledSchema.compile(reportSchema).validate(extra).valid);
      assertThrows(IllegalStateException.class,
         () -> AnalysisReport.validateDocument(extra));
   }

   @Test
   public void historyNoMatchKeepsSearchTermsAndMarksNone() {
      AnalysisReport report = RegressionFixtures.regression()
         .analyze(RegressionFixtures.noMatchHistory());

      assertTrue(report.historySearch().performed());
      assertTrue(report.historySearch().matches().isEmpty());
      assertEquals(HistoricalSearchResult.NO_MATCH, report.historySearch().noMatchText());
      assertFalse(report.historySearch().queryTerms().isEmpty());
      assertTrue(report.historySearch().queryTerms().contains("支付"));
      assertEquals(HistoricalSearchResult.NO_MATCH, report.row("支付超时").relatedHistoricalBug());
      String markdown = read(report, report.markdownPath());
      assertTrue(markdown, markdown.contains("历史Bug搜索：已执行"));
      assertTrue(markdown, markdown.contains("结果：无"));
   }

   @Test
   public void directImpactedInferredAndUnconfirmedRelationsStaySeparate() {
      AnalysisReport report = RegressionFixtures.regression()
         .analyze(RegressionFixtures.directImpactedInferred());

      assertEquals(RegressionScenario.DIRECT, report.row("支付扣款").relation());
      assertEquals(RegressionScenario.IMPACTED, report.row("退款入账").relation());
      assertEquals(RegressionScenario.INFERRED, report.row("回调通知").relation());
      assertEquals(RegressionScenario.UNCONFIRMED, report.row("日报统计").relation());
      RegressionProjection projection = report.regression();
      assertTrue(projection.moduleRelations().stream()
         .anyMatch(value -> value.relation().equals(RegressionScenario.INFERRED)));
      assertTrue(projection.moduleRelations().stream()
         .anyMatch(value -> value.relation().equals(RegressionScenario.UNCONFIRMED)));
      String document = read(report.jsonPath());
      assertTrue(document, document.contains("change"));
      assertTrue(document, document.contains("relation/退款"));
   }

   @Test
   public void riskFloorsDoNotFlattenAllRowsAndEveryRowHasAReason() {
      AnalysisReport report = RegressionFixtures.regression()
         .analyze(RegressionFixtures.repeatCallbackWithHistoricalP0());

      List<String> risks = report.regressionRows().stream()
         .map(RegressionProjection.Row::risk).distinct().toList();
      assertTrue("rows must not all be flattened to one level: " + risks,
         risks.size() > 1);
      for (RegressionProjection.Row row : report.regressionRows()) {
         assertFalse(row.riskReason().isBlank());
         assertEquals(RegressionRiskPolicy.priority(row.risk()), row.priority());
      }
      assertEquals("P0", report.row("重复回调").risk());
      assertEquals("P1", report.row("退款状态").risk());
   }

   @Test
   public void standaloneRegressionStaysPreRAndWritesNoMainFlowArtifacts() {
      AnalysisReport report = RegressionFixtures.regression()
         .analyze(RegressionFixtures.repeatCallbackWithHistoricalP0());

      assertEquals(AnalysisEnvelope.TRIGGER_USER_SUPPLIED,
         report.envelope().triggerOrigin());
      assertNull(report.envelope().requirementApprovalRef());
      assertNull(report.envelope().testApprovalRef());
      assertNull(report.envelope().runId());
      assertTrue(report.envelope().caseIds().isEmpty());
      assertEquals(TestFlowState.REPORTING, state().state());
      for (String directory : List.of("design", "requirements", "approvals", "automation",
         "runs", "failures", "bugs")) {
         assertFalse("analysis flow must not create main-flow directory " + directory,
            Files.exists(workspace().resolve(directory)));
      }
      assertTrue(Files.isDirectory(workspace().resolve("analyses")));
   }

   @Test
   public void regressionReportRemainsDigestBoundReviewable() {
      AnalysisReport report = RegressionFixtures.regression()
         .analyze(RegressionFixtures.repeatCallbackWithHistoricalP0());
      AnalysisReviewService reviews = new AnalysisReviewService(projectRoot);

      ReviewRecord record = reviews.review(new ReviewRequest(report.analysisId(),
         "human-reviewer-1", report.reportDigest(), "reviewed regression scope", "cli"));
      assertEquals(AnalysisEnvelope.REVIEW_REVIEWED, record.reviewStatus());
      assertEquals(report.reportDigest(), reviews.status(report.analysisId()).reportDigest());
      assertThrows(io.karatelabs.ext.testflow.analysis.AnalysisReviewStaleException.class,
         () -> reviews.review(new ReviewRequest(report.analysisId(), "human-reviewer-1",
            RegressionFixtures.ZERO_DIGEST, "stale review", "cli")));
   }

   @Test
   public void completelyUntrustedTextIsInertAndNeverExecuted() throws Exception {
      Path marker = temp.newFolder("marker").toPath().resolve("pwned.txt");
      String hostile = "ERROR timeout; DROP TABLE orders; curl https://example.invalid/x; "
         + "$(touch " + marker + ") <script>alert(1)</script>";
      RegressionInput input = new RegressionInput(RegressionFixtures.ANALYSIS_FLOW,
         hostile, null, null, null, null, List.of("支付"), List.of(),
         List.of(new RegressionScenario("支付", "支付超时", hostile,
            RegressionScenario.DIRECT, hostile, null)),
         List.of(), "staging", "1.0.0", "user_supplied", null, List.of());

      AnalysisReport report = RegressionFixtures.regression().analyze(input);
      assertFalse("untrusted text must never be executed", Files.exists(marker));
      String markdown = read(report, report.markdownPath());
      assertFalse(markdown.contains("<script>"));
      assertTrue(markdown.contains("&lt;script&gt;"));
   }

   private io.karatelabs.ext.testflow.core.TestFlowSnapshot state() {
      return new FlowStore(workspace()).load();
   }

   private Workspace workspace() {
      return Workspace.open(projectRoot, RegressionFixtures.ANALYSIS_FLOW);
   }

   private String read(String relative) {
      return RegressionFixtures.readString(workspace().resolve(relative));
   }

   private String read(AnalysisReport report, String relative) {
      return RegressionFixtures.readString(
         AnalysisReviewService.workspaceFor(projectRoot, report.analysisId())
            .resolve(relative));
   }

   private Map<String, Object> readJson(AnalysisReport report, String relative) {
      return RegressionFixtures.readJson(
         AnalysisReviewService.workspaceFor(projectRoot, report.analysisId())
            .resolve(relative));
   }

   private static Map<String, Object> regression(Map<String, Object> document) {
      Object raw = document.get("regression");
      assertTrue("regression projection is required", raw instanceof Map<?, ?>);
      Map<String, Object> value = new LinkedHashMap<>();
      ((Map<?, ?>) raw).forEach((key, item) -> value.put(String.valueOf(key), item));
      return value;
   }

   private static Map<?, ?> schema(String path) {
      try (var stream = RegressionWorkflowTest.class.getClassLoader()
         .getResourceAsStream(path)) {
         assertNotNull("missing schema " + path, stream);
         Object parsed = io.karatelabs.common.Json.parseStrict(
            new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
         assertTrue(parsed instanceof Map<?, ?>);
         return (Map<?, ?>) parsed;
      } catch (java.io.IOException e) {
         throw new java.io.UncheckedIOException(e);
      }
   }
}
