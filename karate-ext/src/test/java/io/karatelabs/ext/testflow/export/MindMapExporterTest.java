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
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class MindMapExporterTest {

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path exportDir;

   @Before
   public void setUp() throws Exception {
      exportDir = temp.newFolder("mindmaps").toPath().toRealPath();
   }

   @Test
   public void writesXmindFreeMindAndOfflineHtmlFromTheSameCases() throws Exception {
      GroupedCases grouped = DesignFixtures.groupedOneCase();
      List<ArtifactRef> refs = new MindMapExporter().write(grouped, exportDir);

      assertEquals(3, refs.size());
      assertEquals("mindmap.xmind", Path.of(refs.get(0).path()).getFileName().toString());
      assertEquals("mindmap.mm", Path.of(refs.get(1).path()).getFileName().toString());
      assertEquals("mindmap.html", Path.of(refs.get(2).path()).getFileName().toString());
      for (ArtifactRef ref : refs) {
         Path file = Path.of(ref.path());
         assertTrue(Files.isRegularFile(file));
         byte[] bytes = Files.readAllBytes(file);
         assertEquals(Sha256.a(bytes), ref.sha256());
         assertEquals(bytes.length, ref.size());
      }
      assertEquals(1, grouped.uniqueFormalCount());
      assertEquals(0, grouped.uniqueCandidateCount());
   }

   @Test
   public void xmindIsAValidZipWithCorrectCrcAndDeterministicStableIds() throws Exception {
      GroupedCases grouped = DesignFixtures.groupedOneCase();
      Path firstDir = temp.newFolder("xmind-a").toPath();
      Path secondDir = temp.newFolder("xmind-b").toPath();
      MindMapExporter exporter = new MindMapExporter();

      Path first = Path.of(exporter.write(grouped, firstDir).get(0).path());
      Path second = Path.of(exporter.write(grouped, secondDir).get(0).path());

      Map<String, byte[]> entries = zipEntries(first);
      assertEquals(List.of("content.json", "metadata.json", "manifest.json"),
         List.copyOf(entries.keySet()));
      for (Map.Entry<String, byte[]> entry : entries.entrySet()) {
         assertTrue(entry.getKey(), entry.getValue().length > 0);
      }
      assertArrayEquals(Files.readAllBytes(first), Files.readAllBytes(second));

      JsonNode content = MAPPER.readTree(entries.get("content.json"));
      assertTrue(content.isArray());
      assertEquals(1, content.size());
      JsonNode sheet = content.get(0);
      assertEquals("Shop 测试用例", sheet.get("title").asText());
      assertTrue(sheet.get("id").asText().startsWith("sheet-"));
      JsonNode root = sheet.get("rootTopic");
      assertEquals("Shop 测试用例", root.get("title").asText());
      assertTrue(root.get("id").asText().matches("topic-[0-9a-f]{32}"));
      JsonNode module = attached(root).get(0);
      assertEquals("订单", module.get("title").asText());
      JsonNode group = attached(module).get(0);
      assertEquals("创建订单", group.get("title").asText());
      JsonNode scenario = attached(group).get(0);
      assertEquals("TC-001｜创建成功", scenario.get("title").asText());
      List<String> details = titles(attached(scenario));
      assertTrue(details.toString(), details.contains("用例集：正式"));
      assertTrue(details.toString(), details.stream().anyMatch(text -> text.startsWith("步骤：")));
      assertTrue(details.toString(), details.stream().anyMatch(text -> text.startsWith("预期：")));
      assertTrue(details.toString(), details.stream().anyMatch(text -> text.contains("TP-001")));

      JsonNode metadata = MAPPER.readTree(entries.get("metadata.json"));
      assertEquals(sheet.get("id").asText(), metadata.get("activeSheetId").asText());
      JsonNode manifest = MAPPER.readTree(entries.get("manifest.json"));
      assertTrue(manifest.get("file-entries").has("content.json"));
      assertTrue(manifest.get("file-entries").has("metadata.json"));
      assertTrue(manifest.get("file-entries").has("manifest.json"));
   }

   @Test
   public void freeMindIsWellFormedXmlWithTheSameHierarchy() throws Exception {
      List<ArtifactRef> refs = new MindMapExporter().write(
         DesignFixtures.groupedOneCase(), exportDir);
      Path freeMind = Path.of(refs.get(1).path());
      String raw = Files.readString(freeMind, StandardCharsets.UTF_8);
      assertTrue(raw.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>"));
      assertTrue(raw.contains("<map version=\"1.0.1\">"));

      Document document = parse(freeMind);
      Element map = document.getDocumentElement();
      assertEquals("map", map.getTagName());
      Element root = firstChildElement(map, "node");
      assertEquals("Shop 测试用例", root.getAttribute("TEXT"));
      Element module = firstChildElement(root, "node");
      assertEquals("订单", module.getAttribute("TEXT"));
      Element group = firstChildElement(module, "node");
      assertEquals("创建订单", group.getAttribute("TEXT"));
      Element scenario = firstChildElement(group, "node");
      assertEquals("TC-001｜创建成功", scenario.getAttribute("TEXT"));
      List<String> details = childTexts(scenario);
      assertTrue(details.toString(), details.contains("用例集：正式"));
      assertTrue(details.toString(), details.stream().anyMatch(text -> text.startsWith("步骤：")));
      assertTrue(details.toString(), details.stream().anyMatch(text -> text.contains("TP-001")));
   }

   @Test
   public void offlineHtmlIsSelfContainedAndEscapesUntrustedCaseText() throws Exception {
      List<ArtifactRef> refs = new MindMapExporter().write(
         DesignFixtures.groupedOneCaseWithUntrustedText(), exportDir);
      Path htmlFile = Path.of(refs.get(2).path());
      String html = Files.readString(htmlFile, StandardCharsets.UTF_8);

      assertTrue(html.startsWith("<!DOCTYPE html>"));
      assertTrue(html.contains("<style>"));
      assertTrue(html.contains("Content-Security-Policy"));
      assertTrue(html.contains("default-src 'none'"));
      String lower = html.toLowerCase(java.util.Locale.ROOT);
      assertFalse(lower.contains("<script"));
      assertFalse(lower.contains("http://"));
      assertFalse(lower.contains("https://"));
      assertFalse(lower.contains("<link"));
      assertFalse(lower.contains("<img"));
      assertFalse(lower.contains("<iframe"));
      assertFalse(html.contains("<img src=x onerror=alert(1)>"));
      assertTrue(html.contains("&lt;script&gt;"));
      assertTrue(html.contains("&amp;"));
      assertTrue(html.contains("TC-002"));
      assertTrue(html.contains("注入&lt;script&gt;alert(&#39;x&#39;)&lt;/script&gt;"));
   }

   @Test
   public void xmindAndFreeMindKeepUntrustedCaseTextAsData() throws Exception {
      List<ArtifactRef> refs = new MindMapExporter().write(
         DesignFixtures.groupedOneCaseWithUntrustedText(), exportDir);

      Map<String, byte[]> entries = zipEntries(Path.of(refs.get(0).path()));
      JsonNode content = MAPPER.readTree(entries.get("content.json"));
      JsonNode root = content.get(0).get("rootTopic");
      JsonNode module = attached(root).get(0);
      JsonNode group = attached(module).get(0);
      JsonNode scenario = attached(group).get(0);
      assertEquals("TC-002｜注入<script>alert('x')</script> & <b>粗体</b>",
         scenario.get("title").asText());
      List<String> xmindDetails = titles(attached(scenario));
      assertTrue(xmindDetails.toString(), xmindDetails.contains(
         "步骤：1. 打开 </outline><script>evil()</script> 2. 提交 & 确认 < >"));

      Path freeMindFile = Path.of(refs.get(1).path());
      String raw = Files.readString(freeMindFile, StandardCharsets.UTF_8);
      assertFalse(raw.contains("<script>"));
      assertTrue(raw.contains("&lt;script&gt;"));
      assertTrue(raw.contains("&amp;"));
      Document document = parse(freeMindFile);
      List<String> nodeTexts = new ArrayList<>();
      org.w3c.dom.NodeList nodes = document.getElementsByTagName("node");
      for (int index = 0; index < nodes.getLength(); index++) {
         nodeTexts.add(((Element) nodes.item(index)).getAttribute("TEXT"));
      }
      assertTrue(nodeTexts.toString(), nodeTexts.contains(
         "TC-002｜注入<script>alert('x')</script> & <b>粗体</b>"));
      assertTrue(nodeTexts.toString(), nodeTexts.stream().anyMatch(
         text -> text.startsWith("步骤：") && text.contains("</outline><script>evil()</script>")));
   }

   @Test
   public void candidateGapsStayVisibleAndCaseTotalsAreNotInflated() throws Exception {
      GroupedCases grouped = DesignFixtures.groupedOneCaseWithCandidateGap();
      int formal = grouped.uniqueFormalCount();
      int candidate = grouped.uniqueCandidateCount();
      List<ArtifactRef> refs = new MindMapExporter().write(grouped, exportDir);

      assertEquals(1, formal);
      assertEquals(1, candidate);
      assertEquals(1, grouped.uniqueFormalCount());
      assertEquals(1, grouped.uniqueCandidateCount());

      Map<String, byte[]> entries = zipEntries(Path.of(refs.get(0).path()));
      String content = new String(entries.get("content.json"), StandardCharsets.UTF_8);
      assertEquals(1, occurrences(content, "TC-001"));
      assertEquals(1, occurrences(content, "TC-C-001"));
      assertTrue(content.contains("用例集：候选（未批准）"));
      assertTrue(content.contains("缺口：等待产品确认金额阈值与错误提示"));
      assertTrue(content.contains("用例集：正式"));

      String html = Files.readString(Path.of(refs.get(2).path()), StandardCharsets.UTF_8);
      assertTrue(html.contains("候选（未批准）"));
      assertTrue(html.contains("等待产品确认金额阈值与错误提示"));
      assertTrue(html.contains("正式"));
   }

   @Test
   public void analysisOnlyAndEmptyInputsNeverBecomeCases() throws Exception {
      MindMapExporter exporter = new MindMapExporter();

      GroupedCases analysisOnly = DesignFixtures.groupedAnalysisOnly();
      List<ArtifactRef> analysisRefs = exporter.write(analysisOnly, exportDir);
      Map<String, byte[]> entries = zipEntries(Path.of(analysisRefs.get(0).path()));
      String content = new String(entries.get("content.json"), StandardCharsets.UTF_8);
      assertFalse(content.contains("只有分析行"));
      assertEquals(0, analysisOnly.cases().size());

      Path emptyDir = temp.newFolder("empty").toPath();
      List<ArtifactRef> emptyRefs = exporter.write(DesignFixtures.groupedNoCases(), emptyDir);
      Map<String, byte[]> emptyEntries = zipEntries(Path.of(emptyRefs.get(0).path()));
      JsonNode emptyContent = MAPPER.readTree(emptyEntries.get("content.json"));
      assertEquals("产品 测试用例", emptyContent.get(0).get("rootTopic").get("title").asText());
      assertFalse(emptyContent.get(0).get("rootTopic").has("children"));
      Document freeMind = parse(Path.of(emptyRefs.get(1).path()));
      assertEquals("产品 测试用例",
         firstChildElement(freeMind.getDocumentElement(), "node").getAttribute("TEXT"));
   }

   @Test
   public void exportUsesSafeDeduplicatedNamesAndNeverOverwrites() throws Exception {
      Path xmind = exportDir.resolve("mindmap.xmind");
      Path freeMind = exportDir.resolve("mindmap.mm");
      Path html = exportDir.resolve("mindmap.html");
      Files.writeString(xmind, "keep-xmind", StandardCharsets.UTF_8);
      Files.writeString(freeMind, "keep-mm", StandardCharsets.UTF_8);
      Files.writeString(html, "keep-html", StandardCharsets.UTF_8);

      List<ArtifactRef> refs = new MindMapExporter().write(
         DesignFixtures.groupedOneCase(), exportDir);

      assertEquals("mindmap-1.xmind",
         Path.of(refs.get(0).path()).getFileName().toString());
      assertEquals("mindmap-1.mm",
         Path.of(refs.get(1).path()).getFileName().toString());
      assertEquals("mindmap-1.html",
         Path.of(refs.get(2).path()).getFileName().toString());
      assertEquals("keep-xmind", Files.readString(xmind, StandardCharsets.UTF_8));
      assertEquals("keep-mm", Files.readString(freeMind, StandardCharsets.UTF_8));
      assertEquals("keep-html", Files.readString(html, StandardCharsets.UTF_8));
      try (Stream<Path> files = Files.list(exportDir)) {
         assertFalse(files.map(path -> path.getFileName().toString())
            .anyMatch(name -> name.startsWith(".artifact-") && name.endsWith(".tmp")));
      }
   }

   @Test
   public void explicitXmindTargetWritesOnlyThatArtifact() throws Exception {
      Path target = exportDir.resolve("custom.xmind");
      List<ArtifactRef> refs = new MindMapExporter().write(
         DesignFixtures.groupedOneCase(), target);

      assertEquals(1, refs.size());
      assertEquals(target.toAbsolutePath().normalize(), Path.of(refs.get(0).path()));
      assertEquals("content.json", zipEntries(target).keySet().iterator().next());
   }

   private static Map<String, byte[]> zipEntries(Path file) throws IOException {
      Map<String, byte[]> result = new LinkedHashMap<>();
      try (ZipFile zip = new ZipFile(file.toFile())) {
         Enumeration<? extends ZipEntry> entries = zip.entries();
         while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            assertFalse("duplicate ZIP entry " + entry.getName(),
               result.containsKey(entry.getName()));
            byte[] bytes = zip.getInputStream(entry).readAllBytes();
            CRC32 crc = new CRC32();
            crc.update(bytes);
            assertEquals("CRC for " + entry.getName(), entry.getCrc(), crc.getValue());
            assertEquals("size for " + entry.getName(), entry.getSize(), bytes.length);
            result.put(entry.getName(), bytes);
         }
      }
      return result;
   }

   private static JsonNode attached(JsonNode topic) {
      JsonNode children = topic.get("children");
      assertTrue("topic must have attached children: " + topic, children != null);
      return children.get("attached");
   }

   private static List<String> titles(JsonNode topics) {
      List<String> result = new ArrayList<>();
      for (JsonNode topic : topics) {
         result.add(topic.get("title").asText());
      }
      return result;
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

   private static Element firstChildElement(Element parent, String tag) {
      for (Element element : childElements(parent)) {
         if (tag.equals(element.getTagName())) {
            return element;
         }
      }
      throw new AssertionError("no " + tag + " under " + parent.getTagName());
   }

   private static List<Element> childElements(Element parent) {
      List<Element> result = new ArrayList<>();
      NodeList children = parent.getChildNodes();
      for (int index = 0; index < children.getLength(); index++) {
         Node child = children.item(index);
         if (child instanceof Element element) {
            result.add(element);
         }
      }
      return result;
   }

   private static List<String> childTexts(Element parent) {
      List<String> result = new ArrayList<>();
      for (Element element : childElements(parent)) {
         if ("node".equals(element.getTagName())) {
            result.add(element.getAttribute("TEXT"));
         }
      }
      return result;
   }
}
