package io.karatelabs.ext.testflow.export;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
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
      Files.writeString(workspace.projectRoot().resolve("docs/prd.md"), "explicit cited product evidence");
   }

   @Test
   public void mindmapContainsDualContentAndExactOriginalSourceAttachment() throws Exception {
      install();
      ArtifactRef map = artifact(exports.export(DesignFixtures.exportRequest()), "mindmap.xmind");
      try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(workspace.resolve(map.path()).toFile())) {
         assertTrue("XMind must include its XML interoperability content", zip.getEntry("content.xml") != null);
         var entry = zip.getEntry("attachments/001-prototype.md");
         assertTrue("original source is a required attachment, not a metadata flag", entry != null);
         org.junit.Assert.assertArrayEquals(Files.readAllBytes(workspace.projectRoot().resolve("docs/prototype.md")), zip.getInputStream(entry).readAllBytes());
      }
   }

   @Test
   public void changedOriginalSourceBytesCannotBeExportedUnderAnUnchangedSourceManifest() throws Exception {
      install();
      Files.writeString(workspace.projectRoot().resolve("docs/prototype.md"), "mutated source after approval");
      assertThrows(IllegalStateException.class, () -> exports.export(DesignFixtures.exportRequest()));
      assertFalse(Files.exists(workspace.resolve(OUTPUT + "/design-report.json")));
   }

   @Test
   public void configuredCatalogMasksOrdinaryTextInActualDesignExports() throws Exception {
      install();
      String generated=java.util.UUID.randomUUID().toString();
      var catalog=new io.karatelabs.ext.agent.llm.SecretRedactor(()->Map.of("LOCAL_TEST_CREDENTIAL",generated));
      var request=DesignFixtures.withTitle("ordinary quoted value " + generated + " secret://vault/key");
      byte[] original=Files.readAllBytes(workspace.resolve("design/canonical-cases.json"));
      var configured=new DesignExportService(ArtifactLimits.defaults(),catalog);
      for(ArtifactRef artifact:configured.export(request)) {
         byte[] bytes=Files.readAllBytes(workspace.resolve(artifact.path()));
         if(artifact.path().endsWith(".xlsx")||artifact.path().endsWith(".xmind")) {
            try(var zip=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(bytes))) {
               while(zip.getNextEntry()!=null) assertFalse("configured value leaked in archive",new String(zip.readAllBytes(),StandardCharsets.UTF_8).contains(generated));
            }
         } else assertFalse("configured value leaked in presentation",new String(bytes,StandardCharsets.UTF_8).contains(generated));
      }
      assertTrue(Files.readString(workspace.resolve(OUTPUT+"/design-report.json")).contains("secret://vault/key"));
      org.junit.Assert.assertArrayEquals(original,Files.readAllBytes(workspace.resolve("design/canonical-cases.json")));
      Path source=workspace.projectRoot().resolve("ordinary.md");Files.writeString(source,"ordinary value "+generated);
      var snapshot=ExportPublisher.snapshot(workspace.projectRoot(),"ordinary.md",ArtifactLimits.defaults());
      var failure=assertThrows(IllegalArgumentException.class,()->new MindMapExporter(ArtifactLimits.defaults(),catalog)
         .write(DesignFixtures.groupedOneCase(),workspace.resolve("reports/rejected"),Map.of(),List.of(snapshot)));
      assertFalse("refusal error must not reveal configured values",failure.toString().contains(generated));
      assertTrue("original attachment must remain unchanged", ("ordinary value "+generated).equals(Files.readString(source)));
   }

   @Test
   public void genericAssignmentsAreRedactedInEveryDesignFormatWithoutChangingCanonicalBytes() throws Exception {
      install();
      DesignExportRequest request = DesignFixtures.withTitle("=1+1 <script>bad</script> password=SHOULD_NOT_LEAK secret://vault/key");
      byte[] canonical = Files.readAllBytes(workspace.resolve("design/canonical-cases.json"));
      for (ArtifactRef artifact : exports.export(request)) {
         byte[] bytes = Files.readAllBytes(workspace.resolve(artifact.path()));
         if (artifact.path().endsWith(".xlsx") || artifact.path().endsWith(".xmind")) {
            try (java.util.zip.ZipInputStream zip = new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(bytes))) {
               while (zip.getNextEntry() != null) assertFalse(artifact.path(), new String(zip.readAllBytes(), StandardCharsets.UTF_8).contains("SHOULD_NOT_LEAK"));
            }
         } else assertFalse(artifact.path(), new String(bytes, StandardCharsets.UTF_8).contains("SHOULD_NOT_LEAK"));
      }
      org.junit.Assert.assertArrayEquals(canonical, Files.readAllBytes(workspace.resolve("design/canonical-cases.json")));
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

   @Test
   public void staticHtmlIsParsedStructureWithSafeEmbeddedJson() throws Exception {
      install();
      List<ArtifactRef> artifacts = exports.export(
         DesignFixtures.withTitle("<img src=x onerror=alert(1)>"));
      String html = Files.readString(workspace.resolve(
         artifact(artifacts, "test-cases.html").path()), StandardCharsets.UTF_8);

      assertTrue(html.startsWith("<!DOCTYPE html>"));
      java.util.Set<String> tags = htmlTags(html);
      for (String tag : List.of("html", "head", "body", "h1", "table")) {
         assertTrue("missing parsed tag " + tag + " in " + tags, tags.contains(tag));
      }
      assertTrue(html.contains("<main"));
      assertTrue(html.contains("<section"));
      assertFalse("the offline report must not contain executable script",
         tags.contains("script"));
      assertFalse(html.contains("<script"));

      Map<String, Object> payload = embeddedJson(html);
      assertEquals("karate-test-flow-design-report/v1", payload.get("schema"));
      assertEquals(DesignFixtures.FLOW_ID, payload.get("flowId"));
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> cases = (List<Map<String, Object>>) payload.get("cases");
      assertEquals(3, cases.size());
      assertTrue(cases.stream().anyMatch(row -> "GEN-C-001".equals(row.get("caseId"))
         && "等待产品确认金额阈值".equals(row.get("gap"))));
      Map<String, Object> first = cases.get(0);
      assertEquals("<img src=x onerror=alert(1)>", first.get("title"));
      String data = embeddedJsonText(html);
      assertTrue("embedded JSON must escape raw markup", data.contains("\\u003c"));
      assertFalse(data.contains("<img src=x onerror=alert(1)>"));
   }

   @Test
   public void aMissingCitationTargetIsNotPublishedAsASafeEvidenceLink() throws Exception {
      install();
      var artifacts = exports.export(DesignFixtures.withHostileEvidence());
      var report = readObject(artifact(artifacts, "design-report.json").path());
      @SuppressWarnings("unchecked") var links = (List<Map<String,Object>>) report.get("evidenceLinks");
      assertTrue(links.stream().anyMatch(link -> "docs/ok.md".equals(link.get("sourceId")) && Boolean.FALSE.equals(link.get("safe"))));
   }

   @Test
   public void hostileEvidenceTextAndUrlsCannotInjectMarkdown() throws Exception {
      install();
      for (String name : List.of("docs/ok.md", "docs/a)b.md", "docs/`tick`.md"))
         Files.writeString(workspace.projectRoot().resolve(name), "explicit source evidence");
      List<ArtifactRef> artifacts = exports.export(DesignFixtures.withHostileEvidence());
      Map<String, Object> report = readObject(artifact(artifacts, "design-report.json").path());
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> links = (List<Map<String, Object>>) report.get("evidenceLinks");
      assertTrue(links.stream().anyMatch(link -> "docs/ok.md".equals(link.get("sourceId"))
         && Boolean.TRUE.equals(link.get("safe"))));
      assertTrue(links.stream().anyMatch(link -> "javascript:alert(1)".equals(
         link.get("sourceId")) && !Boolean.TRUE.equals(link.get("safe"))));
      assertTrue(links.stream().anyMatch(link -> "../../etc/passwd".equals(
         link.get("sourceId")) && !Boolean.TRUE.equals(link.get("safe"))));
      assertTrue(links.stream().anyMatch(link -> "docs/%2e%2e/secret.md".equals(
         link.get("sourceId")) && !Boolean.TRUE.equals(link.get("safe"))));
      assertTrue(links.stream().anyMatch(link -> "docs/a%2fb.md".equals(
         link.get("sourceId")) && !Boolean.TRUE.equals(link.get("safe"))));

      String markdown = Files.readString(
         workspace.resolve(artifact(artifacts, "design-report.md").path()), StandardCharsets.UTF_8);
      assertTrue(markdown.contains("../../../../docs/ok.md"));
      assertFalse(markdown.contains("](javascript:"));
      assertFalse(markdown.contains("](../../etc/passwd"));
      assertFalse("percent-encoded traversal must not become a link",
         markdown.contains("](../../../../docs/%2e%2e"));
      for (String line : markdown.split("\n")) {
         int link = line.indexOf("[link](");
         if (link < 0) {
            continue;
         }
         String href = line.substring(link + "[link](".length(), line.indexOf(')', link));
         assertFalse(href, href.toLowerCase(java.util.Locale.ROOT).contains("%2e")
            || href.toLowerCase(java.util.Locale.ROOT).contains("%2f"));
      }
      assertTrue("a percent-encoded unsafe source is reported, not linked",
         markdown.contains("unsafe link omitted"));
      assertTrue("parentheses in a safe path must be encoded",
         markdown.contains("docs/a%29b.md"));
      assertFalse("a newline must not create a Markdown heading line",
         markdown.matches("(?s).*\\n### injected.*"));
      assertTrue("table pipes must be escaped", markdown.contains("\\|"));
      assertFalse(markdown.contains("\n| fake | row |"));
      assertTrue(markdown.contains("unsafe link omitted"));
      assertFalse("backticks in link text must be escaped",
         markdown.contains("docs/`tick`.md"));
      assertTrue(markdown.contains("docs/\\`tick\\`.md"));

      String html = Files.readString(workspace.resolve(
         artifact(artifacts, "test-cases.html").path()), StandardCharsets.UTF_8);
      assertFalse("HTML must not link a scheme", html.contains("href=\"javascript:"));
      assertFalse("HTML must not link encoded traversal",
         html.contains("href=\"../../../../docs/%2e%2e")
            || html.contains("href=\"%2e%2e"));
      assertTrue(html.contains("Content-Security-Policy"));
   }

   @Test
   public void explicitOpmlAndStagingCleanupStaysConfined() throws Exception {
      install();
      DesignExportRequest request = DesignExportRequest.of(workspace,
         DesignFixtures.approvals().requirementsApproval(DesignFixtures.FLOW_ID),
         "reports/opml", Set.of(DesignExportRequest.Format.OUTLINE,
            DesignExportRequest.Format.OPML));
      List<ArtifactRef> artifacts = exports.export(request);

      assertEquals(Set.of("xmind-outline.md", "xmind-outline.opml"), names(artifacts));
      String opml = Files.readString(
         workspace.resolve("reports/opml/xmind-outline.opml"), StandardCharsets.UTF_8);
      assertTrue(opml.startsWith("<?xml"));
      assertTrue(opml.contains("<opml"));
      assertTrue(opml.contains("<outline"));

      try (var stream = Files.list(workspace.resolve("reports"))) {
         assertTrue("staging directories must be cleaned up",
            stream.noneMatch(path -> path.getFileName().toString()
               .startsWith(".design-export-")));
      }
   }

   @Test
   public void refusesSymlinkedOutputDirectoriesAndFilesWithoutPartialPublication()
      throws Exception {
      install();
      Path outside = temp.newFolder("outside-" + System.nanoTime()).toPath();
      Files.createSymbolicLink(workspace.resolve("reports/linkout"), outside);
      DesignExportRequest linked = DesignExportRequest.of(workspace,
         DesignFixtures.approvals().requirementsApproval(DesignFixtures.FLOW_ID),
         "reports/linkout", Set.of(DesignExportRequest.Format.JSON,
            DesignExportRequest.Format.HTML));
      assertThrows(RuntimeException.class, () -> exports.export(linked));
      try (var stream = Files.list(outside)) {
         assertEquals("nothing may be published through a symlinked directory",
            0, stream.count());
      }

      exports.export(DesignFixtures.exportRequest());
      Path html = workspace.resolve("reports/design/test-cases.html");
      byte[] previousReport = Files.readAllBytes(
         workspace.resolve("reports/design/design-report.json"));
      Path outsideFile = outside.resolve("outside.html");
      Files.writeString(outsideFile, "outside", StandardCharsets.UTF_8);
      Files.delete(html);
      Files.createSymbolicLink(html, outsideFile);
      assertThrows(IllegalStateException.class,
         () -> exports.export(DesignFixtures.exportRequest()));
      assertEquals("outside", Files.readString(outsideFile, StandardCharsets.UTF_8));
      assertEquals("a refused symlink must not trigger partial publication",
         Sha256.a(previousReport), Sha256.a(Files.readAllBytes(
            workspace.resolve("reports/design/design-report.json"))));
   }

   @Test
   public void markdownCodeSpansNeutralizeBackticks() {
      assertEquals("a&#96;b", DesignExportService.markdownSafeCode("a`b"));
      assertEquals("line&#96; safe", DesignExportService.markdownSafeCode("line`\nsafe"));
      assertEquals("&#96;outside&#96;", DesignExportService.markdownSafeCode("`outside`"));
   }

   @Test
   public void expectedFileNamesMatchDefaultSubsetAndOpmlRequests() throws Exception {
      install();
      ApprovalRecord approval = DesignFixtures.approvals()
         .requirementsApproval(DesignFixtures.FLOW_ID);
      DesignExportRequest all = DesignExportRequest.all(workspace, approval);
      assertEquals(List.of("design-report.json", "design-report.md", "test-cases.html",
         "test-cases.xlsx", "xmind-outline.md", "mindmap.xmind", "mindmap.mm",
         "mindmap.html"), DesignExportService.expectedFileNames(all));
      assertEquals(Set.copyOf(DesignExportService.expectedFileNames(all)),
         names(exports.export(DesignFixtures.exportRequest())));
      assertEquals(List.of("design-report.json", "test-cases.html"),
         DesignExportService.expectedFileNames(DesignExportRequest.of(workspace, approval,
            "reports/subset", Set.of(DesignExportRequest.Format.JSON,
               DesignExportRequest.Format.HTML))));
      assertEquals(List.of("xmind-outline.md", "xmind-outline.opml"),
         DesignExportService.expectedFileNames(DesignExportRequest.of(workspace, approval,
            "reports/opml", Set.of(DesignExportRequest.Format.OUTLINE,
               DesignExportRequest.Format.OPML))));
   }

   private static Set<String> htmlTags(String html) throws Exception {
      java.util.Set<String> tags = new java.util.HashSet<>();
      javax.swing.text.html.parser.ParserDelegator parser =
         new javax.swing.text.html.parser.ParserDelegator();
      parser.parse(new java.io.StringReader(html),
         new javax.swing.text.html.HTMLEditorKit.ParserCallback() {
            @Override
            public void handleStartTag(javax.swing.text.html.HTML.Tag tag,
                                       javax.swing.text.MutableAttributeSet attributes,
                                       int position) {
               tags.add(tag.toString());
            }
         }, true);
      return tags;
   }

   private static String embeddedJsonText(String html) {
      String start = "<pre id=\"design-report-data\" hidden>";
      int from = html.indexOf(start);
      int to = html.indexOf("</pre>", from);
      assertTrue("embedded JSON data block is missing", from >= 0 && to > from);
      return html.substring(from + start.length(), to).trim();
   }

   private static Map<String, Object> embeddedJson(String html) throws Exception {
      String json = embeddedJsonText(html)
         .replace("\\u003c", "<").replace("\\u003e", ">")
         .replace("\\u0026", "&").replace("\\u2028", " ")
         .replace("\\u2029", " ");
      Object parsed = Json.parseStrict(json);
      @SuppressWarnings("unchecked")
      Map<String, Object> value = (Map<String, Object>) parsed;
      return new LinkedHashMap<>(value);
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
