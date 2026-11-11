package io.karatelabs.ext.testflow.report;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import io.karatelabs.ext.testflow.design.GroupedCases;
import io.karatelabs.ext.testflow.export.MindMapExporter;
import io.karatelabs.ext.testflow.export.XlsxSupport;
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
