package io.karatelabs.ext.testflow.report;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import io.karatelabs.ext.testflow.design.GroupedCases;
import io.karatelabs.ext.testflow.export.MindMapExporter;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.ext.testflow.export.XlsxSupport;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class ExecutionReportServiceTest {

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private final ExecutionReportService reports = new ExecutionReportService();

   @Test
   public void publicationFailureRestoresExistingSummaryAndRemovesOnlyNewPartialReports() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("publication").toPath(), "report");
      ReportRequest request = ReportFixtures.exportable(workspace);
      workspace.replaceAtomic("reports/test-report.json", "previous valid report".getBytes(StandardCharsets.UTF_8));
      workspace.replaceAtomic("reports/test-report.md", "previous markdown".getBytes(StandardCharsets.UTF_8));
      Files.createDirectory(workspace.resolve("reports/test-report.html"));
      org.junit.Assert.assertThrows(RuntimeException.class, () -> reports.export(request));
      assertTrue("previous summary must survive a later publication failure", Files.isRegularFile(workspace.resolve("reports/test-report.json")));
      assertEquals("previous valid report", Files.readString(workspace.resolve("reports/test-report.json")));
      assertEquals("previous markdown", Files.readString(workspace.resolve("reports/test-report.md")));
      assertTrue(Files.isDirectory(workspace.resolve("reports/test-report.html")));
      assertFalse(Files.exists(workspace.resolve("reports/test-report.xlsx")));
   }

   @Test
   public void blockedApprovedCasePreventsOverallPass() {
      TestReport report = reports.build(ReportFixtures.oneGreenOneBlocked());
      assertEquals("INCOMPLETE", report.testVerdict());
      assertEquals(2, report.uniqueApprovedCaseCount());
      assertEquals(1, report.blockedCount());
   }

   @Test
   public void unimplementedApprovedCaseStaysInTheDenominatorAndPreventsPass() {
      TestReport report = reports.build(ReportFixtures.oneGreenOneUnimplemented());
      assertEquals("INCOMPLETE", report.testVerdict());
      assertEquals(2, report.uniqueApprovedCaseCount());
      assertEquals(1, report.unimplementedCount());
      assertEquals(1, report.notRunCount());
   }

   @Test
   public void auxiliaryAnalysesAndRepairsAreCountedSeparatelyWithReviewStatusAndGaps() {
      TestReport report = reports.build(ReportFixtures.withAuxiliaryAndRepair());
      @SuppressWarnings("unchecked")
      Map<String, Object> repairs = (Map<String, Object>) report.sections()
         .get("9-failures-repairs");
      assertEquals(1, ((List<?>) repairs.get("repairs")).size());
      assertTrue(repairs.toString().contains("flaky: run-1 disclosed"));
      assertTrue(repairs.toString().contains("automation-defect"));
      @SuppressWarnings("unchecked")
      Map<String, Object> auxiliary = (Map<String, Object>) report.sections()
         .get("10-auxiliary");
      assertEquals(1, ((List<?>) auxiliary.get("analyses")).size());
      assertTrue(auxiliary.toString().contains("unreviewed"));
      assertTrue(auxiliary.toString().contains("evidence.gap:console-log"));
      assertEquals(2, report.uniqueApprovedCaseCount());
   }

   @Test
   public void everyApprovedCasePassesBeforeTheBusinessVerdictCanPass() {
      TestReport report = reports.build(ReportFixtures.allGreen());
      assertEquals("PASS", report.testVerdict());
      assertEquals(2, report.uniqueApprovedCaseCount());
      assertEquals(2, report.passedCount());
      assertEquals(0, report.blockedCount());
      assertEquals(0, report.notRunCount());
   }

   @Test
   public void mockOnlyTechnicalGreenIsPendingAndDisclosedNotCountedAsBusinessPass() {
      TestReport report = reports.build(ReportFixtures.oneMockOnlyPending());
      assertEquals("INCOMPLETE", report.testVerdict());
      assertEquals(1, report.pendingCount());
      assertEquals(0, report.passedCount());
      assertEquals(1, report.mockModelOracleOnlyCount());
   }

   @Test
   public void callerLabeledMockGreenIsDowngradedInsteadOfBecomingABusinessPass() {
      TestReport report = reports.build(ReportFixtures.passWithMockQualifier());
      assertEquals("INCOMPLETE", report.testVerdict());
      assertEquals(0, report.passedCount());
      assertEquals(1, report.pendingCount());
      assertEquals("待定", report.cases().get(0).executionResult());
      assertEquals(1, report.mockModelOracleOnlyCount());
   }

   @Test
   public void caseScenarioStepAssertionRunAndUniqueCountsStayDistinct() {
      TestReport report = reports.build(ReportFixtures.distinctCounts());
      assertEquals(2, report.uniqueApprovedCaseCount());
      assertEquals(3, report.executedUniqueCaseCount());
      assertEquals(3, report.scenarioCount());
      assertEquals(5, report.stepCount());
      assertEquals(3, report.assertionCount());
      assertEquals(2, report.runCount());
   }

   @Test
   public void directBuildDoesNotPublishAnUnverifiedBugAsTrusted() {
      TestReport report = reports.build(ReportFixtures.oneProductRedWithBug());
      assertEquals(1, report.failedCount());
      assertEquals(0, report.bugs().size());
      assertTrue(report.notCreatedBugs().toString().contains("untrusted"));
      assertTrue(report.integrityIssues().toString().contains("integrity.bug.untrusted"));
   }

   @Test
   public void bugRejectionsStayVisibleWithoutBecomingBugs() {
      ReportRequest base = ReportFixtures.oneGreenOneBlocked();
      ReportRequest request = new ReportRequest(base.flowId(), base.workspace(),
         base.outputDir(), base.cases(), base.bugs(),
         List.of(new ReportRequest.BugRejection("USR-002", "", "inconclusive",
            "no current formal product-defect-candidate diagnosis")),
         base.summary(), base.repairs(), base.analyses(), base.integrityIssues());
      TestReport report = reports.build(request);
      assertEquals(0, report.bugs().size());
      assertEquals(1, report.notCreatedBugs().size());
      assertTrue(report.sections().get("11-bugs").toString().contains("inconclusive"));
   }

   @Test
   public void integrityDigestOrLinkFailurePreventsASuccessSummary() {
      TestReport report = reports.build(ReportFixtures.integrityFailure());
      assertEquals("INCOMPLETE", report.testVerdict());
      assertFalse(report.integrityIssues().isEmpty());
   }

   @Test
   public void exportWritesJsonMarkdownOfflineHtmlXlsxAndNativeLinks() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("project").toPath(),
         "flow-report-export");
      ReportRequest request = ReportFixtures.exportable(workspace);
      TestReport report = reports.build(request);
      assertEquals("PASS", report.testVerdict());

      List<ArtifactRef> refs = reports.export(request);
      List<String> names = refs.stream().map(ArtifactRef::path).toList();
      for (String expected : List.of(
            "reports/test-report.json",
            "reports/test-report.md",
            "reports/test-report.html",
            "reports/test-report.xlsx",
            "reports/karate/junit.xml",
            "reports/karate/flow-summary.json",
            "reports/karate/native/run-green-1/karate-summary.html",
            "reports/coverage/coverage.json",
            "reports/traceability/traceability.json",
            "reports/traceability/traceability.csv")) {
         assertTrue(expected + " in " + names, names.contains(expected));
         assertTrue(Files.isRegularFile(workspace.resolve(expected)));
      }
      for (ArtifactRef ref : refs) {
         byte[] bytes = Files.readAllBytes(workspace.resolve(ref.path()));
         assertEquals(ref.sha256(), Sha256.a(bytes));
         assertEquals(ref.size(), bytes.length);
      }

      JsonNode json = MAPPER.readTree(workspace.resolve("reports/test-report.json"));
      assertEquals("PASS", json.get("testVerdict").asText());
      assertEquals(2, json.get("counts").get("uniqueApprovedCases").asInt());
      assertEquals("1-inputs", json.get("sections").propertyNames().iterator().next());
      assertEquals(11, json.get("sections").size());
      assertFalse(json.get("sections").toString().contains("hypothesisAsFact"));

      String markdown = Files.readString(workspace.resolve("reports/test-report.md"));
      for (String section : List.of("输入文档/图片 hash 和审批版本", "准入结论", "用例分布",
            "实际结果", "authoring/dry-run/formal", "链接", "Requirement matrix",
            "环境", "失败分类", "辅助分析", "Bug 草稿")) {
         assertTrue(section, markdown.contains(section));
      }

      String html = Files.readString(workspace.resolve("reports/test-report.html"));
      assertTrue(html.startsWith("<!DOCTYPE html>"));
      assertTrue(html.contains("Content-Security-Policy"));
      assertTrue(html.contains("default-src 'none'"));
      assertFalse(html.toLowerCase().contains("<script src"));
      assertFalse(html.toLowerCase().contains("<link"));
      assertFalse(html.toLowerCase().contains("<img"));

      XlsxSupport.validatePackage(
         Files.readAllBytes(workspace.resolve("reports/test-report.xlsx")),
         io.karatelabs.ext.testflow.core.ArtifactLimits.defaults());
      String junit = Files.readString(workspace.resolve("reports/karate/junit.xml"));
      assertTrue(junit.contains("<testsuite"));
      assertTrue(junit.contains("USR-001"));
      JsonNode coverage = MAPPER.readTree(workspace.resolve("reports/coverage/coverage.json"));
      assertEquals("karate-test-flow-coverage/v1", coverage.get("schema").asText());
      JsonNode traceability = MAPPER.readTree(
         workspace.resolve("reports/traceability/traceability.json"));
      assertEquals(2, traceability.get("rows").size());
   }

   @Test
   public void exportedTextAndWorkbookAreRedactedAndHtmlEscaped() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("project-untrusted").toPath(),
         "flow-report-untrusted");
      ReportRequest request = ReportFixtures.untrustedAndSecretBearing();
      ReportRequest withWorkspace = new ReportRequest(request.flowId(), workspace,
         request.outputDir(), request.cases(), request.bugs(), request.notCreatedBugs(),
         request.summary(), request.repairs(), request.analyses(), request.integrityIssues());
      reports.export(withWorkspace);

      String json = Files.readString(workspace.resolve("reports/test-report.json"));
      String md = Files.readString(workspace.resolve("reports/test-report.md"));
      String html = Files.readString(workspace.resolve("reports/test-report.html"));
      byte[] xlsx = Files.readAllBytes(workspace.resolve("reports/test-report.xlsx"));
      for (String text : List.of(json, md, html)) {
         assertFalse(text.contains(io.karatelabs.ext.testflow.bug.BugFixtures.SECRET_VALUE));
      }
      assertFalse(new String(xlsx, StandardCharsets.UTF_8)
         .contains(io.karatelabs.ext.testflow.bug.BugFixtures.SECRET_VALUE));
      assertFalse(html.contains("<script>alert('x')</script>"));
      assertTrue(html.contains("&lt;script&gt;alert"));
   }

   @Test
   public void digestOrMissingEvidenceFailureIsDisclosedAndCannotExportASuccessVerdict()
      throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("project-tampered").toPath(),
         "flow-report-tampered");
      ReportRequest base = ReportFixtures.exportable(workspace);
      ReportRequest.CaseInput original = base.cases().get(0);
      ArtifactRef wrong = new ArtifactRef(original.evidenceRefs().get(0).path(),
         "f".repeat(64), original.evidenceRefs().get(0).size());
      ReportRequest.CaseInput tampered = new ReportRequest.CaseInput(original.approvedCase(),
         original.execution(), original.scriptRef(), original.scenarioIds(),
         original.assertionIds(), List.of(wrong), original.automationStatus(),
         original.technicalValidation(), original.blocked(), original.unimplemented(),
         original.mockModelOracleTechnicalGreen(), original.bugId(), original.disclosures());
      List<ReportRequest.CaseInput> cases = new ArrayList<>(base.cases());
      cases.set(0, tampered);
      ReportRequest request = new ReportRequest(base.flowId(), base.workspace(),
         base.outputDir(), cases, base.bugs(), base.notCreatedBugs(), base.summary(),
         base.repairs(), base.analyses(), base.integrityIssues());

      reports.export(request);
      JsonNode json = MAPPER.readTree(workspace.resolve("reports/test-report.json"));
      assertEquals("INCOMPLETE", json.get("testVerdict").asText());
      assertTrue(json.get("integrityIssues").toString().contains("integrity.digest"));
   }

   @Test
   public void configuredCatalogRefusesOrdinaryNativeSecretWithoutRewritingOriginals() throws Exception {
      Workspace workspace=Workspace.create(temp.newFolder("configured-native").toPath(),"configured-native");
      String generated=java.util.UUID.randomUUID().toString();
      var catalog=new io.karatelabs.ext.agent.llm.SecretRedactor(()->Map.of("LOCAL_TEST_CREDENTIAL",generated));
      byte[] original=("<html><body>ordinary value "+generated+"</body></html>").getBytes(StandardCharsets.UTF_8);
      var exported=new ExecutionReportService(io.karatelabs.ext.testflow.core.ArtifactLimits.defaults(),catalog)
         .exportWithReport(ReportFixtures.exportable(workspace,original));
      assertEquals("INCOMPLETE",exported.report().testVerdict());
      assertTrue(exported.report().integrityIssues().toString().contains("native.karate.artifact.secret"));
      assertFalse(Files.exists(workspace.resolve("reports/karate/native/run-green-1/karate-summary.html")));
      org.junit.Assert.assertArrayEquals(original,Files.readAllBytes(workspace.resolve("runs/run-green-1/karate-summary.html")));
      for(ArtifactRef ref:exported.artifacts()) assertFalse("configured value leaked in report",new String(Files.readAllBytes(workspace.resolve(ref.path())),StandardCharsets.UTF_8).contains(generated));
   }

   @Test
   public void secretBearingNativeBytesAreNotMirroredOrRewritten() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("project-native-secret").toPath(), "flow-native-secret");
      byte[] original = "<html><body>password=RAW_NATIVE_VALUE</body></html>".getBytes(StandardCharsets.UTF_8);
      ReportRequest request = ReportFixtures.exportable(workspace, original);
      var exported = reports.exportWithReport(request);
      assertEquals("INCOMPLETE", exported.report().testVerdict());
      assertTrue(exported.report().integrityIssues().toString().contains("native.karate.artifact.secret"));
      assertFalse(Files.exists(workspace.resolve("reports/karate/native/run-green-1/karate-summary.html")));
      org.junit.Assert.assertArrayEquals(original, Files.readAllBytes(workspace.resolve("runs/run-green-1/karate-summary.html")));
      for (ArtifactRef ref : exported.artifacts()) assertFalse(new String(Files.readAllBytes(workspace.resolve(ref.path())),
         StandardCharsets.UTF_8).contains("RAW_NATIVE_VALUE"));
   }

   @Test
   public void projectFileCannotSubstituteForMissingWorkspaceEvidence() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("project-shadow").toPath(), "flow-shadow");
      ReportRequest request = ReportFixtures.exportable(workspace);
      ArtifactRef ref = request.cases().get(0).evidenceRefs().get(0);
      byte[] bytes = Files.readAllBytes(workspace.resolve(ref.path()));
      Files.delete(workspace.resolve(ref.path()));
      Path shadow = workspace.projectRoot().resolve(ref.path());
      Files.createDirectories(shadow.getParent());
      Files.write(shadow, bytes);
      var exported = reports.exportWithReport(request);
      assertTrue(exported.report().integrityIssues().toString(),
         exported.report().integrityIssues().stream().anyMatch(issue -> issue.equals("integrity.missing:" + ref.path())));
      org.junit.Assert.assertArrayEquals(bytes, Files.readAllBytes(shadow));
   }

   @Test
   public void missingEvidenceLinkIsDisclosedAndCannotExportASuccessVerdict() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("project-missing-link").toPath(),
         "flow-report-missing-link");
      ReportRequest base = ReportFixtures.exportable(workspace);
      ReportRequest.CaseInput original = base.cases().get(0);
      ArtifactRef missing = new ArtifactRef("runs/missing-evidence.json", "e".repeat(64), 0);
      ReportRequest.CaseInput broken = new ReportRequest.CaseInput(original.approvedCase(),
         original.execution(), original.scriptRef(), original.scenarioIds(),
         original.assertionIds(), List.of(missing), original.automationStatus(),
         original.technicalValidation(), original.blocked(), original.unimplemented(),
         original.mockModelOracleTechnicalGreen(), original.bugId(), original.disclosures());
      List<ReportRequest.CaseInput> cases = new ArrayList<>(base.cases());
      cases.set(0, broken);
      ReportRequest request = new ReportRequest(base.flowId(), base.workspace(),
         base.outputDir(), cases, base.bugs(), base.notCreatedBugs(), base.summary(),
         base.repairs(), base.analyses(), base.integrityIssues());

      reports.export(request);
      JsonNode json = MAPPER.readTree(workspace.resolve("reports/test-report.json"));
      assertEquals("INCOMPLETE", json.get("testVerdict").asText());
      assertTrue(json.get("integrityIssues").toString().contains("integrity.missing"));
   }

   @Test
   public void mindMapOverlayComesOnlyFromFormalResultAndBugSidecars() throws Exception {
      GroupedCases grouped = DesignFixtures.groupedOneCase();
      String caseId = grouped.cases().get(0).caseId();
      Path dir = temp.newFolder("overlay").toPath();
      Map<String, MindMapExporter.Overlay> overlays = new LinkedHashMap<>();
      overlays.put(caseId, new MindMapExporter.Overlay("不通过", "BUG-ABC123", "qa-owner"));

      List<ArtifactRef> refs = new MindMapExporter().write(grouped, dir, overlays);
      Map<String, byte[]> entries = zip(Path.of(refs.get(0).path()));
      String content = new String(entries.get("content.json"), StandardCharsets.UTF_8);
      assertTrue(content.contains("不通过"));
      assertTrue(content.contains("BUG-ABC123"));
      assertTrue(content.contains("qa-owner"));
      String html = Files.readString(Path.of(refs.get(2).path()), StandardCharsets.UTF_8);
      assertTrue(html.contains("不通过"));
      assertTrue(html.contains("BUG-ABC123"));
      assertTrue(html.contains("qa-owner"));

      Path plain = temp.newFolder("plain").toPath();
      List<ArtifactRef> plainRefs = new MindMapExporter().write(grouped, plain);
      String plainContent = new String(zip(Path.of(plainRefs.get(0).path()))
         .get("content.json"), StandardCharsets.UTF_8);
      assertFalse(plainContent.contains("BUG-ABC123"));
   }

   @Test
   public void junitIsWellFormedForQuoteBearingValuesAndCsvXlsxAreFormulaHardened()
      throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("project-formula").toPath(),
         "flow-report-formula");
      ReportRequest base = ReportFixtures.exportable(workspace);
      ReportRequest.CaseInput original = base.cases().get(0);
      CanonicalCase approved = original.approvedCase();
      CanonicalCase untrusted = new CanonicalCase(approved.caseId(), "module \"quoted\"",
         "=1+1", approved.preconditions(), approved.steps(), approved.expectedResult(),
         approved.priority(), approved.executionResult(), approved.caseSet(), approved.gap(),
         approved.metadata());
      ReportRequest.CaseInput changed = new ReportRequest.CaseInput(untrusted,
         original.execution(), "=SUM(1,1)", original.scenarioIds(), original.assertionIds(),
         original.evidenceRefs(), original.automationStatus(), original.technicalValidation(),
         original.blocked(), original.unimplemented(), original.mockModelOracleTechnicalGreen(),
         original.bugId(), original.disclosures());
      List<ReportRequest.CaseInput> cases = new ArrayList<>(base.cases());
      cases.set(0, changed);
      ReportRequest request = new ReportRequest(base.flowId(), workspace, base.outputDir(), cases,
         base.bugs(), base.notCreatedBugs(), base.summary(), base.repairs(), base.analyses(),
         base.integrityIssues());
      reports.export(request);

      javax.xml.parsers.DocumentBuilderFactory factory =
         javax.xml.parsers.DocumentBuilderFactory.newInstance();
      factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
      factory.newDocumentBuilder().parse(workspace.resolve("reports/karate/junit.xml").toFile());
      String csv = Files.readString(workspace.resolve("reports/traceability/traceability.csv"));
      assertTrue(csv, csv.contains("'=SUM(1,1)"));
      Map<String, byte[]> xlsx = zip(workspace.resolve("reports/test-report.xlsx"));
      String sheet = new String(xlsx.get("xl/worksheets/sheet2.xml"), StandardCharsets.UTF_8);
      assertTrue(sheet, sheet.contains("=1+1"));
      assertFalse("formula cells must remain inline strings", sheet.contains("<f>"));
   }

   @Test
   public void nativeReportClosureIsExportedWithRunRelativeLayout() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("native-closure").toPath(),
         "flow-native-closure");
      byte[] legacy = "<html>summary</html>".getBytes(StandardCharsets.UTF_8);
      byte[] index = "<html>index</html>".getBytes(StandardCharsets.UTF_8);
      byte[] feature = "<html>feature</html>".getBytes(StandardCharsets.UTF_8);
      byte[] css = "body{margin:0}".getBytes(StandardCharsets.UTF_8);
      byte[] svg = "<svg/>".getBytes(StandardCharsets.UTF_8);
      Map<String, byte[]> files = new LinkedHashMap<>();
      files.put("runs/run-green-1/karate-summary.html", legacy);
      files.put("runs/run-green-1/index.html", index);
      files.put("runs/run-green-1/feature-html/USR-001.html", feature);
      files.put("runs/run-green-1/res/karate-report.css", css);
      files.put("runs/run-green-1/res/icons/karate-logo.svg", svg);
      var exported = reports.exportWithReport(nativeClosureRequest(workspace, "run-green-1", files));

      assertEquals("PASS", exported.report().testVerdict());
      String base = "reports/karate/native/run-green-1/";
      assertArrayEquals(legacy, Files.readAllBytes(workspace.resolve(base + "karate-summary.html")));
      assertArrayEquals(index, Files.readAllBytes(workspace.resolve(base + "index.html")));
      assertArrayEquals(feature,
         Files.readAllBytes(workspace.resolve(base + "feature-html/USR-001.html")));
      assertArrayEquals(css, Files.readAllBytes(workspace.resolve(base + "res/karate-report.css")));
      assertArrayEquals(svg,
         Files.readAllBytes(workspace.resolve(base + "res/icons/karate-logo.svg")));
      for (ArtifactRef ref : exported.artifacts()) {
         byte[] bytes = Files.readAllBytes(workspace.resolve(ref.path()));
         assertEquals(ref.sha256(), Sha256.a(bytes));
      }
   }

   @Test
   public void exportedNativeFeatureResolvesRunnerEmbedAndDisclosesMissingReceipt() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("native-embed").toPath(), "flow-native-embed");
      Files.writeString(workspace.projectRoot().resolve("attachment.feature"), """
         Feature: Local report attachment
         Scenario: Record native attachment
         * eval karate.embed('owned report attachment', 'text/plain', 'evidence')
         * match 1 == 1
         """);
      var gateway = new io.karatelabs.ext.testflow.execution.KarateRunGateway(workspace.projectRoot());
      gateway.suite(io.karatelabs.ext.testflow.execution.SuiteRequest.builder().runId("run-green-1")
         .paths("attachment.feature").origin("authoring").mode("authoring").build());
      var nativeRun = gateway.readEvidence("run-green-1");
      var embed = nativeRun.artifacts().stream().filter(ref -> ref.path().contains("/embeds/")).findFirst().orElseThrow();
      Map<String, byte[]> files = new LinkedHashMap<>();
      for (var artifact : nativeRun.artifacts()) {
         files.put(artifact.path(), Files.readAllBytes(workspace.projectRoot().resolve(artifact.path())));
      }
      var first = reports.exportWithReport(nativeClosureRequest(workspace, "run-green-1", files));
      String mirrored = "reports/karate/native/" + embed.path().substring("runs/".length());
      assertEquals(first.report().integrityIssues().toString(), "PASS", first.report().testVerdict());
      assertArrayEquals(files.get(embed.path()), Files.readAllBytes(workspace.resolve(mirrored)));
      var parser = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder();
      var junitFile = workspace.resolve("reports/karate/junit.xml").toFile();
      var greenSuite = parser.parse(junitFile).getDocumentElement();
      assertEquals("1", greenSuite.getAttribute("tests"));
      assertEquals("0", greenSuite.getAttribute("errors"));
      assertEquals(0, greenSuite.getElementsByTagName("error").getLength());

      byte[] embedBytes = files.remove(embed.path());
      var second = reports.exportWithReport(nativeClosureRequest(workspace, "run-green-1", files));
      assertEquals("INCOMPLETE", second.report().testVerdict());
      assertTrue(second.report().integrityIssues().toString().contains("native.karate.artifact.dependency"));
      assertFalse(Files.exists(workspace.resolve(mirrored)));
      var suite = parser.parse(junitFile).getDocumentElement();
      assertEquals(1, second.report().passedCount());
      assertEquals("2", suite.getAttribute("tests"));
      assertEquals(2, suite.getElementsByTagName("testcase").getLength());
      assertEquals("0", suite.getAttribute("failures"));
      assertEquals("0", suite.getAttribute("skipped"));
      assertEquals("1", suite.getAttribute("errors"));
      var errors = suite.getElementsByTagName("error");
      assertEquals(1, errors.getLength());
      assertEquals("report integrity", errors.item(0).getParentNode().getAttributes().getNamedItem("name").getNodeValue());
      assertEquals(String.join("\n", second.report().integrityIssues()), errors.item(0).getTextContent());

      files.put(embed.path(), embedBytes);
      String featurePage = files.keySet().stream().filter(path -> path.contains("/feature-html/")).findFirst().orElseThrow();
      files.remove(featurePage);
      var third = reports.exportWithReport(nativeClosureRequest(workspace, "run-green-1", files));
      assertEquals("INCOMPLETE", third.report().testVerdict());
      assertTrue(third.report().integrityIssues().toString()
         .contains("native.karate.artifact.dependency:run-green-1/karate-summary.html"));
   }

   @Test
   public void nativeExportOmitsActiveAttachmentAndThePageThatWouldRenderIt() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("native-active").toPath(), "flow-native-active");
      byte[] legacy = "<html>summary</html>".getBytes(StandardCharsets.UTF_8);
      byte[] attachment = "<p>Local HTML attachment</p>".getBytes(StandardCharsets.UTF_8);
      String featurePath = "runs/run-green-1/feature-html/fixture.html";
      String attachmentPath = "runs/run-green-1/embeds/fixture.html";
      byte[] feature = """
         <script id="karate-data" type="application/json">
         {"steps":[{"embeds":[{"parts":[{"mime":"text/html","file":"fixture.html"}]}]}]}
         </script>
         """.getBytes(StandardCharsets.UTF_8);
      var request = nativeClosureRequest(workspace, "run-green-1", Map.of(
         "runs/run-green-1/karate-summary.html", legacy, featurePath, feature, attachmentPath, attachment));
      var exported = reports.exportWithReport(request);
      assertEquals("INCOMPLETE", exported.report().testVerdict());
      assertTrue(exported.report().integrityIssues().toString().contains("native.karate.artifact.unsupported-attachment"));
      assertArrayEquals(attachment, Files.readAllBytes(workspace.resolve(attachmentPath)));
      assertFalse(Files.exists(workspace.resolve("reports/karate/native/run-green-1/embeds/fixture.html")));
      assertFalse(Files.exists(workspace.resolve("reports/karate/native/run-green-1/feature-html/fixture.html")));
   }

   @Test
   public void activeMimeWithAnAllowedFilenameIsNotPublished() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("native-active-mime").toPath(), "flow-native-active-mime");
      byte[] feature = """
         <script id="karate-data" type="application/json">
         {"steps":[{"embeds":[{"parts":[{"mime":"text/html","url":"embeds/fixture.txt"}]}]}]}
         </script>
         """.getBytes(StandardCharsets.UTF_8);
      byte[] attachment = "<p>Local HTML fixture</p>".getBytes(StandardCharsets.UTF_8);
      var request = nativeClosureRequest(workspace, "run-green-1", Map.of(
         "runs/run-green-1/karate-summary.html", "<html>summary</html>".getBytes(StandardCharsets.UTF_8),
         "runs/run-green-1/feature-html/fixture.html", feature,
         "runs/run-green-1/embeds/fixture.txt", attachment));

      var result = reports.exportWithReport(request);
      assertEquals("INCOMPLETE", result.report().testVerdict());
      assertTrue(result.report().integrityIssues().toString().contains("native.karate.artifact.unsupported-attachment"));
      assertFalse(Files.exists(workspace.resolve("reports/karate/native/run-green-1/feature-html/fixture.html")));
      assertFalse(Files.exists(workspace.resolve("reports/karate/native/run-green-1/embeds/fixture.txt")));
      assertArrayEquals(attachment, Files.readAllBytes(workspace.resolve("runs/run-green-1/embeds/fixture.txt")));
   }

   @Test
   public void nativeExportDisclosesMissingTimelineAndIndexTargets() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("native-entry-links").toPath(), "flow-native-entry-links");
      byte[] timeline = """
         <script id="karate-data" type="application/json">
         {"scenarios":[{"featureHtmlName":"fixture","refId":"scenario-1"}]}
         </script>
         """.getBytes(StandardCharsets.UTF_8);
      var request = nativeClosureRequest(workspace, "run-green-1", Map.of(
         "runs/run-green-1/index.html", "<a href=\"karate-summary.html\">Summary</a>".getBytes(StandardCharsets.UTF_8),
         "runs/run-green-1/karate-timeline.html", timeline));

      var result = reports.exportWithReport(request);
      assertEquals("INCOMPLETE", result.report().testVerdict());
      String issues = result.report().integrityIssues().toString();
      assertTrue(issues.contains("native.karate.artifact.dependency:run-green-1/index.html"));
      assertTrue(issues.contains("native.karate.artifact.dependency:run-green-1/karate-timeline.html"));
   }

   @Test
   public void nativeDependencyScanIgnoresLinkLikeReportTextAndChecksActualMarkup() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("native-link-text").toPath(), "flow-native-link-text");
      String page = """
         <html><body><script id="karate-data" type="application/json">
         {"steps":[{"text":"Link help says href='next.html'"}]}
         </script></body></html>
         """;
      Map<String, byte[]> files = new LinkedHashMap<>();
      files.put("runs/run-green-1/karate-summary.html", "<html>summary</html>".getBytes(StandardCharsets.UTF_8));
      files.put("runs/run-green-1/feature-html/fixture.html", page.getBytes(StandardCharsets.UTF_8));
      assertEquals("PASS", reports.exportWithReport(nativeClosureRequest(workspace, "run-green-1", files)).report().testVerdict());

      files.put("runs/run-green-1/feature-html/fixture.html",
         page.replace("</body>", "<a href='next.html'>Next</a></body>").getBytes(StandardCharsets.UTF_8));
      var missing = reports.exportWithReport(nativeClosureRequest(workspace, "run-green-1", files));
      assertEquals("INCOMPLETE", missing.report().testVerdict());
      assertTrue(missing.report().integrityIssues().toString()
         .contains("native.karate.artifact.dependency:run-green-1/feature-html/fixture.html"));
   }

   @Test
   public void nativeExportChecksReportRelativeAttachmentLinks() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("native-linked").toPath(), "flow-native-linked");
      byte[] feature = """
         <script id="karate-data" type="application/json">
         {"steps":[{"embeds":[{"parts":[{"mime":"text/plain","url":"embeds/notes.txt"}]}]}]}
         </script>
         """.getBytes(StandardCharsets.UTF_8);
      Map<String, byte[]> files = new LinkedHashMap<>();
      files.put("runs/run-green-1/karate-summary.html", "<html>summary</html>".getBytes(StandardCharsets.UTF_8));
      files.put("runs/run-green-1/feature-html/fixture.html", feature);
      files.put("runs/run-green-1/embeds/notes.txt", "Local report notes".getBytes(StandardCharsets.UTF_8));
      assertEquals("PASS", reports.exportWithReport(nativeClosureRequest(workspace, "run-green-1", files)).report().testVerdict());
      files.remove("runs/run-green-1/embeds/notes.txt");
      var missing = reports.exportWithReport(nativeClosureRequest(workspace, "run-green-1", files));
      assertEquals("INCOMPLETE", missing.report().testVerdict());
      assertTrue(missing.report().integrityIssues().toString()
         .contains("native.karate.artifact.dependency:run-green-1/feature-html/fixture.html"));
   }

   @Test
   public void nativeExportCannotRetireAnUnownedCustomDirectory() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("unowned-native").toPath(), "flow-unowned-native");
      var base = ReportFixtures.exportable(workspace);
      var request = new ReportRequest(base.flowId(), workspace, "reports/custom", base.cases(),
         base.bugs(), base.notCreatedBugs(), base.summary(), base.repairs(), base.analyses(), base.integrityIssues());
      Path directory = Files.createDirectories(workspace.resolve("reports/custom/karate/native"));
      Path previous = Files.writeString(directory.resolve("local-notes.txt"), "keep the user's notes");
      var failure = org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> reports.export(request));
      assertTrue(failure.getMessage().contains("no ownership receipt"));
      assertEquals("keep the user's notes", Files.readString(previous));
      assertFalse(Files.exists(workspace.resolve("reports/custom/test-report.json")));
   }

   @Test
   public void tighteningRedactionRetiresNativeOutputFromThePreviousPublication() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("native-re-export").toPath(), "flow-native-re-export");
      byte[] original = "<html><body>ordinary local fixture value</body></html>".getBytes(StandardCharsets.UTF_8);
      var request = ReportFixtures.exportable(workspace, original);
      String mirrored = "reports/karate/native/run-green-1/karate-summary.html";
      reports.export(request);
      assertArrayEquals(original, Files.readAllBytes(workspace.resolve(mirrored)));

      var stricter = new ExecutionReportService(io.karatelabs.ext.testflow.core.ArtifactLimits.defaults(),
         text -> text.replace("ordinary local fixture value", "‹masked›"));
      Path blocked = workspace.resolve("reports/test-report.xlsx");
      Files.delete(blocked);
      Files.createDirectory(blocked);
      org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> stricter.exportWithReport(request));
      assertArrayEquals(original, Files.readAllBytes(workspace.resolve(mirrored)));
      Files.delete(blocked);

      var result = stricter.exportWithReport(request);
      assertEquals("INCOMPLETE", result.report().testVerdict());
      assertFalse(Files.exists(workspace.resolve(mirrored)));
      assertArrayEquals(original, Files.readAllBytes(workspace.resolve("runs/run-green-1/karate-summary.html")));
   }

   @Test
   public void nativeExportDisclosesAggregateByteLimitBeforeLoadingAnotherArtifact() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("native-total-limit").toPath(), "flow-native-total-limit");
      var defaults = io.karatelabs.ext.testflow.core.ArtifactLimits.defaults();
      var tightened = new io.karatelabs.ext.testflow.core.ArtifactLimits(defaults.maxFiles(),
         defaults.maxImageBytes(), defaults.maxImagePixels(), defaults.maxWorkbookBytes(),
         defaults.maxArchiveExpansionRatio(), 1024 * 1024, defaults.maxAttachments());
      byte[] asset = "local fixture data\n".repeat(35_000).getBytes(StandardCharsets.UTF_8);
      Map<String, byte[]> files = new LinkedHashMap<>();
      files.put("runs/run-green-1/karate-summary.html", "<html>summary</html>".getBytes(StandardCharsets.UTF_8));
      files.put("runs/run-green-1/res/first.txt", asset);
      files.put("runs/run-green-1/res/second.txt", asset);
      var result = new ExecutionReportService(tightened).exportWithReport(nativeClosureRequest(workspace, "run-green-1", files));

      assertEquals("INCOMPLETE", result.report().testVerdict());
      assertTrue(result.report().integrityIssues().toString().contains("native.karate.artifact.limit:runs/run-green-1/res/second.txt"));
      assertTrue(Files.isRegularFile(workspace.resolve("reports/karate/native/run-green-1/res/first.txt")));
      assertFalse(Files.exists(workspace.resolve("reports/karate/native/run-green-1/res/second.txt")));
   }

   @Test
   public void nativePathsOutsideTheDeclaredClosureAreNotExported() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("native-shape").toPath(),
         "flow-native-shape");
      Map<String, byte[]> files = new LinkedHashMap<>();
      files.put("runs/run-green-1/karate-summary.html",
         "<html>summary</html>".getBytes(StandardCharsets.UTF_8));
      files.put("runs/run-green-1/other/deep.html",
         "<html>other</html>".getBytes(StandardCharsets.UTF_8));
      files.put("runs/run-green-1/feature-html/deep/nested.html",
         "<html>nested</html>".getBytes(StandardCharsets.UTF_8));
      var exported = reports.exportWithReport(nativeClosureRequest(workspace, "run-green-1", files));

      assertEquals("PASS", exported.report().testVerdict());
      String base = "reports/karate/native/run-green-1/";
      assertTrue(Files.isRegularFile(workspace.resolve(base + "karate-summary.html")));
      assertFalse(Files.exists(workspace.resolve(base + "other/deep.html")));
      assertFalse(Files.exists(workspace.resolve(base + "feature-html/deep/nested.html")));
      assertFalse(Files.exists(workspace.resolve(base + "feature-html")));
   }

   @Test
   public void packagedPrismBytesAreMirroredForNativeFeaturePages() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("native-prism").toPath(), "flow-native-prism");
      byte[] prism = bundledPrism();
      var exported = reports.exportWithReport(nativeClosureRequest(workspace, "run-green-1",
         Map.of("runs/run-green-1/karate-summary.html", "<html>summary</html>".getBytes(StandardCharsets.UTF_8),
            "runs/run-green-1/res/prism.min.js", prism)));

      assertEquals("PASS", exported.report().testVerdict());
      assertArrayEquals(prism, Files.readAllBytes(workspace.resolve("reports/karate/native/run-green-1/res/prism.min.js")));
   }

   @Test
   public void packagedPrismStillRespectsConfiguredRedaction() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("configured-prism").toPath(), "flow-configured-prism");
      byte[] prism = bundledPrism();
      assertTrue(new String(prism, StandardCharsets.UTF_8).contains("Prism"));
      var service = new ExecutionReportService(io.karatelabs.ext.testflow.core.ArtifactLimits.defaults(),
         text -> text.replace("Prism", "‹masked›"));
      var exported = service.exportWithReport(nativeClosureRequest(workspace, "run-green-1",
         Map.of("runs/run-green-1/karate-summary.html", "<html>summary</html>".getBytes(StandardCharsets.UTF_8),
            "runs/run-green-1/res/prism.min.js", prism)));

      assertEquals("INCOMPLETE", exported.report().testVerdict());
      assertTrue(exported.report().integrityIssues().toString().contains("native.karate.artifact.secret"));
      assertFalse(Files.exists(workspace.resolve("reports/karate/native/run-green-1/res/prism.min.js")));
   }

   private static byte[] bundledPrism() throws IOException {
      try (var resource = io.karatelabs.output.HtmlReportWriter.class.getResourceAsStream("res/prism.min.js")) {
         assertNotNull("Prism must be shipped with the native report writer", resource);
         return resource.readAllBytes();
      }
   }

   @Test
   public void secretBearingNestedNativeBytesAreNotMirrored() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("native-nested-secret").toPath(),
         "flow-native-nested-secret");
      byte[] legacy = "<html>summary</html>".getBytes(StandardCharsets.UTF_8);
      byte[] secret = "const token='password=RAW_NATIVE_VALUE'".getBytes(StandardCharsets.UTF_8);
      Map<String, byte[]> files = new LinkedHashMap<>();
      files.put("runs/run-green-1/karate-summary.html", legacy);
      files.put("runs/run-green-1/res/prism.min.js", secret);
      var exported = reports.exportWithReport(nativeClosureRequest(workspace, "run-green-1", files));

      assertEquals("INCOMPLETE", exported.report().testVerdict());
      assertTrue(exported.report().integrityIssues().toString()
         .contains("native.karate.artifact.secret"));
      assertFalse(Files.exists(workspace.resolve("reports/karate/native/run-green-1/res/prism.min.js")));
      assertArrayEquals(secret, Files.readAllBytes(workspace.resolve("runs/run-green-1/res/prism.min.js")));
      for (ArtifactRef ref : exported.artifacts()) {
         assertFalse(new String(Files.readAllBytes(workspace.resolve(ref.path())),
            StandardCharsets.UTF_8).contains("RAW_NATIVE_VALUE"));
      }
   }

   @Test
   public void sanitizedNativeTargetCollisionIsDisclosedInsteadOfOverwritten() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("native-collision").toPath(),
         "flow-native-collision");
      byte[] legacy = "<html>summary</html>".getBytes(StandardCharsets.UTF_8);
      byte[] first = "first".getBytes(StandardCharsets.UTF_8);
      Map<String, byte[]> files = new LinkedHashMap<>();
      files.put("runs/run-green-1/karate-summary.html", legacy);
      files.put("runs/run-green-1/res/a b.js", first);
      files.put("runs/run-green-1/res/a-b.js", "second".getBytes(StandardCharsets.UTF_8));
      var exported = reports.exportWithReport(nativeClosureRequest(workspace, "run-green-1", files));

      assertEquals("INCOMPLETE", exported.report().testVerdict());
      assertTrue(exported.report().integrityIssues().toString(),
         exported.report().integrityIssues().toString()
            .contains("native.karate.artifact.collision:runs/run-green-1/res/a-b.js"));
      assertArrayEquals(first,
         Files.readAllBytes(workspace.resolve("reports/karate/native/run-green-1/res/a-b.js")));
   }

   @Test
   public void nativeClaimByTraversalIsStillReportedAsCrossRun() throws Exception {
      Workspace workspace = Workspace.create(temp.newFolder("native-traversal").toPath(),
         "flow-native-traversal");
      byte[] legacy = "<html>summary</html>".getBytes(StandardCharsets.UTF_8);
      byte[] other = "<html>other run</html>".getBytes(StandardCharsets.UTF_8);
      Map<String, byte[]> files = new LinkedHashMap<>();
      files.put("runs/run-green-1/karate-summary.html", legacy);
      workspace.replaceAtomic("runs/other-run/karate-summary.html", other);
      ArtifactRef traversal = new ArtifactRef("runs/run-green-1/../other-run/karate-summary.html",
         Sha256.a(other), other.length);
      var exported = reports.exportWithReport(
         nativeClosureRequest(workspace, "run-green-1", files, List.of(traversal)));

      assertEquals("INCOMPLETE", exported.report().testVerdict());
      assertTrue(exported.report().integrityIssues().toString(),
         exported.report().integrityIssues().toString()
            .contains("native.karate.artifact.cross-run:"
               + "runs/run-green-1/../other-run/karate-summary.html"));
      assertFalse(exported.artifacts().stream().map(ArtifactRef::path)
         .anyMatch(path -> path.contains("other-run")));
   }

   private ReportRequest nativeClosureRequest(Workspace workspace, String runId,
                                              Map<String, byte[]> files) {
      return nativeClosureRequest(workspace, runId, files, List.of());
   }

   private ReportRequest nativeClosureRequest(Workspace workspace, String runId,
                                              Map<String, byte[]> files,
                                              List<ArtifactRef> extraRefs) {
      CanonicalCase approved = io.karatelabs.ext.testflow.automation.AutomationFixtures
         .formalApiCase();
      List<ArtifactRef> artifacts = new ArrayList<>();
      files.forEach((path, bytes) -> {
         workspace.replaceAtomic(path, bytes);
         artifacts.add(new ArtifactRef(path, Sha256.a(bytes), bytes.length));
      });
      RunEvidence evidence = new RunEvidence(RunEvidence.SCHEMA, runId,
         RunEvidence.ORIGIN_FORMAL, "formal", RunEvidence.STATUS_PASSED, true, false, false,
         true, false, ReportFixtures.SOURCE_DIGEST, ReportFixtures.CASE_DIGEST,
         RunEvidence.TargetEvidence.none(), List.of(), List.of(), List.of(), artifacts, Map.of());
      byte[] evidenceBytes = io.karatelabs.ext.testflow.execution.RunFixtures
         .evidenceBytes(evidence);
      String relative = "runs/" + runId + "/testflow-run-evidence.json";
      workspace.replaceAtomic(relative, evidenceBytes);
      ArtifactRef evidenceRef = new ArtifactRef(relative, Sha256.a(evidenceBytes),
         evidenceBytes.length);
      byte[] source = "approved source\n".getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic("source/prd.md", source);
      ReportRequest.CaseInput input = new ReportRequest.CaseInput(approved,
         ReportFixtures.result(approved.caseId(),
            io.karatelabs.ext.testflow.execution.CaseExecutionResult.PASS, "passed", runId,
            1, 2, 2),
         "automation/features/USR-001.feature", List.of("USR-001-main"),
         List.of("USR-001-A1", "USR-001-A2"), evidenceRefs(evidenceRef, extraRefs), "implemented",
         "verified-green", false, false, false, "", List.of());
      ReportRequest.FlowSummary summary = ReportRequest.FlowSummary.empty()
         .withInputs(List.of(new ReportRequest.InputRecord("source/prd.md",
            Sha256.a(source), source.length, "document", "approved PRD")));
      return new ReportRequest(workspace.flowId(), workspace, "reports", List.of(input),
         List.of(), List.of(), summary, List.of(), List.of(), List.of());
   }

   private static List<ArtifactRef> evidenceRefs(ArtifactRef evidence, List<ArtifactRef> extra) {
      List<ArtifactRef> refs = new ArrayList<>();
      refs.add(evidence);
      refs.addAll(extra);
      return List.copyOf(refs);
   }

   private static Map<String, byte[]> zip(Path file) throws Exception {
      Map<String, byte[]> entries = new LinkedHashMap<>();
      try (ZipFile zip = new ZipFile(file.toFile())) {
         Enumeration<? extends ZipEntry> enumeration = zip.entries();
         while (enumeration.hasMoreElements()) {
            ZipEntry entry = enumeration.nextElement();
            entries.put(entry.getName(), zip.getInputStream(entry).readAllBytes());
         }
      }
      return entries;
   }
}
