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
      AnalysisFixtures.installMainFlowWithFormalFailure();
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
         if (BugAnalysisProjection.SECTION_REVIEW.equals(section)) {
            continue;
         }
         assertFalse("an incomplete analysis must not contain a complete section: " + section,
            report.markdown().contains(section));
      }
      assertIncompleteReviews(report);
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
   public void incompleteReviewsPersistActualGapsWithoutGrantingBugOrExecutionAuthority() {
      for (BugAnalysisInput input : List.of(BugAnalysisFixtures.missingRequiredInput(),
            BugAnalysisFixtures.flaggedContradictionInput())) {
         AnalysisReport report = BugAnalysisFixtures.workflow().analyze(input);
         assertIncompleteReviews(report);
         BugAnalysisProjection persisted = BugAnalysisProjection.fromMap(
            (Map<String, Object>) BugAnalysisFixtures.reportDocument(report).get("bug"));
         assertEquals(report.bug().humanReviewItems(), persisted.humanReviewItems());
         assertFalse(persisted.hasTenRequiredSections());
         assertEquals("unreviewed", report.envelope().reviewStatus());
         assertEquals(BugAnalysisProjection.HANDOFF_NOT_ELIGIBLE, persisted.handoffStatus());
         assertNull(persisted.bugId());
         assertNull(persisted.executionResult());
         assertNull(persisted.releaseDecision());
         assertTrue(persisted.contractViolations().toString(), persisted.contractViolations().isEmpty());
         assertTrue(Files.notExists(BugAnalysisFixtures.analysisWorkspace(report)
            .resolve("bugs/bugs.json")));
      }
   }

   private static void assertIncompleteReviews(AnalysisReport report) {
      BugAnalysisProjection projection = report.bug();
      assertFalse("incomplete reports need actual review items", projection.humanReviewItems().isEmpty());
      for (String clarification : projection.clarificationItems()) {
         assertTrue(clarification, projection.humanReviewItems().stream()
            .anyMatch(item -> item.item().contains(clarification)));
      }
      for (String missing : projection.missingInputs()) {
         assertTrue(missing, projection.humanReviewItems().stream()
            .anyMatch(item -> item.item().contains(missing)));
      }
      assertTrue(report.markdown(), report.markdown().contains("## 人工复核点\n"));
      for (BugAnalysisProjection.HumanReviewItem item : projection.humanReviewItems()) {
         assertFalse(item.checked());
         assertTrue(report.markdown(), report.markdown().contains("- [ ] " + item.item()));
      }
      assertFalse(report.markdown().contains("- [x]"));
      assertFalse(report.markdown().contains("- [X]"));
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
      AnalysisFixtures.installMainFlowWithFormalFailure();
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.formalLookingExternalInput());

      assertEquals("user_supplied", report.envelope().triggerOrigin());
      assertNull(report.envelope().runId());
      assertNull(report.bugId());
      assertTrue("a historical library reference may start with BUG- but is not an allocation",
         report.bug().historicalBugs().stream()
            .anyMatch(match -> BugAnalysisFixtures.HISTORICAL_BUG_PREFIXED_ID
               .equals(match.bugId())));
      assertTrue(Files.notExists(BugAnalysisFixtures.analysisWorkspace(report)
         .resolve("bugs/bugs.json")));
      assertTrue(Files.notExists(projectRoot
         .resolve("test-flows/" + AnalysisFixtures.MAIN_FLOW_ID + "/bugs/bugs.json")));
   }

   @Test
   public void missingEnvironmentStillPersistsIncompleteReportWithFactsAndClarifications()
      throws Exception {
      assertPartialTargetReport(BugAnalysisFixtures.missingEnvironmentInput(),
         "bug-analysis-missing-env", "environment");
   }

   @Test
   public void missingVersionStillPersistsIncompleteReportWithFactsAndClarifications()
      throws Exception {
      assertPartialTargetReport(BugAnalysisFixtures.missingVersionInput(),
         "bug-analysis-missing-version", "version");
   }

   @Test
   public void missingEnvironmentAndVersionTogetherStillPersistIncompleteReport()
      throws Exception {
      AnalysisReport report = assertPartialTargetReport(
         BugAnalysisFixtures.missingEnvironmentAndVersionInput(),
         "bug-analysis-missing-target", "environment");
      assertTrue(report.bug().missingInputs().contains("version"));
   }

   private AnalysisReport assertPartialTargetReport(BugAnalysisInput input, String flowId,
                                                     String missing) throws Exception {
      AnalysisReport report = BugAnalysisFixtures.workflow().analyze(input);
      Workspace workspace = Workspace.open(projectRoot, flowId);

      assertEquals(TestFlowState.REPORTING, new FlowStore(workspace).load().state());
      assertTrue(Files.isRegularFile(workspace.resolve(report.jsonPath())));
      assertTrue(Files.isRegularFile(workspace.resolve(report.markdownPath())));
      assertEquals("bug-analysis-incomplete", report.bug().reportKind());
      assertFalse(report.hasTenRequiredSections());
      assertFalse(report.bug().requiredInputsPresent());
      assertTrue(report.bug().missingInputs().contains(missing));
      assertFalse(report.bug().observedFacts().isEmpty());
      assertFalse(report.bug().clarificationItems().isEmpty());
      assertNull(report.bugId());
      if (missing.equals("environment")) {
         assertNull(report.envelope().environment());
         // Version may be present or absent depending on the fixture.
         assertTrue(report.envelope().version() == null
            || !report.envelope().version().isBlank());
      }
      if (missing.equals("version")) {
         assertEquals("staging", report.envelope().environment());
         assertNull(report.envelope().version());
      }
      for (String section : BugAnalysisProjection.SECTIONS) {
         if (BugAnalysisProjection.SECTION_REVIEW.equals(section)) {
            continue;
         }
         assertFalse("an incomplete target report must not contain " + section,
            report.markdown().contains(section));
      }
      assertIncompleteReviews(report);
      assertTrue(Files.notExists(workspace.resolve("bugs/bugs.json")));
      assertNull(report.bug().releaseDecision());
      return report;
   }

   @Test
   public void completeBugReportStillRequiresNonblankTargetFields() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.completeExternalInput());
      Map<String, Object> document = new LinkedHashMap<>(
         BugAnalysisFixtures.reportDocument(report));
      Map<String, Object> envelope = new LinkedHashMap<>(
         (Map<String, Object>) document.get("envelope"));
      envelope.put("environment", null);
      envelope.put("version", null);
      document.put("envelope", envelope);

      assertThrows(IllegalStateException.class,
         () -> AnalysisReport.validateDocument(document));
   }

   @Test
   public void nonBugWorkflowsStillRequireNonblankTargetFields() {
      Map<String, Object> inputs = BugAnalysisFixtures.baseInputs();
      inputs.remove("environment");
      AnalysisRequest request = new AnalysisRequest("prompt-missing-target",
         AnalysisKind.PROMPT, inputs, "user_supplied", null);

      AnalysisBlockedException blocked = assertThrows(AnalysisBlockedException.class,
         () -> AnalysisFixtures.analyses().analyze(request));
      assertTrue(blocked.blockers().toString(),
         blocked.blockers().stream().anyMatch(code -> code.contains("analysis.environment.missing")));
   }

   @Test
   public void compatibleParaphraseBusinessExpectationStaysCompleteWithSupportingNote() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.paraphraseBusinessExpectationInput());

      assertTrue(report.hasTenRequiredSections());
      assertEquals("bug-analysis-report", report.bug().reportKind());
      assertTrue(report.bug().requiredInputsPresent());
      assertTrue(report.bug().missingInputs().isEmpty());
      assertTrue(report.bug().clarificationItems().stream()
         .anyMatch(item -> item.contains("表述不同") || item.contains("已按兼容")));
      assertNull(report.bugId());
   }

   @Test
   public void explicitContradictionFlagDowngradesToIncompleteButKeepsRequiredInputsPresent() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.flaggedContradictionInput());

      assertFalse(report.hasTenRequiredSections());
      assertEquals("bug-analysis-incomplete", report.bug().reportKind());
      assertTrue("required inputs are present; only the expectation is contradictory",
         report.bug().requiredInputsPresent());
      assertTrue(report.bug().missingInputs().isEmpty());
      assertTrue(report.bug().clarificationItems().stream()
         .anyMatch(item -> item.contains("矛盾") && item.contains("澄清")));
      assertNull(report.bugId());
   }

   @Test
   public void explicitNegationContradictionDowngradesToIncomplete() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.negationContradictionInput());

      assertFalse(report.hasTenRequiredSections());
      assertEquals("bug-analysis-incomplete", report.bug().reportKind());
      assertTrue(report.bug().requiredInputsPresent());
      assertTrue(report.bug().clarificationItems().stream()
         .anyMatch(item -> item.contains("矛盾")));
   }

   @Test
   public void historicalRiskVocabularyStaysDistinctFromCurrentRisk() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.completeExternalInput());

      assertEquals("P1", report.bug().riskLevel());
      assertFalse(report.bug().historicalBugs().isEmpty());
      for (BugAnalysisProjection.HistoricalMatch match : report.bug().historicalBugs()) {
         assertTrue("historical risk must use its own vocabulary: " + match.historicalRisk(),
            BugAnalysisInput.HISTORICAL_RISKS.contains(match.historicalRisk()));
         assertFalse("historical risk must not be the current risk vocabulary",
            BugAnalysisProjection.RISKS.contains(match.historicalRisk()));
      }
   }

   @Test
   public void compatibleParaphraseWithUnrelatedNegationStaysCompleteWithNote() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.paraphraseWithUnrelatedNegationInput());

      assertTrue(report.hasTenRequiredSections());
      assertTrue(report.bug().requiredInputsPresent());
      assertTrue(report.bug().clarificationItems().stream()
         .anyMatch(item -> item.contains("表述不同") || item.contains("已按兼容")));
      assertNull(report.bugId());
   }

   @Test
   public void failureThenRetrySuccessStaysCompleteWithNote() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.failureThenRetrySuccessInput());

      assertTrue(report.hasTenRequiredSections());
      assertTrue(report.bug().clarificationItems().stream()
         .anyMatch(item -> item.contains("表述不同") || item.contains("已按兼容")));
   }

   @Test
   public void explicitFalseOverridesContradictionHeuristics() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.explicitFalseContradictionInput());

      assertTrue("an explicit false flag is authoritative", report.hasTenRequiredSections());
      assertTrue(report.bug().requiredInputsPresent());
      assertTrue(report.bug().clarificationItems().stream()
         .anyMatch(item -> item.contains("表述不同") || item.contains("已按兼容")));
   }

   @Test
   public void omittedHistoricalRiskPersistsNullInTheDirectWorkflow() {
      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.completeExternalWithOmittedHistoricalOptionalFields());

      BugAnalysisProjection.HistoricalMatch omitted = null;
      for (BugAnalysisProjection.HistoricalMatch match : report.bug().historicalBugs()) {
         if ("HIST-OMITTED-OPTIONAL".equals(match.bugId())) {
            omitted = match;
         }
      }
      assertNotNull(omitted);
      assertNull("an omitted historical risk must stay null, never \"\"", omitted.historicalRisk());
      assertNull(omitted.title());
      assertNull(omitted.historicalRootCauseHypothesis());
      assertTrue(report.hasTenRequiredSections());
      assertTrue(BugAnalysisFixtures.reportDocument(report).get("bug") instanceof Map);
   }

   @Test
   public void omittedAndNullHistoricalRiskPersistNullThroughPublicRequest() throws Exception {
      for (String mode : List.of("omitted", "null")) {
         String flowId = "bug-request-risk-" + mode;
         Map<String, Object> inputs = BugAnalysisFixtures.baseInputs();
         inputs.put("symptom_tags", List.of("超时", "500"));
         inputs.put("modules", List.of("支付"));
         Map<String, Object> history = new LinkedHashMap<>();
         history.put("bugId", "H-REQUEST-OMIT");
         history.put("symptomTags", List.of("超时"));
         history.put("modules", List.of("支付"));
         if ("null".equals(mode)) {
            history.put("risk", null);
         }
         inputs.put("historical_bugs", List.of(history));
         AnalysisRequest request = new AnalysisRequest(flowId, AnalysisKind.BUG, inputs,
            "user_supplied", null);
         AnalysisReport report = AnalysisFixtures.analyses().analyze(request).report();

         assertTrue(report.hasTenRequiredSections());
         BugAnalysisProjection.HistoricalMatch match = report.bug().historicalBugs().stream()
            .filter(value -> "H-REQUEST-OMIT".equals(value.bugId())).findFirst().orElse(null);
         assertNotNull(match);
         assertNull(match.historicalRisk());
      }
   }

   @Test
   public void wrongTypedHistoricalRiskIsTypedBlocked() throws Exception {
      Map<String, Object> inputs = BugAnalysisFixtures.baseInputs();
      inputs.put("historical_bugs", List.of(Map.of(
         "bugId", "H-1", "title", "x", "symptomTags", List.of("超时"),
         "modules", List.of("支付"), "risk", 42)));
      assertTypedBlocked("bug-bad-risk-type", inputs, "analysis.bug.historicalRisk");
   }

   @Test
   public void wrongTypedHistoricalOptionalTextIsTypedBlocked() throws Exception {
      assertWrongTypedHistoryField("title", 42, "bug-bad-history-title");
      assertWrongTypedHistoryField("rootCause", List.of("x"), "bug-bad-history-root-cause");
      assertWrongTypedHistoryField("logSignature", Map.of("x", 1),
         "bug-bad-history-signature");
   }

   private void assertWrongTypedHistoryField(String field, Object value, String flowId)
      throws Exception {
      Map<String, Object> history = new LinkedHashMap<>();
      history.put("bugId", "H-1");
      history.put("symptomTags", List.of("超时"));
      history.put("modules", List.of("支付"));
      history.put(field, value);
      Map<String, Object> inputs = BugAnalysisFixtures.baseInputs();
      inputs.put("historical_bugs", List.of(history));
      assertTypedBlocked(flowId, inputs, "analysis.bug.historicalBugs");
   }

   @Test
   public void scalarBlankEvidenceGapsIsTypedBlocked() throws Exception {
      Map<String, Object> inputs = BugAnalysisFixtures.baseInputs();
      inputs.put("evidence_gaps", "   ");
      assertTypedBlocked("bug-scalar-blank-gap", inputs, "analysis.bug.evidenceGaps");
   }

   @Test
   public void malformedHistoricalBugWithoutIdUsesTheTypedBlockedContract() throws Exception {
      Map<String, Object> inputs = BugAnalysisFixtures.baseInputs();
      inputs.put("historical_bugs", List.of(Map.of(
         "symptomTags", List.of("超时"), "modules", List.of("支付"))));
      assertTypedBlocked("bug-malformed-history", inputs, "analysis.bug.historicalBugs");
   }

   @Test
   public void blankEvidenceGapUsesTheTypedBlockedContract() throws Exception {
      Map<String, Object> inputs = BugAnalysisFixtures.baseInputs();
      inputs.put("evidence_gaps", List.of(""));
      assertTypedBlocked("bug-blank-gap", inputs, "analysis.bug.evidenceGaps");
   }

   @Test
   public void outOfVocabularyHistoricalRiskUsesTheTypedBlockedContract() throws Exception {
      Map<String, Object> inputs = BugAnalysisFixtures.baseInputs();
      inputs.put("historical_bugs", List.of(Map.of(
         "bugId", "H-1", "title", "historical", "symptomTags", List.of("超时"),
         "modules", List.of("支付"), "risk", "critical")));
      assertTypedBlocked("bug-bad-history-risk", inputs, "analysis.bug.historicalRisk");
   }

   @Test
   public void wrongTypedHistoricalBugsUsesTheTypedBlockedContract() throws Exception {
      Map<String, Object> inputs = BugAnalysisFixtures.baseInputs();
      inputs.put("historical_bugs", "not-an-array");
      assertTypedBlocked("bug-bad-history-type", inputs, "analysis.bug.historicalBugs");
   }

   private void assertTypedBlocked(String flowId, Map<String, Object> inputs, String code)
      throws Exception {
      AnalysisRequest request = new AnalysisRequest(flowId, AnalysisKind.BUG, inputs,
         "user_supplied", null);

      AnalysisBlockedException blocked = assertThrows(AnalysisBlockedException.class,
         () -> AnalysisFixtures.analyses().analyze(request));

      assertEquals(flowId, blocked.flowId());
      assertTrue(blocked.blockers().toString(),
         blocked.blockers().stream().anyMatch(value -> value.contains(code)));
      Workspace workspace = Workspace.open(projectRoot, flowId);
      assertEquals(TestFlowState.BLOCKED, new FlowStore(workspace).load().state());
      assertFalse("malformed optional input must not write a report", hasReport(workspace));
   }

   @Test
   public void formalBugMarkdownKeepsTenSectionNamesAndEscapesHostileAuxiliaryText()
      throws Exception {
      BugAnalysisFixtures.installFormalHandoff(projectRoot);

      AnalysisReport report = BugAnalysisFixtures.workflow()
         .analyze(BugAnalysisFixtures.completeFormalInputWithHostileAuxiliary());

      assertNotNull(report.bugId());
      Path source = BugAnalysisFixtures.formalSourceWorkspace().root();
      String markdown = Files.readString(source.resolve("bugs/" + report.bugId() + ".md"),
         StandardCharsets.UTF_8);
      for (String heading : List.of("输入摘要", "问题现象", "影响模块", "日志排查建议",
         "SQL 排查建议", "历史 Bug 关联", "回归范围（必测/建议测/抽测）", "风险等级",
         "待验证假设", "人工复核点")) {
         assertTrue("missing BUG-*.md auxiliary heading " + heading,
            markdown.contains("### " + heading));
      }
      assertTrue(markdown, markdown.contains("必测："));
      assertTrue(markdown, markdown.contains("建议测："));
      assertTrue(markdown, markdown.contains("抽测："));
      assertFalse("English bucket keys must not leak into BUG-*.md",
         markdown.contains("mustTest"));
      assertFalse("hostile HTML must be escaped in BUG-*.md",
         markdown.contains("<script>"));
      assertFalse(markdown.contains("<b>"));
      assertTrue(markdown, markdown.contains("&lt;script&gt;"));
      assertTrue(markdown, markdown.contains("&lt;b&gt;"));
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
