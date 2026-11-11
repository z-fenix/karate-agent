package io.karatelabs.ext.testflow.analysis.regression;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.analysis.AnalysisFixtures;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisResult;
import io.karatelabs.ext.testflow.analysis.AnalysisReviewService;
import io.karatelabs.ext.testflow.core.ApprovalFixtures;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.TestFlowStateMachine;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.DesignBinding;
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
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Production-shaped tests for the digest-bound main-flow regression scope import.
 *
 * <p>The fixture uses a real current R approval and a durable initial Design binding. Import must
 * reject a missing/mismatched association or digest, merge canonical cases after initial Design,
 * return to AUDITING and never execute automation.</p>
 */
public class RegressionScopeImporterTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path projectRoot;
   private RegressionFixtures.MainFlow main;
   private RegressionScopeImporter importer;

   @Before
   public void setUp() throws Exception {
      projectRoot = temp.newFolder("regression-import").toPath();
      RegressionFixtures.install(projectRoot);
      main = RegressionFixtures.installMainFlowWithInitialDesign(projectRoot);
      importer = new RegressionScopeImporter(projectRoot);
   }

   @Test
   public void importRequiresExactAnalysisIdDigestAndVerifiedAssociation() {
      AnalysisReport report = RegressionFixtures.analyze(
         RegressionFixtures.repeatCallbackWithHistoricalP0());

      assertThrows(IllegalStateException.class, () -> importer.importIntoMain(
         main.flowId(), report.analysisId(), report.reportDigest()));
      assertFalse(Files.exists(scopeJson()));

      RegressionFixtures.recordAssociation(main, report);
      assertThrows(IllegalStateException.class, () -> importer.importIntoMain(
         main.flowId(), "another-analysis", report.reportDigest()));
      assertThrows(IllegalStateException.class, () -> importer.importIntoMain(
         main.flowId(), report.analysisId(), RegressionFixtures.ZERO_DIGEST));
      assertFalse(Files.exists(scopeJson()));
   }

   @Test
   public void importRequiresTheCurrentRConfirmationOfTheExactChange() {
      AnalysisReport report = RegressionFixtures.analyze(
         RegressionFixtures.repeatCallbackWithHistoricalP0());
      RegressionFixtures.recordAssociation(main, report);

      RegressionFixtures.updateData(main, data -> {
         Map<String, Object> association = new java.util.LinkedHashMap<>(
            (Map<String, Object>) data.get(RegressionScopeImporter.ASSOCIATION_KEY));
         association.put("changeDigest", RegressionFixtures.ZERO_DIGEST);
         data.put(RegressionScopeImporter.ASSOCIATION_KEY, association);
      });
      assertThrows(IllegalStateException.class, () -> importReport(report));

      RegressionFixtures.recordAssociation(main, report);
      ApprovalFixtures.withOpenP0();
      assertThrows(IllegalStateException.class, () -> importReport(report));
      assertFalse(Files.exists(scopeJson()));
   }

   @Test
   public void importMergesCanonicalCasesAfterInitialDesignAndReturnsToAuditing() {
      AnalysisReport report = RegressionFixtures.analyze(
         RegressionFixtures.repeatCallbackWithHistoricalP0());
      RegressionFixtures.recordAssociation(main, report);

      RegressionImport result = importer.importIntoMain(main.flowId(), report.analysisId(),
         report.reportDigest());

      assertEquals("AUDITING", result.state());
      assertEquals(TestFlowState.AUDITING, main.state());
      assertTrue(result.scopeChanged());
      assertFalse(result.addedCaseIds().isEmpty());
      assertFalse(result.mergedCaseIds().isEmpty());
      assertTrue(result.requiresAudit());
      assertTrue(result.requiresCaseApproval());
      assertFalse(result.executed());
      assertNull(result.businessTestVerdict());

      assertTrue(Files.isRegularFile(scopeJson()));
      String markdown = RegressionFixtures.readString(scopeMarkdown());
      assertTrue(markdown.contains("## 改动摘要"));
      assertTrue(markdown.contains("## 回归测试清单"));
      assertTrue(markdown.contains("## 人工复核清单"));
      assertTrue(markdown.contains(
         "| 回归模块 | 回归场景 | 触发原因 | 关联历史Bug | 风险 | 优先级 | 测试建议 |"));

      Map<String, Object> scope = RegressionFixtures.readJson(scopeJson());
      assertEquals(RegressionProjection.SCHEMA, scope.get("schema"));
      assertEquals(report.analysisId(), scope.get("analysisId"));
      assertEquals(report.reportDigest(), scope.get("reportDigest"));
      assertNull(scope.get("releaseDecision"));
      assertNull(scope.get("executionResult"));
      assertEquals(3, ((List<?>) scope.get("rows")).size());
      assertNotNull(scope.get("analysisScopeDigest"));
      assertNotEquals("the scope digest re-derives over the post-Design canonical mapping",
         scope.get("analysisScopeDigest"), scope.get("scopeDigest"));
      assertFalse(((List<?>) scope.get("ruleCoverage")).isEmpty());
      assertTrue(scope.containsKey("mustTest"));
      assertTrue(scope.containsKey("suggested"));
      assertTrue(scope.containsKey("sampled"));
      assertTrue(scope.containsKey("unselectedReasons"));

      Map<String, Object> canonical = RegressionFixtures.readJson(
         main.workspace().resolve("design/canonical-cases.json"));
      List<Map<String, Object>> cases = RegressionFixtures.cases(canonical);
      assertTrue("base case is preserved", cases.stream()
         .anyMatch(value -> "PAY-001".equals(value.get("caseId"))));
      assertTrue("regression suggestions are merged as candidate cases", cases.stream()
         .anyMatch(value -> "candidate".equals(value.get("caseSet"))
            && value.get("caseId").toString().startsWith("REG-")));
      assertEquals(4, cases.size());
      assertEquals(3, result.addedCaseIds().size());
      assertEquals(cases.size(), 1 + result.addedCaseIds().size());
      DesignBinding binding = DesignBinding.read(main.workspace());
      assertTrue(binding.attemptId().startsWith("regression-"));
      assertTrue(Files.isDirectory(main.workspace().resolve("automation")));
      try (var stream = Files.list(main.workspace().resolve("automation"))) {
         assertEquals("import never writes automation", 0, stream.count());
      } catch (java.io.IOException e) {
         throw new java.io.UncheckedIOException(e);
      }
   }

   @Test
   public void scopeDigestIsRederivedAgainstThePostDesignCanonicalMapping() {
      AnalysisReport report = RegressionFixtures.analyze(
         RegressionFixtures.repeatCallbackWithHistoricalP0("regression-rederive"));
      RegressionFixtures.recordAssociation(main, report);
      RegressionImport first = importer.importIntoMain(main.flowId(), report.analysisId(),
         report.reportDigest());

      RegressionFixtures.addCanonicalCandidate(main, "EXTRA-CAND");

      RegressionImport second = importer.importIntoMain(main.flowId(), report.analysisId(),
         report.reportDigest());
      assertTrue("a post-Design canonical change must change the re-derived scope digest",
         second.scopeChanged());
      assertFalse(second.executed());
      assertEquals(TestFlowState.AUDITING, main.state());
      assertNotEquals(first.scopeDigest(), second.scopeDigest());
   }

   @Test
   public void staleAnalysisPointerWithANewAssociationDigestIsRejected() {
      AnalysisReport report = RegressionFixtures.analyze(
         RegressionFixtures.repeatCallbackWithHistoricalP0());
      RegressionFixtures.recordAssociation(main, report);

      String newDigest = RegressionFixtures.rewriteReportJson(report.analysisId());
      RegressionFixtures.updateData(main, data -> {
         Map<String, Object> association = new java.util.LinkedHashMap<>(
            (Map<String, Object>) data.get(RegressionScopeImporter.ASSOCIATION_KEY));
         association.put("reportDigest", newDigest);
         data.put(RegressionScopeImporter.ASSOCIATION_KEY, association);
      });

      assertThrows(IllegalStateException.class,
         () -> importer.importIntoMain(main.flowId(), report.analysisId(), newDigest));
      assertFalse(Files.exists(scopeJson()));
   }

   @Test
   public void committedBindingRechecksTheDocumentAnalysisId() {
      AnalysisReport report = RegressionFixtures.analyze(
         RegressionFixtures.repeatCallbackWithHistoricalP0("regression-identity"));
      String digest = RegressionFixtures.rewriteReportAnalysisId(report.analysisId(),
         "forged-analysis");
      assertThrows(io.karatelabs.ext.testflow.analysis.AnalysisReviewStaleException.class,
         () -> new AnalysisReviewService(projectRoot)
            .committed(report.analysisId(), digest));
   }

   @Test
   public void linkRejectsAnUnsettledAnalysisFlow() {
      AnalysisReport report = RegressionFixtures.analyze(
         RegressionFixtures.repeatCallbackWithHistoricalP0("regression-unsettled"));
      Workspace analysis = AnalysisReviewService.workspaceFor(projectRoot,
         report.analysisId());
      TestFlowStateMachine machine = new TestFlowStateMachine();
      new io.karatelabs.ext.testflow.core.FlowStore(analysis).update(flow ->
         machine.transition(flow, TestFlowState.BLOCKED));
      assertThrows(IllegalStateException.class,
         () -> RegressionFixtures.recordAssociation(main, report));
   }

   @Test
   public void crashAfterDurableBindingWriteBeforeFlowCommitRecovers() {
      AnalysisReport report = RegressionFixtures.analyze(
         RegressionFixtures.repeatCallbackWithHistoricalP0("regression-durable-write"));
      RegressionFixtures.recordAssociation(main, report);
      importer.importIntoMain(main.flowId(), report.analysisId(), report.reportDigest());

      RegressionFixtures.stageBindingWriteWithoutFlowCommit(main, report, "STAGED-CAND");
      byte[] canonical = RegressionFixtures.readBytes(
         main.workspace().resolve("design/canonical-cases.json"));
      assertTrue(Files.exists(main.workspace().resolve(
         RegressionScopeImporter.PENDING_JSON)));

      RegressionImport recovered = importer.importIntoMain(main.flowId(),
         report.analysisId(), report.reportDigest());

      assertEquals(TestFlowState.AUDITING, main.state());
      DesignBinding durable = DesignBinding.read(main.workspace());
      assertEquals(Sha256.a(canonical), durable.canonicalSha256());
      assertEquals(durable.toMap(), map(main.data().get("designBinding")));
      assertFalse(Files.exists(main.workspace().resolve(
         RegressionScopeImporter.PENDING_JSON)));
      assertFalse(recovered.executed());

      RegressionImport retry = importer.importIntoMain(main.flowId(),
         report.analysisId(), report.reportDigest());
      assertEquals(recovered.scopeDigest(), retry.scopeDigest());
      assertFalse("the retry after recovery must not claim a new scope change",
         retry.scopeChanged());
      assertTrue(retry.addedCaseIds().isEmpty());
   }

   @Test
   public void secondCrashAfterRecoveryMarkerRewritePreservesOriginalOldDigest() {
      AnalysisReport first = RegressionFixtures.analyze(
         RegressionFixtures.repeatCallbackWithHistoricalP0("regression-recover-a"));
      RegressionFixtures.recordAssociation(main, first);
      importer.importIntoMain(main.flowId(), first.analysisId(), first.reportDigest());
      DesignBinding firstBinding = DesignBinding.read(main.workspace());

      AnalysisReport second = RegressionFixtures.analyze(
         RegressionFixtures.noMatchHistory("regression-recover-b"));
      RegressionFixtures.updateAssociation(main, second);
      importer.importIntoMain(main.flowId(), second.analysisId(), second.reportDigest());

      byte[] canonical = RegressionFixtures.readBytes(
         main.workspace().resolve("design/canonical-cases.json"));
      RegressionFixtures.simulateStaleBindingWithPendingMarker(main, firstBinding,
         second.analysisId(), second.reportDigest(), Sha256.a(canonical));

      RegressionScopeImporter.afterPendingWrite = () -> {
         throw new IllegalStateException("simulated second crash after marker rewrite");
      };
      try {
         assertThrows(IllegalStateException.class, () -> importer.importIntoMain(
            main.flowId(), second.analysisId(), second.reportDigest()));
      } finally {
         RegressionScopeImporter.afterPendingWrite = null;
      }

      Map<String, Object> pending = RegressionFixtures.readPendingMarker(main);
      assertEquals("the recovery retry must preserve the original old binding digest",
         firstBinding.canonicalSha256(), pending.get("oldCanonicalSha"));
      assertEquals(Sha256.a(canonical), pending.get("newCanonicalSha"));

      RegressionImport recovered = importer.importIntoMain(main.flowId(),
         second.analysisId(), second.reportDigest());
      assertEquals(TestFlowState.AUDITING, main.state());
      assertEquals(Sha256.a(canonical),
         DesignBinding.read(main.workspace()).canonicalSha256());
      assertFalse(Files.exists(main.workspace().resolve(
         RegressionScopeImporter.PENDING_JSON)));
      assertFalse(recovered.executed());

      RegressionImport retry = importer.importIntoMain(main.flowId(),
         second.analysisId(), second.reportDigest());
      assertFalse(retry.scopeChanged());
      assertEquals(recovered.scopeDigest(), retry.scopeDigest());
   }

   @Test
   public void sameScopeReimportIsIdempotentAndDoesNotDuplicateCases() {
      AnalysisReport report = RegressionFixtures.analyze(
         RegressionFixtures.repeatCallbackWithHistoricalP0());
      RegressionFixtures.recordAssociation(main, report);
      RegressionImport first = importer.importIntoMain(main.flowId(), report.analysisId(),
         report.reportDigest());
      byte[] firstCanonical = RegressionFixtures.readBytes(
         main.workspace().resolve("design/canonical-cases.json"));

      RegressionImport second = importer.importIntoMain(main.flowId(), report.analysisId(),
         report.reportDigest());
      byte[] secondCanonical = RegressionFixtures.readBytes(
         main.workspace().resolve("design/canonical-cases.json"));

      assertFalse(second.scopeChanged());
      assertTrue(second.addedCaseIds().isEmpty());
      assertEquals(first.mergedCaseIds(), second.mergedCaseIds());
      assertEquals(Sha256.a(firstCanonical), Sha256.a(secondCanonical));
      assertEquals(TestFlowState.AUDITING, main.state());
   }

   @Test
   public void importRejectsInsufficientNonRegressionAndTamperedReports() {
      AnalysisReport vague = RegressionFixtures.analyze(RegressionFixtures.onlyText("优化支付"));
      assertThrows(IllegalStateException.class,
         () -> RegressionFixtures.recordAssociation(main, vague));

      AnalysisFixtures.install(projectRoot);
      AnalysisResult log = AnalysisFixtures.analyses()
         .analyze(AnalysisFixtures.standaloneLogRequest("analysis-log"));
      assertThrows(IllegalStateException.class,
         () -> RegressionFixtures.recordAssociation(main, log.report().analysisId(),
            log.report().reportDigest()));

      AnalysisReport report = RegressionFixtures.analyze(
         RegressionFixtures.repeatCallbackWithHistoricalP0("regression-analysis-tamper"));
      RegressionFixtures.recordAssociation(main, report);
      Path reportPath = AnalysisReviewService.reportPath(projectRoot, report.analysisId());
      byte[] bytes = RegressionFixtures.readBytes(reportPath);
      try {
         Files.write(reportPath, (new String(bytes, StandardCharsets.UTF_8) + " ")
            .getBytes(StandardCharsets.UTF_8));
      } catch (java.io.IOException e) {
         throw new java.io.UncheckedIOException(e);
      }
      assertThrows(IllegalStateException.class, () -> importReport(report));
      assertFalse(Files.exists(scopeJson()));
   }

   @Test
   public void standaloneScopeRemainsPreRAndOnlyMainFlowImportWritesDesignScope() {
      AnalysisReport report = RegressionFixtures.analyze(
         RegressionFixtures.repeatCallbackWithHistoricalP0());
      assertFalse(Files.exists(scopeJson()));
      assertFalse(Files.exists(scopeMarkdown()));

      RegressionFixtures.recordAssociation(main, report);
      importer.importIntoMain(main.flowId(), report.analysisId(), report.reportDigest());
      assertTrue(Files.isRegularFile(scopeJson()));
      assertTrue(Files.isRegularFile(scopeMarkdown()));
   }

   private RegressionImport importReport(AnalysisReport report) {
      return importer.importIntoMain(main.flowId(), report.analysisId(), report.reportDigest());
   }

   private Path scopeJson() {
      return main.workspace().resolve(RegressionScopeImporter.SCOPE_JSON);
   }

   private Path scopeMarkdown() {
      return main.workspace().resolve(RegressionScopeImporter.SCOPE_MARKDOWN);
   }

   private static Map<String, Object> map(Object value) {
      if (!(value instanceof Map<?, ?> source)) {
         return Map.of();
      }
      Map<String, Object> copy = new java.util.LinkedHashMap<>();
      source.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }
}
