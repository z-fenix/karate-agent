package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.clarification.ClarificationFixtures;
import io.karatelabs.ext.testflow.clarification.ClarificationReport;
import io.karatelabs.ext.testflow.clarification.ResolutionBatch;
import io.karatelabs.ext.testflow.clarification.ResolutionRequest;
import io.karatelabs.ext.testflow.clarification.ResolutionService;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry;
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class ClarificationXlsxTest {

   private static final List<String> QUESTION_HEADERS = List.of(
      "问题 ID", "问题分类", "需要产品确认的问题", "影响范围",
      "优先级", "阻断状态", "产品答复", "备注");

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   @Test
   public void zeroQuestionsProducesValidTwoSheetWorkbookWithoutReversedDropdown()
      throws Exception {
      Path file = temp.newFile("empty.xlsx").toPath();

      new ClarificationXlsxExporter().write(ClarificationFixtures.zeroQuestions(), file);

      XlsxAssert.sheetNames(file, "产品核对问题表", "需求澄清摘要");
      XlsxAssert.headerRow(file, "产品核对问题表", 4);
      XlsxAssert.noDataValidationWithRange(file, "E5:E4", "F5:F4");
      XlsxAssert.assertValidZip(file);
      assertEquals(0, XlsxAssert.dataRowCount(file, "产品核对问题表"));
   }

   @Test
   public void questionSheetHasTheExactEightColumnContract() throws Exception {
      Path file = export(ClarificationFixtures.zeroQuestions(), "headers.xlsx");

      XlsxAssert.assertHeaderRow(file, "产品核对问题表", 4, QUESTION_HEADERS.toArray(String[]::new));
      assertEquals(8, XlsxAssert.headerRow(file, "产品核对问题表", 4).size());
   }

   @Test
   public void workbookFreezesFourRowsAndAppliesFiltersAndWrapping() throws Exception {
      Path file = export(reportWithQuestions(), "layout.xlsx");

      assertEquals(4, XlsxAssert.frozenRows(file, "产品核对问题表"));
      assertTrue(XlsxAssert.autoFilter(file, "产品核对问题表").startsWith("A4:H"));
      assertTrue(XlsxAssert.rowWraps(file, "产品核对问题表", 4));
      assertTrue(XlsxAssert.rowWraps(file, "产品核对问题表", 5));
      assertTrue(XlsxAssert.rowWraps(file, "需求澄清摘要", 4));
      assertEquals(4, XlsxAssert.frozenRows(file, "需求澄清摘要"));
   }

   @Test
   public void onlyUnresolvedP0RowsAreHighlighted() throws Exception {
      Map<String, Object> report = ClarificationFixtures.baseReport();
      report.put("admission", ClarificationFixtures.admission(
         "不建议开测", false, true, "P0 未确认"));
      List<Map<String, Object>> questions = new ArrayList<>();
      questions.add(ClarificationFixtures.question("Q001", "主流程",
         "未回答的 P0 问题是什么？", "订单管理", "P0", "⛔ BLOCKING", "", "",
         ClarificationFixtures.resolution("open", null, null)));
      questions.add(ClarificationFixtures.question("Q002", "主流程",
         "已回答但未确认的 P0 问题是什么？", "订单管理", "P0", "⛔ BLOCKING",
         "已有答复", "", ClarificationFixtures.resolution("answered", null, "tester")));
      questions.add(ClarificationFixtures.question("Q003", "主流程",
         "已确认关闭的历史 P0 问题是什么？", "订单管理", "P0", "非阻断",
         "主管可删除", "产品纪要", ClarificationFixtures.resolution(
            "confirmed", "产品纪要 C-017", "tester")));
      questions.add(ClarificationFixtures.question("Q004", "展示",
         "普通 P1 问题是什么？", "订单列表", "P1", "非阻断", "", "",
         ClarificationFixtures.resolution("open", null, null)));
      report.put("questions", questions);
      Path file = export(ClarificationReport.from(report), "highlight.xlsx");

      XlsxAssert.assertRowHighlighted(file, "产品核对问题表", 5);
      XlsxAssert.assertRowHighlighted(file, "产品核对问题表", 6);
      XlsxAssert.assertRowNotHighlighted(file, "产品核对问题表", 7);
      XlsxAssert.assertRowNotHighlighted(file, "产品核对问题表", 8);
   }

   @Test
   public void formulaLookingTextRemainsInertStringDataOnWriteAndRead() throws Exception {
      Map<String, Object> report = ClarificationFixtures.baseReport();
      report.put("questions", new ArrayList<>(List.of(
         ClarificationFixtures.question("Q001", "展示",
            "=HYPERLINK(\"http://evil\",\"click\") 是否展示空状态？", "订单列表", "P1",
            "非阻断", "=1+1", "@SUM(A1:A2)",
            ClarificationFixtures.resolution("answered", null, "tester")))));
      Path file = export(ClarificationReport.from(report), "formula.xlsx");

      assertEquals("=1+1", XlsxAssert.cellText(file, "产品核对问题表", 5, 7));
      assertEquals("inlineStr", XlsxAssert.cellType(file, "产品核对问题表", 5, 7));
      XlsxAssert.assertNoFormula(file, "产品核对问题表");

      ResolutionBatch batch = new ClarificationXlsxImporter().read(file);
      assertEquals("=1+1", batch.resolution("Q001").productAnswer());
      assertEquals("answered", batch.resolution("Q001").status());
   }

   @Test
   public void userTextIsXmlEscapedAndControlCharactersAreRemoved() throws Exception {
      String raw = "<script>alert(\"x\")</script> & 'q'\u0001";
      Map<String, Object> report = ClarificationFixtures.baseReport();
      report.put("questions", new ArrayList<>(List.of(
         ClarificationFixtures.question("Q001", "展示", raw, "订单列表", "P1",
            "非阻断", raw, raw,
            ClarificationFixtures.resolution("open", null, null)))));
      Path file = export(ClarificationReport.from(report), "escaping.xlsx");

      String expected = raw.replace("\u0001", "");
      assertEquals(expected, XlsxAssert.cellText(file, "产品核对问题表", 5, 3));
      assertEquals(expected, XlsxAssert.cellText(file, "产品核对问题表", 5, 7));
      String xml = XlsxAssert.rawSheetXml(file, "产品核对问题表");
      assertTrue(xml.contains("&lt;script&gt;"));
      assertFalse(xml.contains("<script>"));
   }

   @Test
   public void importedAnswerDoesNotConfirmP0Automatically() throws Exception {
      ResolutionBatch batch = new ClarificationXlsxImporter()
         .read(ClarificationFixtures.filledAnswerWorkbook());

      assertEquals("answered", batch.resolution("Q001").status());
      assertEquals("raw product answer", batch.resolution("Q001").productAnswer());
   }

   @Test
   public void importAnswersKeepsP0BlockingAndAdmissionConsistent() throws Exception {
      ResolutionService resolutions = new ResolutionService(
         ClarificationReport.from(ClarificationFixtures.openP0()));

      ClarificationReport imported = resolutions.importAnswers(
         new ClarificationXlsxImporter().read(ClarificationFixtures.filledAnswerWorkbook()));

      assertEquals("answered", imported.question("Q001").resolutionStatus());
      assertEquals("raw product answer", imported.question("Q001").productAnswer());
      assertTrue(imported.question("Q001").isUnresolved());
      assertFalse(imported.question("Q001").isActionable());
      assertEquals("⛔ BLOCKING", imported.question("Q001").blockingStatus());
      Map<String, Object> admission = cast(imported.value().get("admission"));
      assertEquals(true, admission.get("has_p0_blocking"));
      assertEquals(false, admission.get("can_generate_test_cases"));
      assertFalse(imported.value().containsKey("approval"));
   }

   @Test
   public void unmodifiedExportedWorkbookDoesNotChangeTheReport() throws Exception {
      ClarificationReport report = ClarificationReport.from(ClarificationFixtures.openP0());
      Path file = export(report, "unmodified.xlsx");
      ResolutionService resolutions = new ResolutionService(report);

      ResolutionBatch batch = new ClarificationXlsxImporter().read(file);
      ClarificationReport imported = resolutions.importAnswers(batch);

      assertTrue(batch.isEmpty());
      assertEquals(report.digest(), imported.digest());
   }

   @Test
   public void confirmedAnswerCannotBeRewrittenByWorkbookImport() {
      ResolutionService resolutions = new ResolutionService(
         ClarificationReport.from(ClarificationFixtures.confirmedP0()));
      ResolutionBatch altered = new ResolutionBatch(List.of(
         new ResolutionBatch.Answer("Q001", "被改写的答复", "")));

      IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
         () -> resolutions.importAnswers(altered));
      assertTrue(failure.getMessage().toLowerCase(java.util.Locale.ROOT)
         .contains("raw product answer"));
      assertEquals("confirmed", resolutions.report().question("Q001").resolutionStatus());
   }

   @Test
   public void importingTheSameConfirmedAnswerIsANoOp() {
      ClarificationReport report = ClarificationReport.from(ClarificationFixtures.confirmedP0());
      ResolutionService resolutions = new ResolutionService(report);
      ResolutionBatch same = new ResolutionBatch(List.of(
         new ResolutionBatch.Answer("Q001", "主管可删除", "")));

      ClarificationReport imported = resolutions.importAnswers(same);

      assertEquals(report.digest(), imported.digest());
   }

   @Test
   public void importRejectsUnknownQuestionIdsWithoutChangingTheReport() {
      ClarificationReport report = ClarificationReport.from(ClarificationFixtures.openP0());
      ResolutionService resolutions = new ResolutionService(report);

      assertThrows(IllegalArgumentException.class, () -> resolutions.importAnswers(
         new ResolutionBatch(List.of(new ResolutionBatch.Answer("Q999", "答复", "")))));
      assertEquals(report.digest(), resolutions.report().digest());
   }

   @Test
   public void importerRejectsMismatchedSheetNames() throws Exception {
      Path file = workbook("问题表", "需求澄清摘要", QUESTION_HEADERS,
         List.<String[]>of(questionRow("Q001", "answer")), false);

      IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
         () -> new ClarificationXlsxImporter().read(file));
      assertTrue(failure.getMessage(), failure.getMessage().contains("产品核对问题表"));
   }

   @Test
   public void importerRejectsMismatchedHeaders() throws Exception {
      List<String> headers = new ArrayList<>(QUESTION_HEADERS);
      headers.set(0, "问题ID");
      Path file = workbook("产品核对问题表", "需求澄清摘要", headers,
         List.<String[]>of(questionRow("Q001", "answer")), false);

      assertThrows(IllegalArgumentException.class,
         () -> new ClarificationXlsxImporter().read(file));
   }

   @Test
   public void importerRejectsContinuousIdBreaks() throws Exception {
      Path file = workbook("产品核对问题表", "需求澄清摘要", QUESTION_HEADERS,
         List.of(questionRow("Q001", "answer"), questionRow("Q003", "answer")), false);

      IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
         () -> new ClarificationXlsxImporter().read(file));
      assertTrue(failure.getMessage(), failure.getMessage().contains("continuous"));
   }

   @Test
   public void importerRejectsUnexpectedExtraSheets() throws Exception {
      Path file = workbook("产品核对问题表", "需求澄清摘要", QUESTION_HEADERS,
         List.<String[]>of(questionRow("Q001", "answer")), true);

      assertThrows(IllegalArgumentException.class,
         () -> new ClarificationXlsxImporter().read(file));
   }

   @Test
   public void importerRejectsAnswerRowsWithoutAQuestionId() throws Exception {
      Path file = workbook("产品核对问题表", "需求澄清摘要", QUESTION_HEADERS,
         List.<String[]>of(questionRow("", "orphan answer")), false);

      assertThrows(IllegalArgumentException.class,
         () -> new ClarificationXlsxImporter().read(file));
   }

   @Test
   public void importerRejectsEncryptedOrNonZipInput() throws Exception {
      Path ole = temp.newFile("encrypted.xlsx").toPath();
      Files.write(ole, new byte[]{(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0,
         (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1, 1, 2, 3, 4});
      IllegalArgumentException oleFailure = assertThrows(IllegalArgumentException.class,
         () -> new ClarificationXlsxImporter().read(ole));
      assertTrue(oleFailure.getMessage(), oleFailure.getMessage().contains("OLE"));

      Path junk = temp.newFile("junk.xlsx").toPath();
      Files.writeString(junk, "not a zip", StandardCharsets.UTF_8);
      assertThrows(IllegalArgumentException.class,
         () -> new ClarificationXlsxImporter().read(junk));
   }

   @Test
   public void importerEnforcesWorkbookSizeEntryCountAndExpansionLimits() throws Exception {
      Path valid = export(ClarificationFixtures.zeroQuestions(), "limits.xlsx");
      byte[] bytes = XlsxAssert.bytes(valid);

      ArtifactLimits tinySize = limits(1000, Math.max(1, bytes.length - 1), 100);
      assertThrows(IllegalArgumentException.class,
         () -> new ClarificationXlsxImporter(tinySize).read(valid));

      ArtifactLimits tinyEntries = limits(2, ArtifactLimits.DEFAULT_MAX_WORKBOOK_BYTES, 100);
      assertThrows(IllegalArgumentException.class,
         () -> new ClarificationXlsxImporter(tinyEntries).read(valid));

      Path bomb = temp.newFile("bomb.xlsx").toPath();
      writeZip(bomb, Map.of(
         "[Content_Types].xml", "<Types/>".getBytes(StandardCharsets.UTF_8),
         "xl/workbook.xml", "<workbook/>".getBytes(StandardCharsets.UTF_8),
         "xl/bomb.xml", new byte[2 * 1024 * 1024]));
      ArtifactLimits tightRatio = limits(1000, ArtifactLimits.DEFAULT_MAX_WORKBOOK_BYTES, 5);
      IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
         () -> new ClarificationXlsxImporter(tightRatio).read(bomb));
      assertTrue(failure.getMessage(), failure.getMessage().contains("ratio"));
   }

   @Test
   public void importerRejectsMacroAndExternalLinkParts() throws Exception {
      Path macro = temp.newFile("macro.xlsx").toPath();
      writeZip(macro, Map.of(
         "[Content_Types].xml", "<Types/>".getBytes(StandardCharsets.UTF_8),
         "xl/workbook.xml", "<workbook/>".getBytes(StandardCharsets.UTF_8),
         "xl/vbaProject.bin", new byte[]{1, 2, 3}));
      assertThrows(IllegalArgumentException.class,
         () -> new ClarificationXlsxImporter().read(macro));

      Path external = temp.newFile("external.xlsx").toPath();
      writeZip(external, Map.of(
         "[Content_Types].xml", "<Types/>".getBytes(StandardCharsets.UTF_8),
         "xl/workbook.xml", "<workbook/>".getBytes(StandardCharsets.UTF_8),
         "xl/externalLinks/externalLink1.xml", "<externalLink/>".getBytes(StandardCharsets.UTF_8)));
      assertThrows(IllegalArgumentException.class,
         () -> new ClarificationXlsxImporter().read(external));
   }

   @Test
   public void exportUsesSafeDeduplicatedFileNamesInsideADirectory() throws Exception {
      Map<String, Object> raw = ClarificationFixtures.baseReport();
      cast(raw.get("report_meta")).put("requirement_name", "../../evil / 名称*?");
      ClarificationReport report = ClarificationReport.from(raw);
      Path dir = temp.newFolder("exports").toPath().toRealPath();
      ClarificationXlsxExporter exporter = new ClarificationXlsxExporter();

      ArtifactRef first = exporter.write(report, dir);
      ArtifactRef second = exporter.write(report, dir);

      Path firstPath = Path.of(first.path());
      Path secondPath = Path.of(second.path());
      assertEquals(dir, firstPath.getParent());
      assertEquals(dir, secondPath.getParent());
      assertNotEquals(firstPath, secondPath);
      for (Path path : List.of(firstPath, secondPath)) {
         String name = path.getFileName().toString();
         assertTrue(name, name.startsWith("需求澄清问题表_"));
         assertTrue(name, name.endsWith(".xlsx"));
         assertFalse(name, name.contains(".."));
         assertFalse(name, name.contains("/"));
         assertFalse(name, name.contains("?"));
         assertFalse(name, name.contains("*"));
      }
      assertTrue(secondPath.getFileName().toString().contains("-1"));
      assertTrue(Files.isRegularFile(firstPath));
      assertTrue(Files.isRegularFile(secondPath));
   }

   @Test
   public void exportedBytesAreDeterministicAndTheArtifactDigestMatches() throws Exception {
      ClarificationReport report = reportWithQuestions();
      Path first = temp.newFile("deterministic-a.xlsx").toPath();
      Path second = temp.newFile("deterministic-b.xlsx").toPath();
      ClarificationXlsxExporter exporter = new ClarificationXlsxExporter();

      ArtifactRef firstRef = exporter.write(report, first);
      exporter.write(report, second);

      assertArrayEquals(XlsxAssert.bytes(first), XlsxAssert.bytes(second));
      assertEquals(Sha256.a(XlsxAssert.bytes(first)), firstRef.sha256());
      assertEquals(XlsxAssert.bytes(first).length, firstRef.size());
   }

   @Test
   public void exportRejectsAWorkbookLargerThanTheConfiguredLimit() throws Exception {
      Path file = temp.newFile("too-big.xlsx").toPath();
      ClarificationXlsxExporter exporter = new ClarificationXlsxExporter(limits(
         1000, 200, 100));

      assertThrows(IllegalArgumentException.class,
         () -> exporter.write(reportWithQuestions(), file));
   }

   @Test
   public void importAnswersPersistFailureRestoresMemoryAndDurableArtifacts() throws Exception {
      Workspace workspace = Workspace.create(
         temp.newFolder("rollback-import").toPath(), "flow-import");
      Seeded seeded = seedDurableArtifacts(workspace);
      ClarificationReport before = ClarificationReport.from(ClarificationFixtures.openP0());
      ResolutionService resolutions = new ResolutionService(workspace, before);

      RuntimeException failure = assertThrows(RuntimeException.class,
         () -> resolutions.importAnswers(new ResolutionBatch(List.of(
            new ResolutionBatch.Answer("Q001", "imported answer", "")))));

      assertTrue(failure.getMessage(), failure.getMessage().contains("resolutions.jsonl"));
      assertEquals(before.digest(), resolutions.report().digest());
      assertDurableStateRestored(workspace, seeded);
   }

   @Test
   public void resolvePersistFailureRestoresMemoryAndDurableArtifacts() throws Exception {
      Workspace workspace = Workspace.create(
         temp.newFolder("rollback-resolve").toPath(), "flow-resolve");
      Seeded seeded = seedDurableArtifacts(workspace);
      ClarificationReport before = ClarificationReport.from(ClarificationFixtures.openP0());
      ResolutionService resolutions = new ResolutionService(workspace, before);

      RuntimeException failure = assertThrows(RuntimeException.class,
         () -> resolutions.resolve(ResolutionRequest.confirm(
            "Q001", "主管可删除", "产品纪要 C-017", "tester")));

      assertTrue(failure.getMessage(), failure.getMessage().contains("resolutions.jsonl"));
      assertEquals(before.digest(), resolutions.report().digest());
      assertDurableStateRestored(workspace, seeded);
   }

   @Test
   public void importerRejectsLocalCentralNameMismatch() throws Exception {
      Path valid = export(ClarificationFixtures.zeroQuestions(), "mismatch-source.xlsx");
      Path patched = temp.newFile("local-name-mismatch.xlsx").toPath();
      patchLocalName(valid, patched, "xl/styles.xml", "xl/sty1es.xml");

      IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
         () -> new ClarificationXlsxImporter().read(patched));
      assertTrue(failure.getMessage(), failure.getMessage().contains("local header"));
   }

   @Test
   public void importerRejectsLocalCentralSizeMismatch() throws Exception {
      Path stored = temp.newFile("stored-source.xlsx").toPath();
      writeStoredZip(stored, List.of(
         entry("[Content_Types].xml", "<Types/>"),
         entry("xl/workbook.xml", "<workbook/>")));
      Path patched = temp.newFile("local-size-mismatch.xlsx").toPath();
      patchLocalUncompressedSize(stored, patched, "xl/workbook.xml", 999);

      assertThrows(IllegalArgumentException.class,
         () -> new ClarificationXlsxImporter().read(patched));
   }

   @Test
   public void importerRejectsDuplicateCentralDirectoryEntries() throws Exception {
      Path file = temp.newFile("duplicate-central.xlsx").toPath();
      writeArchive(file, List.of(
         entry("[Content_Types].xml", "<Types/>"),
         entry("[Content_Types].xml", "<Types/>"),
         entry("xl/workbook.xml", "<workbook/>")));

      IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
         () -> new ClarificationXlsxImporter().read(file));
      assertTrue(failure.getMessage(), failure.getMessage().toLowerCase(
         java.util.Locale.ROOT).contains("duplicate"));
   }

   @Test
   public void importerRejectsDangerousNormalizedPathAliases() throws Exception {
      for (String dangerous : List.of(
            "xl/./externalLinks/link.xml",
            "xl//externalLinks/link.xml")) {
         Path file = temp.newFile("alias-" + System.nanoTime() + ".xlsx").toPath();
         writeArchive(file, List.of(
            entry("[Content_Types].xml", "<Types/>"),
            entry("xl/workbook.xml", "<workbook/>"),
            entry(dangerous, "<externalLink/>")));
         IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
            () -> new ClarificationXlsxImporter().read(file));
         assertTrue(failure.getMessage(), failure.getMessage().contains("segment"));
      }
   }

   @Test
   public void noteOnlyProductInputIsRejectedAndNotesWithAnswersSurvive() throws Exception {
      Path noteOnly = workbook("产品核对问题表", "需求澄清摘要", QUESTION_HEADERS,
         List.<String[]>of(questionRow("Q001", "", "only a note")), false);
      IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
         () -> new ClarificationXlsxImporter().read(noteOnly));
      assertTrue(failure.getMessage(), failure.getMessage().contains("note"));

      Path answered = workbook("产品核对问题表", "需求澄清摘要", QUESTION_HEADERS,
         List.<String[]>of(questionRow("Q001", "answer", "important note")), false);
      ResolutionBatch batch = new ClarificationXlsxImporter().read(answered);
      assertEquals("important note", batch.resolution("Q001").note());

      ResolutionService resolutions = new ResolutionService(
         ClarificationReport.from(ClarificationFixtures.openP0()));
      ClarificationReport imported = resolutions.importAnswers(batch);
      assertEquals("answer", imported.question("Q001").productAnswer());
      assertEquals("important note", imported.question("Q001").note());
      assertEquals("answered", imported.question("Q001").resolutionStatus());
   }

   @Test
   public void derivedFileNamesBudgetUtf8BytesAndPreserveSafeAscii() throws Exception {
      Map<String, Object> raw = ClarificationFixtures.baseReport();
      cast(raw.get("report_meta")).put("requirement_name", "需求" + "测".repeat(200));
      ClarificationReport report = ClarificationReport.from(raw);
      Path dir = temp.newFolder("utf8-names").toPath().toRealPath();

      ArtifactRef first = new ClarificationXlsxExporter().write(report, dir);
      ArtifactRef second = new ClarificationXlsxExporter().write(report, dir);
      for (ArtifactRef ref : List.of(first, second)) {
         Path path = Path.of(ref.path());
         String fileName = path.getFileName().toString();
         assertTrue(fileName, fileName.getBytes(StandardCharsets.UTF_8).length <= 255);
         assertTrue(fileName, fileName.endsWith(".xlsx"));
         assertFalse(fileName, fileName.contains(".."));
         assertTrue(Files.isRegularFile(path));
      }
      assertNotEquals(first.path(), second.path());

      Map<String, Object> ascii = ClarificationFixtures.baseReport();
      cast(ascii.get("report_meta")).put("requirement_name", "order-service");
      ArtifactRef asciiRef = new ClarificationXlsxExporter().write(
         ClarificationReport.from(ascii), dir);
      assertEquals("需求澄清问题表_order-service.xlsx",
         Path.of(asciiRef.path()).getFileName().toString());
   }

   @Test
   public void styleAssertionsAggregateEveryPopulatedCell() throws IOException {
      Path file = temp.newFile("aggregate-styles.xlsx").toPath();
      XlsxSupport.Workbook workbook = new XlsxSupport.Workbook(List.of(
         new XlsxSupport.Sheet("样式", 0, List.of(
            new XlsxSupport.Row(List.of(
               new XlsxSupport.Cell("a", XlsxSupport.STYLE_WARNING),
               new XlsxSupport.Cell("b", XlsxSupport.STYLE_WRAP))),
            new XlsxSupport.Row(List.of(
               new XlsxSupport.Cell("a", XlsxSupport.STYLE_NORMAL),
               new XlsxSupport.Cell("b", XlsxSupport.STYLE_WRAP))),
            new XlsxSupport.Row(List.of(
               new XlsxSupport.Cell("a", XlsxSupport.STYLE_WARNING),
               new XlsxSupport.Cell("b", XlsxSupport.STYLE_WARNING)))),
            List.of(10.0, 10.0), null, List.of())));
      XlsxSupport.writeAtomic(file, XlsxSupport.write(workbook), ArtifactLimits.defaults());

      assertNull(XlsxAssert.rowFill(file, "样式", 1));
      assertTrue(XlsxAssert.rowWraps(file, "样式", 1));
      assertFalse(XlsxAssert.rowWraps(file, "样式", 2));
      assertEquals(XlsxSupport.WARNING_FILL, XlsxAssert.rowFill(file, "样式", 3));
   }

   private ClarificationReport reportWithQuestions() {
      Map<String, Object> report = ClarificationFixtures.baseReport();
      report.put("admission", ClarificationFixtures.admission(
         "不建议开测", false, true, "P0 未确认"));
      report.put("questions", new ArrayList<>(List.of(
         ClarificationFixtures.question("Q001", "主流程",
            "删除订单是否只有主管可以操作？", "订单管理", "P0", "⛔ BLOCKING", "", "",
            ClarificationFixtures.resolution("open", null, null)),
         ClarificationFixtures.question("Q002", "展示",
            "列表为空时展示什么？", "订单列表", "P1", "非阻断", "展示空状态", "",
            ClarificationFixtures.resolution("answered", null, "tester")))));
      return ClarificationReport.from(report);
   }

   private Path export(ClarificationReport report, String name) throws IOException {
      Path file = temp.newFile(name).toPath();
      new ClarificationXlsxExporter().write(report, file);
      return file;
   }

   private Path workbook(String questionSheet, String summarySheet, List<String> headers,
                         List<String[]> dataRows, boolean extraSheet) throws IOException {
      List<XlsxSupport.Row> questionRows = new ArrayList<>();
      questionRows.add(XlsxSupport.row(XlsxSupport.STYLE_TITLE, "产品核对问题表"));
      questionRows.add(XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE, "需求：订单管理"));
      questionRows.add(XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE, "填写说明"));
      questionRows.add(XlsxSupport.row(XlsxSupport.STYLE_HEADER,
         headers.toArray(String[]::new)));
      for (String[] values : dataRows) {
         questionRows.add(XlsxSupport.row(XlsxSupport.STYLE_WRAP, values));
      }
      List<XlsxSupport.Sheet> sheets = new ArrayList<>();
      sheets.add(new XlsxSupport.Sheet(questionSheet, 4, questionRows,
         List.of(12.0, 12.0, 50.0, 18.0, 10.0, 14.0, 40.0, 30.0),
         "A4:H" + Math.max(4, 4 + dataRows.size()), List.of()));
      sheets.add(new XlsxSupport.Sheet(summarySheet, 4, List.of(
         XlsxSupport.row(XlsxSupport.STYLE_TITLE, "需求澄清摘要"),
         XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE, "需求：订单管理"),
         XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE, "摘要"),
         XlsxSupport.row(XlsxSupport.STYLE_HEADER, "项目", "内容"),
         XlsxSupport.row(XlsxSupport.STYLE_WRAP, "开测准入", "可开测")),
         List.of(24.0, 60.0), "A4:B5", List.of()));
      if (extraSheet) {
         sheets.add(new XlsxSupport.Sheet("额外表", 0,
            List.of(XlsxSupport.row(XlsxSupport.STYLE_WRAP, "unexpected")),
            List.of(20.0), null, List.of()));
      }
      Path file = temp.newFile("import-" + System.nanoTime() + ".xlsx").toPath();
      XlsxSupport.writeAtomic(file, XlsxSupport.write(new XlsxSupport.Workbook(sheets)),
         ArtifactLimits.defaults());
      return file;
   }

   private static String[] questionRow(String id, String answer) {
      return questionRow(id, answer, "");
   }

   private static String[] questionRow(String id, String answer, String note) {
      return new String[]{id, "展示", "列表为空时展示什么？", "订单列表", "P1",
         "非阻断", answer, note};
   }

   private static Seeded seedDurableArtifacts(Workspace workspace) throws IOException {
      byte[] json = "seed-json\n".getBytes(StandardCharsets.UTF_8);
      byte[] markdown = "seed-markdown\n".getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic("clarification/clarification-report.json", json);
      workspace.replaceAtomic("clarification/clarification-report.md", markdown);
      Path log = workspace.resolve("clarification/resolutions.jsonl");
      Files.createDirectories(log);
      Files.writeString(log.resolve("sentinel.txt"), "audit-before\n",
         StandardCharsets.UTF_8);
      return new Seeded(json, markdown);
   }

   private static void assertDurableStateRestored(Workspace workspace, Seeded seeded)
      throws IOException {
      assertArrayEquals(seeded.json(), Files.readAllBytes(
         workspace.resolve("clarification/clarification-report.json")));
      assertArrayEquals(seeded.markdown(), Files.readAllBytes(
         workspace.resolve("clarification/clarification-report.md")));
      Path log = workspace.resolve("clarification/resolutions.jsonl");
      assertTrue(Files.isDirectory(log));
      assertEquals("audit-before\n", Files.readString(log.resolve("sentinel.txt"),
         StandardCharsets.UTF_8));
      try (Stream<Path> files = Files.list(workspace.resolve("clarification"))) {
         assertFalse(files.map(path -> path.getFileName().toString())
            .anyMatch(name -> name.startsWith(".") && name.endsWith(".tmp")));
      }
   }

   private static void patchLocalName(Path source, Path target, String from, String to)
      throws IOException {
      if (from.getBytes(StandardCharsets.UTF_8).length
            != to.getBytes(StandardCharsets.UTF_8).length) {
         throw new IllegalArgumentException("patched local names must have equal byte length");
      }
      byte[] bytes = Files.readAllBytes(source);
      byte[] fromBytes = from.getBytes(StandardCharsets.UTF_8);
      byte[] toBytes = to.getBytes(StandardCharsets.UTF_8);
      int index = indexOf(bytes, fromBytes);
      if (index < 0) {
         throw new IllegalArgumentException("local header name not found: " + from);
      }
      System.arraycopy(toBytes, 0, bytes, index, toBytes.length);
      Files.write(target, bytes);
   }

   private static void patchLocalUncompressedSize(Path source, Path target, String name,
                                                  int size) throws IOException {
      byte[] bytes = Files.readAllBytes(source);
      int nameIndex = indexOf(bytes, name.getBytes(StandardCharsets.UTF_8));
      int header = nameIndex - 30;
      if (nameIndex < 0 || header < 0 || intAt(bytes, header) != 0x04034b50) {
         throw new IllegalArgumentException("local header not found for " + name);
      }
      bytes[header + 22] = (byte) (size & 0xFF);
      bytes[header + 23] = (byte) ((size >>> 8) & 0xFF);
      bytes[header + 24] = (byte) ((size >>> 16) & 0xFF);
      bytes[header + 25] = (byte) ((size >>> 24) & 0xFF);
      Files.write(target, bytes);
   }

   private static int intAt(byte[] bytes, int offset) {
      return (bytes[offset] & 0xFF)
         | ((bytes[offset + 1] & 0xFF) << 8)
         | ((bytes[offset + 2] & 0xFF) << 16)
         | ((bytes[offset + 3] & 0xFF) << 24);
   }

   private static int indexOf(byte[] haystack, byte[] needle) {
      for (int index = 0; index <= haystack.length - needle.length; index++) {
         boolean match = true;
         for (int offset = 0; offset < needle.length; offset++) {
            if (haystack[index + offset] != needle[offset]) {
               match = false;
               break;
            }
         }
         if (match) {
            return index;
         }
      }
      return -1;
   }

   private static Map.Entry<String, byte[]> entry(String name, String content) {
      return Map.entry(name, content.getBytes(StandardCharsets.UTF_8));
   }

   private static void writeArchive(Path file, List<Map.Entry<String, byte[]>> entries)
      throws IOException {
      try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(file.toFile())) {
         for (Map.Entry<String, byte[]> entry : entries) {
            ZipArchiveEntry value = new ZipArchiveEntry(entry.getKey());
            zip.putArchiveEntry(value);
            zip.write(entry.getValue());
            zip.closeArchiveEntry();
         }
      }
   }

   private static void writeStoredZip(Path file, List<Map.Entry<String, byte[]>> entries)
      throws IOException {
      try (ZipArchiveOutputStream zip = new ZipArchiveOutputStream(file.toFile())) {
         for (Map.Entry<String, byte[]> entry : entries) {
            byte[] data = entry.getValue();
            CRC32 crc = new CRC32();
            crc.update(data);
            ZipArchiveEntry value = new ZipArchiveEntry(entry.getKey());
            value.setMethod(ZipEntry.STORED);
            value.setSize(data.length);
            value.setCompressedSize(data.length);
            value.setCrc(crc.getValue());
            zip.putArchiveEntry(value);
            zip.write(data);
            zip.closeArchiveEntry();
         }
      }
   }

   private record Seeded(byte[] json, byte[] markdown) {
   }

   private static ArtifactLimits limits(int maxFiles, long maxWorkbookBytes, int ratio) {
      return new ArtifactLimits(maxFiles,
         ArtifactLimits.DEFAULT_MAX_IMAGE_BYTES,
         ArtifactLimits.DEFAULT_MAX_IMAGE_PIXELS,
         maxWorkbookBytes,
         ratio,
         ArtifactLimits.DEFAULT_MAX_STAGE_OUTPUT_BYTES,
         ArtifactLimits.DEFAULT_MAX_ATTACHMENTS);
   }

   private static void writeZip(Path file, Map<String, byte[]> entries) throws IOException {
      try (ZipOutputStream zip = new ZipOutputStream(Files.newOutputStream(file))) {
         for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
            zip.putNextEntry(new ZipEntry(entry.getKey()));
            zip.write(entry.getValue());
            zip.closeEntry();
         }
      }
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> cast(Object value) {
      return (Map<String, Object>) value;
   }
}
