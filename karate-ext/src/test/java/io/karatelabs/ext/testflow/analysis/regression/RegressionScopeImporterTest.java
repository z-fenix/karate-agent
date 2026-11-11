package io.karatelabs.ext.testflow.analysis.regression;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.analysis.AnalysisFixtures;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisResult;
import io.karatelabs.ext.testflow.analysis.AnalysisReviewService;
import io.karatelabs.ext.testflow.core.ApprovalFixtures;
import io.karatelabs.ext.testflow.core.TestFlowState;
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
   public void changedScopeInvalidatesCaseApprovalAndNeverExecutes() {
      AnalysisReport first = RegressionFixtures.analyze(
         RegressionFixtures.repeatCallbackWithHistoricalP0());
      RegressionFixtures.recordAssociation(main, first);
      importer.importIntoMain(main.flowId(), first.analysisId(), first.reportDigest());

      RegressionFixtures.moveState(main, TestFlowState.AWAITING_CASE_REVIEW);
      RegressionFixtures.moveState(main, TestFlowState.AWAITING_CASE_APPROVAL);
      RegressionFixtures.setCasesApprovalMarker(main);

      AnalysisReport changed = RegressionFixtures.analyze(
         RegressionFixtures.noMatchHistory("regression-analysis-changed"));
      RegressionFixtures.updateAssociation(main, changed);

      RegressionImport result = importer.importIntoMain(main.flowId(), changed.analysisId(),
         changed.reportDigest());

      assertEquals(TestFlowState.AUDITING, main.state());
      assertTrue(result.scopeChanged());
      assertTrue(result.caseApprovalInvalidated());
      assertFalse(result.executed());
      assertFalse(main.data().containsKey("casesApproval"));
      assertNotNull(main.data().get("casesApprovalInvalidated"));
      assertNull(main.data().get("designAudit"));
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
      RegressionFixtures.recordAssociation(main, vague);
      assertThrows(IllegalStateException.class, () -> importReport(vague));

      AnalysisFixtures.install(projectRoot);
      AnalysisResult log = AnalysisFixtures.analyses()
         .analyze(AnalysisFixtures.standaloneLogRequest("analysis-log"));
      RegressionFixtures.recordAssociation(main, log.report().analysisId(),
         log.report().reportDigest(), RegressionFixtures.ZERO_DIGEST);
      assertThrows(IllegalStateException.class, () -> importer.importIntoMain(
         main.flowId(), log.report().analysisId(), log.report().reportDigest()));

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
}
