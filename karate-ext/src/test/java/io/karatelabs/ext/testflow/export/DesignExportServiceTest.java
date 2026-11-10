package io.karatelabs.ext.testflow.export;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import io.karatelabs.ext.testflow.design.DesignBinding;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Offline design export contract.
 *
 * <p>The fixtures exercise the real R approval, canonical document, audit and durable design
 * binding. The static HTML is parsed as text and the XLSX/ZIP artifacts are parsed as actual
 * packages; no assertion trusts the exporter's in-memory model.</p>
 */
public class DesignExportServiceTest {

   private static final String OUTPUT = "reports/design";

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private final DesignExportService exports = new DesignExportService();

   private Workspace workspace;

   private void install() throws Exception {
      Path projectRoot = temp.newFolder("export-" + System.nanoTime()).toPath();
      DesignFixtures.installExport(projectRoot);
      workspace = DesignFixtures.workspace();
   }

   @Test
   public void htmlEscapesPrototypeTextAndDoesNotTreatLocalStorageAsExecutionInput()
      throws Exception {
      install();

      ArtifactRef html = artifact(exports.export(
         DesignFixtures.withTitle("<img src=x onerror=alert(1)>")), "test-cases.html");
      String text = Files.readString(workspace.resolve(html.path()));

      assertFalse(text.contains("<img src=x onerror=alert(1)>"));
      assertTrue(text.contains("&lt;img"));
      assertFalse(text.contains("localStorage.getItem('executionResult')"));
      assertFalse(text.contains("sessionStorage"));
      assertFalse("static report must not load remote resources", text.contains("http://"));
      assertFalse("static report must not load remote resources", text.contains("https://"));
      assertTrue(text.contains("Content-Security-Policy"));
   }

   @Test
   public void exportSetKeepsEightColumnsCandidateGapsAnalysisAutomationAndEvidenceLinks()
      throws Exception {
      install();

      List<ArtifactRef> artifacts = exports.export(DesignFixtures.exportRequest());
      assertEquals(Set.of(
         "design-report.json",
         "design-report.md",
         "test-cases.html",
         "test-cases.xlsx",
         "xmind-outline.md",
         "mindmap.xmind",
         "mindmap.mm",
         "mindmap.html"), names(artifacts));

      Map<String, Object> report = readObject(artifact(artifacts, "design-report.json").path());
      assertEquals("karate-test-flow-design-report/v1", report.get("schema"));
      assertEquals(DesignFixtures.FLOW_ID, report.get("flowId"));
      @SuppressWarnings("unchecked")
      Map<String, Object> requirements = (Map<String, Object>) report.get("requirements");
      assertEquals(DesignFixtures.approvals().requirementsApproval(DesignFixtures.FLOW_ID)
         .approvalId(), requirements.get("approvalId"));
      @SuppressWarnings("unchecked")
      Map<String, Object> design = (Map<String, Object>) report.get("design");
      byte[] canonical = Files.readAllBytes(workspace.resolve("design/canonical-cases.json"));
      assertEquals(Sha256.a(canonical), design.get("canonicalSha256"));
      assertEquals("design-export-fixture", design.get("attemptId"));

      @SuppressWarnings("unchecked")
      List<Map<String, Object>> sourceHashes =
         (List<Map<String, Object>>) report.get("sourceHashes");
      boolean sourceHash = false;
      for (Map<String, Object> row : sourceHashes) {
         if ("docs/prototype.md".equals(row.get("path"))) {
            sourceHash = Sha256.a(Files.readAllBytes(
               workspace.projectRoot().resolve("docs/prototype.md"))).equals(row.get("sha256"));
         }
      }
      assertTrue("the report must carry source SHA-256 values", sourceHash);

      @SuppressWarnings("unchecked")
      List<Map<String, Object>> evidenceLinks =
         (List<Map<String, Object>>) report.get("evidenceLinks");
      assertFalse(evidenceLinks.isEmpty());
      for (Map<String, Object> link : evidenceLinks) {
         String href = String.valueOf(link.get("href"));
         assertTrue(href, href.startsWith("../../../"));
         assertFalse(href, href.startsWith("/"));
         assertTrue(href, href.contains("docs/prd.md"));
      }

      @SuppressWarnings("unchecked")
      List<Map<String, Object>> cases = (List<Map<String, Object>>) report.get("cases");
      assertEquals(2, cases.stream().filter(row -> "formal".equals(row.get("caseSet")))
         .count());
      assertEquals(1, cases.stream().filter(row -> "candidate".equals(row.get("caseSet")))
         .count());
      Map<String, Object> automationCase = cases.stream()
         .filter(row -> "GEN-001".equals(row.get("caseId"))).findFirst().orElseThrow();
      @SuppressWarnings("unchecked")
      Map<String, Object> metadata = (Map<String, Object>) automationCase.get("metadata");
      @SuppressWarnings("unchecked")
      Map<String, Object> automation = (Map<String, Object>) metadata.get("automation");
      assertEquals("yes", automation.get("candidate"));
      assertEquals("ui", automation.get("layer"));
      assertEquals("not_implemented", automation.get("status"));
      Map<String, Object> candidate = cases.stream()
         .filter(row -> "GEN-C-001".equals(row.get("caseId"))).findFirst().orElseThrow();
      assertEquals("等待产品确认金额阈值", candidate.get("gap"));

      @SuppressWarnings("unchecked")
      List<Map<String, Object>> gaps = (List<Map<String, Object>>) report.get("candidateGaps");
      assertEquals(List.of("GEN-C-001"), gaps.stream().map(row -> row.get("caseId")).toList());
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> analysis = (List<Map<String, Object>>) report.get("analysis");
      assertEquals(2, analysis.size());
      assertEquals("分析", analysis.get(0).get("sheet"));
      assertEquals(2, analysis.get(0).get("row"));

      String markdown = Files.readString(workspace.resolve(
         artifact(artifacts, "design-report.md").path()), StandardCharsets.UTF_8);
      assertTrue(markdown.contains("候选（未批准）"));
      assertTrue(markdown.contains("等待产品确认金额阈值"));
      assertTrue(markdown.contains("automation.layer"));
      assertTrue(markdown.contains("../../../../docs/prd.md"));
      assertFalse(markdown.contains("runs/formal"));

      Path xlsx = workspace.resolve(artifact(artifacts, "test-cases.xlsx").path());
      XlsxAssert.assertValidZip(xlsx);
      XlsxAssert.sheetNames(xlsx, "正式用例", "候选用例", "分析记录");
      for (String sheet : List.of("正式用例", "候选用例")) {
         XlsxAssert.assertHeaderRow(xlsx, sheet, 4,
            TestCaseXlsxExporter.CASE_COLUMNS.toArray(String[]::new));
      }
      assertEquals(List.of("GEN-001", "GEN-002"), XlsxAssert.ids(xlsx, "正式用例"));
      assertEquals(List.of("GEN-C-001"), XlsxAssert.ids(xlsx, "候选用例"));
      assertEquals(2, XlsxAssert.dataRowCount(xlsx, "分析记录"));
      assertEquals("保留的额外分析行", XlsxAssert.cellText(xlsx, "分析记录", 5, 4));

      Path xmind = workspace.resolve(artifact(artifacts, "mindmap.xmind").path());
      XlsxAssert.assertValidZip(xmind);
      String freeMind = Files.readString(
         workspace.resolve(artifact(artifacts, "mindmap.mm").path()), StandardCharsets.UTF_8);
      assertTrue(freeMind.startsWith("<?xml"));
      assertTrue(freeMind.contains("<map"));
      String mindMapHtml = Files.readString(
         workspace.resolve(artifact(artifacts, "mindmap.html").path()), StandardCharsets.UTF_8);
      assertTrue(mindMapHtml.contains("候选（未批准）"));
      assertFalse(mindMapHtml.contains("runs/formal"));

      for (ArtifactRef ref : artifacts) {
         assertFalse("export must never emit execution evidence: " + ref.path(),
            ref.path().startsWith("runs/"));
         assertTrue(ref.path(), ref.path().startsWith(OUTPUT + "/"));
      }
   }

   @Test
   public void requestedFormatsProduceOnlyThatExportSet() throws Exception {
      install();
      DesignExportRequest request = DesignExportRequest.of(workspace,
         DesignFixtures.approvals().requirementsApproval(DesignFixtures.FLOW_ID),
         "reports/custom", Set.of(DesignExportRequest.Format.JSON,
            DesignExportRequest.Format.HTML));

      List<ArtifactRef> artifacts = exports.export(request);

      assertEquals(Set.of("design-report.json", "test-cases.html"), names(artifacts));
      assertTrue(Files.isRegularFile(workspace.resolve("reports/custom/test-cases.html")));
      assertFalse(Files.exists(workspace.resolve("reports/custom/test-cases.xlsx")));
   }

   @Test
   public void laterFormatPublicationFailureRollsBackEveryEarlierFormat() throws Exception {
      install();
      DesignExportRequest request = DesignFixtures.exportRequest();
      exports.export(request);
      Path directory = workspace.resolve(OUTPUT);
      byte[] previousHtml = Files.readAllBytes(directory.resolve("test-cases.html"));
      byte[] previousJson = Files.readAllBytes(directory.resolve("design-report.json"));

      Files.delete(directory.resolve("design-report.md"));
      Files.delete(directory.resolve("test-cases.xlsx"));
      Files.delete(directory.resolve("mindmap.html"));
      Files.createDirectory(directory.resolve("mindmap.html"));

      assertThrows(RuntimeException.class, () -> exports.export(request));

      assertEquals("pre-existing bytes must survive a failed publication",
         Sha256.a(previousHtml), Sha256.a(Files.readAllBytes(
            directory.resolve("test-cases.html"))));
      assertEquals("pre-existing bytes must survive a failed publication",
         Sha256.a(previousJson), Sha256.a(Files.readAllBytes(
            directory.resolve("design-report.json"))));
      assertFalse("a partially published later format must be rolled back",
         Files.exists(directory.resolve("design-report.md")));
      assertFalse(Files.exists(directory.resolve("test-cases.xlsx")));
      assertTrue(Files.isDirectory(directory.resolve("mindmap.html")));

      Files.delete(directory.resolve("mindmap.html"));
      List<ArtifactRef> republished = exports.export(request);
      assertEquals(8, republished.size());
      assertTrue(Files.isRegularFile(directory.resolve("design-report.md")));
      assertTrue(Files.isRegularFile(directory.resolve("test-cases.xlsx")));
      assertTrue(Files.isRegularFile(directory.resolve("mindmap.html")));
   }

   @Test
   public void staleTamperedOrMissingBindingAndCanonicalFailClosed() throws Exception {
      install();
      final DesignExportRequest tamperedBindingRequest = DesignFixtures.exportRequest();

      Path bindingPath = workspace.resolve(DesignBinding.PATH);
      Map<String, Object> binding = readObject(DesignBinding.PATH);
      binding.put("canonicalSha256", "f".repeat(64));
      writeObject(bindingPath, binding);
      assertThrows(IllegalStateException.class,
         () -> exports.export(tamperedBindingRequest));
      assertFalse(Files.exists(workspace.resolve(OUTPUT)));

      DesignFixtures.installExport(temp.newFolder("tampered-canonical").toPath());
      workspace = DesignFixtures.workspace();
      final DesignExportRequest tamperedCanonicalRequest = DesignFixtures.exportRequest();
      Path canonical = workspace.resolve("design/canonical-cases.json");
      Map<String, Object> document = readObject("design/canonical-cases.json");
      @SuppressWarnings("unchecked")
      Map<String, Object> first = (Map<String, Object>)
         ((List<?>) document.get("cases")).get(0);
      first.put("title", "tampered");
      writeObject(canonical, document);
      assertThrows(IllegalStateException.class,
         () -> exports.export(tamperedCanonicalRequest));
      assertFalse(Files.exists(workspace.resolve(OUTPUT)));

      Files.delete(workspace.resolve(DesignBinding.PATH));
      assertThrows(IllegalStateException.class,
         () -> exports.export(tamperedCanonicalRequest));
      assertFalse(Files.exists(workspace.resolve(OUTPUT)));
   }

   @Test
   public void sizePreflightFailsBeforeAnyPublication() throws Exception {
      install();
      DesignExportService strict = new DesignExportService(new ArtifactLimits(
         ArtifactLimits.DEFAULT_MAX_FILES,
         ArtifactLimits.DEFAULT_MAX_IMAGE_BYTES,
         ArtifactLimits.DEFAULT_MAX_IMAGE_PIXELS,
         1L,
         ArtifactLimits.DEFAULT_MAX_ARCHIVE_EXPANSION_RATIO,
         ArtifactLimits.DEFAULT_MAX_STAGE_OUTPUT_BYTES,
         ArtifactLimits.DEFAULT_MAX_ATTACHMENTS));

      assertThrows(IllegalStateException.class,
         () -> strict.export(DesignFixtures.exportRequest()));

      Path directory = workspace.resolve(OUTPUT);
      if (Files.isDirectory(directory)) {
         try (var stream = Files.list(directory)) {
            assertEquals("no artifact may be published after a preflight failure",
               0, stream.count());
         }
      }
   }

   private ArtifactRef artifact(List<ArtifactRef> artifacts, String suffix) {
      for (ArtifactRef ref : artifacts) {
         if (ref.path().endsWith("/" + suffix) || ref.path().equals(suffix)) {
            return ref;
         }
      }
      throw new AssertionError("missing artifact " + suffix + " in " + names(artifacts));
   }

   private static Set<String> names(List<ArtifactRef> artifacts) {
      List<String> names = new ArrayList<>();
      for (ArtifactRef ref : artifacts) {
         names.add(ref.path().substring(ref.path().lastIndexOf('/') + 1));
      }
      return Set.copyOf(names);
   }

   private Map<String, Object> readObject(String relative) {
      try {
         Object parsed = Json.parseStrict(
            Files.readString(workspace.resolve(relative), StandardCharsets.UTF_8));
         @SuppressWarnings("unchecked")
         Map<String, Object> map = (Map<String, Object>) parsed;
         return new LinkedHashMap<>(map);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static void writeObject(Path path, Map<String, Object> value) {
      try {
         Files.writeString(path, Json.of(value).toStringPretty() + "\n",
            StandardCharsets.UTF_8);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }
}
