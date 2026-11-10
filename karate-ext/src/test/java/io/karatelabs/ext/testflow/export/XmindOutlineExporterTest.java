package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import io.karatelabs.ext.testflow.design.GroupedCases;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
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
   public void markdownIsUtf8AndUsesOnlyH1ToH4WithOneSpaceAndNoTabs() throws Exception {
      GroupedCases grouped = DesignFixtures.groupedOneCase();
      String markdown = new XmindOutlineExporter().render(grouped);

      assertArrayEquals(markdown.getBytes(StandardCharsets.UTF_8),
         new String(markdown.getBytes(StandardCharsets.UTF_8),
            StandardCharsets.UTF_8).getBytes(StandardCharsets.UTF_8));
      assertTrue(markdown.contains("订单"));
      assertTrue(markdown.endsWith("\n"));
      assertFalse(markdown.contains("\t"));

      String[] lines = markdown.split("\n", -1);
      boolean insideCase = false;
      for (int index = 0; index < lines.length; index++) {
         String line = lines[index];
         if (index == lines.length - 1 && line.isEmpty()) {
            continue;
         }
         assertFalse("no line may start with more than four heading marks", line.startsWith("#####"));
         if (line.startsWith("#")) {
            assertTrue(line, line.matches("^#{1,4} \\S.*$"));
            insideCase = line.startsWith("#### ");
            continue;
         }
         assertTrue("only case detail bullets are allowed: " + line, line.startsWith("- "));
         assertTrue("bullets must stay under a #### case node: " + line, insideCase);
      }
      assertEquals(1, countHeadings(markdown, 4));
      assertTrue(markdown.contains("1. 打开创建订单页面 2. 输入有效订单数据 3. 提交"));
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
      try (Stream<Path> files = Files.list(exportDir)) {
         assertFalse(files.map(path -> path.getFileName().toString())
            .anyMatch(name -> name.startsWith(".outline-") && name.endsWith(".tmp")));
      }
   }

   @Test
   public void explicitMarkdownTargetWritesExplicitFileAndSiblingOpml() throws Exception {
      Path markdown = exportDir.resolve("custom-outline.md");
      XmindOutlineExporter exporter = new XmindOutlineExporter();

      List<ArtifactRef> one = exporter.write(DesignFixtures.groupedOneCase(), markdown, false);
      assertEquals(1, one.size());
      assertEquals(markdown.toAbsolutePath().normalize(), Path.of(one.get(0).path()));
      assertTrue(Files.isRegularFile(markdown));

      List<ArtifactRef> two = exporter.write(DesignFixtures.groupedOneCase(), markdown, true);
      assertEquals(2, two.size());
      Path sibling = exportDir.resolve("custom-outline.opml");
      assertEquals(sibling.toAbsolutePath().normalize(), Path.of(two.get(1).path()));
      assertTrue(Files.isRegularFile(sibling));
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
