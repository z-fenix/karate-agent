package io.karatelabs.ext.testflow.analysis.bug;

import io.karatelabs.common.Json;
import io.karatelabs.ext.jsonschema.validation.CompiledSchema;
import io.karatelabs.ext.testflow.analysis.AnalysisBlockedException;
import io.karatelabs.ext.testflow.analysis.AnalysisFixtures;
import io.karatelabs.ext.testflow.analysis.AnalysisKind;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisRequest;
import io.karatelabs.ext.testflow.bug.BugDraftService;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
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
 * Deterministic Bug analysis inside the isolated analysis-only workflow.
 *
 * <p>A complete external/user-supplied analysis never allocates a TestFlow Bug ID and never writes
 * {@code bugs/bugs.json}. Only a genuinely bound formal failure that also passes the Plan 03
 * formal Bug gate may hand a draft to {@link BugDraftService}. Historical root causes stay
 * hypotheses, the global P0–P3 risk never becomes Bug severity and SQL suggestions are
 * parameterized read-only SELECT text for developer/DBA review that is never executed.</p>
 */
public class BugAnalysisWorkflowTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path projectRoot;

   @Before
   public void setUp() throws Exception {
      projectRoot = temp.newFolder("bug-" + System.nanoTime()).toPath();
      BugAnalysisFixtures.install(projectRoot);
      AnalysisFixtures.install(projectRoot);
   }

   @Test
   public void completeExternalBugAnalysisDoesNotAllocateBugId() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.completeExternalInput());

      assertTrue(report.hasTenRequiredSections());
      assertNull(report.bugId());
      assertTrue(Files.notExists(BugAnalysisFixtures.analysisWorkspace(report)
         .resolve("bugs/bugs.json")));
      assertTrue(Files.notExists(projectRoot
         .resolve("test-flows/" + AnalysisFixtures.MAIN_FLOW_ID + "/bugs/bugs.json")));
      assertEquals("user_supplied", report.envelope().triggerOrigin());
      assertEquals("bug-analysis-report", report.bug().reportKind());
      assertTrue(report.bug().requiredInputsPresent());
   }

   @Test
   public void completeReportHasExactlyTheTenFixedSectionsInOrder() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.completeExternalInput());

      assertEquals(BugAnalysisProjection.SECTIONS, List.of(
         "## 输入摘要", "## 问题现象", "## 影响模块", "## 日志排查建议", "## SQL 排查建议",
         "## 历史 Bug 关联", "## 回归范围（必测/建议测/抽测）", "## 风险等级",
         "## 待验证假设", "## 人工复核点"));
      String markdown = report.markdown();
      int previous = -1;
      for (String section : BugAnalysisProjection.SECTIONS) {
         int index = markdown.indexOf(section);
         assertTrue("missing section " + section + " in " + markdown, index >= 0);
         assertTrue("section order is wrong at " + section, index > previous);
         previous = index;
      }
      assertEquals("bug-analysis-report", report.bug().reportKind());
   }

   @Test
   public void missingRequiredInputProducesOnlyExtractedFactsAndClarifications() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.missingRequiredInput());

      assertFalse(report.hasTenRequiredSections());
      assertEquals("bug-analysis-incomplete", report.bug().reportKind());
      assertFalse(report.bug().completeSections());
      assertFalse(report.bug().requiredInputsPresent());
      assertTrue(report.bug().missingInputs().contains("reproduction_steps"));
      assertTrue(report.bug().missingInputs().contains("actual_result"));
      assertFalse(report.bug().observedFacts().isEmpty());
      assertFalse(report.bug().clarificationItems().isEmpty());
      assertNull(report.bugId());
      for (String section : BugAnalysisProjection.SECTIONS) {
         assertFalse("an incomplete analysis must not contain a complete section: " + section,
            report.markdown().contains(section));
      }
      assertTrue(report.markdown(), report.markdown().contains("已提取"));
      assertTrue(Files.notExists(BugAnalysisFixtures.analysisWorkspace(report)
         .resolve("bugs/bugs.json")));
   }

   @Test
   public void contradictoryBusinessExpectationRequiresClarification() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.contradictoryExpectationInput());

      assertFalse(report.hasTenRequiredSections());
      assertTrue(report.bug().clarificationItems().stream()
         .anyMatch(item -> item.contains("业务预期") && item.contains("澄清")));
      assertNull(report.bugId());
   }

   @Test
   public void observedFactsOnlyAndNoCertainRootCauseWithoutLogsApiOrSql() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.completeExternalWithoutTechnicalEvidence());

      assertEquals("待确认", report.bug().rootCause());
      String gaps = report.bug().evidenceGaps().toString();
      assertTrue(gaps, gaps.contains("日志"));
      assertTrue(gaps, gaps.contains("API"));
      assertTrue(gaps, gaps.contains("SQL"));
      for (BugAnalysisProjection.ObservedFact fact : report.bug().observedFacts()) {
         assertFalse("a hypothesis must not be an observed fact: " + fact.fact(),
            fact.fact().contains("连接池耗尽"));
         assertEquals("user_supplied", fact.origin());
         assertNotNull(fact.evidenceRef());
      }
      assertFalse(report.markdown().contains("确定根因"));
   }

   @Test
   public void historicalRootCauseStaysAHypothesisAndNeverBecomesACurrentFact() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.completeExternalInput());

      assertFalse(report.bug().historicalBugs().isEmpty());
      Map<String, String> levels = new LinkedHashMap<>();
      for (BugAnalysisProjection.HistoricalMatch match : report.bug().historicalBugs()) {
         levels.put(match.bugId(), match.similarity());
         assertEquals("historical root cause must stay a hypothesis",
            "hypothesis", match.historicalRootCauseHypothesisOrigin());
      }
      assertEquals("high", levels.get(BugAnalysisFixtures.HIGH_BUG));
      assertEquals("medium", levels.get(BugAnalysisFixtures.MEDIUM_BUG));
      assertEquals("low", levels.get(BugAnalysisFixtures.LOW_BUG));
      assertTrue(report.bug().hypotheses().stream()
         .anyMatch(item -> item.contains("连接池耗尽") && item.contains("假设")));
      assertFalse(report.bug().phenomenon().contains("连接池耗尽"));
      for (BugAnalysisProjection.ObservedFact fact : report.bug().observedFacts()) {
         assertFalse(fact.fact(), fact.fact().contains("连接池耗尽"));
      }
   }

   @Test
   public void sqlSuggestionsAreParameterizedReadOnlySelectsRequiringReview() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.completeExternalInput());

      assertFalse(report.bug().sqlTroubleshooting().isEmpty());
      for (String sql : report.bug().sqlTroubleshooting()) {
         String upper = sql.toUpperCase(java.util.Locale.ROOT);
         assertTrue("SQL advice must be a SELECT: " + sql, upper.contains("SELECT "));
         assertTrue("SQL advice must use a named bind parameter: " + sql, sql.contains(":"));
         assertTrue("SQL advice requires developer/DBA review: " + sql,
            sql.contains("开发/DBA") || sql.contains("DBA"));
         assertTrue("SQL advice must not execute: " + sql, sql.contains("不自动执行"));
         for (String keyword : List.of("DELETE", "UPDATE", "INSERT", "DROP", "ALTER",
            "TRUNCATE", "EXEC")) {
            assertFalse("SQL advice must stay read-only: " + sql, upper.contains(keyword));
         }
      }
   }

   @Test
   public void riskUsesP0ToP3WithBusinessImpactAndNeverBecomesSeverity() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.completeExternalInput());

      assertTrue(BugAnalysisProjection.RISKS.contains(report.bug().riskLevel()));
      assertFalse(report.bug().riskReason().isBlank());
      assertEquals("UNTRIAGED", report.bug().severity());
      assertEquals("UNTRIAGED", report.bug().priority());
      assertFalse(report.markdown().contains("severity=P0"));
      assertFalse(report.markdown().contains("severity=P1"));
   }

   @Test
   public void reviewBoxesAreUncheckedAndNoReleaseOrExecutionDecisionIsProduced() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.completeExternalInput());

      assertNull(report.bug().releaseDecision());
      assertNull(report.bug().executionResult());
      assertFalse(report.bug().humanReviewItems().isEmpty());
      for (BugAnalysisProjection.HumanReviewItem item : report.bug().humanReviewItems()) {
         assertFalse(item.checked());
      }
      String markdown = report.markdown();
      assertTrue(markdown.contains("- [ ]"));
      assertFalse(markdown.contains("可以上线"));
      assertFalse(markdown.contains("可以发布"));
      assertTrue(markdown.contains("不产生发布决定"));
   }

   @Test
   public void persistedBugSidecarValidatesAndExposesTheTypedProjection() throws Exception {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.completeExternalInput());
      Map<String, Object> document = BugAnalysisFixtures.reportDocument(report);
      Object schema = Json.parseStrict(resource(
         "META-INF/karate/test-flow/analysis-report.schema.json"));

      assertTrue("the persisted bug sidecar must satisfy its shipped schema",
         CompiledSchema.compile(schema).validate(document).valid);
      assertNotNull(document.get("bug"));
      assertNull(document.get("regression"));
      assertNull(document.get("log"));
      assertNull(document.get("businessTestVerdict"));
      assertEquals(document.get("bug"), report.bugDocument());
      assertEquals("unreviewed",
         ((Map<?, ?>) document.get("envelope")).get("reviewStatus"));
   }

   @Test
   public void secretsAndHostileHtmlAreNotPersisted() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.secretAndHtmlInput());

      String json = BugAnalysisFixtures.reportJson(report);
      String markdown = report.markdown();
      assertFalse(json, json.contains("hunter2"));
      assertFalse(markdown, markdown.contains("hunter2"));
      assertFalse(markdown, markdown.contains("<img"));
      assertFalse(markdown, markdown.contains("<script>"));
      assertTrue(markdown, markdown.contains("&lt;"));
   }

   @Test
   public void serviceRejectsMalformedTypedBugInputWithTheBlockedContract() throws Exception {
      Map<String, Object> inputs = BugAnalysisFixtures.baseInputs();
      inputs.put("title", 42);
      AnalysisRequest request = new AnalysisRequest("bug-bad-title", AnalysisKind.BUG, inputs,
         "user_supplied", null);

      AnalysisBlockedException blocked = assertThrows(AnalysisBlockedException.class,
         () -> AnalysisFixtures.analyses().analyze(request));

      assertEquals("bug-bad-title", blocked.flowId());
      assertTrue(blocked.blockers().toString(),
         blocked.blockers().stream().anyMatch(value -> value.contains("analysis.request.invalid")));
      Workspace workspace = Workspace.open(projectRoot, "bug-bad-title");
      assertEquals(TestFlowState.BLOCKED, new FlowStore(workspace).load().state());
      assertFalse(hasReport(workspace));
   }

   @Test
   public void formalFailureThatDoesNotPassThePlan03GateProducesNoBugDraft() throws Exception {
      AnalysisFixtures.installMainFlowWithFormalFailure();

      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.completeFormalInput(
            AnalysisFixtures.MAIN_FLOW_ID + ":" + AnalysisFixtures.FAILURE_PATH));

      assertEquals("formal_run", report.envelope().triggerOrigin());
      assertEquals(AnalysisFixtures.RUN_ID, report.envelope().runId());
      assertTrue(report.hasTenRequiredSections());
      assertNull("analysis-only evidence cannot create a Bug draft", report.bugId());
      assertEquals("formal_gate_not_passed", report.bug().handoffStatus());
      Path source = projectRoot.resolve("test-flows/" + AnalysisFixtures.MAIN_FLOW_ID);
      assertTrue(Files.notExists(source.resolve("bugs/bugs.json")));
      assertTrue(Files.notExists(BugAnalysisFixtures.analysisWorkspace(report)
         .resolve("bugs/bugs.json")));
   }

   @Test
   public void formalFailurePassingThePlan03GateHandsOffToBugDraftService() throws Exception {
      BugAnalysisFixtures.installFormalHandoff(projectRoot);

      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.completeFormalInput());

      assertEquals("formal_run", report.envelope().triggerOrigin());
      assertTrue(report.hasTenRequiredSections());
      assertNotNull("the formal gate must hand off a real Bug draft", report.bugId());
      assertEquals("drafted", report.bug().handoffStatus());
      assertTrue(report.bugId().matches("BUG-[0-9A-F]{12,64}"));

      Path source = BugAnalysisFixtures.formalSourceWorkspace().root();
      Path bugs = source.resolve("bugs/bugs.json");
      assertTrue(Files.isRegularFile(bugs));
      Map<String, Object> document = BugAnalysisFixtures.readJson(bugs);
      List<?> drafts = (List<?>) document.get("bugs");
      assertEquals(1, drafts.size());
      Map<?, ?> draft = (Map<?, ?>) drafts.get(0);
      assertEquals(report.bugId(), draft.get("bugId"));
      assertEquals("UNTRIAGED", draft.get("severity"));
      assertEquals("UNTRIAGED", draft.get("priority"));
      assertEquals("formal", draft.get("runType"));
      Map<?, ?> auxiliary = (Map<?, ?>) draft.get("auxiliary");
      assertEquals(report.bug().riskLevel(), auxiliary.get("riskLevel"));
      assertFalse(String.valueOf(draft.get("actual")).contains("连接池耗尽"));
      assertFalse(String.valueOf(draft.get("expected")).contains("连接池耗尽"));
      assertFalse(String.valueOf(draft.get("failureMessage")).contains("连接池耗尽"));
      String markdown = Files.readString(source.resolve("bugs/" + report.bugId() + ".md"),
         StandardCharsets.UTF_8);
      assertTrue(markdown.contains("辅助分析视图"));
      assertTrue(markdown.contains("未复核"));
   }

   @Test
   public void completeExternalAnalysisWithFormalLookingTextStillWritesNoBugsFile()
      throws Exception {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.formalLookingExternalInput());

      assertEquals("user_supplied", report.envelope().triggerOrigin());
      assertNull(report.envelope().runId());
      assertNull(report.bugId());
      assertTrue(Files.notExists(BugAnalysisFixtures.analysisWorkspace(report)
         .resolve("bugs/bugs.json")));
      assertFalse(BugAnalysisFixtures.reportJson(report).contains("BUG-"));
   }

   private static boolean hasReport(Workspace workspace) {
      Path analyses = workspace.resolve("analyses");
      if (!Files.isDirectory(analyses)) {
         return false;
      }
      try (var stream = Files.walk(analyses)) {
         return stream.anyMatch(path -> path.getFileName().toString().equals("report.json"));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private String resource(String path) throws Exception {
      try (var stream = getClass().getClassLoader().getResourceAsStream(path)) {
         return stream == null ? null : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      }
   }
}
