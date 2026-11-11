package io.karatelabs.ext.testflow.compat;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.analysis.*;
import io.karatelabs.ext.testflow.analysis.linkage.LinkageFixtures;
import io.karatelabs.ext.testflow.clarification.*;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.design.*;
import io.karatelabs.ext.testflow.export.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.zip.*;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static org.junit.Assert.*;

/** Offline reference adapter. Expectations are checked-in, not computed by JVM producers. */
public final class ReferenceCompatibility {
   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final ArtifactLimits LIMITS = ArtifactLimits.defaults();
   private static final String QUESTION_SHEET = "产品核对问题表";
   private static final Path OUTPUT = repositoryRoot().resolve("target/test-flow-compat");

   public CompatibilityResult compareClarification(String fixture) throws Exception {
      return compareClarification(fixture, path -> { });
   }

   public CompatibilityResult compareClarification(String name, Consumer<Path> exportedMutation)
      throws Exception {
      Map<String,Object> data = fixture(name), input = object(data.get("payload"));
      Path dir = directory(name);
      Map<String,Object> actual = new LinkedHashMap<>();
      actual.put("schema", new ClarificationValidator().validate(input).stream().map(ClarificationIssue::code).toList());
      Path workbook = dir.resolve("clarification.xlsx");
      new ClarificationXlsxExporter().write(ClarificationReport.from(input), workbook);
      exportedMutation.accept(workbook);
      actual.put("sheet-names", XlsxAssert.sheetNames(workbook));
      actual.put("headers", XlsxAssert.headerRow(workbook, QUESTION_SHEET, 4));
      actual.put("answers", XlsxAssert.columnValues(workbook, QUESTION_SHEET, 7, 5));
      actual.put("rows", XlsxAssert.dataRowCount(workbook, QUESTION_SHEET));
      actual.put("dropdown-ranges", XlsxAssert.dataValidationRanges(workbook, QUESTION_SHEET));
      Map<String,Object> styles = new LinkedHashMap<>();
      styles.put("freeze", XlsxAssert.frozenRows(workbook, QUESTION_SHEET));
      styles.put("wrap", XlsxAssert.rowWraps(workbook, QUESTION_SHEET, 4));
      styles.put("p0Fill", XlsxAssert.dataRowCount(workbook, QUESTION_SHEET) == 0 ? null
         : XlsxAssert.rowFill(workbook, QUESTION_SHEET, 5));
      actual.put("styles", styles);
      actual.put("zip-crc", crcValid(workbook));
      Map<String,String> differences = new LinkedHashMap<>();
      if (XlsxAssert.dataRowCount(workbook, QUESTION_SHEET) == 0
         && XlsxAssert.dataValidationRanges(workbook, QUESTION_SHEET).isEmpty()) {
         differences.put("dropdown-ranges", correction("dropdown-ranges"));
      }
      return result(name, data, actual, differences, List.of(), dir);
   }

   public CompatibilityResult compareCases(String name) throws Exception {
      Map<String,Object> data = fixture(name), actual = new LinkedHashMap<>();
      JsonNode input = tree(data.get("payload"));
      CanonicalCaseValidator validator = new CanonicalCaseValidator();
      List<CanonicalCase> cases = validator.read(input);
      GroupedCases grouped = new CaseGrouper().group(input);
      Path dir = directory(name);
      if (name.contains("legacy-")) {
         Path workbook = dir.resolve("legacy.xlsx");
         new TestCaseXlsxExporter().write(grouped, workbook);
         actual.put("headers", XlsxAssert.headerRow(workbook, "候选用例", 4));
         List<List<String>> external = new ArrayList<>();
         for (int row=5; row < 5 + cases.size(); row++) {
            List<String> cells = new ArrayList<>();
            for (int col=1; col<=8; col++) cells.add(XlsxAssert.cellText(workbook, "候选用例", row, col));
            external.add(cells);
         }
         actual.put("external", external);
         actual.put("analysis-values", grouped.analysis().stream().map(row -> row.get("value").asText()).toList());
      } else if (name.endsWith("grouping")) {
         actual.put("formal", grouped.uniqueFormalCount());
         actual.put("candidate", grouped.uniqueCandidateCount());
         Map<String,Object> primary = new LinkedHashMap<>();
         Map<String,String> labels = Map.of("functional","功能测试", "api","接口测试",
            "performance","性能测试", "ui","UI测试", "unclassified","待分类");
         for (var view : grouped.views()) if (GroupedCases.PRIMARY.equals(view.kind())) {
            if (!view.formalCaseIds().isEmpty()) primary.put(labels.get(view.name()), view.formalCaseIds());
            if (!view.candidateCaseIds().isEmpty()) primary.put(labels.get(view.name()) + "-候选", view.candidateCaseIds());
         }
         actual.put("primary", primary);
         actual.put("api-view", grouped.view("ui-e2e-api").caseIds());
         List<ArtifactRef> maps = new MindMapExporter().write(grouped, dir);
         String content = new String(new SecureArchiveReader().read(Path.of(maps.get(0).path()), LIMITS)
            .entry("content.json"), StandardCharsets.UTF_8);
         actual.put("admission", List.of("待实现").stream().filter(content::contains).toList());
      } else if (name.endsWith("merge")) {
         JsonNode supplement = tree(data.get("supplement"));
         MergeResult merged = new CaseMerger().merge(input,
            MergeSupplement.fromDocument(supplement).withMetadataDefault("mockPolicy", "none"));
         actual.put("ids", merged.cases().stream().map(CanonicalCase::caseId).toList());
         actual.put("formal", merged.uniqueFormalCount());
         actual.put("candidate", merged.uniqueCandidateCount());
         actual.put("default", merged.cases().get(2).metadataText("mockPolicy"));
         actual.put("duplicate-rejected", rejected(() -> new CaseMerger().merge(input, MergeSupplement.fromDocument(input))));
         ObjectNode stale = (ObjectNode) supplement.deepCopy();
         stale.put("uniqueFormalCount", 99);
         actual.put("stale-rejected", rejected(() -> MergeSupplement.fromDocument(stale)));
      } else {
         List<ArtifactRef> artifacts = new MindMapExporter().write(grouped, dir);
         Path xmind = Path.of(artifacts.get(0).path());
         JsonNode topic = MAPPER.readTree(new SecureArchiveReader().read(xmind, LIMITS).entry("content.json")).get(0).get("rootTopic");
         List<String> path = new ArrayList<>();
         for (int i=0; i<4; i++) { path.add(topic.get("title").asText()); if (i<3) topic=attached(topic).get(0); }
         actual.put("path", path);
         List<String> details = new ArrayList<>();
         for (JsonNode detail : attached(topic)) if (detail.get("title").asText().startsWith("automation.")) details.add(detail.get("title").asText());
         actual.put("automation", details);
         actual.put("zip-crc", crcValid(xmind));
         String mm = Files.readString(Path.of(artifacts.get(1).path()));
         String html = Files.readString(Path.of(artifacts.get(2).path()));
         for (String title : path) {
            assertTrue(mm.contains(title));
            for (String part : title.split("｜", 2)) assertTrue(html.contains(part));
         }
         for (String title : details) { assertTrue(mm.contains(title)); assertTrue(html.contains(title)); }
      }
      return result(name,data,actual,Map.of(),List.of(),dir);
   }

   public CompatibilityResult comparePrd(String name) throws Exception {
      Map<String,Object> data = fixture(name), input = object(data.get("payload"));
      Map<String,Object> actual = new LinkedHashMap<>();
      Path dir = directory(name);
      if (name.endsWith("xmind-hierarchy")) {
         GroupedCases grouped = new CaseGrouper().group(tree(input));
         Path outline = Path.of(new XmindOutlineExporter().write(grouped, dir, false).get(0).path());
         String text = Files.readString(outline, StandardCharsets.UTF_8);
         actual.put("headings", text.lines().filter(line -> line.startsWith("#")).toList());
         actual.put("valid", validOutline(text));
         actual.put("invalid", validOutline(text.replace("#### ", "### ")));
      } else {
         DesignEvidence evidence = DesignEvidence.fromApprovedMap(object(input.get("evidence")), "0".repeat(64));
         List<CanonicalCase> cases = new CanonicalCaseValidator().read(tree(input.get("cases")));
         actual.put("issues", codes(new DesignCoverageValidator().validate(evidence, cases)));
         List<CanonicalCase> completed = new CanonicalCaseValidator().read(tree(input.get("completeCases")));
         actual.put("complete-issues", codes(new DesignCoverageValidator().validate(evidence, completed)));
      }
      return result(name,data,actual,Map.of(),List.of(),dir);
   }

   public CompatibilityResult analyzeToolboxFixture(String name) throws Exception {
      Map<String,Object> data = fixture(name), input = object(data.get("payload"));
      String workflow = (String)data.get("workflow");
      Path dir = directory(name), project = Files.createDirectory(dir.resolve("project"));
      String origin = "user_supplied", formal = null;
      if ("linkage".equals(workflow)) {
         LinkageFixtures.install(project); // persisted synthetic terminal run/receipt/approvals, never a runner
         Map<String,Object> children = object(input.remove("children"));
         for (String child : List.of("bug","log","sql","regression")) input.put(child, children.get(child));
         origin="formal_run"; formal=LinkageFixtures.formalFailureRef();
      }
      AnalysisReport report = new AuxiliaryAnalysisService(project).analyze(new AnalysisRequest(null,
         AnalysisKind.valueOf(workflow.toUpperCase(Locale.ROOT)),input,origin,formal)).report();
      Map<String,Object> document = object(Json.parseStrict(Files.readString(AnalysisReviewService.reportPath(project, report.analysisId()))));
      AnalysisReport.validateDocument(document);
      String markdown = Files.readString(AnalysisReviewService.reportPath(project,report.analysisId()).getParent().resolve("report.md"));
      Map<String,Object> actual = new LinkedHashMap<>();
      Map<String,Object> expected = object(data.get("expected"));
      if (expected.containsKey("sections")) {
         List<String> found = new ArrayList<>();
         int previous=-1;
         for (Object value : (List<?>)expected.get("sections")) {
            String section=(String)value; int position=markdown.indexOf("## " + section);
            if (position>previous) { found.add(section); previous=position; }
         }
         actual.put("sections",found);
      }
      actual.put("review", "unreviewed".equals(report.envelope().reviewStatus())
         && markdown.contains("- [ ]") && !markdown.contains("- [x]") && !markdown.contains("- [X]"));
      var envelope = report.envelope();
      actual.put("envelope", "linkage".equals(workflow)
         ? "formal_run".equals(envelope.triggerOrigin()) && envelope.runId() != null
            && envelope.requirementApprovalRef() != null && envelope.testApprovalRef() != null
            && !envelope.caseIds().isEmpty()
         : envelope.requirementApprovalRef() == null && envelope.testApprovalRef() == null
            && envelope.runId() == null && envelope.caseIds().isEmpty());
      Map<String,Object> typed = object(document.get(workflow));
      if (expected.containsKey("domain")) {
         Map<String,Object> domain = new LinkedHashMap<>();
         for (String key : object(expected.get("domain")).keySet()) domain.put(key, typed.get(key));
         if ("regression".equals(workflow)) {
            domain.put("historySearchPerformed", report.historySearch().performed());
            domain.put("riskLevels", report.regression().rows().stream().map(row -> row.risk()).toList());
            domain.put("priorities", report.regression().rows().stream().map(row -> row.priority()).toList());
            assertTrue(markdown.contains("| 回归模块 | 回归场景 | 触发原因 | 关联历史Bug | 风险 | 优先级 | 测试建议 |"));
         }
         actual.put("domain",domain);
      }
      List<String> facts = new ArrayList<>();
      if ("bug".equals(workflow)) {
         collectObservedFacts(typed.get("observedFacts"), facts);
         if (!name.endsWith("-missing")) assertFalse("library match must actually be consumed",
            ((List<?>) typed.get("historicalBugs")).isEmpty());
      }
      if ("linkage".equals(workflow)) {
         actual.put("order",report.childWorkflowOrder()); actual.put("status",report.linkageStatus());
         for (var child : report.childReports()) if (child.analysisId()!=null) {
            Map<String,Object> childDoc = object(Json.parseStrict(Files.readString(AnalysisReviewService.reportPath(project,child.analysisId()))));
            AnalysisReport.validateDocument(childDoc);
            assertEquals(child.reportDigest(), Sha256.a(Files.readAllBytes(AnalysisReviewService.reportPath(project,child.analysisId()))));
            assertTrue(child.derivedReference());
            if ("bug".equals(child.workflow())) collectObservedFacts(object(childDoc.get("bug")).get("observedFacts"), facts);
         }
      }
      assertFalse("library trace must never be copied", facts.stream().anyMatch(value -> value.contains("abc123") || value.contains("sample-table-volume")));
      assertNull(document.get("businessTestVerdict"));
      return result(name,data,actual,Map.of(),facts,dir);
   }

   public CompatibilityResult compareSourceAndPencil() throws Exception {
      String name = "qa/source-and-pencil";
      Map<String,Object> data = fixture(name), input = object(data.get("payload"));
      Path dir = directory(name), project = Files.createDirectory(dir.resolve("project"));
      Files.writeString(project.resolve("fixture-source.md"), (String) input.get("sourceText"));
      Workspace workspace = Workspace.create(project, "fixture-source-index");
      var intake = new io.karatelabs.ext.testflow.intake.SourceIntakeService(workspace).intake(
         io.karatelabs.ext.testflow.intake.IntakeRequest.documents(Path.of("fixture-source.md")));
      var source = intake.sourceManifest().document("fixture-source.md");
      Map<String,Object> actual = new LinkedHashMap<>();
      actual.put("sourceSha256", source.sha256());
      actual.put("headings", source.headings().stream().map(heading -> heading.text()).toList());
      actual.put("lines", source.headings().stream().map(heading -> heading.line()).toList());
      Path snapshot = project.resolve("fixture-pencil.json");
      Files.writeString(snapshot, Json.of(input.get("snapshot")).toString());
      var inventory = new io.karatelabs.ext.testflow.intake.PencilSnapshotImporter(project).importJson(snapshot);
      actual.put("nodes", inventory.pages().get(0).nodes().stream().map(node -> node.id()).toList());
      actual.put("penRejected", rejected(() -> new io.karatelabs.ext.testflow.intake.PencilSnapshotImporter(project)
         .importJson(project.resolve("never-read.pen"))));
      return result(name, data, actual, Map.of(), List.of(), dir);
   }

   public void verifySourceIntegrityDiscrimination() throws Exception {
      Path dir=directory("qa/integrity");
      Files.writeString(dir.resolve("fixture-source.txt"),"fixture=true\n合成库存规则\n");
      var source=ExportPublisher.snapshot(dir,"fixture-source.txt",LIMITS);
      GroupedCases grouped=new CaseGrouper().group(tree(payload("qa/mind-map")));
      Path maps=Files.createDirectory(dir.resolve("maps"));
      var refs=new MindMapExporter().write(grouped,maps,Map.of(),List.of(source));
      Path archive=Path.of(refs.get(0).path());
      String entry=MindMapExporter.attachmentName(0,source);
      ArtifactRef ref=new ArtifactRef(archive.getFileName().toString(),refs.get(0).sha256(),refs.get(0).size());
      ExportManifest manifest=new ExportManifest(maps,dir,maps,List.of(source),List.of(ref),List.of(),List.of(),LIMITS,
         List.of(new ExportManifest.ArchiveAttachment(ref.path(),entry,source)));
      assertEquals(List.of(),new ExportIntegrityValidator().validate(manifest));
      assertArrayEquals(Files.readAllBytes(dir.resolve("fixture-source.txt")),new SecureArchiveReader().read(archive,LIMITS).entry(entry));
      replaceZipText(archive,entry,"合成库存规则","被篡改的规则");
      assertTrue(codes(new ExportIntegrityValidator().validate(manifest)).contains("export.attachment.bytes"));
      Files.writeString(dir.resolve("fixture-source.txt"),"changed source");
      assertTrue(codes(new ExportIntegrityValidator().validate(manifest)).contains("export.source.digest"));
      byte[] bytes=Files.readAllBytes(archive); // corrupt central CRC; source digest failures are distinct
      for(int i=0;i+20<bytes.length;i++) if(bytes[i]==0x50 && bytes[i+1]==0x4b && bytes[i+2]==1 && bytes[i+3]==2) {bytes[i+16]^=1;break;}
      Path corrupt=dir.resolve("crc-corrupt.xmind");Files.write(corrupt,bytes);
      assertThrows(IllegalArgumentException.class,()->new SecureArchiveReader().read(corrupt,LIMITS));
   }

   public void verifyDisplayAndImportCorrections() throws Exception {
      Path dir=directory("qa/corrections");
      Map<String,Object> raw = payload("qa/small");
      object(raw.get("report_meta")).put("requirement_name", "../../夹具:*?");
      ClarificationReport report = ClarificationReport.from(raw);
      ArtifactRef first=new ClarificationXlsxExporter().write(report,dir);
      byte[] before=Files.readAllBytes(Path.of(first.path()));
      ArtifactRef second=new ClarificationXlsxExporter().write(report,dir);
      assertNotEquals(first.path(), second.path());
      assertArrayEquals(before, Files.readAllBytes(Path.of(first.path())));
      for (ArtifactRef ref : List.of(first, second)) {
         Path path = Path.of(ref.path());
         assertEquals(dir, path.getParent());
         assertFalse(path.getFileName().toString().matches(".*[?*:].*"));
         assertFalse(path.getFileName().toString().contains(".."));
      }
      ResolutionBatch batch=new ClarificationXlsxImporter().read(Path.of(first.path()));
      assertEquals("answered",batch.resolution("Q001").status());
      assertTrue(new ResolutionService(report).importAnswers(batch).question("Q001").isUnresolved());
      Path altered=dir.resolve("bad-headers.xlsx");Files.write(altered,before);
      replaceZipText(altered,"xl/worksheets/sheet1.xml","问题 ID","wrong ID");
      assertThrows(IllegalArgumentException.class,()->new ClarificationXlsxImporter().read(altered));
      GroupedCases grouped=new CaseGrouper().group(tree(payload("qa/mind-map")));
      new MindMapExporter().write(grouped,dir);
      Files.writeString(dir.resolve("browser-localStorage.json"),"{\"F-1\":\"通过\"}");
      List<ArtifactRef> after=new MindMapExporter().write(grouped,dir);
      assertEquals("未执行",grouped.cases().get(0).executionResult());
      String content=new String(new SecureArchiveReader().read(Path.of(after.get(0).path()),LIMITS).entry("content.json"),StandardCharsets.UTF_8);
      assertTrue(content.contains("执行结果：未执行"));assertFalse(content.contains("执行结果：通过"));
   }

   private CompatibilityResult result(String name,Map<String,Object> fixture,Map<String,Object> actual,
      Map<String,String> differences,List<String> facts,Path directory) throws IOException {
      List<CompatibilityResult.FixtureRef> inputs=new ArrayList<>();
      inputs.add(new CompatibilityResult.FixtureRef(name,Boolean.TRUE.equals(fixture.get("fixture")),"fixture"));
      if(fixture.get("libraryInputs") instanceof List<?> library) for(Object row:library)
         inputs.add(new CompatibilityResult.FixtureRef(name+"/library",Boolean.TRUE.equals(object(row).get("fixture")),"library"));
      CompatibilityResult result=new CompatibilityResult(object(fixture.get("expected")),actual,differences,facts,inputs);
      Map<String,Object> report=new LinkedHashMap<>();report.put("fixture",name);report.put("fixtureOnly",true);
      report.put("provenance",fixture.get("provenance"));report.put("expected",result.expected());report.put("actual",result.actual());
      report.put("matches",result.allMatch());report.put("intentionalDifferences",differences);report.put("currentFacts",facts);
      report.put("referenceQa","separate development-only invocation; see reference-qa.json");
      Files.writeString(directory.resolve("comparison.json"),Json.of(report).toStringPretty()+"\n");
      return result;
   }

   public static Map<String,Object> fixture(String name) {
      try (InputStream in = ReferenceCompatibility.class.getResourceAsStream(
            "/test-flow-compat/" + name + ".json")) {
         if (in == null) throw new IllegalArgumentException("missing fixture " + name);
         return object(Json.parseStrict(new String(in.readAllBytes(), StandardCharsets.UTF_8)));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   public static Map<String,Object> payload(String name) {
      return object(fixture(name).get("payload"));
   }

   @SuppressWarnings("unchecked")
   public static Map<String,Object> object(Object value) {
      return (Map<String,Object>) value;
   }

   private static JsonNode tree(Object value) {
      return MAPPER.readTree(Json.of(value).toString());
   }

   private static List<String> codes(List<ValidationIssue> issues) {
      return issues.stream().map(ValidationIssue::code).toList();
   }

   private static JsonNode attached(JsonNode topic) {
      return topic.get("children").get("attached");
   }

   private static String correction(String id) {
      return (String) object(fixture("expected-differences").get(id)).get("correction");
   }

   private static Path directory(String name) throws IOException {
      Files.createDirectories(OUTPUT);
      return Files.createTempDirectory(OUTPUT, name.replace('/', '-') + "-");
   }

   private static Path repositoryRoot() {
      Path path = Path.of("").toAbsolutePath();
      while (path != null && !Files.exists(path.resolve(".git"))) path = path.getParent();
      if (path == null) throw new IllegalStateException("not a worktree");
      return path;
   }

   private static boolean rejected(Runnable action) {
      try {
         action.run();
         return false;
      } catch (IllegalArgumentException | DuplicateCaseException e) {
         return true;
      }
   }
   private static void collectObservedFacts(Object value, List<String> out) {
      for (Object row : (List<?>) value) {
         Map<String,Object> fact = object(row);
         assertNotEquals("library", fact.get("origin"));
         out.add((String) fact.get("fact"));
      }
   }
   /** Independent reference grammar, not a production validation substitute. */
   private static boolean validOutline(String text) {
      int level = 0;
      for (String line : text.lines().toList()) {
         if (line.isBlank()) continue;
         if (line.startsWith("#")) {
            int space = line.indexOf(' ');
            if (space < 1 || space > 4 || space > level + 1) return false;
            level = space;
         } else if (!line.startsWith("- ") || level != 4) {
            return false;
         }
      }
      return level == 4;
   }

   /** Independent ZIP CRC observation in addition to production SecureArchiveReader validation. */
   private static boolean crcValid(Path path) throws IOException {
      try (ZipFile zip = new ZipFile(path.toFile())) {
         for (var entries = zip.entries(); entries.hasMoreElements();) {
            ZipEntry entry = entries.nextElement();
            byte[] bytes = zip.getInputStream(entry).readAllBytes();
            CRC32 crc = new CRC32();
            crc.update(bytes);
            if (crc.getValue() != entry.getCrc() || bytes.length != entry.getSize()) return false;
         }
         return true;
      }
   }

   /** Test-only artifact fault injection: all untouched entries retain their original bytes. */
   public static void replaceZipText(Path path, String entry, String from, String to) {
      try {
         var entries = new SecureArchiveReader().read(path, LIMITS).entries();
         try (ZipOutputStream out = new ZipOutputStream(Files.newOutputStream(path))) {
            for (var item : entries.entrySet()) {
               out.putNextEntry(new ZipEntry(item.getKey()));
               byte[] bytes = item.getValue();
               if (item.getKey().equals(entry)) {
                  bytes = new String(bytes, StandardCharsets.UTF_8).replace(from, to)
                     .getBytes(StandardCharsets.UTF_8);
               }
               out.write(bytes);
               out.closeEntry();
            }
         }
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }
}
