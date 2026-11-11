package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import io.karatelabs.ext.testflow.design.GroupedCases;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class XmindOutlineExporterTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path exportDir;

   @Before
   public void setUp() throws Exception {
      exportDir = temp.newFolder("exports").toPath().toRealPath();
   }

   @Test
   public void outlineUsesGroupingThenCaseAtH4WithDetailBullets() {
      String markdown = new XmindOutlineExporter().render(DesignFixtures.groupedOneCase());
      assertTrue(markdown.contains("# Shop 测试用例\n## 订单\n### 创建订单\n#### TC-001｜创建成功"));
      assertTrue(markdown.contains("\n- 步骤："));
      assertTrue(markdown.contains("\n- 预期："));
      assertFalse(markdown.contains("\t"));
   }

   @Test
   public void opmlIsOnlyWrittenWhenExplicitlyRequested() throws Exception {
      assertEquals(1, new XmindOutlineExporter().write(
         DesignFixtures.groupedOneCase(), exportDir, false).size());
      assertEquals(2, new XmindOutlineExporter().write(
         DesignFixtures.groupedOneCase(), exportDir, true).size());

      try (Stream<Path> files = Files.list(exportDir)) {
         List<String> names = files.map(path -> path.getFileName().toString()).sorted().toList();
         assertEquals(List.of("xmind-outline-1.md", "xmind-outline.md",
            "xmind-outline.opml"), names);
      }
   }

   @Test
   public void writtenMarkdownAndOpmlAreRealUtf8WithExactChineseContent() throws Exception {
      List<ArtifactRef> refs = new XmindOutlineExporter().write(
         DesignFixtures.groupedOneCase(), exportDir, true);
      byte[] markdownBytes = Files.readAllBytes(Path.of(refs.get(0).path()));
      String markdown = new String(markdownBytes, StandardCharsets.UTF_8);
      assertArrayEquals(markdown.getBytes(StandardCharsets.UTF_8), markdownBytes);
      assertUtf8Sequence(markdownBytes, "订单");
      assertTrue(markdown.startsWith(
         "# Shop 测试用例\n## 订单\n### 创建订单\n#### TC-001｜创建成功\n"));
      assertTrue(markdown.contains("- 步骤：1. 打开创建订单页面 2. 输入有效订单数据 3. 提交"));
      assertTrue(markdown.contains("- 预期：1. 返回可观察的订单创建成功结果 2. 订单可在列表中查询"));
      assertTrue(markdown.endsWith("\n"));
      assertFalse(markdown.contains("\t"));

      String[] lines = markdown.split("\n", -1);
      boolean insideCase = false;
      for (int index = 0; index < lines.length; index++) {
         String line = lines[index];
         if (index == lines.length - 1 && line.isEmpty()) {
            continue;
         }
         assertFalse("no line may start with more than four heading marks",
            line.startsWith("#####"));
         if (line.startsWith("#")) {
            assertTrue(line, line.matches("^#{1,4} \\S.*$"));
            insideCase = line.startsWith("#### ");
            continue;
         }
         assertTrue("only case detail bullets are allowed: " + line, line.startsWith("- "));
         assertTrue("bullets must stay under a #### case node: " + line, insideCase);
      }
      assertEquals(1, countHeadings(markdown, 4));

      byte[] opmlBytes = Files.readAllBytes(Path.of(refs.get(1).path()));
      String opml = new String(opmlBytes, StandardCharsets.UTF_8);
      assertArrayEquals(opml.getBytes(StandardCharsets.UTF_8), opmlBytes);
      assertUtf8Sequence(opmlBytes, "创建订单");
      assertTrue(opml.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"));
      assertTrue(opml.contains("<title>Shop 测试用例</title>"));
      assertTrue(opml.contains("text=\"订单\""));
      assertTrue(opml.contains("text=\"创建订单\""));
      assertTrue(opml.contains("TC-001｜创建成功"));
   }

   @Test
   public void caseIdTraceabilityAndTotalsArePreservedDeterministically() throws Exception {
      GroupedCases grouped = DesignFixtures.groupedOneCase();
      XmindOutlineExporter exporter = new XmindOutlineExporter();

      String markdown = exporter.render(grouped);
      assertTrue(markdown.contains("#### TC-001｜创建成功"));
      assertTrue(markdown.contains("- 优先级：P1"));
      assertTrue(markdown.contains("- 执行结果：未执行"));
      assertTrue(markdown.contains("- 需求：REQ-001/criterion-1"));
      assertTrue(markdown.contains("- 测试点：TP-001"));
      assertTrue(markdown.contains("docs/prd.md"));
      assertTrue(markdown.contains("9.3 创建订单"));
      assertTrue(markdown.contains("CHG-001"));
      assertEquals(markdown, exporter.render(grouped));
      assertEquals(1, grouped.uniqueFormalCount());
      assertEquals(0, grouped.uniqueCandidateCount());
      assertEquals(1, grouped.cases().size());

      Path first = temp.newFolder("first").toPath();
      Path second = temp.newFolder("second").toPath();
      ArtifactRef firstRef = exporter.write(grouped, first, true).get(0);
      ArtifactRef secondRef = exporter.write(grouped, second, true).get(0);
      byte[] firstBytes = Files.readAllBytes(Path.of(firstRef.path()));
      byte[] secondBytes = Files.readAllBytes(Path.of(secondRef.path()));
      assertArrayEquals(firstBytes, secondBytes);
      assertEquals(Sha256.a(firstBytes), firstRef.sha256());
      assertEquals(firstBytes.length, firstRef.size());
   }

   @Test
   public void modulePathGrammarIsLosslessAtRenderAndWrite() throws Exception {
      assertHierarchy(DesignFixtures.groupedOneSegmentModule(),
         "# 产品 测试用例\n## 订单\n### 功能\n#### TC-101｜创建成功", "one-segment");
      assertHierarchy(DesignFixtures.groupedTwoSegmentModule(),
         "# 产品 测试用例\n## 订单\n### 创建订单\n#### TC-201｜创建成功", "two-segment");
      assertHierarchy(DesignFixtures.groupedOneCase(),
         "# Shop 测试用例\n## 订单\n### 创建订单\n#### TC-001｜创建成功", "three-segment");
      assertHierarchy(DesignFixtures.groupedFourSegmentModule(),
         "# Shop 测试用例\n## 订单\n### 创建订单/成功\n#### TC-401｜提交成功",
         "four-segment");
   }

   @Test
   public void heterogeneousProductRootsFailClosedAtEveryEntryPoint() throws Exception {
      for (GroupedCases grouped : List.of(
            DesignFixtures.groupedHeterogeneousProducts(),
            DesignFixtures.groupedExplicitAndDefaultProduct())) {
         XmindOutlineExporter exporter = new XmindOutlineExporter();
         IllegalArgumentException renderFailure = assertThrows(
            IllegalArgumentException.class, () -> exporter.render(grouped));
         assertTrue(renderFailure.getMessage(),
            renderFailure.getMessage().contains("product"));

         Path directory = temp.newFolder().toPath().toRealPath();
         assertThrows(IllegalArgumentException.class,
            () -> exporter.write(grouped, directory, true));
         assertOutputsAbsent(directory);

         Path explicit = temp.newFolder().toPath().toRealPath()
            .resolve("product-failure.md");
         assertThrows(IllegalArgumentException.class,
            () -> exporter.write(grouped, explicit, false));
         assertFalse(Files.exists(explicit));
         assertNoTemps(explicit.getParent());
      }
   }

   @Test
   public void completeAutomationAssessmentSurvivesMarkdownAndOpml() throws Exception {
      GroupedCases grouped = DesignFixtures.groupedOneCase();
      String markdown = new XmindOutlineExporter().render(grouped);
      for (String value : List.of("automation.candidate：no", "automation.layer：none",
         "automation.status：not_implemented",
         "automation.reason：manual exploratory coverage is preferable",
         "automation.script_ref：", "automation.evidence_ref：")) {
         assertTrue("markdown must retain " + value, markdown.contains("- " + value));
      }

      List<ArtifactRef> refs = new XmindOutlineExporter().write(grouped, exportDir, true);
      Document document = parse(Path.of(refs.get(1).path()));
      List<String> texts = texts(document.getDocumentElement(), "outline");
      for (String value : List.of("automation.candidate：no", "automation.layer：none",
         "automation.status：not_implemented",
         "automation.reason：manual exploratory coverage is preferable",
         "automation.script_ref：", "automation.evidence_ref：")) {
         assertTrue(texts.toString(), texts.contains(value));
      }
   }

   @Test
   public void candidateAdmissionOverridesClassificationAndClaimedVerifiedReferences() throws Exception {
      assertAdmission(CanonicalCase.CANDIDATE, "unclassified",
         automation("yes", "api", "verified"), "候选隔离");
   }

   @Test
   public void unclassifiedAdmissionPrecedesAutomationAssessment() throws Exception {
      assertAdmission(CanonicalCase.FORMAL, "unclassified",
         automation("unassessed", "none", "not_implemented"), "待分类");
      assertAdmission(CanonicalCase.FORMAL, "unclassified",
         automation("no", "none", "verified"), "待分类");
   }

   @Test
   public void assessmentAndExclusionPrecedeClaimedImplementation() throws Exception {
      assertAdmission(CanonicalCase.FORMAL, "api", Map.of(), "待评估");
      assertAdmission(CanonicalCase.FORMAL, "api",
         automation("unassessed", "none", "verified"), "待评估");
      assertAdmission(CanonicalCase.FORMAL, "api",
         automation("no", "none", "verified"), "不纳入自动化");
      assertAdmission(CanonicalCase.FORMAL, "api",
         automation("blocked", "api", "verified"), "自动化受阻");
   }

   @Test
   public void applicableUnimplementedCaseNeedsLayerBeforeImplementationDisplay() throws Exception {
      assertAdmission(CanonicalCase.FORMAL, "api",
         automation("yes", "api", "not_implemented"), "待实现");
      Map<String, Object> missingLayer = automation("yes", "api", "not_implemented");
      missingLayer.remove("layer");
      assertAdmission(CanonicalCase.FORMAL, "api", missingLayer, "待评估");
      assertAdmission(CanonicalCase.FORMAL, "api",
         automation("yes", "none", "not_implemented"), "待评估");
   }

   @Test
   public void designMetadataAndNonexistentReferencesNeverConferExecutionEvidence() throws Exception {
      for (String status : List.of("implemented", "verified")) {
         assertAdmission(CanonicalCase.FORMAL, "api",
            automation("yes", "api", status), "已实现待验证");
      }
   }

   private static Map<String, Object> automation(String candidate, String layer, String status) {
      return new LinkedHashMap<>(Map.of("candidate", candidate, "layer", layer,
         "status", status, "reason", "fixture declaration only",
         "script_ref", "nonexistent-script.feature", "evidence_ref", "nonexistent-run.json"));
   }

   private void assertAdmission(String caseSet, String kind, Map<String, Object> automation,
                                String expected) throws Exception {
      CanonicalCase base = DesignFixtures.groupedOneCase().cases().get(0);
      Map<String, Object> metadata = new LinkedHashMap<>(base.metadata());
      metadata.put("caseType", kind);
      metadata.put("automation", automation);
      CanonicalCase value = new CanonicalCase(base.caseId(), base.module(), base.title(),
         base.preconditions(), base.steps(), base.expectedResult(), base.priority(),
         base.executionResult(), caseSet,
         CanonicalCase.CANDIDATE.equals(caseSet) ? "fixture-only gap" : null, metadata);
      // Exercise the display seam directly, including absent metadata that canonical intake rejects.
      // This does not grant those incomplete declarations admission through the canonical validator.
      GroupedCases grouped = new GroupedCases(List.of(value), List.of(), List.of());
      String detail = "自动化准入：" + expected;
      String markdown = new XmindOutlineExporter().render(grouped);
      assertTrue(markdown, markdown.contains("- " + detail + "\n"));
      assertFalse(markdown, markdown.contains("具备执行证据"));

      List<ArtifactRef> maps = new MindMapExporter().write(grouped, temp.newFolder().toPath());
      var archive = new SecureArchiveReader().read(Path.of(maps.get(0).path()), ArtifactLimits.defaults());
      String xmind = new String(archive.entry("content.json"), StandardCharsets.UTF_8);
      assertTrue(xmind, xmind.contains(detail));
      String freeMind = Files.readString(Path.of(maps.get(1).path()));
      String html = Files.readString(Path.of(maps.get(2).path()));
      assertTrue(freeMind, freeMind.contains(detail));
      assertTrue(html, html.contains(detail));
      assertFalse(xmind, xmind.contains("具备执行证据"));
      assertFalse(freeMind, freeMind.contains("具备执行证据"));
      assertFalse(html, html.contains("具备执行证据"));
      for (var entry : automation.entrySet()) {
         String raw = "automation." + entry.getKey() + "：" + entry.getValue();
         assertTrue(markdown, markdown.contains(raw));
         assertTrue(xmind, xmind.contains(raw));
         assertTrue(freeMind, freeMind.contains(raw));
         assertTrue(html, html.contains(raw));
      }
      assertEquals(automation, value.metadataMap("automation"));
      assertEquals(value, grouped.cases().get(0));
      assertEquals(CanonicalCase.FORMAL.equals(caseSet) ? 1 : 0, grouped.uniqueFormalCount());
      assertEquals(CanonicalCase.CANDIDATE.equals(caseSet) ? 1 : 0, grouped.uniqueCandidateCount());
      Path workbook = Path.of(new TestCaseXlsxExporter().write(grouped,
         temp.newFolder().toPath()).path());
      assertEquals(List.of("用例 ID", "所属模块", "用例标题", "前置条件", "测试步骤",
         "预期结果", "优先级", "执行结果"), XlsxAssert.headerRow(workbook, "正式用例", 4));
   }

   @Test
   public void duplicateTitlesAndDuplicateIdsAreNeverCollapsed() {
      String duplicateTitles = new XmindOutlineExporter()
         .render(DesignFixtures.groupedDuplicateTitles());
      assertEquals(2, countHeadings(duplicateTitles, 4));
      assertTrue(duplicateTitles.contains("#### TC-D1｜创建成功"));
      assertTrue(duplicateTitles.contains("#### TC-D2｜创建成功"));

      String duplicateIds = new XmindOutlineExporter()
         .render(DesignFixtures.groupedDuplicateIds());
      assertEquals(2, countHeadings(duplicateIds, 4));
      assertEquals(2, occurrences(duplicateIds, "#### TC-DUP｜"));
      assertTrue(duplicateIds.contains("#### TC-DUP｜创建成功"));
      assertTrue(duplicateIds.contains("#### TC-DUP｜创建失败"));
   }

   @Test
   public void explicitTargetSymlinkIsRefusedWithoutTouchingTheRealFile() throws Exception {
      Path real = exportDir.resolve("real-outline.md");
      Files.writeString(real, "real-bytes", StandardCharsets.UTF_8);
      Path link = exportDir.resolve("linked-outline.md");
      Files.createSymbolicLink(link, real.getFileName());

      assertThrows(IllegalArgumentException.class,
         () -> new XmindOutlineExporter().write(
            DesignFixtures.groupedOneCase(), link, true));
      assertEquals("real-bytes", Files.readString(real, StandardCharsets.UTF_8));
      assertTrue(Files.isSymbolicLink(link));
      assertNoTemps(exportDir);
   }

   @Test
   public void laterPreflightFailurePublishesNothing() throws Exception {
      GroupedCases grouped = DesignFixtures.groupedOneCase();
      Path sizeDir = temp.newFolder().toPath().toRealPath();
      List<ArtifactRef> baseline = new XmindOutlineExporter().write(grouped, sizeDir, true);
      long markdownSize = baseline.get(0).size();
      long opmlSize = baseline.get(1).size();
      assertTrue("fixture must make OPML the later failing artifact",
         markdownSize < opmlSize);

      Path target = temp.newFolder().toPath().toRealPath();
      XmindOutlineExporter exporter = new XmindOutlineExporter(limits(markdownSize));
      assertThrows(IllegalArgumentException.class,
         () -> exporter.write(grouped, target, true));
      assertOutputsAbsent(target);
      assertNoTemps(target);
   }

   @Test
   public void directoryPublicationFailureRemovesNewlyCreatedMarkdown() throws Exception {
      GroupedCases grouped = DesignFixtures.groupedOneCase();
      Path target = temp.newFolder("directory-publication-failure").toPath().toRealPath();
      exhaustDedup(target, "xmind-outline.opml");

      IllegalStateException failure = assertThrows(IllegalStateException.class,
         () -> new XmindOutlineExporter().write(grouped, target, true));
      assertTrue(failure.getMessage(),
         failure.getMessage().contains("could not find a free artifact name"));
      assertFalse("earlier Markdown publication must be rolled back",
         Files.exists(target.resolve("xmind-outline.md")));
      assertTrue("the pre-existing collision is preserved",
         Files.isRegularFile(target.resolve("xmind-outline.opml")));
      assertNoTemps(target);
   }

   @Test
   public void explicitMarkdownReplacementRollsBackAfterLaterPublicationFailure()
      throws Exception {
      GroupedCases grouped = DesignFixtures.groupedOneCase();
      Path markdown = exportDir.resolve("rollback-outline.md");
      Files.writeString(markdown, "previous-markdown-bytes", StandardCharsets.UTF_8);
      exhaustDedup(exportDir, "rollback-outline.opml");

      IllegalStateException failure = assertThrows(IllegalStateException.class,
         () -> new XmindOutlineExporter().write(grouped, markdown, true));
      assertTrue(failure.getMessage(),
         failure.getMessage().contains("could not find a free artifact name"));
      assertEquals("previous-markdown-bytes",
         Files.readString(markdown, StandardCharsets.UTF_8));
      assertTrue(Files.isRegularFile(exportDir.resolve("rollback-outline.opml")));
      assertNoTemps(exportDir);

      Files.delete(markdown);
      assertThrows(IllegalStateException.class,
         () -> new XmindOutlineExporter().write(grouped, markdown, true));
      assertFalse("a newly created explicit target must be removed on rollback",
         Files.exists(markdown));
      assertNoTemps(exportDir);
   }

   @Test
   public void candidateStatusAndGapSurviveOpml() throws Exception {
      List<ArtifactRef> refs = new XmindOutlineExporter().write(
         DesignFixtures.groupedOneCaseWithCandidateGap(), exportDir, true);
      Document document = parse(Path.of(refs.get(1).path()));
      List<String> texts = texts(document.getDocumentElement(), "outline");
      assertTrue(texts.toString(), texts.contains("用例集：候选（未批准）"));
      assertTrue(texts.toString(),
         texts.contains("缺口：等待产品确认金额阈值与错误提示"));
      assertTrue(texts.toString(), texts.contains("TC-C-001｜金额阈值未知"));
   }

   @Test
   public void candidateGapsStayVisibleAndCandidatesAreNotPresentedAsFormal() {
      GroupedCases grouped = DesignFixtures.groupedOneCaseWithCandidateGap();
      String markdown = new XmindOutlineExporter().render(grouped);

      assertEquals(1, grouped.uniqueFormalCount());
      assertEquals(1, grouped.uniqueCandidateCount());
      assertEquals(2, grouped.cases().size());
      assertEquals(2, countHeadings(markdown, 4));
      assertTrue(markdown.contains("#### TC-001｜创建成功"));
      assertTrue(markdown.contains("#### TC-C-001｜金额阈值未知"));
      assertTrue(markdown.contains("- 用例集：正式"));
      assertTrue(markdown.contains("- 用例集：候选（未批准）"));
      assertTrue(markdown.contains("- 缺口：等待产品确认金额阈值与错误提示"));
      assertEquals(1, occurrences(markdown, "候选（未批准）"));
      assertEquals(1, grouped.uniqueFormalCount());
      assertEquals(1, grouped.uniqueCandidateCount());
   }

   @Test
   public void analysisRowsNeverBecomeCasesInTheOutline() {
      GroupedCases grouped = DesignFixtures.groupedAnalysisOnly();
      String markdown = new XmindOutlineExporter().render(grouped);

      assertEquals(0, grouped.cases().size());
      assertEquals(1, grouped.analysis().size());
      assertEquals(0, countHeadings(markdown, 4));
      assertFalse(markdown.contains("只有分析行"));
      assertTrue(markdown.contains("# 产品 测试用例\n"));
   }

   @Test
   public void untrustedTextCannotInjectHeadingsTabsOrExtraHierarchy() {
      GroupedCases grouped = DesignFixtures.groupedOneCaseWithUntrustedText();
      String markdown = new XmindOutlineExporter().render(grouped);

      assertFalse(markdown.contains("\t"));
      assertEquals(1, countHeadings(markdown, 4));
      assertEquals(1, countHeadings(markdown, 1));
      assertEquals(1, countHeadings(markdown, 2));
      assertEquals(1, countHeadings(markdown, 3));
      assertTrue(markdown.contains(
         "#### TC-002｜注入<script>alert('x')</script> & <b>粗体</b>"));
      // A newline in a case field is normalized to a single line, never a new heading or bullet.
      for (String line : markdown.split("\n")) {
         if (!line.isEmpty() && !line.startsWith("#")) {
            assertTrue(line, line.startsWith("- "));
         }
      }
      assertEquals(markdown, new XmindOutlineExporter().render(grouped));
   }

   @Test
   public void opmlIsWellFormedAndKeepsTheSameHierarchy() throws Exception {
      List<ArtifactRef> refs = new XmindOutlineExporter().write(
         DesignFixtures.groupedOneCase(), exportDir, true);
      Path opml = Path.of(refs.get(1).path());
      String raw = Files.readString(opml, StandardCharsets.UTF_8);
      assertTrue(raw.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"));
      assertTrue(raw.contains("<opml version=\"2.0\">"));

      Document document = parse(opml);
      assertEquals("opml", document.getDocumentElement().getTagName());
      Element body = firstElement(document.getDocumentElement(), "body");
      Element root = firstElement(body, "outline");
      assertEquals("Shop 测试用例", root.getAttribute("text"));
      Element module = firstElement(root, "outline");
      assertEquals("订单", module.getAttribute("text"));
      Element group = firstElement(module, "outline");
      assertEquals("创建订单", group.getAttribute("text"));
      Element scenario = firstElement(group, "outline");
      assertEquals("TC-001｜创建成功", scenario.getAttribute("text"));
      List<String> details = texts(scenario, "outline");
      assertTrue(details.toString(), details.contains("用例集：正式"));
      assertTrue(details.toString(), details.stream().anyMatch(text -> text.startsWith("步骤：")));
      assertTrue(details.toString(), details.stream().anyMatch(text -> text.startsWith("预期：")));
      assertTrue(details.toString(), details.stream().anyMatch(text -> text.contains("TP-001")));
   }

   @Test
   public void opmlEscapesUntrustedCaseTextIntoWellFormedXml() throws Exception {
      List<ArtifactRef> refs = new XmindOutlineExporter().write(
         DesignFixtures.groupedOneCaseWithUntrustedText(), exportDir, true);
      Path opml = Path.of(refs.get(1).path());
      String raw = Files.readString(opml, StandardCharsets.UTF_8);
      assertFalse(raw.contains("<script>"));
      assertFalse(raw.contains("<img src=x"));
      assertTrue(raw.contains("&lt;script&gt;"));
      assertTrue(raw.contains("&amp;"));

      Document document = parse(opml);
      List<String> all = texts(document.getDocumentElement(), "outline");
      assertTrue(all.toString(), all.contains(
         "TC-002｜注入<script>alert('x')</script> & <b>粗体</b>"));
      assertTrue(all.toString(), all.stream().anyMatch(
         text -> text.startsWith("步骤：") && text.contains("</outline><script>evil()</script>")));
   }

   @Test
   public void exportUsesSafeDeduplicatedNamesAndNeverOverwrites() throws Exception {
      Path markdown = exportDir.resolve("xmind-outline.md");
      Path opml = exportDir.resolve("xmind-outline.opml");
      Files.writeString(markdown, "keep-md", StandardCharsets.UTF_8);
      Files.writeString(opml, "keep-opml", StandardCharsets.UTF_8);

      List<ArtifactRef> refs = new XmindOutlineExporter().write(
         DesignFixtures.groupedOneCase(), exportDir, true);

      assertEquals("xmind-outline-1.md",
         Path.of(refs.get(0).path()).getFileName().toString());
      assertEquals("xmind-outline-1.opml",
         Path.of(refs.get(1).path()).getFileName().toString());
      assertEquals("keep-md", Files.readString(markdown, StandardCharsets.UTF_8));
      assertEquals("keep-opml", Files.readString(opml, StandardCharsets.UTF_8));
      assertNotEquals(markdown, Path.of(refs.get(0).path()));
      assertNoTemps(exportDir);
   }

   @Test
   public void explicitMarkdownTargetWritesExplicitFileAndSiblingOpml() throws Exception {
      Path markdown = exportDir.resolve("custom-outline.md");
      XmindOutlineExporter exporter = new XmindOutlineExporter();

      List<ArtifactRef> one = exporter.write(DesignFixtures.groupedOneCase(), markdown, false);
      assertEquals(1, one.size());
      assertEquals(markdown.toRealPath(), Path.of(one.get(0).path()).toRealPath());
      assertTrue(Files.isRegularFile(markdown));

      List<ArtifactRef> two = exporter.write(DesignFixtures.groupedOneCase(), markdown, true);
      assertEquals(2, two.size());
      Path sibling = exportDir.resolve("custom-outline.opml");
      assertEquals(sibling.toRealPath(), Path.of(two.get(1).path()).toRealPath());
      assertTrue(Files.isRegularFile(sibling));
   }

   private void assertHierarchy(GroupedCases grouped, String expected, String directoryName)
      throws Exception {
      XmindOutlineExporter exporter = new XmindOutlineExporter();
      String markdown = exporter.render(grouped);
      assertTrue(markdown, markdown.startsWith(expected));
      Path directory = temp.newFolder(directoryName).toPath();
      ArtifactRef ref = exporter.write(grouped, directory, false).get(0);
      assertTrue(Files.readString(Path.of(ref.path()), StandardCharsets.UTF_8)
         .startsWith(expected));
   }

   private static ArtifactLimits limits(long maxStageOutputBytes) {
      return new ArtifactLimits(
         ArtifactLimits.DEFAULT_MAX_FILES,
         ArtifactLimits.DEFAULT_MAX_IMAGE_BYTES,
         ArtifactLimits.DEFAULT_MAX_IMAGE_PIXELS,
         ArtifactLimits.DEFAULT_MAX_WORKBOOK_BYTES,
         ArtifactLimits.DEFAULT_MAX_ARCHIVE_EXPANSION_RATIO,
         maxStageOutputBytes,
         ArtifactLimits.DEFAULT_MAX_ATTACHMENTS);
   }

   private static void assertOutputsAbsent(Path directory) throws IOException {
      try (Stream<Path> files = Files.list(directory)) {
         assertEquals("publication must not leave any output", 0, files.count());
      }
   }

   private static void assertNoTemps(Path directory) throws IOException {
      try (Stream<Path> files = Files.list(directory)) {
         assertFalse(files.map(path -> path.getFileName().toString())
            .anyMatch(name -> name.startsWith(".artifact-") && name.endsWith(".tmp")));
      }
   }

   private static void exhaustDedup(Path directory, String fileName) throws IOException {
      int dot = fileName.lastIndexOf('.');
      String stem = dot > 0 ? fileName.substring(0, dot) : fileName;
      String extension = dot > 0 ? fileName.substring(dot) : "";
      Files.createFile(directory.resolve(fileName));
      for (int attempt = 1; attempt < 10_000; attempt++) {
         Files.createFile(directory.resolve(stem + "-" + attempt + extension));
      }
   }

   private static void assertUtf8Sequence(byte[] bytes, String text) {
      byte[] expected = text.getBytes(StandardCharsets.UTF_8);
      boolean found = false;
      for (int index = 0; index <= bytes.length - expected.length; index++) {
         boolean match = true;
         for (int offset = 0; offset < expected.length; offset++) {
            if (bytes[index + offset] != expected[offset]) {
               match = false;
               break;
            }
         }
         if (match) {
            found = true;
            break;
         }
      }
      assertTrue("written bytes must contain the UTF-8 sequence for " + text, found);
   }

   private static int countHeadings(String markdown, int level) {
      String prefix = "#".repeat(level) + " ";
      int count = 0;
      for (String line : markdown.split("\n")) {
         if (line.startsWith(prefix) && !line.startsWith(prefix + "#")) {
            count++;
         }
      }
      return count;
   }

   private static int occurrences(String text, String needle) {
      int count = 0;
      int index = 0;
      while ((index = text.indexOf(needle, index)) >= 0) {
         count++;
         index += needle.length();
      }
      return count;
   }

   private static Document parse(Path path) throws Exception {
      DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
      factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
      factory.setXIncludeAware(false);
      factory.setExpandEntityReferences(false);
      return factory.newDocumentBuilder().parse(path.toFile());
   }

   private static Element firstElement(Element parent, String tag) {
      List<Element> elements = elements(parent, tag);
      assertFalse("expected a " + tag + " under " + parent.getTagName(), elements.isEmpty());
      return elements.get(0);
   }

   private static List<Element> elements(Element parent, String tag) {
      List<Element> result = new ArrayList<>();
      NodeList children = parent.getChildNodes();
      for (int index = 0; index < children.getLength(); index++) {
         Node child = children.item(index);
         if (child instanceof Element element && tag.equals(element.getTagName())) {
            result.add(element);
         }
      }
      return result;
   }

   private static List<String> texts(Element parent, String tag) {
      List<String> result = new ArrayList<>();
      NodeList nodes = parent.getElementsByTagName(tag);
      for (int index = 0; index < nodes.getLength(); index++) {
         result.add(((Element) nodes.item(index)).getAttribute("text"));
      }
      return result;
   }
}
