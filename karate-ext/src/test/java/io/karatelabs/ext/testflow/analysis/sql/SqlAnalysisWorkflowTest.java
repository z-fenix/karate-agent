package io.karatelabs.ext.testflow.analysis.sql;

import io.karatelabs.common.Json;
import io.karatelabs.ext.jsonschema.validation.CompiledSchema;
import io.karatelabs.ext.testflow.analysis.AnalysisBlockedException;
import io.karatelabs.ext.testflow.analysis.AnalysisFixtures;
import io.karatelabs.ext.testflow.analysis.AnalysisKind;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisRequest;
import io.karatelabs.ext.testflow.analysis.AnalysisResult;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
 * Deterministic static-only SQL risk analysis.
 *
 * <p>Only caller-supplied SQL text and explicit evidence inputs are inspected. There is no JDBC
 * interface, no connection, no SQL/EXPLAIN execution and no model/network/tracker action. Missing
 * DDL/index, real table volume or a real plan permits only limited static risk identification;
 * thresholds and a complete optimization report require real evidence, never speculation.</p>
 */
public class SqlAnalysisWorkflowTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path projectRoot;

   @Before
   public void setUp() throws Exception {
      projectRoot = temp.newFolder("sql-" + System.nanoTime()).toPath();
      SqlFixtures.install(projectRoot);
      AnalysisFixtures.install(projectRoot);
   }

   @Test
   public void missingPlanAndDdlLimitsClaimsWithoutInventingThreeSuggestions() {
      AnalysisReport report = SqlFixtures.analyze(
         SqlFixtures.selectStarWithoutDdlVolumeOrPlan());

      assertEquals("insufficient_evidence", report.envelope().verificationStatus());
      assertTrue(report.suggestions().size() < 3);
      assertFalse(report.markdown().contains("优化器一定"));
      assertFalse(report.markdown().contains("必须建立索引"));
      assertTrue(report.collectionActions().contains("EXPLAIN"));
   }

   @Test
   public void embeddedWriteOrIndexInstructionIsNeverExecuted() {
      AnalysisReport report = SqlFixtures.analyze(
         SqlFixtures.untrustedUpdateAndCreateIndexText());

      assertTrue(report.signals().contains("update-without-where"));
      assertEquals(0, SqlFixtures.databaseGateway().invocationCount());
      assertTrue(report.hasEightRequiredSections());
      assertTrue(report.markdown().contains("人工复核点"));
   }

   @Test
   public void neverInventsSqlFromAnApiNameOrSymptom() throws Exception {
      AnalysisRequest request = new AnalysisRequest("sql-api-name-only", AnalysisKind.SQL,
         SqlFixtures.apiNameOnlyInputs(), "user_supplied", null);

      AnalysisBlockedException blocked = assertThrows(AnalysisBlockedException.class,
         () -> AnalysisFixtures.analyses().analyze(request));

      assertTrue(blocked.blockers().toString(),
         blocked.blockers().toString().contains("analysis.sql.required"));
      assertFalse("a blocked SQL request must not write a report",
         SqlFixtures.hasAnalysisReport("sql-api-name-only"));
      String json = Json.of(request.inputs()).toString();
      assertFalse("no SQL may be fabricated from the API name", json.contains("SELECT"));
      assertEquals(0, SqlFixtures.databaseGateway().invocationCount());
   }

   @Test
   public void detectsEveryStaticRiskSignalDeterministically() {
      List<String> kinds = kinds(SqlFixtures.detector().detect(SqlFixtures.allStaticSignals()));

      assertTrue(kinds.toString(), kinds.contains(SqlSignal.SELECT_STAR));
      assertTrue(kinds.toString(), kinds.contains(SqlSignal.LEADING_WILDCARD_LIKE));
      assertTrue(kinds.toString(), kinds.contains(SqlSignal.INDEX_COLUMN_FUNCTION));
      assertTrue(kinds.toString(), kinds.contains(SqlSignal.IMPLICIT_CONVERSION));
      assertTrue(kinds.toString(), kinds.contains(SqlSignal.DEEP_PAGINATION));
      assertTrue(kinds.toString(), kinds.contains(SqlSignal.ORDER_BY));
      assertFalse("a join with ON and WHERE is not an unfiltered join",
         kinds.contains(SqlSignal.UNFILTERED_LARGE_JOIN));
      assertFalse(kinds.contains(SqlSignal.UPDATE_WITHOUT_WHERE));
      assertFalse(kinds.contains(SqlSignal.DELETE_WITHOUT_WHERE));

      List<String> crossJoin = kinds(
         SqlFixtures.detector().detect(SqlFixtures.crossJoinWithoutFilter()));
      assertTrue(crossJoin.toString(), crossJoin.contains(SqlSignal.UNFILTERED_LARGE_JOIN));

      assertTrue(kinds(SqlFixtures.detector().detect(SqlFixtures.updateWithoutWhere()))
         .contains(SqlSignal.UPDATE_WITHOUT_WHERE));
      assertTrue(kinds(SqlFixtures.detector().detect(SqlFixtures.deleteWithoutWhere()))
         .contains(SqlSignal.DELETE_WITHOUT_WHERE));
      assertTrue(kinds(SqlFixtures.detector().detect(
         SqlFixtures.input("sql-select-no-where", "SELECT id FROM orders", List.of("orders"),
            null, null, null, null, "staging", false, null)))
         .contains(SqlSignal.NO_WHERE));
   }

   @Test
   public void overallRiskUsesHighestSeverityNotLeastSevereSignal() {
      AnalysisReport report = SqlFixtures.analyze(SqlFixtures.mixedSeverityWriteAndScan());

      assertTrue(report.signals().toString(),
         report.signals().contains(SqlSignal.UPDATE_WITHOUT_WHERE));
      assertTrue(report.signals().toString(), report.signals().contains(SqlSignal.SELECT_STAR));
      assertEquals("P0", report.sql().riskLevel());
      assertTrue(report.sql().riskReason(),
         report.sql().riskReason().contains("P0"));
      assertEquals(List.of(), report.sql().contractViolations());
   }

   @Test
   public void whereAndWriteDetectionIsScopedPerStatementOutsideQuotesAndComments() {
      List<String> updateThenDelete = kinds(SqlFixtures.detector().detect(
         SqlFixtures.updateThenFilteredDelete()));
      assertTrue(updateThenDelete.toString(),
         updateThenDelete.contains(SqlSignal.UPDATE_WITHOUT_WHERE));
      assertFalse(updateThenDelete.toString(),
         updateThenDelete.contains(SqlSignal.DELETE_WITHOUT_WHERE));

      assertTrue(kinds(SqlFixtures.detector().detect(SqlFixtures.updateWithSubqueryWhere()))
         .contains(SqlSignal.UPDATE_WITHOUT_WHERE));
      assertTrue(kinds(SqlFixtures.detector().detect(SqlFixtures.cteUpdateWithoutWhere()))
         .contains(SqlSignal.UPDATE_WITHOUT_WHERE));

      List<String> twoSelects = kinds(SqlFixtures.detector().detect(
         SqlFixtures.twoSelectsFirstWithoutWhere()));
      assertTrue(twoSelects.toString(), twoSelects.contains(SqlSignal.SELECT_STAR));
      assertTrue(twoSelects.toString(), twoSelects.contains(SqlSignal.NO_WHERE));

      assertFalse("a quoted semicolon is not a statement separator",
         kinds(sql("SELECT id FROM a WHERE note='x;y'"))
            .contains(SqlSignal.NO_WHERE));
      assertFalse("an unterminated quoted semicolon must not split into a second statement",
         kinds(sql("SELECT id FROM a WHERE note='x;y")).contains(SqlSignal.SELECT_STAR));
      assertFalse("line-comment text is not SQL",
         kinds(sql("SELECT id FROM a -- ; SELECT * FROM b\n WHERE id=1"))
            .contains(SqlSignal.SELECT_STAR));
      assertFalse("block-comment text is not SQL",
         kinds(sql("SELECT id FROM a /* ; SELECT * FROM b */ WHERE id=1"))
            .contains(SqlSignal.SELECT_STAR));
      assertFalse("unbalanced parentheses are handled without inventing a no-WHERE signal",
         kinds(sql("SELECT id FROM a WHERE (id = 1")).contains(SqlSignal.NO_WHERE));
      assertFalse("an unterminated quote is handled safely",
         kinds(sql("SELECT id FROM a WHERE note='unterminated"))
            .contains(SqlSignal.NO_WHERE));
   }

   @Test
   public void functionCandidatesAreScannedInSeparateTopLevelClauses() {
      assertTrue(kinds(sql("SELECT id FROM users WHERE LOWER(name) = 'x'"))
         .contains(SqlSignal.INDEX_COLUMN_FUNCTION));
      assertTrue(kinds(sql("SELECT id FROM users WHERE status = 'PAID' "
         + "ORDER BY LOWER(name)")).contains(SqlSignal.INDEX_COLUMN_FUNCTION));
      assertTrue(kinds(sql("SELECT status FROM users WHERE status = 'PAID' "
         + "GROUP BY LOWER(status)")).contains(SqlSignal.INDEX_COLUMN_FUNCTION));
      assertTrue(kinds(sql("SELECT status FROM users GROUP BY status "
         + "HAVING LOWER(status) = 'paid'")).contains(SqlSignal.INDEX_COLUMN_FUNCTION));
   }

   @Test
   public void deepPaginationRequiresDocumentedMinimumAndParsesOverflow() {
      assertFalse(deepPagination("LIMIT 10 OFFSET 0"));
      assertFalse(deepPagination("LIMIT 10 OFFSET 1"));
      assertFalse(deepPagination("LIMIT 10 OFFSET 999"));
      assertTrue(deepPagination("LIMIT 10 OFFSET 1000"));
      assertTrue(deepPagination("LIMIT 10 OFFSET 3000000000"));
      assertTrue("big offsets must not overflow into no signal",
         deepPagination("LIMIT 10 OFFSET 123456789012345678901234567890"));
      assertFalse(deepPagination("LIMIT 999, 10"));
      assertTrue(deepPagination("LIMIT 1000, 10"));
   }

   @Test
   public void contractRejectsContradictoryProjections() {
      SqlProjection fabricated = projection(false, true, "Seq Scan on orders",
         false, false, false, List.of(), null);
      assertTrue(fabricated.contractViolations().toString(),
         fabricated.contractViolations().contains("sql.explain.fabricated"));

      SqlProjection unevidencedRisk = projection(false, false, null,
         false, false, false, List.of(), "P0");
      assertTrue(unevidencedRisk.contractViolations().toString(),
         unevidencedRisk.contractViolations().contains("sql.risk.threshold.unevidenced"));

      SqlProjection belowSignal = projection(true, true, "Seq Scan on orders",
         true, false, false,
         List.of(new SqlProjection.Signal(SqlSignal.UPDATE_WITHOUT_WHERE,
            SqlSignal.CATEGORY_WRITE, "UPDATE orders SET a=1", "P0", "高危写")),
         "P1");
      assertTrue(belowSignal.contractViolations().toString(),
         belowSignal.contractViolations().contains("sql.risk.aggregate.mismatch"));
   }

   @Test
   public void contractRejectsSqlProjectionOnAnotherWorkflow() throws Exception {
      AnalysisReport logReport = AnalysisFixtures.analyses()
         .analyze(AnalysisFixtures.standaloneLogRequest("sql-wrong-workflow-log")).report();
      AnalysisReport sqlReport = SqlFixtures.analyze(
         SqlFixtures.completeWithVolumeAndPlan());
      Map<String, Object> document = new LinkedHashMap<>(
         AnalysisFixtures.reportDocument(logReport.analysisId()));
      document.put("sql", sqlReport.sqlDocument());

      assertThrows(IllegalStateException.class,
         () -> AnalysisReport.validateDocument(document));
   }

   @Test
   public void missingTablesAndExplainResultAreLegalAndReportedAsMissing() {
      AnalysisRequest request = new AnalysisRequest("sql-optional-inputs", AnalysisKind.SQL,
         baseInputs(), "user_supplied", null);
      AnalysisReport report = AnalysisFixtures.analyses().analyze(request).report();

      assertNotNull(report.sql());
      assertTrue(report.missingInformation().toString(),
         report.missingInformation().toString().contains("tables"));
      assertTrue(report.missingInformation().toString(),
         report.missingInformation().toString().contains("执行计划"));
      assertFalse(report.completeOptimization());
      assertEquals(0, SqlFixtures.databaseGateway().invocationCount());
   }

   @Test
   public void shippedTopicDocumentsOptionalVersusBlockingInputs() throws Exception {
      String topic = resource(
         "META-INF/karate/skills/ai-test-workflow-toolbox-skill/topics/sql-analysis.md");

      assertNotNull(topic);
      for (String token : List.of("sql", "has_explain", "boolean", "tables",
         "explain_result", "合法", "missingInformation", "BLOCKED")) {
         assertTrue("topic must document " + token, topic.contains(token));
      }
      assertFalse("the topic must not claim optional tables/explain_result block",
         topic.contains("缺少/畸形 `sql`、`has_explain`、`tables` 或 `explain_result`"));
   }

   private List<String> kinds(SqlInput input) {
      return kinds(SqlFixtures.detector().detect(input));
   }

   private SqlInput sql(String statement) {
      return SqlFixtures.input("sql-detector-case", statement, List.of("t"), null, null,
         null, null, "staging", Boolean.FALSE, null);
   }

   private boolean deepPagination(String tail) {
      return kinds(sql("SELECT id FROM t " + tail))
         .contains(SqlSignal.DEEP_PAGINATION);
   }

   private static SqlProjection projection(boolean hasExplain, boolean explainProvided,
                                           String explainResult, boolean realVolume,
                                           boolean qps, boolean latency,
                                           List<SqlProjection.Signal> signals,
                                           String riskLevel) {
      return new SqlProjection(false, hasExplain, explainProvided, explainResult,
         realVolume, qps, latency, signals, List.of(), List.of(), List.of(), riskLevel,
         "风险", "SQL 分析", List.of(), null, null);
   }

   @Test
   public void hasExplainFalseIsLegalAndAPlanIsNeverFabricated() {
      AnalysisReport report = SqlFixtures.analyze(
         SqlFixtures.hasExplainFalseWithExplainResult());

      assertFalse(report.sql().hasExplain());
      assertFalse("has_explain=false must never expose a plan", report.sql().explainProvided());
      assertNull(report.sql().explainResult());
      assertTrue(report.collectionActions().contains("EXPLAIN"));
      assertTrue(report.missingInformation().toString(),
         report.missingInformation().toString().contains("has_explain=false"));
      assertFalse(report.markdown().contains("Seq Scan on orders"));
   }

   @Test
   public void hasExplainTrueWithoutResultStillNeverFabricatesAPlan() {
      AnalysisReport report = SqlFixtures.analyze(SqlFixtures.hasExplainTrueWithoutResult());

      assertTrue(report.sql().hasExplain());
      assertFalse(report.sql().explainProvided());
      assertNull(report.sql().explainResult());
      assertTrue(report.collectionActions().contains("EXPLAIN"));
      assertFalse(report.completeOptimization());
   }

   @Test
   public void riskThresholdsRequireRealVolumeQpsLatencyOrPlanEvidence() {
      AnalysisReport staticOnly = SqlFixtures.analyze(SqlFixtures.staticScanWithoutEvidence());
      assertEquals("P2", staticOnly.sql().riskLevel());
      assertTrue(staticOnly.sql().riskReason(),
         staticOnly.sql().riskReason().contains("缺少真实"));

      AnalysisReport evidenced = SqlFixtures.analyze(
         SqlFixtures.highRiskWriteWithEvidence());
      assertEquals("P0", evidenced.sql().riskLevel());
      assertTrue(evidenced.sql().realVolumeProvided());
      assertTrue(evidenced.sql().qpsProvided());
      assertTrue(evidenced.sql().latencyProvided());

      AnalysisReport complete = SqlFixtures.analyze(
         SqlFixtures.completeWithVolumeAndPlan());
      assertEquals("P1", complete.sql().riskLevel());
      assertTrue(complete.sql().realVolumeProvided());
      assertTrue(complete.sql().explainProvided());
   }

   @Test
   public void completeOptimizationRequiresAtLeastThreeEvidenceBackedSuggestions() {
      AnalysisReport complete = SqlFixtures.analyze(
         SqlFixtures.completeWithVolumeAndPlan());

      assertTrue(complete.completeOptimization());
      assertTrue(complete.suggestions().size() >= 3);
      assertEquals("pending_verification", complete.envelope().verificationStatus());
      assertEquals(List.of(), complete.sql().contractViolations());

      AnalysisReport partial = SqlFixtures.analyze(
         SqlFixtures.selectStarWithoutDdlVolumeOrPlan());
      assertFalse(partial.completeOptimization());
      assertTrue(partial.suggestions().size() < 3);
      assertEquals("insufficient_evidence", partial.envelope().verificationStatus());
   }

   @Test
   public void eightFixedSectionsInOrderThenOptionalMissingInfoThenReviewLast() {
      AnalysisReport report = SqlFixtures.analyze(
         SqlFixtures.completeWithVolumeAndPlan());
      String typedMarkdown = report.sql().markdown();

      int previous = -1;
      for (String section : SqlProjection.SECTIONS) {
         int index = typedMarkdown.indexOf(section);
         assertTrue("missing section " + section + " in " + typedMarkdown, index >= 0);
         assertTrue("section order is wrong at " + section, index > previous);
         previous = index;
      }
      assertEquals(List.of("## SQL 风险识别", "## where 条件分析", "## 索引判断",
         "## 慢查询判断", "## join 风险", "## order by 风险", "## 性能风险", "## 优化建议"),
         SqlProjection.SECTIONS);

      int missing = typedMarkdown.indexOf(SqlProjection.SECTION_MISSING);
      int review = typedMarkdown.indexOf(SqlProjection.SECTION_REVIEW);
      assertTrue("missing-info section is conditional but present when evidence is missing",
         missing > typedMarkdown.indexOf(SqlProjection.SECTION_SUGGESTIONS));
      assertTrue("review must come after missing info", review > missing);
      assertEquals("review must be the final typed section",
         typedMarkdown.lastIndexOf("## "), review);
      String markdown = report.markdown();
      assertTrue(markdown.contains("- [ ]"));
      assertFalse(markdown.contains("- [x]"));
      assertFalse(markdown.contains("可以上线"));
      assertFalse(markdown.contains("可以发布"));
      assertTrue(markdown.contains("不产生发布决定"));
      assertTrue(markdown.contains("business verdict"));
   }

   @Test
   public void partialAnalysisStillRendersAllEightSectionsAndCollectionActions() {
      AnalysisReport report = SqlFixtures.analyze(
         SqlFixtures.selectStarWithoutDdlVolumeOrPlan());

      assertTrue(report.hasEightRequiredSections());
      String typedMarkdown = report.sql().markdown();
      assertTrue(typedMarkdown.contains(SqlProjection.SECTION_MISSING));
      assertEquals("review must be the final typed section",
         typedMarkdown.indexOf(SqlProjection.SECTION_REVIEW),
         typedMarkdown.lastIndexOf("## "));
      assertTrue(report.collectionActions().contains("EXPLAIN"));
      assertTrue(report.collectionActions().contains("DDL/index"));
      assertTrue(report.collectionActions().contains("真实表数据量"));
      assertFalse(report.suggestions().toString(), report.suggestions().size() >= 3);
   }

   @Test
   public void sqlRiskVocabularyIsSeparateFromCasePriorityAndBugSeverity() {
      AnalysisReport report = SqlFixtures.analyze(
         SqlFixtures.completeWithVolumeAndPlan());
      Map<String, Object> sql = report.sqlDocument();

      assertFalse(sql.containsKey("severity"));
      assertFalse(sql.containsKey("priority"));
      assertFalse(sql.containsKey("casePriority"));
      assertFalse(sql.containsKey("bugSeverity"));
      Set<Object> risks = new LinkedHashSet<>();
      for (SqlProjection.Signal signal : report.sql().signals()) {
         risks.add(signal.risk());
      }
      assertTrue(risks.toString(), risks.stream()
         .allMatch(risk -> List.of("P0", "P1", "P2").contains(risk)));
      assertTrue(report.markdown(), report.markdown().contains("SQL P0–P2"));
      assertTrue(report.markdown(), report.markdown().contains("业务影响"));
   }

   @Test
   public void indexAndRewriteAdviceIsReviewOnlyAndNeverApplied() {
      AnalysisReport report = SqlFixtures.analyze(
         SqlFixtures.completeWithVolumeAndPlan());

      for (String suggestion : report.suggestions()) {
         String upper = suggestion.toUpperCase(java.util.Locale.ROOT);
         assertTrue(suggestion, suggestion.contains("复核") || suggestion.contains("验证"));
         assertFalse("advice must never be an applied change: " + suggestion,
            upper.contains("CREATE INDEX") || upper.contains("ALTER TABLE")
               || upper.contains("DROP INDEX") || upper.contains("DROP TABLE")
               || upper.contains("TRUNCATE"));
         assertTrue(suggestion, suggestion.contains("未应用"));
      }
      String markdown = report.markdown();
      assertTrue(markdown, markdown.contains("未应用"));
      assertFalse(markdown.contains("CREATE INDEX"));
      assertFalse(markdown.contains("ALTER TABLE"));
      assertFalse(markdown.contains("已执行"));
   }

   @Test
   public void withoutDatabaseGatewayInvocationsOrSideEffects() throws Exception {
      Path wouldBePwned = projectRoot.resolve("PWNED-BY-SQL");
      assertFalse(Files.exists(wouldBePwned));

      AnalysisReport report = SqlFixtures.analyze(
         SqlFixtures.suspiciousSql(wouldBePwned));

      assertFalse("SQL text must never be executed", Files.exists(wouldBePwned));
      assertEquals(0, SqlFixtures.databaseGateway().invocationCount());
      assertFalse(SqlFixtures.reportJson(report).contains("PWNED-BY-SQL"));
      assertTrue(report.signals().contains(SqlSignal.SELECT_STAR));

      SqlFixtures.DatabaseGateway probe = SqlFixtures.newDatabaseGateway();
      probe.execute("SELECT 1");
      assertEquals(1, probe.invocationCount());
      assertEquals("production must never touch the shared tripwire",
         0, SqlFixtures.databaseGateway().invocationCount());
   }

   @Test
   public void secretsAreRedactedAndHtmlIsEscaped() {
      AnalysisReport report = SqlFixtures.analyze(SqlFixtures.secretAndHtmlInput());
      String json = SqlFixtures.reportJson(report);
      String markdown = report.markdown();

      assertFalse(json, json.contains("hunter2"));
      assertFalse(json, json.contains("SECRETVALUE12345"));
      assertTrue(json, json.contains("‹masked›"));
      assertFalse(markdown, markdown.contains("hunter2"));
      assertFalse(markdown, markdown.contains("<img"));
      assertFalse(markdown, markdown.contains("<script"));
      assertFalse(markdown, markdown.contains("<b>"));
      assertTrue(markdown, markdown.contains("&lt;img"));
      assertTrue(markdown, markdown.contains("&amp;"));
   }

   @Test
   public void persistedSqlSidecarValidatesAndExposesTheTypedProjection() throws Exception {
      AnalysisReport report = SqlFixtures.analyze(
         SqlFixtures.completeWithVolumeAndPlan());
      Map<String, Object> document = SqlFixtures.reportDocument(report);

      Object schema = Json.parseStrict(resource(
         "META-INF/karate/test-flow/analysis-report.schema.json"));
      assertTrue("the persisted SQL sidecar must satisfy its shipped schema",
         CompiledSchema.compile(schema).validate(document).valid);
      assertNotNull(document.get("sql"));
      assertNull(document.get("regression"));
      assertNull(document.get("log"));
      assertNull(document.get("bug"));
      assertNull(document.get("businessTestVerdict"));

      Map<?, ?> sql = (Map<?, ?>) document.get("sql");
      assertEquals(true, sql.get("completeOptimization"));
      assertEquals("P1", sql.get("riskLevel"));
      assertEquals(null, sql.get("releaseDecision"));
      assertEquals(null, sql.get("executionResult"));
      assertEquals("unreviewed",
         ((Map<?, ?>) document.get("envelope")).get("reviewStatus"));
      assertEquals(document.get("sql"), report.sqlDocument());
   }

   @Test
   public void validateDocumentRejectsASqlReportWithoutTypedProjection() throws Exception {
      AnalysisReport report = SqlFixtures.analyze(
         SqlFixtures.completeWithVolumeAndPlan());
      Map<String, Object> withoutProjection = new LinkedHashMap<>(
         SqlFixtures.reportDocument(report));
      withoutProjection.remove("sql");

      assertThrows(IllegalStateException.class,
         () -> AnalysisReport.validateDocument(withoutProjection));
      Object schema = Json.parseStrict(resource(
         "META-INF/karate/test-flow/analysis-report.schema.json"));
      assertFalse("workflow=sql must require the typed projection at schema level",
         CompiledSchema.compile(schema).validate(withoutProjection).valid);
   }

   @Test
   public void validateDocumentRejectsASqlReportThatBypassedEvidenceGates() throws Exception {
      AnalysisReport report = SqlFixtures.analyze(
         SqlFixtures.completeWithVolumeAndPlan());
      Map<String, Object> document = new LinkedHashMap<>(SqlFixtures.reportDocument(report));
      Map<String, Object> sql = new LinkedHashMap<>(castMap(document.get("sql")));
      sql.put("completeOptimization", true);
      sql.put("suggestions", List.of("候选索引（复核项，未应用）"));
      sql.put("realVolumeProvided", false);
      sql.put("qpsProvided", false);
      sql.put("latencyProvided", false);
      sql.put("explainProvided", false);
      sql.put("explainResult", null);
      document.put("sql", sql);

      assertThrows(IllegalStateException.class,
         () -> AnalysisReport.validateDocument(document));
   }

   @Test
   public void serviceRoutesSqlThroughTheTypedProjection() throws Exception {
      AnalysisRequest request = new AnalysisRequest("sql-service", AnalysisKind.SQL,
         SqlFixtures.selectStarWithoutDdlVolumeOrPlan().toInputs(), "user_supplied", null);
      AnalysisResult result = AnalysisFixtures.analyses().analyze(request);

      assertEquals("sql", result.report().envelope().workflow().wireName());
      assertNotNull(result.report().sql());
      assertTrue(result.report().signals().contains(SqlSignal.SELECT_STAR));
      Workspace workspace = Workspace.open(projectRoot, result.flowId());
      assertEquals(TestFlowState.REPORTING, new FlowStore(workspace).load().state());
      assertEquals(0, SqlFixtures.databaseGateway().invocationCount());
   }

   @Test
   public void malformedTypedSqlInputUsesTheEstablishedBlockedContract() throws Exception {
      Map<String, Object> missingSql = baseInputs();
      missingSql.remove("sql");
      assertBlockedNoReport("sql-missing-required", missingSql, "analysis.sql.required");

      Map<String, Object> badExplainFlag = baseInputs();
      badExplainFlag.put("has_explain", "yes");
      assertBlockedNoReport("sql-bad-explain-flag", badExplainFlag,
         "analysis.sql.hasExplain");

      Map<String, Object> missingExplainFlag = baseInputs();
      missingExplainFlag.remove("has_explain");
      assertBlockedNoReport("sql-missing-explain-flag", missingExplainFlag,
         "analysis.sql.hasExplain");

      Map<String, Object> badTables = baseInputs();
      badTables.put("tables", 42);
      assertBlockedNoReport("sql-bad-tables", badTables, "analysis.sql.tables");

      Map<String, Object> badExplainResult = baseInputs();
      badExplainResult.put("explain_result", 42);
      assertBlockedNoReport("sql-bad-explain-result", badExplainResult,
         "analysis.sql.explainResult");

      Map<String, Object> badEvidence = baseInputs();
      badEvidence.put("evidenceRefs", List.of("not-an-object"));
      assertBlockedNoReport("sql-bad-evidence", badEvidence, "analysis.sql.evidence");
   }

   @Test
   public void inputsAreExactlyTheExplicitSqlAndCommonEnvelopeFields() {
      SqlInput input = SqlFixtures.completeWithVolumeAndPlan();
      Map<String, Object> inputs = input.toInputs();

      assertEquals(Set.of("workflowVersion", "sql", "tables", "business_scene",
         "data_volume", "api_name", "symptom", "environment", "version", "has_explain",
         "explain_result", "evidenceRefs"), inputs.keySet());
      assertFalse(inputs.containsKey("jdbc"));
      assertFalse(inputs.containsKey("jdbc_url"));
      assertFalse(inputs.containsKey("connection"));
      assertFalse(inputs.containsKey("database_gateway"));
   }

   @Test
   public void formalFailureSqlAnalysisPreservesTheBoundEnvelope() {
      AnalysisFixtures.install(projectRoot);
      AnalysisFixtures.installMainFlowWithFormalFailure();

      SqlInput input = new SqlInput(null, "SELECT * FROM orders WHERE id = 1",
         List.of("orders"), "订单查询", null, "GET /api/orders", "P99 3s", "staging",
         "2.1.0", Boolean.FALSE, null, "formal_run",
         AnalysisFixtures.MAIN_FLOW_ID + ":" + AnalysisFixtures.FAILURE_PATH, List.of());
      AnalysisReport report = new SqlAnalysisWorkflow(projectRoot).analyze(input);

      assertEquals("formal_run", report.envelope().triggerOrigin());
      assertEquals(AnalysisFixtures.RUN_ID, report.envelope().runId());
      assertEquals("formal_run", report.envelope().evidence("run").origin());
      assertTrue(report.signals().contains(SqlSignal.SELECT_STAR));
      assertNotNull(report.sql());
   }

   private static List<String> kinds(List<SqlSignal> signals) {
      java.util.List<String> kinds = new java.util.ArrayList<>();
      for (SqlSignal signal : signals) {
         kinds.add(signal.kind());
      }
      return kinds;
   }

   private Map<String, Object> baseInputs() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("environment", "staging");
      inputs.put("version", "2.1.0");
      inputs.put("sql", "SELECT * FROM orders");
      inputs.put("has_explain", false);
      inputs.put("evidenceRefs", List.of());
      inputs.put("libraryMatches", List.of());
      return inputs;
   }

   private void assertBlockedNoReport(String flowId, Map<String, Object> inputs,
                                      String code) {
      AnalysisRequest request = new AnalysisRequest(flowId, AnalysisKind.SQL, inputs,
         "user_supplied", null);
      AnalysisBlockedException blocked = assertThrows(AnalysisBlockedException.class,
         () -> AnalysisFixtures.analyses().analyze(request));

      assertEquals(flowId, blocked.flowId());
      assertTrue(blocked.blockers().toString(),
         blocked.blockers().toString().contains(code));
      assertFalse("a blocked SQL request must not write a report",
         SqlFixtures.hasAnalysisReport(flowId));
      assertEquals(0, SqlFixtures.databaseGateway().invocationCount());
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> castMap(Object value) {
      return (Map<String, Object>) value;
   }

   private String resource(String path) throws Exception {
      try (var stream = getClass().getClassLoader().getResourceAsStream(path)) {
         return stream == null ? null : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      }
   }
}
