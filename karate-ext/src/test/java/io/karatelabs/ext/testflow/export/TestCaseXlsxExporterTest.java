package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CaseGrouper;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import io.karatelabs.ext.testflow.design.GroupedCases;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class TestCaseXlsxExporterTest {

   private static final List<String> CASE_HEADERS = List.of(
      "用例 ID", "所属模块", "用例标题", "前置条件",
      "测试步骤", "预期结果", "优先级", "执行结果");
   private static final List<String> ANALYSIS_HEADERS = List.of(
      "来源 Sheet", "来源行", "来源列", "值");

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   @Test
   public void standaloneExportersRedactSecretAssignmentsButKeepFormulaTextInert() throws Exception {
      CanonicalCase baseline = DesignFixtures.groupedOneCase().cases().get(0);
      CanonicalCase value = new CanonicalCase(baseline.caseId(), baseline.module(), "=1+1 password=RAW_VALUE secret://vault/key",
         baseline.preconditions(), baseline.steps(), baseline.expectedResult(), baseline.priority(), baseline.executionResult(),
         baseline.caseSet(), baseline.gap(), baseline.metadata());
      GroupedCases grouped = new CaseGrouper().group(List.of(value));
      Path xlsx = export(grouped, "secret.xlsx");
      String title = XlsxAssert.cellText(xlsx, "正式用例", 5, 3);
      assertFalse(title, title.contains("RAW_VALUE"));
      assertTrue(title, title.contains("secret://vault/key"));
      assertTrue(title.startsWith("=1+1"));
      XlsxAssert.assertNoFormula(xlsx, "正式用例");
      Path directory = temp.newFolder("direct-mindmap").toPath();
      for (ArtifactRef ref : new MindMapExporter().write(grouped, directory)) {
         Path file = Path.of(ref.path());
         if (file.toString().endsWith(".xmind")) try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(file.toFile())) {
            var entries = zip.entries(); while (entries.hasMoreElements())
               assertFalse(new String(zip.getInputStream(entries.nextElement()).readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).contains("RAW_VALUE"));
         } else assertFalse(Files.readString(file).contains("RAW_VALUE"));
      }
   }

   @Test
   public void writesFormalCandidateAndAnalysisSheetsWithExactCaseColumns() throws Exception {
      GroupedCases grouped = new CaseGrouper().group(DesignFixtures.baseCases());
      Path file = export(grouped, "cases.xlsx");

      XlsxAssert.sheetNames(file, "正式用例", "候选用例", "分析记录");
      for (String sheet : List.of("正式用例", "候选用例")) {
         XlsxAssert.assertHeaderRow(file, sheet, 4, CASE_HEADERS.toArray(String[]::new));
      }
      XlsxAssert.assertHeaderRow(file, "分析记录", 4,
         ANALYSIS_HEADERS.toArray(String[]::new));
      assertEquals(List.of("BASE-001"), XlsxAssert.ids(file, "正式用例"));
      assertEquals(List.of("CAND-001"), XlsxAssert.ids(file, "候选用例"));
      XlsxAssert.continuousIds(file, "正式用例", "BASE-");
      XlsxAssert.continuousIds(file, "候选用例", "CAND-");
   }

   @Test
   public void caseSheetsFreezeFourRowsAndApplyFiltersAndWrapping() throws Exception {
      Path file = export(new CaseGrouper().group(DesignFixtures.baseCases()), "layout.xlsx");

      for (String sheet : List.of("正式用例", "候选用例", "分析记录")) {
         assertEquals(sheet, 4, XlsxAssert.frozenRows(file, sheet));
         assertTrue(sheet, XlsxAssert.autoFilter(file, sheet).startsWith("A4:"));
         assertTrue(sheet, XlsxAssert.rowWraps(file, sheet, 4));
      }
      assertTrue(XlsxAssert.rowWraps(file, "正式用例", 5));
      assertTrue(XlsxAssert.rowWraps(file, "候选用例", 5));
   }

   @Test
   public void tenAndElevenColumnExtrasSurviveWithSourceProvenance() throws Exception {
      for (int columnCount : List.of(10, 11)) {
         GroupedCases grouped = new CaseGrouper().group(
            DesignFixtures.normalizedLegacy(columnCount));
         Path file = export(grouped, "legacy-" + columnCount + ".xlsx");

         assertEquals(0, grouped.uniqueFormalCount());
         assertEquals(1, grouped.uniqueCandidateCount());
         assertEquals(columnCount - 8, grouped.analysis().size());
         assertEquals(columnCount - 8, XlsxAssert.dataRowCount(file, "分析记录"));
         assertEquals("", XlsxAssert.cellText(file, "分析记录", 5, 1));
         assertEquals("1", XlsxAssert.cellText(file, "分析记录", 5, 2));
         assertEquals("附加列1", XlsxAssert.cellText(file, "分析记录", 5, 3));
         assertEquals("legacy-8", XlsxAssert.cellText(file, "分析记录", 5, 4));
         if (columnCount == 11) {
            assertEquals("附加列2", XlsxAssert.cellText(file, "分析记录", 6, 3));
            assertEquals("legacy-9", XlsxAssert.cellText(file, "分析记录", 6, 4));
         }
      }
   }

   @Test
   public void multiSheetRowsKeepSheetRowAndColumnProvenanceAndDoNotBecomeCases()
      throws Exception {
      GroupedCases grouped = new CaseGrouper().group(
         DesignFixtures.multiSheetLegacyDocument());
      Path file = export(grouped, "multi.xlsx");

      assertEquals(0, grouped.uniqueFormalCount());
      assertEquals(3, grouped.uniqueCandidateCount());
      assertEquals(6, grouped.analysis().size());
      assertEquals(0, XlsxAssert.dataRowCount(file, "正式用例"));
      assertEquals(3, XlsxAssert.dataRowCount(file, "候选用例"));
      assertEquals(6, XlsxAssert.dataRowCount(file, "分析记录"));
      assertEquals(List.of("PAY-001", "PAY-002", "CAND-001"),
         XlsxAssert.ids(file, "候选用例"));

      assertEquals("订单用例", XlsxAssert.cellText(file, "分析记录", 5, 1));
      assertEquals("1", XlsxAssert.cellText(file, "分析记录", 5, 2));
      assertEquals("附加列1", XlsxAssert.cellText(file, "分析记录", 5, 3));
      assertEquals("order-a1", XlsxAssert.cellText(file, "分析记录", 5, 4));
      assertEquals("订单用例", XlsxAssert.cellText(file, "分析记录", 7, 1));
      assertEquals("3", XlsxAssert.cellText(file, "分析记录", 7, 2));
      assertEquals("order-b1", XlsxAssert.cellText(file, "分析记录", 7, 4));
      assertEquals("候选用例", XlsxAssert.cellText(file, "分析记录", 9, 1));
      assertEquals("1", XlsxAssert.cellText(file, "分析记录", 9, 2));
      assertEquals("cand-c1", XlsxAssert.cellText(file, "分析记录", 9, 4));
   }

   @Test
   public void dividerAndAnalysisOnlyRowsNeverBecomeCases() throws Exception {
      GroupedCases divider = new CaseGrouper().group(
         DesignFixtures.dividerLegacyDocument());
      Path dividerFile = export(divider, "divider.xlsx");
      assertEquals(1, divider.cases().size());
      assertEquals(1, XlsxAssert.dataRowCount(dividerFile, "候选用例"));
      assertEquals(2, XlsxAssert.dataRowCount(dividerFile, "分析记录"));

      GroupedCases analysisOnly = new CaseGrouper().group(
         DesignFixtures.analysisOnlyDocument());
      Path analysisOnlyFile = export(analysisOnly, "analysis-only.xlsx");
      assertEquals(0, analysisOnly.cases().size());
      assertEquals(0, XlsxAssert.dataRowCount(analysisOnlyFile, "正式用例"));
      assertEquals(0, XlsxAssert.dataRowCount(analysisOnlyFile, "候选用例"));
      assertEquals(1, XlsxAssert.dataRowCount(analysisOnlyFile, "分析记录"));
      assertEquals("分析", XlsxAssert.cellText(analysisOnlyFile, "分析记录", 5, 1));
      assertEquals("只有分析行", XlsxAssert.cellText(analysisOnlyFile, "分析记录", 5, 4));
   }

   @Test
   public void formulaLookingCaseValuesStayInertStringCells() throws Exception {
      CanonicalCase base = DesignFixtures.formalCase("F-001",
         DesignFixtures.MODULE_ORDER, "functional", "TP-GEN-MAIN");
      CanonicalCase tricky = new CanonicalCase(base.caseId(), base.module(),
         "=1+1", base.preconditions(), "@SUM(A1:A2)", base.expectedResult(),
         base.priority(), base.executionResult(), base.caseSet(), base.gap(),
         base.metadata());
      Path file = export(new CaseGrouper().group(List.of(tricky)), "formula.xlsx");

      assertEquals("=1+1", XlsxAssert.cellText(file, "正式用例", 5, 3));
      assertEquals("@SUM(A1:A2)", XlsxAssert.cellText(file, "正式用例", 5, 5));
      assertEquals("inlineStr", XlsxAssert.cellType(file, "正式用例", 5, 3));
      XlsxAssert.assertNoFormula(file, "正式用例");
      XlsxAssert.assertNoFormula(file, "候选用例");
      XlsxAssert.assertNoFormula(file, "分析记录");
   }

   @Test
   public void deterministicBytesMatchTheArtifactDigest() throws Exception {
      GroupedCases grouped = new CaseGrouper().group(DesignFixtures.baseCases());
      Path first = temp.newFile("a.xlsx").toPath();
      Path second = temp.newFile("b.xlsx").toPath();
      TestCaseXlsxExporter exporter = new TestCaseXlsxExporter();

      ArtifactRef ref = exporter.write(grouped, first);
      exporter.write(grouped, second);

      assertArrayEquals(XlsxAssert.bytes(first), XlsxAssert.bytes(second));
      assertEquals(Sha256.a(XlsxAssert.bytes(first)), ref.sha256());
      assertEquals(XlsxAssert.bytes(first).length, ref.size());
   }

   @Test
   public void exportUsesSafeDeduplicatedTestCasesFileName() throws Exception {
      GroupedCases grouped = new CaseGrouper().group(DesignFixtures.baseCases());
      Path dir = temp.newFolder("exports").toPath().toRealPath();
      TestCaseXlsxExporter exporter = new TestCaseXlsxExporter();

      ArtifactRef first = exporter.write(grouped, dir);
      ArtifactRef second = exporter.write(grouped, dir);

      Path firstPath = Path.of(first.path());
      Path secondPath = Path.of(second.path());
      assertEquals(dir, firstPath.getParent());
      assertEquals(dir, secondPath.getParent());
      assertEquals("test-cases.xlsx", firstPath.getFileName().toString());
      assertEquals("test-cases-1.xlsx", secondPath.getFileName().toString());
      assertNotEquals(firstPath, secondPath);
      assertTrue(Files.isRegularFile(firstPath));
      assertTrue(Files.isRegularFile(secondPath));
   }

   @Test
   public void exportRejectsAWorkbookLargerThanTheConfiguredLimit() throws Exception {
      GroupedCases grouped = new CaseGrouper().group(DesignFixtures.baseCases());
      Path file = temp.newFile("too-big.xlsx").toPath();
      TestCaseXlsxExporter exporter = new TestCaseXlsxExporter(new ArtifactLimits(
         1000,
         ArtifactLimits.DEFAULT_MAX_IMAGE_BYTES,
         ArtifactLimits.DEFAULT_MAX_IMAGE_PIXELS,
         200,
         ArtifactLimits.DEFAULT_MAX_ARCHIVE_EXPANSION_RATIO,
         ArtifactLimits.DEFAULT_MAX_STAGE_OUTPUT_BYTES,
         ArtifactLimits.DEFAULT_MAX_ATTACHMENTS));

      assertThrows(IllegalArgumentException.class,
         () -> exporter.write(grouped, file));
   }

   @Test
   public void candidateSheetLabelDoesNotClaimApproval() throws Exception {
      Path file = export(new CaseGrouper().group(DesignFixtures.baseCases()), "labels.xlsx");

      String formal = XlsxAssert.cellText(file, "正式用例", 2, 1);
      String candidate = XlsxAssert.cellText(file, "候选用例", 2, 1);
      assertTrue(formal, formal.contains("已批准"));
      assertTrue(candidate, candidate.contains("候选"));
      assertFalse(candidate, candidate.contains("已批准"));
   }

   @Test
   public void existingArtifactIsNeverOverwrittenAndNoTempFileRemains() throws Exception {
      GroupedCases grouped = new CaseGrouper().group(DesignFixtures.baseCases());
      Path dir = temp.newFolder("existing").toPath().toRealPath();
      Path existing = dir.resolve("test-cases.xlsx");
      Files.writeString(existing, "keep-me", java.nio.charset.StandardCharsets.UTF_8);

      ArtifactRef ref = new TestCaseXlsxExporter().write(grouped, dir);

      assertEquals("test-cases-1.xlsx", Path.of(ref.path()).getFileName().toString());
      assertEquals("keep-me", Files.readString(existing,
         java.nio.charset.StandardCharsets.UTF_8));
      try (Stream<Path> files = Files.list(dir)) {
         assertFalse(files.map(path -> path.getFileName().toString())
            .anyMatch(name -> name.startsWith(".xlsx-") && name.endsWith(".tmp")));
      }
   }

   private Path export(GroupedCases grouped, String name) throws Exception {
      Path file = temp.newFile(name).toPath();
      new TestCaseXlsxExporter().write(grouped, file);
      return file;
   }
}
