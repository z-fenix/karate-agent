package io.karatelabs.ext.testflow;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.coverage.CoverageSnapshotPublisher;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.bug.BugDraft;
import io.karatelabs.ext.testflow.bug.BugDraftService;
import io.karatelabs.ext.testflow.bug.BugEvidence;
import io.karatelabs.ext.testflow.bug.BugEvidenceGate;
import io.karatelabs.ext.testflow.bug.BugFixtures;
import io.karatelabs.ext.testflow.core.ApprovalFixtures;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import io.karatelabs.ext.testflow.design.CaseAudit;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import io.karatelabs.ext.testflow.diagnosis.DiagnosisRequest;
import io.karatelabs.ext.testflow.diagnosis.FailureAnalysis;
import io.karatelabs.ext.testflow.diagnosis.FailureClassification;
import io.karatelabs.ext.testflow.diagnosis.FailureDiagnosisService;
import io.karatelabs.ext.testflow.execution.ExecutionEvidenceLinker;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.ext.testflow.execution.RunFixtures;
import io.karatelabs.ext.testflow.execution.RunRecord;
import io.karatelabs.ext.testflow.report.ExecutionReportService;
import io.karatelabs.ext.testflow.report.ReportRequest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Stream;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Integration proof that saved formal evidence can be exported into Bug drafts and complete
 * reports without rerunning any test, creating a third approval or writing to a tracker.
 *
 * <p>The test installs a real R approval/design/T approval through the production services, then
 * writes explicitly synthetic report-consumer inputs: modeled authoring/formal evidence, native
 * report bytes, links and batches. Saved source and technical review use their production owners,
 * but the seeded run claims are not proof of Runner/SUT execution or runtime acceptance. No browser,
 * SUT, model, network socket, tracker or database is started.</p>
 */
public class AutomationEvidenceIT {

   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final String FLOW_ID = DesignFixtures.FLOW_ID;

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path projectRoot;
   private Workspace workspace;
   private TestFlowService service;
   private final Map<String, Map<String, Object>> manifests = new LinkedHashMap<>();
   private final Map<String, String> eligibilityByCase = new LinkedHashMap<>();

   @Before
   public void setUp() throws Exception {
      projectRoot = temp.newFolder("project").toPath();
      DesignFixtures.installCaseReview(projectRoot);
      workspace = DesignFixtures.workspace();
      installConsumerApiDesign();
      service = new TestFlowService(projectRoot);
      manifests.clear();
      eligibilityByCase.clear();
   }

   @Test
   public void configuredJsHostMasksCatalogAcrossExecutionViewsAndErrors() throws Exception {
      String generated=java.util.UUID.randomUUID().toString();
      var catalog=new io.karatelabs.ext.agent.llm.SecretRedactor(()->Map.of("LOCAL_TEST_CREDENTIAL",generated));
      DesignFixtures.withTitle("ordinary value "+generated+" secret://vault/key");
      var selected=approveSelectedFormalCases();installGreenFormalEvidence(selected);
      byte[] canonical=Files.readAllBytes(workspace.resolve("design/canonical-cases.json"));
      var api=new io.karatelabs.ext.max.jsapi.TestFlow(projectRoot,catalog);
      var call=(io.karatelabs.js.JavaCallable)api.jsGet("export");
      var result=(Map<?,?>)call.call(null,FLOW_ID,Map.of("outputDir","reports-configured"));
      assertEquals("PASS",result.get("testVerdict"));
      for(Object raw:(List<?>)result.get("artifacts")) {
         String path=String.valueOf(((Map<?,?>)raw).get("path"));
         byte[] bytes=Files.readAllBytes(workspace.resolve(path));
         if(path.endsWith(".xlsx")||path.endsWith(".xmind")) {
            try(var zip=new java.util.zip.ZipInputStream(new java.io.ByteArrayInputStream(bytes))) {
               while(zip.getNextEntry()!=null) assertFalse("configured value leaked in archive",new String(zip.readAllBytes(),StandardCharsets.UTF_8).contains(generated));
            }
         } else assertFalse("configured value leaked in view",new String(bytes,StandardCharsets.UTF_8).contains(generated));
      }
      assertTrue(Files.readString(workspace.resolve("reports-configured/test-report.json")).contains("secret://vault/key"));
      org.junit.Assert.assertArrayEquals(canonical,Files.readAllBytes(workspace.resolve("design/canonical-cases.json")));
      var failure=(Map<?,?>)call.call(null,FLOW_ID,Map.of("outputDir","../"+generated));
      assertTrue(failure.containsKey("error"));
      assertFalse("configured host error leaked a catalog value",failure.toString().contains(generated));
   }

   @Test
   public void savedFormalEvidenceExportsWithoutRerunningTestsOrAddingAnApproval() throws Exception {
      List<String> selected = approveSelectedFormalCases();
      installGreenFormalEvidence(selected);
      Map<String, Object> regression = new LinkedHashMap<>();
      regression.put("mustTest", List.of("order creation"));
      regression.put("suggested", List.of("order validation"));
      regression.put("sampled", List.of("payment callback"));
      regression.put("ruleCoverage", List.of("API-001"));
      regression.put("unselectedReasons", Map.of("USR-999", "not impacted"));
      workspace.replaceAtomic("design/regression-scope.json",
         (io.karatelabs.common.Json.of(regression).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));

      ApprovalRecord before = service.approvals().casesApproval(FLOW_ID);
      Map<String, String> runsBefore = runFiles();
      long approvalFilesBefore = countApprovalFiles();
      long runCountBefore = Files.walk(workspace.resolve("runs"))
         .filter(Files::isRegularFile).count();

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals(FLOW_ID, result.flowId());
      assertEquals("PASS", result.testVerdict());
      for (String expected : List.of("reports/test-report.json", "reports/test-report.md",
            "reports/test-report.html", "reports/test-report.xlsx",
            "reports/karate/junit.xml", "reports/coverage/coverage.json",
            "reports/traceability/traceability.json", "reports/mindmap.xmind",
            "reports/mindmap.mm", "reports/mindmap.html")) {
         assertTrue(expected + " in " + result.artifacts().stream().map(ArtifactRef::path).toList(),
            result.artifacts().stream().anyMatch(ref -> ref.path().equals(expected)));
         assertTrue(expected, Files.isRegularFile(workspace.resolve(expected)));
      }
      assertEquals("PASS", MAPPER.readTree(workspace.resolve("reports/test-report.json"))
         .get("testVerdict").asText());
      assertEquals(0, MAPPER.readTree(workspace.resolve("reports/test-report.json"))
         .get("notCreatedBugs").size());
      for (tools.jackson.databind.JsonNode value : MAPPER.readTree(
            workspace.resolve("reports/test-report.json")).get("cases")) {
         assertEquals("", value.get("failureClassification").asText());
      }
      String report = MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString();
      assertTrue(report.contains("Q002"));
      assertTrue(report.contains("N001"));
      assertTrue(report.contains("chrome-120"));
      assertTrue(report.contains("cfg-it"));
      assertTrue(report.contains("order creation"));
      assertTrue(report.contains("API-001"));
      tools.jackson.databind.JsonNode counts = MAPPER.readTree(
         workspace.resolve("reports/test-report.json")).get("counts");
      assertEquals(0, counts.get("steps").asInt());
      assertEquals(selected.size() * 3, counts.get("assertions").asInt());
      assertEquals(selected.size(), counts.get("executedUniqueCases").asInt());
      assertTrue(report.contains("report.gap.readiness.not-evaluated"));
      assertFalse(report.contains("not_called_before_execution"));
      assertTrue(Files.readString(workspace.resolve("reports/test-report.md"))
         .contains("count.gap.steps"));
      assertTrue(Files.readString(workspace.resolve("reports/test-report.html"))
         .contains("count.gap.steps"));
      assertEquals(before, service.approvals().casesApproval(FLOW_ID));
      assertEquals("export adds no human approval", approvalFilesBefore, countApprovalFiles());
      assertEquals(runsBefore, runFiles());
      assertEquals("export never adds or reruns a test", runCountBefore,
         Files.walk(workspace.resolve("runs")).filter(Files::isRegularFile).count());
      for (ArtifactRef ref : result.artifacts()) {
         byte[] bytes = Files.readAllBytes(workspace.resolve(ref.path()));
         assertEquals(ref.sha256(), Sha256.a(bytes));
      }

      // The existing JSAPI control surface reaches the same read-only export.
      io.karatelabs.ext.max.jsapi.TestFlow api =
         new io.karatelabs.ext.max.jsapi.TestFlow(service);
      @SuppressWarnings("unchecked")
      Map<String, Object> jsapi = (Map<String, Object>) ((io.karatelabs.js.JavaCallable)
         api.jsGet("export")).call(null, FLOW_ID, Map.of("outputDir", "reports-js"));
      assertEquals("PASS", jsapi.get("testVerdict"));
      assertEquals("reports-js", jsapi.get("outputDir"));
      assertTrue(Files.isRegularFile(workspace.resolve("reports-js/test-report.json")));

      // A digest failure is disclosed and downgrades the export instead of producing a green
      // success summary from tampered evidence.
      Path evidence = workspace.resolve("runs/" + firstRunId()
         + "/testflow-run-evidence.json");
      Files.writeString(evidence, "tampered\n", StandardCharsets.UTF_8);
      TestFlowService.ExportResult tampered = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", tampered.testVerdict());
      assertEquals("INCOMPLETE", MAPPER.readTree(workspace.resolve("reports/test-report.json"))
         .get("testVerdict").asText());
      assertTrue(tampered.integrityIssues().toString().contains("integrity.digest"));
   }

   @Test
   public void localBugDraftIsRedactedAndHasNoTrackerSubmission() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      BugDraft bug = saveBugFor(caseId, "bug-it-run");
      String json = Files.readString(workspace.resolve("bugs/bugs.json"),
         StandardCharsets.UTF_8);
      String markdown = Files.readString(workspace.resolve("bugs/" + bug.bugId() + ".md"),
         StandardCharsets.UTF_8);
      assertFalse(json.contains(BugFixtures.SECRET_VALUE));
      assertFalse(markdown.contains(BugFixtures.SECRET_VALUE));
      assertTrue(json.contains("draft"));
      assertTrue(json.contains("UNTRIAGED"));
      assertFalse(json.contains("externalTrackerKey\": \""));
      assertTrue(markdown.contains("正式证据"));
      assertTrue(markdown.contains("bug-it-run"));
      new BugDraftService().save(workspace, bug);
      tools.jackson.databind.JsonNode saved = MAPPER.readTree(
         workspace.resolve("bugs/bugs.json"));
      assertEquals(1, saved.get("bugs").size());
      assertEquals(bug.bugId(), saved.get("bugs").get(0).get("bugId").asText());
   }

   @Test
   public void perCaseBlockedAndUnimplementedComeFromPersistedChecklistNotSelectedOrder()
      throws Exception {
      List<String> selected = new ArrayList<>(formalCaseIds().subList(0, 2));
      selected.sort(String::compareTo);
      approveSelected(selected);
      String first = selected.get(0);
      String second = selected.get(1);
      // Persisted exact eligibility is deliberately the reverse of the selected order.
      writeChecklist(Map.of(first, "unimplemented", second, "blocked"), 0, 0, 1, 1,
         selected.size());
      writeBatch(selected.size(), 0, 1, 1, List.of());

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      Map<String, tools.jackson.databind.JsonNode> cases = reportCases();
      assertTrue(cases.get(first).get("unimplemented").asBoolean());
      assertFalse(cases.get(first).get("blocked").asBoolean());
      assertTrue(cases.get(second).get("blocked").asBoolean());
      assertFalse(cases.get(second).get("unimplemented").asBoolean());
      tools.jackson.databind.JsonNode json = MAPPER.readTree(
         workspace.resolve("reports/test-report.json"));
      assertEquals(0, json.get("counts").get("executedUniqueCases").asInt());
      assertEquals(0, json.get("counts").get("steps").asInt());
      String junit = Files.readString(workspace.resolve("reports/karate/junit.xml"));
      assertTrue(junit.contains("tests=\"2\""));
      assertTrue(junit.contains("skipped=\"2\""));
   }

   @Test
   public void diagnosedFormalProductRedWithoutBugIsABusinessFailure() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      Map<String, Object> run = installFailedRun(caseId, "formal-red-it-1", "expected-value",
         "actual-value", "match response.code == 0", true);
      writeDiagnosis(caseId, "formal-red-it-1", "product-defect-candidate");
      writeChecklist(Map.of(caseId, "formal-eligible-product-red"), 0, 1, 0, 0, 1);
      writeBatch(1, 1, 0, 0, List.of(run));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("FAIL", result.testVerdict());
      tools.jackson.databind.JsonNode json = MAPPER.readTree(
         workspace.resolve("reports/test-report.json"));
      assertEquals("FAIL", json.get("testVerdict").asText());
      assertEquals(0, json.get("bugs").size());
      assertEquals(1, json.get("notCreatedBugs").size());
      assertTrue(json.get("notCreatedBugs").toString().contains("saved local Bug"));
      Map<String, tools.jackson.databind.JsonNode> cases = reportCases();
      assertEquals("不通过", cases.get(caseId).get("executionResult").asText());
      assertEquals("product-defect-candidate",
         cases.get(caseId).get("failureClassification").asText());
      assertEquals("", cases.get(caseId).get("bugId").asText());
   }

   @Test
   public void nonProductFormalRedWithoutBugStaysPendingAndIsNotProductDefect() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      Map<String, Object> run = installFailedRun(caseId, "formal-red-inconclusive", "", "",
         "", false);
      writeChecklist(Map.of(caseId, "formal-eligible-product-red"), 0, 1, 0, 0, 1);
      writeBatch(1, 1, 0, 0, List.of(run));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      Map<String, tools.jackson.databind.JsonNode> cases = reportCases();
      assertEquals("待定", cases.get(caseId).get("executionResult").asText());
      assertEquals("inconclusive", cases.get(caseId).get("failureClassification").asText());
      assertEquals("", cases.get(caseId).get("bugId").asText());
   }

   @Test
   public void productShapedRedWithoutADurableDiagnosisMustNotBecomeProductFail() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      Map<String, Object> run = installFailedRun(caseId, "formal-red-unpersisted",
         "expected-value", "actual-value", "match response.code == 0", true);
      writeChecklist(Map.of(caseId, "formal-eligible-product-red"), 0, 1, 0, 0, 1);
      writeBatch(1, 1, 0, 0, List.of(run));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      Map<String, tools.jackson.databind.JsonNode> cases = reportCases();
      assertEquals("待定", cases.get(caseId).get("executionResult").asText());
      assertFalse("product-defect-candidate",
         cases.get(caseId).get("failureClassification").asText()
            .equals("product-defect-candidate"));
      assertEquals("", cases.get(caseId).get("bugId").asText());
      String json = MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString();
      assertTrue(json.contains("diagnosis.persistence"));
   }

   @Test
   public void staleDurableProductClassificationCannotAuthorizeTheCurrentRun() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      writeDiagnosis(caseId, "old-run-product", "product-defect-candidate");
      Map<String, Object> run = installFailedRun(caseId, "formal-red-current-2",
         "expected-value", "actual-value", "match response.code == 0", true);
      writeChecklist(Map.of(caseId, "formal-eligible-product-red"), 0, 1, 0, 0, 1);
      writeBatch(1, 1, 0, 0, List.of(run));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      Map<String, tools.jackson.databind.JsonNode> cases = reportCases();
      assertEquals("待定", cases.get(caseId).get("executionResult").asText());
      assertEquals("", cases.get(caseId).get("bugId").asText());
      String json = MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString();
      assertTrue(json.contains("formal-red-current-2"));
      assertTrue(json.contains("diagnosis.persistence"));
   }

   @Test
   public void bugBoundToAnotherRunDoesNotAuthorizeTheCurrentRed() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      BugDraft stale = saveBugFor(caseId, "old-run-product");
      Map<String, Object> run = installFailedRun(caseId, "formal-red-current", "", "", "",
         false);
      writeChecklist(Map.of(caseId, "formal-eligible-product-red"), 0, 1, 0, 0, 1);
      writeBatch(1, 1, 0, 0, List.of(run));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      Map<String, tools.jackson.databind.JsonNode> cases = reportCases();
      assertEquals("待定", cases.get(caseId).get("executionResult").asText());
      assertEquals("", cases.get(caseId).get("bugId").asText());
      assertEquals(1, MAPPER.readTree(workspace.resolve("reports/test-report.json"))
         .get("bugs").size());
      assertTrue(MAPPER.readTree(workspace.resolve("reports/test-report.json"))
         .get("notCreatedBugs").toString().contains("formal-red-current"));
      assertEquals("old-run-product", stale.runId());
   }

   @Test
   public void savedExactRunAutomationDefectPreventsAProductFailure() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      Map<String, Object> run = installFailedRun(caseId, "formal-red-automation", "expected-value",
         "actual-value", "match response.code == 0", true);
      writeChecklist(Map.of(caseId, "formal-eligible-product-red"), 0, 1, 0, 0, 1);
      writeBatch(1, 1, 0, 0, List.of(run));
      writeRepairAttempt(caseId, "formal-red-automation", "automation-defect");

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      Map<String, tools.jackson.databind.JsonNode> cases = reportCases();
      assertEquals("待定", cases.get(caseId).get("executionResult").asText());
      assertEquals("automation-defect",
         cases.get(caseId).get("failureClassification").asText());
      assertEquals("", cases.get(caseId).get("bugId").asText());
   }

   @Test
   public void trustedBugLinksToTheExactCurrentRun() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      BugDraft bug = saveBugFor(caseId, "bug-link-run");
      Map<String, Object> run = installFailedRun(caseId, "bug-link-run", "expected-value",
         "actual-value", "match response.code == 0", true);
      writeDiagnosis(caseId, "bug-link-run", "product-defect-candidate");
      writeBatch(1, 1, 0, 0, List.of(run));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("FAIL", result.testVerdict());
      Map<String, tools.jackson.databind.JsonNode> cases = reportCases();
      assertEquals("不通过", cases.get(caseId).get("executionResult").asText());
      assertEquals(bug.bugId(), cases.get(caseId).get("bugId").asText());
      assertEquals(1, MAPPER.readTree(workspace.resolve("reports/test-report.json"))
         .get("bugs").size());
   }

   @Test
   public void completedFlowCanReexportUnchangedEvidence() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      completeFlow();
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("PASS", result.testVerdict());
   }

   @Test
   public void completedFlowRejectsAChangedDefinition() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      completeFlow();
      Path canonical = workspace.resolve("design/canonical-cases.json");
      tools.jackson.databind.JsonNode tree = MAPPER.readTree(Files.readAllBytes(canonical));
      ((tools.jackson.databind.node.ObjectNode) tree.get("cases").get(0))
         .put("title", "post-completion revision");
      Files.write(canonical, MAPPER.writeValueAsBytes(tree));
      org.junit.Assert.assertThrows(
         io.karatelabs.ext.testflow.core.ApprovalRequiredException.class,
         () -> service.export(FLOW_ID, "reports"));
   }

   private void completeFlow() {
      io.karatelabs.ext.testflow.core.FlowStore store =
         new io.karatelabs.ext.testflow.core.FlowStore(workspace);
      io.karatelabs.ext.testflow.core.TestFlowStateMachine machine =
         new io.karatelabs.ext.testflow.core.TestFlowStateMachine();
      for (io.karatelabs.ext.testflow.core.TestFlowState target : List.of(
            io.karatelabs.ext.testflow.core.TestFlowState.AUTHORING,
            io.karatelabs.ext.testflow.core.TestFlowState.VALIDATING_AUTHORING,
            io.karatelabs.ext.testflow.core.TestFlowState.STATIC_VERIFYING,
            io.karatelabs.ext.testflow.core.TestFlowState.EXECUTING,
            io.karatelabs.ext.testflow.core.TestFlowState.REPORTING,
            io.karatelabs.ext.testflow.core.TestFlowState.COMPLETED)) {
         store.update(flow -> machine.transition(flow, target));
      }
   }

   @Test
   public void staleChecklistDryRunCaseDigestCannotSupplyExpectations() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Files.deleteIfExists(workspace.resolve(
         io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex.MANIFEST_FILE));
      String script = "automation/features/" + caseId + ".feature";
      String sourceDigest = Sha256.a(Files.readAllBytes(workspace.resolve(script)));
      String dryRunId = "dry-stale-" + caseId;
      RunEvidence dryRun = new RunEvidence(RunEvidence.SCHEMA, dryRunId,
         io.karatelabs.ext.testflow.execution.SuiteRequest.ORIGIN_DRY_RUN,
         io.karatelabs.ext.testflow.execution.SuiteRequest.MODE_STATIC,
         RunEvidence.STATUS_PASSED, true, true, false, false, false, sourceDigest,
         "f".repeat(64),
         new RunEvidence.TargetEvidence("", "", "", false, "", ""),
         List.of(new RunEvidence.Unit(caseId, caseId + "-main", true, false,
            List.of(caseId + "-A1"), "skipped")),
         List.of(), List.of(), List.of(), Map.of("dryRun", true));
      workspace.replaceAtomic("automation/validation/dry-runs/"
         + io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex.safe(caseId) + "-"
         + io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex.safe(dryRunId) + ".json",
         RunFixtures.evidenceBytes(dryRun));
      Map<String, Object> checklistCase = new LinkedHashMap<>();
      checklistCase.put("caseId", caseId);
      checklistCase.put("eligibility", "formal-eligible-green");
      checklistCase.put("issues", List.of());
      checklistCase.put("units", List.of(Map.of(
         "scriptRef", script,
         "eligibility", "formal-eligible-green",
         "technicalStatus", "verified-green",
         "sourceDigest", sourceDigest,
         "dryRunRunId", dryRunId)));
      Map<String, Object> checklist = new LinkedHashMap<>();
      checklist.put("schema",
         io.karatelabs.ext.testflow.execution.StaticEligibility.SCHEMA);
      checklist.put("approvedCases", 1);
      checklist.put("formalEligibleGreen", 1);
      checklist.put("formalEligibleProductRed", 0);
      checklist.put("formalEligible", 1);
      checklist.put("blocked", 0);
      checklist.put("unimplemented", 0);
      checklist.put("cases", List.of(checklistCase));
      workspace.replaceAtomic("automation/validation/static-checklist.json",
         (io.karatelabs.common.Json.of(checklist).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
      assertTrue(MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString()
         .contains("approved-dry-run.mismatch"));
   }

   @Test
   public void multipleApprovedUnitsForOneCaseAreMergedNotOverwritten() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path manifestFile = workspace.resolve(
         io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex.MANIFEST_FILE);
      Map<String, Object> document = readObject(manifestFile);
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> list = new ArrayList<>(
         (List<Map<String, Object>>) (List<?>) document.get("manifests"));
      Map<String, Object> second = new LinkedHashMap<>(list.get(0));
      second.put("assertionIds", List.of(caseId + "-A4"));
      list.add(second);
      document.put("manifests", list);
      workspace.replaceAtomic(
         io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex.MANIFEST_FILE,
         (io.karatelabs.common.Json.of(document).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
      assertTrue(MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString()
         .contains("assertion.missing"));
   }

   @Test
   public void modifiedSavedScriptBytesCannotPass() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Files.writeString(workspace.resolve("automation/features/" + caseId + ".feature"),
         "Feature: changed after approval\n", StandardCharsets.UTF_8);
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().toString().contains("integrity.approved-source"));
   }

   @Test
   public void blockedCurrentEligibilityContradictsAnOldGreenLink() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      recordEligibility(caseId, "blocked");
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
      assertTrue(MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString()
         .contains("eligibility.contradiction"));
   }

   @Test
   public void multipleBugsForOneCaseLinkTheExactCurrentRun() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      BugDraft first = saveBugFor(caseId, "bug-old-run", "expected-0", "actual-0",
         "match response.body == welcome");
      BugDraft second = saveBugFor(caseId, "bug-current-run", "expected-1", "actual-1",
         "match response.body == failure");
      Map<String, Object> run = installFailedRun(caseId, "bug-current-run", "expected-1",
         "actual-1", "match response.body == failure", true);
      writeDiagnosis(caseId, "bug-current-run", "product-defect-candidate", "expected-1",
         "actual-1");
      writeBatch(1, 1, 0, 0, List.of(run));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("FAIL", result.testVerdict());
      assertEquals(second.bugId(), reportCases().get(caseId).get("bugId").asText());
      assertFalse(first.bugId().equals(reportCases().get(caseId).get("bugId").asText()));
   }

   @Test
   public void debugHtmlAloneIsNotANativeKarateReport() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      byte[] bytes = "<html>debug</html>\n".getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic("runs/run-debug/debug.html", bytes);
      ArtifactRef debug = new ArtifactRef("runs/run-debug/debug.html",
         Sha256.a(bytes), bytes.length);
      Path link = workspace.resolve("execution/formal/formal-it-1.json");
      Map<String, Object> value = readObject(link);
      value.put("artifacts", List.of(Map.of("path", debug.path(), "sha256", debug.sha256(),
         "size", debug.size())));
      workspace.replaceAtomic("execution/formal/formal-it-1.json",
         (io.karatelabs.common.Json.of(value).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      Files.deleteIfExists(workspace.resolve("runs/formal-it-1/karate-summary.html"));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().contains("native.karate.artifact.missing"));
   }

   @Test
   public void linkWithoutProductionRecordedOrderIsDisclosed() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path link = workspace.resolve("execution/formal/formal-it-1.json");
      Map<String, Object> value = readObject(link);
      value.remove("recordedAt");
      workspace.replaceAtomic("execution/formal/formal-it-1.json",
         (io.karatelabs.common.Json.of(value).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().toString().contains("integrity.order.missing"));
   }

   @Test
   public void secretBearingBugOutcomeRemainsTrustedAndRedacted() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      BugDraft bug = saveBugFor(caseId, "bug-secret-outcome", "expected-ok",
         "Authorization: Bearer " + BugFixtures.SECRET_VALUE, "match response.body");
      service.export(FLOW_ID, "reports");
      String json = Files.readString(workspace.resolve("reports/test-report.json"));
      assertFalse(json.contains(BugFixtures.SECRET_VALUE));
      assertEquals(1, MAPPER.readTree(workspace.resolve("reports/test-report.json"))
         .get("bugs").size());
   }

   @Test
   public void concurrentExportsSerializeIntoOneCompleteReportSet() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      java.util.concurrent.ExecutorService pool =
         java.util.concurrent.Executors.newFixedThreadPool(2);
      try {
         java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
         List<java.util.concurrent.Future<TestFlowService.ExportResult>> futures =
            new ArrayList<>();
         for (int index = 0; index < 2; index++) {
            futures.add(pool.submit(() -> {
               start.await();
               return service.export(FLOW_ID, "reports");
            }));
         }
         start.countDown();
         for (java.util.concurrent.Future<TestFlowService.ExportResult> future : futures) {
            assertEquals("PASS", future.get(30, java.util.concurrent.TimeUnit.SECONDS)
               .testVerdict());
         }
      } finally {
         pool.shutdownNow();
      }
      assertEquals("PASS", MAPPER.readTree(workspace.resolve("reports/test-report.json"))
         .get("testVerdict").asText());
   }

   @Test
   public void exportResultReportsTheNormalizedOutputDirectory() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports\\sub");
      assertEquals("reports/sub", result.outputDir());
      assertTrue(result.artifacts().stream()
         .allMatch(ref -> ref.path().startsWith("reports/sub/")));
   }

   @Test
   public void multiScriptCaseWithoutAggregatedEvidenceStaysPending() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      String secondScript = "automation/features/" + caseId + "-b.feature";
      byte[] secondBytes = ("Feature: " + caseId + " b\n").getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic(secondScript, secondBytes);
      Path manifestFile = workspace.resolve(
         io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex.MANIFEST_FILE);
      Map<String, Object> document = readObject(manifestFile);
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> list = new ArrayList<>(
         (List<Map<String, Object>>) (List<?>) document.get("manifests"));
      Map<String, Object> second = new LinkedHashMap<>(list.get(0));
      second.put("scriptRef", secondScript);
      second.put("sourceDigest", Sha256.a(secondBytes));
      second.put("scenarioStableIds", List.of(caseId + "-b-main"));
      second.put("assertionIds", List.of(caseId + "-B1"));
      list.add(second);
      document.put("manifests", list);
      workspace.replaceAtomic(
         io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex.MANIFEST_FILE,
         (io.karatelabs.common.Json.of(document).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
      assertTrue(MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString()
         .contains("multi-unit.aggregation.required"));
   }

   @Test
   public void durableProductDiagnosisWithoutOutcomeCannotAuthorizeFail() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      Map<String, Object> run = installFailedRun(caseId, "red-no-outcome", "expected-value",
         "actual-value", "match response.code == 0", true);
      writeDiagnosisFields(caseId, "red-no-outcome", "product-defect-candidate", "", "", "",
         List.of());
      writeBatch(1, 1, 0, 0, List.of(run));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
      assertTrue(MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString()
         .contains("diagnosis.persistence.outcome"));
   }

   @Test
   public void repairClassificationCannotAuthorizeProductOrBlankOutcome() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      Map<String, Object> run = installFailedRun(caseId, "red-repair", "expected-value",
         "actual-value", "match response.code == 0", true);
      writeDiagnosisFields(caseId, "red-repair", "product-defect-candidate", caseId + "-A1",
         "expected-value", "actual-value",
         List.of("runs/red-repair/testflow-run-evidence.json"));
      writeRepairAttemptFields(caseId, "red-repair", "product-defect-candidate",
         caseId + "-A1", "expected-value", "actual-value",
         List.of("runs/red-repair/testflow-run-evidence.json"));
      writeBatch(1, 1, 0, 0, List.of(run));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString()
         .contains("diagnosis.repair.product"));
      writeRepairAttemptFields(caseId, "red-repair", "automation-defect", "", "", "",
         List.of());
      TestFlowService.ExportResult blank = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", blank.testVerdict());
      assertTrue(MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString()
         .contains("diagnosis.binding.repair"));
   }

   @Test
   public void bugSaveRejectsPersistedRunIdentityMismatchAndScriptChanges() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      BugDraft bug = saveBugFor(caseId, "bug-identity-run");
      Path evidence = workspace.resolve("runs/bug-identity-run/testflow-run-evidence.json");
      tools.jackson.databind.JsonNode tree = MAPPER.readTree(Files.readAllBytes(evidence));
      ((tools.jackson.databind.node.ObjectNode) tree).put("runId", "other-run");
      Files.write(evidence, MAPPER.writeValueAsBytes(tree));
      org.junit.Assert.assertThrows(IllegalArgumentException.class,
         () -> new BugDraftService().save(workspace, bug));

      BugDraft second = saveBugFor(caseId, "bug-script-run");
      Files.writeString(workspace.resolve("automation/features/" + caseId + ".feature"),
         "Feature: modified\n", StandardCharsets.UTF_8);
      org.junit.Assert.assertThrows(IllegalArgumentException.class,
         () -> new BugDraftService().save(workspace, second));
   }

   @Test
   public void mandatoryBugEvidenceMustBelongToTheRunArtifactInventory() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      BugDraft bug = saveBugFor(caseId, "bug-membership-run");
      byte[] fake = "{\"fake\":true}\n".getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic("runs/bug-membership-run/fake-expected.json", fake);
      Map<String, Object> value = bug.toMap();
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> evidence = (List<Map<String, Object>>) value.get("evidence");
      evidence.get(0).put("relativePath", "runs/bug-membership-run/fake-expected.json");
      evidence.get(0).put("sha256", Sha256.a(fake));
      BugDraft forged = BugDraft.fromMap(value);
      org.junit.Assert.assertThrows(IllegalArgumentException.class,
         () -> new BugDraftService().save(workspace, forged));
   }

   @Test
   public void realReadinessProjectionIsUsedWhenPresent() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      writeOwnedCoverageProjection(List.of("formal-it-1"));
      service.export(FLOW_ID, "reports");
      tools.jackson.databind.JsonNode json = MAPPER.readTree(
         workspace.resolve("reports/test-report.json"));
      String readiness = json.get("sections").get("7-coverage").get("readiness").asText();
      assertFalse(readiness.isBlank());
      assertFalse(json.toString().contains("report.gap.readiness.not-evaluated"));
      assertFalse(json.toString().contains("report.gap.readiness.unverified"));
   }

   @Test
   public void tamperedLinkConfigurationCannotAlterReportEnvironment() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path link = workspace.resolve("execution/formal/formal-it-1.json");
      Map<String, Object> value = readObject(link);
      @SuppressWarnings("unchecked")
      Map<String, Object> configuration = (Map<String, Object>) value.get("configuration");
      configuration.put("browser", "tampered-browser");
      workspace.replaceAtomic("execution/formal/formal-it-1.json",
         (io.karatelabs.common.Json.of(value).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().toString().contains("integrity.run-config.mismatch"));
      assertTrue(MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString()
         .contains("chrome-120"));
   }

   @Test
   public void nativeReportIsDiscoveredFromTheExactRunDirectory() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path link = workspace.resolve("execution/formal/formal-it-1.json");
      Map<String, Object> value = readObject(link);
      // The linker projection may omit the native entry, but the evidence artifact digest must
      // stay anchored; the native report is then discovered from the persisted run evidence.
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> artifacts = new ArrayList<>(
         (List<Map<String, Object>>) (List<?>) value.get("artifacts"));
      artifacts.removeIf(artifact -> {
         String path = String.valueOf(artifact.get("path"));
         return !path.endsWith("/testflow-run-evidence.json") && !path.endsWith("/meta.json");
      });
      value.put("artifacts", artifacts);
      workspace.replaceAtomic("execution/formal/formal-it-1.json",
         (io.karatelabs.common.Json.of(value).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("PASS", result.testVerdict());
      assertTrue(result.artifacts().stream().map(ArtifactRef::path)
         .anyMatch(path -> path.endsWith("karate/native/formal-it-1/karate-summary.html")));
   }

   @Test
   public void nativeReportFromAnotherRunIsRejected() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      byte[] bytes = "<html>other</html>\n".getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic("runs/other-run/karate-summary.html", bytes);
      Files.deleteIfExists(workspace.resolve("runs/formal-it-1/karate-summary.html"));
      Path link = workspace.resolve("execution/formal/formal-it-1.json");
      Map<String, Object> value = readObject(link);
      value.put("artifacts", List.of(Map.of("path", "runs/other-run/karate-summary.html",
         "sha256", Sha256.a(bytes), "size", bytes.length)));
      workspace.replaceAtomic("execution/formal/formal-it-1.json",
         (io.karatelabs.common.Json.of(value).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().toString()
         .contains("native.karate.artifact.cross-run"));
      assertTrue(result.integrityIssues().contains("native.karate.artifact.missing"));
   }

   @Test
   public void missingSourceAndAuditEmitIncompleteReportGaps() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Files.delete(workspace.resolve("source/source-manifest.json"));
      Files.delete(workspace.resolve("source/evidence-manifest.json"));
      Files.delete(workspace.resolve("design/case-audit.json"));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      String issues = result.integrityIssues().toString();
      assertTrue(issues.contains("integrity.source-manifest.missing"));
      assertTrue(issues.contains("integrity.evidence-manifest.missing"));
      assertTrue(issues.contains("integrity.case-audit.missing"));
      assertTrue(issues.contains("approval.current.verification-unavailable"));
   }

   @Test
   public void blockedCountsSurviveAnOldGreenLink() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      recordEligibility(caseId, "blocked");
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      tools.jackson.databind.JsonNode counts = MAPPER.readTree(
         workspace.resolve("reports/test-report.json")).get("counts");
      assertEquals(1, counts.get("blocked").asInt());
      assertTrue(reportCases().get(caseId).get("blocked").asBoolean());
   }

   @Test
   public void malformedRecordedTimestampIsDisclosedNotSilentlyReordered() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path link = workspace.resolve("execution/formal/formal-it-1.json");
      Map<String, Object> value = readObject(link);
      value.put("recordedAt", "not-a-date");
      workspace.replaceAtomic("execution/formal/formal-it-1.json",
         (io.karatelabs.common.Json.of(value).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().toString().contains("integrity.order.invalid"));
   }

   @Test
   public void unselectedHistoricalManifestIsIgnored() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path manifestFile = workspace.resolve(
         io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex.MANIFEST_FILE);
      Map<String, Object> document = readObject(manifestFile);
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> list = new ArrayList<>(
         (List<Map<String, Object>>) (List<?>) document.get("manifests"));
      Map<String, Object> historical = new LinkedHashMap<>(list.get(0));
      historical.put("caseId", formalCaseIds().get(1));
      historical.put("approvedCaseDigest", "f".repeat(64));
      list.add(historical);
      document.put("manifests", list);
      workspace.replaceAtomic(
         io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex.MANIFEST_FILE,
         (io.karatelabs.common.Json.of(document).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("PASS", result.testVerdict());
   }

   @Test
   public void completedFlowCanStillSaveATrustedBug() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      completeFlow();
      BugDraft bug = saveBugFor(caseId, "bug-terminal-run");
      assertTrue(Files.isRegularFile(workspace.resolve("bugs/" + bug.bugId() + ".md")));
   }

   @Test
   public void exactRunBugPendingDisclosureNamesTheExistingBug() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      BugDraft bug = saveBugFor(caseId, "bug-pending-run");
      Map<String, Object> run = installFailedRun(caseId, "bug-pending-run", "expected-value",
         "actual-value", "match response.code == 0", true);
      writeDiagnosis(caseId, "bug-pending-run", "product-defect-candidate");
      String secondScript = "automation/features/" + caseId + "-pending.feature";
      byte[] bytes = "Feature: pending\n".getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic(secondScript, bytes);
      Path manifestFile = workspace.resolve(
         io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex.MANIFEST_FILE);
      Map<String, Object> document = readObject(manifestFile);
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> list = new ArrayList<>(
         (List<Map<String, Object>>) (List<?>) document.get("manifests"));
      Map<String, Object> second = new LinkedHashMap<>(list.get(0));
      second.put("scriptRef", secondScript);
      second.put("sourceDigest", Sha256.a(bytes));
      second.put("assertionIds", List.of(caseId + "-B1"));
      list.add(second);
      document.put("manifests", list);
      workspace.replaceAtomic(
         io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex.MANIFEST_FILE,
         (io.karatelabs.common.Json.of(document).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      writeBatch(1, 1, 0, 0, List.of(run));
      service.export(FLOW_ID, "reports");
      String rejections = MAPPER.readTree(workspace.resolve("reports/test-report.json"))
         .get("notCreatedBugs").toString();
      assertTrue(rejections.contains(bug.bugId()));
      assertTrue(rejections.contains("remains PENDING"));
   }

   @Test
   public void revisedApprovedSourceCannotPassAnOlderRun() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      CanonicalCase approved = canonicalCase(caseId);
      writeManifest(caseId, "f".repeat(64), List.of(caseId + "-main"),
         List.of(caseId + "-A1"));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
      assertTrue(MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString()
         .contains("verification.source"));
   }

   @Test
   public void subsetOfApprovedAssertionsCannotPass() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      String script = "automation/features/" + caseId + ".feature";
      String sourceDigest = Sha256.a(Files.readAllBytes(workspace.resolve(script)));
      writeManifest(caseId, sourceDigest, List.of(caseId + "-main"),
         List.of(caseId + "-A1", caseId + "-A2", caseId + "-A3", caseId + "-A4"));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
      assertTrue(MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString()
         .contains("assertion.missing"));
   }

   @Test
   public void staleTApprovalRequiresApprovalBeforeExport() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path canonical = workspace.resolve("design/canonical-cases.json");
      tools.jackson.databind.JsonNode tree = MAPPER.readTree(Files.readAllBytes(canonical));
      ((tools.jackson.databind.node.ObjectNode) tree.get("cases").get(0))
         .put("title", "revised approved title");
      Files.write(canonical, MAPPER.writeValueAsBytes(tree));
      org.junit.Assert.assertThrows(
         io.karatelabs.ext.testflow.core.ApprovalRequiredException.class,
         () -> service.export(FLOW_ID, "reports"));
   }

   @Test
   public void latestIncompleteBatchCannotProduceOverallPass() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Map<String, Object> batch = readObject(workspace.resolve(
         "execution/formal/batches/formal-batch-it-1.json"));
      batch.put("incomplete", true);
      batch.put("issues", List.of("execution.aborted"));
      workspace.replaceAtomic("execution/formal/batches/formal-batch-it-1.json",
         (io.karatelabs.common.Json.of(batch).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString()
         .contains("integrity.batch.incomplete"));
   }

   @Test
   public void corruptLinkTerminalStatusIsPendingAndDoesNotAbortExport() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path link = workspace.resolve("execution/formal/formal-it-1.json");
      Map<String, Object> value = readObject(link);
      value.remove("terminalStatus");
      workspace.replaceAtomic("execution/formal/formal-it-1.json",
         (io.karatelabs.common.Json.of(value).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
   }

   @Test
   public void symlinkedSidecarDirectoryIsRejected() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path batches = workspace.resolve("execution/formal/batches");
      Path outside = temp.newFolder("outside-batches").toPath();
      Files.move(batches, outside.resolve("batches"));
      Files.createSymbolicLink(batches, outside.resolve("batches"));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().toString().contains("integrity.symlink"));
   }

   @Test
   public void missingNativeKarateArtifactDowngradesInsteadOfFabricatingOne()
      throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path link = workspace.resolve("execution/formal/formal-it-1.json");
      Map<String, Object> value = readObject(link);
      value.put("artifacts", List.of());
      workspace.replaceAtomic("execution/formal/formal-it-1.json",
         (io.karatelabs.common.Json.of(value).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      Files.deleteIfExists(workspace.resolve("runs/formal-it-1/karate-summary.html"));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().contains("native.karate.artifact.missing"));
      assertTrue(Files.isRegularFile(workspace.resolve("reports/karate/flow-summary.json")));
   }

   @Test
   public void latestCompleteTerminalEvidenceBeatsANewerInterruptedLink() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      // Older green already has recorded order from file time; add a newer interrupted link.
      writeInterruptedLink(caseId, "formal-interrupted-newer", "2099-01-01T00:00:00Z");
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertEquals("通过", reportCases().get(caseId).get("executionResult").asText());
      assertTrue(result.integrityIssues().toString().contains("latest.run.incomplete"));
   }

   @Test
   public void tamperedBugEvidenceDowngradesTheReport() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      BugDraft bug = saveBugFor(caseId, "bug-tamper-run");
      Files.writeString(workspace.resolve("runs/bug-tamper-run/testflow-run-evidence.json"),
         "tampered\n", StandardCharsets.UTF_8);
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      String json = MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString();
      assertTrue(json.contains("integrity.bug"));
      assertEquals(0, MAPPER.readTree(workspace.resolve("reports/test-report.json"))
         .get("bugs").size());
      assertTrue(MAPPER.readTree(workspace.resolve("reports/test-report.json"))
         .get("notCreatedBugs").toString().contains("untrusted Bug sidecar"));
   }

   @Test
   public void reportedBugOwnerAndSecretValuesAreRedactedButSecretReferencesSurvive()
      throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      saveBugFor(caseId, "bug-secret-run");
      Path bugsFile = workspace.resolve("bugs/bugs.json");
      Map<String, Object> document = readObject(bugsFile);
      @SuppressWarnings("unchecked")
      Map<String, Object> bug = (Map<String, Object>) ((List<?>) document.get("bugs")).get(0);
      bug.put("owner", "owner token=" + BugFixtures.SECRET_VALUE + " "
         + BugFixtures.SECRET_REFERENCE);
      workspace.replaceAtomic("bugs/bugs.json",
         (io.karatelabs.common.Json.of(document).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      service.export(FLOW_ID, "reports");
      String json = Files.readString(workspace.resolve("reports/test-report.json"));
      String html = Files.readString(workspace.resolve("reports/test-report.html"));
      String md = Files.readString(workspace.resolve("reports/test-report.md"));
      for (String text : List.of(json, html, md)) {
         assertFalse(text.contains(BugFixtures.SECRET_VALUE));
         assertTrue(text.contains(BugFixtures.SECRET_REFERENCE));
      }
   }

   @Test
   public void repairClassificationVariantsUseTheCanonicalParser() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      Map<String, Object> run = installFailedRun(caseId, "red-repair-variant",
         "expected-value", "actual-value", "match response.code == 0", true);
      writeBatch(1, 1, 0, 0, List.of(run));
      List<String> refs = List.of("runs/red-repair-variant/testflow-run-evidence.json");

      writeRepairAttemptFields(caseId, "red-repair-variant", " Product-Defect-Candidate ",
         caseId + "-A1", "expected-value", "actual-value", refs);
      TestFlowService.ExportResult product = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", product.testVerdict());
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
      assertTrue(product.integrityIssues().toString().contains("diagnosis.repair.product"));

      writeRepairAttemptFields(caseId, "red-repair-variant", "AUTOMATION-DEFECT",
         caseId + "-A1", "expected-value", "actual-value", refs);
      TestFlowService.ExportResult automation = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", automation.testVerdict());
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
      assertEquals("automation-defect",
         reportCases().get(caseId).get("failureClassification").asText());

      writeRepairAttemptFields(caseId, "red-repair-variant", "not-a-classification",
         caseId + "-A1", "expected-value", "actual-value", refs);
      TestFlowService.ExportResult unknown = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", unknown.testVerdict());
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
      assertTrue(unknown.integrityIssues().toString().contains("diagnosis.invalid"));
   }

   @Test
   public void durableDiagnosisMustBindAnApprovedFailedAssertion() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      Map<String, Object> run = installFailedRun(caseId, "red-unapproved-assertion",
         "expected-value", "actual-value", "match response.code == 0", true);
      appendFailedAssertion(caseId, "red-unapproved-assertion", "UNKNOWN-FAIL",
         "unapproved-scenario", "other-expected", "other-actual");
      writeDiagnosisFields(caseId, "red-unapproved-assertion", "product-defect-candidate",
         "UNKNOWN-FAIL", "other-expected", "other-actual",
         List.of("runs/red-unapproved-assertion/testflow-run-evidence.json"));
      writeBatch(1, 1, 0, 0, List.of(run));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
      assertTrue(result.integrityIssues().toString().contains("diagnosis.outcome.binding"));
   }

   @Test
   public void durableDiagnosisMustBindAnApprovedScenario() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      Map<String, Object> run = installFailedRun(caseId, "red-unapproved-scenario",
         "expected-value", "actual-value", "match response.code == 0", true);
      // A failed approved assertion exists elsewhere in the run; the diagnosis points at the
      // same assertion id under an unapproved scenario with matching outcome values.
      prependFailedAssertion(caseId, "red-unapproved-scenario", caseId + "-A1",
         "unapproved-scenario", "scenario-expected", "scenario-actual");
      writeDiagnosisFields(caseId, "red-unapproved-scenario", "product-defect-candidate",
         caseId + "-A1", "scenario-expected", "scenario-actual",
         List.of("runs/red-unapproved-scenario/testflow-run-evidence.json"));
      writeBatch(1, 1, 0, 0, List.of(run));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
      assertTrue(result.integrityIssues().toString().contains("diagnosis.outcome.binding"));
   }

   @Test
   public void everyDurableDiagnosisEvidenceRefMustBeAnOriginalRunArtifact() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      Map<String, Object> run = installFailedRun(caseId, "red-mixed-refs", "expected-value",
         "actual-value", "match response.code == 0", true);
      byte[] extra = "{\"unrelated\":true}\n".getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic("runs/red-mixed-refs/unrelated.json", extra);
      writeDiagnosisFields(caseId, "red-mixed-refs", "product-defect-candidate",
         caseId + "-A1", "expected-value", "actual-value",
         List.of("runs/red-mixed-refs/testflow-run-evidence.json",
            "runs/red-mixed-refs/unrelated.json"));
      writeBatch(1, 1, 0, 0, List.of(run));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
      assertTrue(result.integrityIssues().toString().contains("diagnosis.outcome.binding"));
   }

   @Test
   public void multipleOriginalArtifactsStillAuthorizeTheExactRed() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      Map<String, Object> run = installFailedRun(caseId, "red-multi-ref", "expected-value",
         "actual-value", "match response.code == 0", true);
      writeDiagnosisFields(caseId, "red-multi-ref", "product-defect-candidate",
         caseId + "-A1", "expected-value", "actual-value",
         List.of("runs/red-multi-ref/testflow-run-evidence.json",
            "runs/red-multi-ref/karate-summary.html"));
      writeBatch(1, 1, 0, 0, List.of(run));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("FAIL", result.testVerdict());
      assertEquals("不通过", reportCases().get(caseId).get("executionResult").asText());
   }

   @Test
   public void realBoundedRepairAttemptPersistsTheOutcomeTheReportConsumes() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      String sourceText = repairableFeature(caseId);
      Map<String, Object> run = installFailedRunWithSource(caseId, "red-real-repair",
         sourceText, "expected-value", "actual-value", "match response.code == 0", true);
      byte[] before = sourceText.getBytes(StandardCharsets.UTF_8);
      byte[] after = sourceText.replace("    * method get\n",
         "    * def ready = 'yes'\n    * method get\n").getBytes(StandardCharsets.UTF_8);
      CanonicalCase approved = canonicalCase(caseId);
      io.karatelabs.ext.testflow.repair.RepairContext context =
         new io.karatelabs.ext.testflow.repair.RepairContext(caseId,
            "automation/features/" + caseId + ".feature",
            io.karatelabs.ext.testflow.repair.RepairContext.REST_API, "formal",
            FailureClassification.AUTOMATION_DEFECT, List.of(caseId + "-main"),
            consumerAssertions(caseId), approved.metadataStrings("requirementCriteria"),
            AutomationManifest.caseDigest(approved), Sha256.a(before),
            ApprovalFixtures.validPolicy());
      io.karatelabs.ext.testflow.repair.RepairResult repair =
         new io.karatelabs.ext.testflow.repair.BoundedRepairService(workspace).repair(
            new io.karatelabs.ext.testflow.repair.RepairRequest("real-attempt", context,
               "red-real-repair", before, after,
               List.of("runs/red-real-repair/testflow-run-evidence.json")));
      assertTrue(repair.issues().toString(), repair.accepted());
      String attempt = newestRepairAttempt(caseId);
      Map<String, Object> stored = readObject(workspace.resolve(attempt));
      assertEquals(caseId + "-A1", stored.get("failedAssertionId"));
      assertEquals("expected-value", stored.get("expected"));
      assertEquals("actual-value", stored.get("actual"));
      assertEquals(Sha256.a(before), stored.get("beforeSourceDigest"));

      writeBatch(1, 1, 0, 0, List.of(run));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
      assertEquals("automation-defect",
         reportCases().get(caseId).get("failureClassification").asText());
   }

   @Test
   public void savedBugAndMissingInputsRenderAnIncompleteIntegrityReport() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      saveBugFor(caseId, "bug-damaged-inputs");
      installFailedRun(caseId, "bug-damaged-inputs", "expected-value", "actual-value",
         "match response.code == 0", true);
      Files.delete(workspace.resolve("source/source-manifest.json"));
      Files.delete(workspace.resolve("source/evidence-manifest.json"));
      Files.delete(workspace.resolve("design/case-audit.json"));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      String issues = result.integrityIssues().toString();
      assertTrue(issues.contains("approval.current.verification-unavailable"));
      assertTrue(issues.contains("integrity.source-manifest.missing"));
      assertTrue(issues.contains("integrity.evidence-manifest.missing"));
      assertEquals(0, MAPPER.readTree(workspace.resolve("reports/test-report.json"))
         .get("bugs").size());
   }

   @Test
   public void tamperedRegularCaseAuditWithSavedBugStillExportsIncomplete() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      saveBugFor(caseId, "bug-tampered-audit");
      installFailedRun(caseId, "bug-tampered-audit", "expected-value", "actual-value",
         "match response.code == 0", true);
      workspace.replaceAtomic("design/case-audit.json",
         "{\"schema\":\"tampered\"}\n".getBytes(StandardCharsets.UTF_8));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().toString()
         .contains("approval.current.verification-unavailable"));
   }

   @Test
   public void tamperedRegularSourceManifestIsDisclosedNotApprovalRequired() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      workspace.replaceAtomic("source/source-manifest.json",
         "not-json\n".getBytes(StandardCharsets.UTF_8));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      String issues = result.integrityIssues().toString();
      assertTrue(issues.contains("approval.current.auxiliary-damage"));
      assertTrue(issues.contains("integrity.source-manifest.unreadable"));
   }

   @Test
   public void genuineCanonicalChangePlusMissingSourceStaysApprovalRequired() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path canonical = workspace.resolve("design/canonical-cases.json");
      tools.jackson.databind.JsonNode tree = MAPPER.readTree(Files.readAllBytes(canonical));
      ((tools.jackson.databind.node.ObjectNode) tree.get("cases").get(0))
         .put("title", "genuine post-approval revision");
      Files.write(canonical, MAPPER.writeValueAsBytes(tree));
      Files.delete(workspace.resolve("source/source-manifest.json"));

      org.junit.Assert.assertThrows(
         io.karatelabs.ext.testflow.core.ApprovalRequiredException.class,
         () -> service.export(FLOW_ID, "reports"));
   }

   @Test
   public void damagedApprovalSnapshotIsAControlledApprovalFailure() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      ApprovalRecord approval = service.approvals().casesApproval(FLOW_ID);
      workspace.replaceAtomic(approval.snapshot().path(),
         "{\"schema\":\"tampered\"}\n".getBytes(StandardCharsets.UTF_8));

      org.junit.Assert.assertThrows(
         io.karatelabs.ext.testflow.core.ApprovalRequiredException.class,
         () -> service.export(FLOW_ID, "reports"));
   }

   @Test
   public void fakeLinkArtifactInventoryCannotAuthorizeMandatoryBugEvidence() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      BugDraft bug = saveBugFor(caseId, "bug-fake-link-run");
      installFailedRun(caseId, "bug-fake-link-run", "expected-value", "actual-value",
         "match response.code == 0", true);
      byte[] fake = "{\"fake\":true}\n".getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic("runs/bug-fake-link-run/fake-expected.json", fake);
      Path link = workspace.resolve("execution/formal/bug-fake-link-run.json");
      Map<String, Object> document = readObject(link);
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> artifacts = new ArrayList<>(
         (List<Map<String, Object>>) (List<?>) document.get("artifacts"));
      artifacts.add(Map.of("path", "runs/bug-fake-link-run/fake-expected.json",
         "sha256", Sha256.a(fake), "size", fake.length));
      document.put("artifacts", artifacts);
      workspace.replaceAtomic("execution/formal/bug-fake-link-run.json",
         (io.karatelabs.common.Json.of(document).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));

      Map<String, Object> forged = bug.toMap();
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> evidence = (List<Map<String, Object>>) forged.get("evidence");
      evidence.get(0).put("relativePath", "runs/bug-fake-link-run/fake-expected.json");
      evidence.get(0).put("sha256", Sha256.a(fake));
      BugDraft unverified = BugDraft.fromMap(forged);
      org.junit.Assert.assertThrows(IllegalArgumentException.class,
         () -> new BugDraftService().save(workspace, unverified));
   }

   @Test
   public void metaOnlyTamperCannotChangeReportConfiguration() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path meta = workspace.resolve("runs/formal-it-1/meta.json");
      Map<String, Object> document = readObject(meta);
      @SuppressWarnings("unchecked")
      Map<String, Object> configuration = (Map<String, Object>) document.get("configuration");
      configuration.put("browser", "evil-browser");
      workspace.replaceAtomic("runs/formal-it-1/meta.json",
         (io.karatelabs.common.Json.of(document).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().toString().contains("integrity.run-meta.digest"));
      assertFalse(MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString()
         .contains("evil-browser"));
   }

   @Test
   public void consistentlyTamperedLinkAndMetaCannotChangeReportConfiguration() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path meta = workspace.resolve("runs/formal-it-1/meta.json");
      Map<String, Object> document = readObject(meta);
      @SuppressWarnings("unchecked")
      Map<String, Object> configuration = (Map<String, Object>) document.get("configuration");
      configuration.put("browser", "evil-browser");
      byte[] metaBytes = (io.karatelabs.common.Json.of(document).toStringPretty() + "\n")
         .getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic("runs/formal-it-1/meta.json", metaBytes);

      Path link = workspace.resolve("execution/formal/formal-it-1.json");
      Map<String, Object> linkDocument = readObject(link);
      @SuppressWarnings("unchecked")
      Map<String, Object> linkConfiguration =
         (Map<String, Object>) linkDocument.get("configuration");
      linkConfiguration.put("browser", "evil-browser");
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> artifacts = new ArrayList<>(
         (List<Map<String, Object>>) (List<?>) linkDocument.get("artifacts"));
      for (Map<String, Object> artifact : artifacts) {
         if ("runs/formal-it-1/meta.json".equals(String.valueOf(artifact.get("path")))) {
            artifact.put("sha256", Sha256.a(metaBytes));
            artifact.put("size", metaBytes.length);
         }
      }
      linkDocument.put("artifacts", artifacts);
      workspace.replaceAtomic("execution/formal/formal-it-1.json",
         (io.karatelabs.common.Json.of(linkDocument).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().toString().contains("integrity.run-config.mismatch"));
      String json = MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString();
      assertFalse(json.contains("evil-browser"));
      assertTrue(json.contains("chrome-120"));
   }

   @Test
   public void aForeignRunMetaIsRejected() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      byte[] foreign = ("{\"schema\":\"karate-test-flow-run-meta/v1\","
         + "\"runId\":\"other-run\",\"configuration\":{\"browser\":\"evil-browser\","
         + "\"protocol\":\"rest\",\"configVersion\":\"cfg-it\"}}\n")
         .getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic("runs/formal-it-1/meta.json", foreign);
      Path link = workspace.resolve("execution/formal/formal-it-1.json");
      Map<String, Object> linkDocument = readObject(link);
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> artifacts = new ArrayList<>(
         (List<Map<String, Object>>) (List<?>) linkDocument.get("artifacts"));
      for (Map<String, Object> artifact : artifacts) {
         if ("runs/formal-it-1/meta.json".equals(String.valueOf(artifact.get("path")))) {
            artifact.put("sha256", Sha256.a(foreign));
            artifact.put("size", foreign.length);
         }
      }
      linkDocument.put("artifacts", artifacts);
      workspace.replaceAtomic("execution/formal/formal-it-1.json",
         (io.karatelabs.common.Json.of(linkDocument).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().toString().contains("integrity.run-meta.identity"));
      String json = MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString();
      assertFalse(json.contains("evil-browser"));
   }

   @Test
   public void nativeTraversalOutOfTheRunDirectoryIsAlwaysInvalid() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      byte[] other = "<html>other run</html>\n".getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic("runs/other-run/karate-summary.html", other);
      Path link = workspace.resolve("execution/formal/formal-it-1.json");
      Map<String, Object> document = readObject(link);
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> artifacts = new ArrayList<>(
         (List<Map<String, Object>>) (List<?>) document.get("artifacts"));
      artifacts.add(Map.of("path",
         "runs/formal-it-1/../other-run/karate-summary.html",
         "sha256", Sha256.a(other), "size", other.length));
      document.put("artifacts", artifacts);
      workspace.replaceAtomic("execution/formal/formal-it-1.json",
         (io.karatelabs.common.Json.of(document).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().toString()
         .contains("native.karate.artifact.cross-run"));
      assertFalse(result.artifacts().stream().map(ArtifactRef::path)
         .anyMatch(path -> path.contains("other-run")));
   }

   @Test
   public void nativeReportMustBeInThePersistedRunEvidenceInventory() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path evidenceFile = workspace.resolve("runs/formal-it-1/testflow-run-evidence.json");
      Map<String, Object> evidence = readObject(evidenceFile);
      evidence.put("artifacts", List.of());
      byte[] bytes = (io.karatelabs.common.Json.of(evidence).toStringPretty() + "\n")
         .getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic("runs/formal-it-1/testflow-run-evidence.json", bytes);
      Path link = workspace.resolve("execution/formal/formal-it-1.json");
      Map<String, Object> document = readObject(link);
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> artifacts = new ArrayList<>(
         (List<Map<String, Object>>) (List<?>) document.get("artifacts"));
      for (Map<String, Object> artifact : artifacts) {
         if ("runs/formal-it-1/testflow-run-evidence.json"
            .equals(String.valueOf(artifact.get("path")))) {
            artifact.put("sha256", Sha256.a(bytes));
            artifact.put("size", bytes.length);
         }
      }
      document.put("artifacts", artifacts);
      workspace.replaceAtomic("execution/formal/formal-it-1.json",
         (io.karatelabs.common.Json.of(document).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().toString()
         .contains("native.karate.artifact.missing:formal-it-1"));
   }

   @Test
   public void invalidHistoricalUnselectedManifestIsIgnored() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path manifestFile = workspace.resolve(
         io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex.MANIFEST_FILE);
      Map<String, Object> document = readObject(manifestFile);
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> list = new ArrayList<>(
         (List<Map<String, Object>>) (List<?>) document.get("manifests"));
      Map<String, Object> historical = new LinkedHashMap<>();
      historical.put("caseId", "historical-unselected-case");
      historical.put("technicalValidation", "not-a-real-status");
      list.add(historical);
      document.put("manifests", list);
      workspace.replaceAtomic(
         io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex.MANIFEST_FILE,
         (io.karatelabs.common.Json.of(document).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("PASS", result.testVerdict());
   }

   @Test
   public void missingBugIndexIsAValidEmptyCollection() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      assertFalse(Files.exists(workspace.resolve(BugDraftService.BUGS_FILE)));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("PASS", result.testVerdict());
      assertFalse(result.integrityIssues().toString().contains("integrity.bugs"));
   }

   @Test
   public void untrustedBugIndexShapesAreExplicitlyDisclosed() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path bugs = workspace.resolve(BugDraftService.BUGS_FILE);
      workspace.replaceAtomic(BugDraftService.BUGS_FILE,
         "not-json\n".getBytes(StandardCharsets.UTF_8));
      TestFlowService.ExportResult malformed = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", malformed.testVerdict());
      assertTrue(malformed.integrityIssues().toString().contains("integrity.bugs"));

      Files.delete(bugs);
      Files.createDirectories(bugs);
      TestFlowService.ExportResult directory = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", directory.testVerdict());
      assertTrue(directory.integrityIssues().toString().contains("integrity.bugs.unreadable"));

      Files.delete(bugs);
      Path outside = temp.newFolder("outside-bug-index").toPath().resolve("bugs.json");
      Files.writeString(outside, "{\"schema\":\"karate-test-flow-bugs/v1\",\"bugs\":[]}\n",
         StandardCharsets.UTF_8);
      Files.createSymbolicLink(bugs, outside);
      TestFlowService.ExportResult symlink = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", symlink.testVerdict());
      assertTrue(symlink.integrityIssues().toString().contains("integrity.symlink"));
   }

   @Test
   public void distributionsAndRecordedRunsUseTheSelectedDenominator() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("PASS", result.testVerdict());
      tools.jackson.databind.JsonNode distribution = MAPPER.readTree(
         workspace.resolve("reports/test-report.json")).get("sections").get("3-distribution");
      assertEquals(1, distribution.get("uniqueApprovedCases").asInt());
      assertEquals(1, distribution.get("recordedRunCount").asInt());
      assertEquals(1, sum(distribution.get("automationDistribution")));
      assertEquals(1, sum(distribution.get("caseSetDistribution")));
      String json = MAPPER.readTree(workspace.resolve("reports/test-report.json")).toString();
      assertTrue(json.contains("report.gap.not-asserted.unavailable"));
   }

   @Test
   public void wrongFlowAndStaleCoverageReadinessAreNotImported() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));

      writeOwnedCoverageProjection(List.of("formal-it-1"), "other-flow", null);
      TestFlowService.ExportResult foreign = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", foreign.testVerdict());
      assertTrue(foreign.integrityIssues().toString()
         .contains("integrity.coverage.flow-mismatch"));
      assertEquals("NOT_EVALUATED", MAPPER.readTree(workspace.resolve("reports/test-report.json"))
         .get("sections").get("7-coverage").get("readiness").asText());

      writeOwnedCoverageProjection(List.of("other-run"), FLOW_ID, null);
      TestFlowService.ExportResult stale = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", stale.testVerdict());
      assertTrue(stale.integrityIssues().toString().contains("integrity.coverage.unverified"));
      assertEquals("NOT_EVALUATED", MAPPER.readTree(workspace.resolve("reports/test-report.json"))
         .get("sections").get("7-coverage").get("readiness").asText());

      writeOwnedCoverageProjection(List.of("formal-it-1"), FLOW_ID, null);
      TestFlowService.ExportResult current = service.export(FLOW_ID, "reports");
      tools.jackson.databind.JsonNode json = MAPPER.readTree(
         workspace.resolve("reports/test-report.json"));
      assertFalse(json.get("sections").get("7-coverage").get("readiness").asText().isBlank());
      assertFalse(json.toString().contains("report.gap.readiness.unverified"));
   }

   @Test
   public void readinessRequiresTheCompleteRecordedRunSetAndAuthenticatedDigest() throws Exception {
      List<String> selected = new ArrayList<>(formalCaseIds().subList(0, 2));
      selected.sort(String::compareTo);
      approveSelected(selected);
      installGreenFormalEvidence(selected);
      List<String> runs = List.of("formal-it-1", "formal-it-2");

      writeOwnedCoverageProjection(List.of("formal-it-1"), FLOW_ID, null);
      TestFlowService.ExportResult subset = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", subset.testVerdict());
      assertTrue(subset.integrityIssues().toString().contains("integrity.coverage.unverified"));
      assertEquals("NOT_EVALUATED", MAPPER.readTree(workspace.resolve("reports/test-report.json"))
         .get("sections").get("7-coverage").get("readiness").asText());

      writeOwnedCoverageProjection(runs, FLOW_ID, null);
      TestFlowService.ExportResult complete = service.export(FLOW_ID, "reports");
      assertEquals("PASS", complete.testVerdict());
      tools.jackson.databind.JsonNode json = MAPPER.readTree(
         workspace.resolve("reports/test-report.json"));
      assertFalse(json.get("sections").get("7-coverage").get("readiness").asText().isBlank());
      assertFalse(json.toString().contains("report.gap.readiness.unverified"));

      byte[] tampered = Files.readAllBytes(
         workspace.resolve("reports/ext/coverage/coverage-data.json"));
      workspace.replaceAtomic("reports/ext/coverage/coverage-data.json",
         (new String(tampered, StandardCharsets.UTF_8) + " ").getBytes(StandardCharsets.UTF_8));
      TestFlowService.ExportResult damage = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", damage.testVerdict());
      assertTrue(damage.integrityIssues().toString().contains("integrity.coverage.unverified"));
   }

   @Test
   public void selectedReadinessIgnoresUnrelatedUnselectedHistoricalRunLinks() throws Exception {
      List<String> cases = new ArrayList<>(formalCaseIds().subList(0, 2));
      cases.sort(String::compareTo);
      approveSelected(List.of(cases.get(0)));
      // Both links have real persisted receipt inventories; only the first case is T-selected.
      installGreenFormalEvidence(cases);
      writeOwnedCoverageProjection(List.of("formal-it-1"));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals(result.integrityIssues().toString(), "PASS", result.testVerdict());
      var json = MAPPER.readTree(workspace.resolve("reports/test-report.json"));
      assertEquals(1, json.get("counts").get("uniqueApprovedCases").asInt());
      assertEquals(1, json.get("counts").get("runs").asInt());
      assertFalse(json.toString().contains("report.gap.readiness.unverified"));
      assertEquals("READY", json.get("sections").get("7-coverage").get("readiness").asText());
      writeOwnedCoverageProjection(List.of("formal-it-1", "formal-it-2"));
      TestFlowService.ExportResult overOwned = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", overOwned.testVerdict());
      assertTrue(overOwned.integrityIssues().toString().contains("integrity.coverage.unverified"));
   }

   @Test
   public void readinessOwnershipCannotOmitAnAlternateEvidenceRun() throws Exception {
      List<String> selected = new ArrayList<>(formalCaseIds().subList(0, 2));
      selected.sort(String::compareTo);
      approveSelected(selected);
      installGreenFormalEvidence(selected);
      String conventional = "runs/formal-it-2/testflow-run-evidence.json";
      String alternate = "runs/formal-it-2/alternate-evidence.json";
      byte[] evidenceBytes = Files.readAllBytes(workspace.resolve(conventional));
      workspace.replaceAtomic(alternate, evidenceBytes);
      Path linkPath = workspace.resolve("execution/formal/formal-it-2.json");
      Map<String, Object> link = readObject(linkPath);
      link.put("evidenceRef", alternate);
      List<Map<String, Object>> artifacts = new ArrayList<>();
      for (Object value : (List<?>) link.get("artifacts")) {
         Map<String, Object> artifact = new LinkedHashMap<>((Map<String, Object>) value);
         if (conventional.equals(artifact.get("path"))) {
            artifact.put("path", alternate);
         }
         artifacts.add(artifact);
      }
      link.put("artifacts", artifacts);
      workspace.replaceAtomic("execution/formal/formal-it-2.json",
         (io.karatelabs.common.Json.of(link).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      writeOwnedCoverageProjection(List.of("formal-it-1", "formal-it-2"),
         List.of("formal-it-1"), FLOW_ID, null);

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().toString().contains("integrity.coverage.unverified"));
      assertEquals("NOT_EVALUATED", MAPPER.readTree(workspace.resolve("reports/test-report.json"))
         .get("sections").get("7-coverage").get("readiness").asText());
   }

   @Test
   public void trustedBugCreationRejectsAnApprovedButWrongAssertionScenarioPair() throws Exception {
      String caseId = formalCaseIds().get(0);
      String runId = "bug-wrong-pair-run";
      approveSelected(List.of(caseId));
      BugEvidence bugEvidence = pairBugEvidence(caseId, runId, true);
      List<String> gateCodes = BugEvidenceGate.codes(new BugEvidenceGate().validate(bugEvidence));
      assertTrue(gateCodes.toString(), gateCodes.contains("assertion-scenario.not-approved"));
      assertTrue(new BugDraftService().createTrusted(workspace, bugEvidence).isEmpty());
   }

   @Test
   public void bugVerifyAndSaveRejectAnIndividuallyApprovedButWrongPair() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      BugDraftService bugs = new BugDraftService();
      BugDraft valid = bugs.createTrusted(workspace,
         pairBugEvidence(caseId, "bug-save-pair", false)).orElseThrow();
      assertTrue(bugs.verifySaved(workspace, valid).toString(), bugs.verifySaved(workspace, valid).isEmpty());
      bugs.save(workspace, valid);
      byte[] before = Files.readAllBytes(workspace.resolve(BugDraftService.BUGS_FILE));
      Map<String, Object> changed = new LinkedHashMap<>(valid.toMap());
      changed.put("scenarioStableId", caseId + "-S2"); // S2 and A1 are each approved, not together.
      BugDraft wrong = BugDraft.fromMap(changed);
      assertTrue(bugs.verifySaved(workspace, wrong).toString(),
         bugs.verifySaved(workspace, wrong).stream().anyMatch(issue ->
            "bug.assertion-scenario.not-approved".equals(issue.code())));
      org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> bugs.save(workspace, wrong));
      org.junit.Assert.assertArrayEquals(before,
         Files.readAllBytes(workspace.resolve(BugDraftService.BUGS_FILE)));
   }

   @Test
   public void reportDoesNotSelectABugWithTheWrongApprovedScenarioAssertionPair() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      BugDraft valid = new BugDraftService().createTrusted(workspace,
         pairBugEvidence(caseId, "bug-select-pair", false)).orElseThrow();
      new BugDraftService().save(workspace, valid);
      service.export(FLOW_ID, "reports");
      assertEquals("positive control: exact failed pair is selectable", 1,
         MAPPER.readTree(workspace.resolve("reports/test-report.json")).get("bugs").size());
      Map<String, Object> changed = new LinkedHashMap<>(valid.toMap());
      changed.put("scenarioStableId", caseId + "-S2");
      workspace.replaceAtomic(BugDraftService.BUGS_FILE,
         io.karatelabs.common.Json.toBytes(Map.of("schema", BugDraftService.BUGS_SCHEMA,
            "bugs", List.of(changed))));
      service.export(FLOW_ID, "reports");
      var json = MAPPER.readTree(workspace.resolve("reports/test-report.json"));
      assertEquals(0, json.get("bugs").size());
      assertTrue(json.get("notCreatedBugs").toString().contains("untrusted Bug sidecar"));
      assertFalse(json.get("cases").toString().contains(valid.bugId()));
   }

   @Test
   public void bugSaveAndSelectionRejectAnApprovedPairThatDidNotActuallyFail() throws Exception {
      String caseId = formalCaseIds().get(0), runId = "bug-passed-pair";
      approveSelected(List.of(caseId));
      BugDraftService bugs = new BugDraftService();
      BugDraft valid = bugs.createTrusted(workspace, pairBugEvidence(caseId, runId, false)).orElseThrow();
      String path = "runs/" + runId + "/testflow-run-evidence.json";
      Map<String, Object> evidence = readObject(workspace.resolve(path));
      List<Map<String, Object>> outcomes = new ArrayList<>();
      for (Object item : (List<?>) evidence.get("assertions")) {
         Map<String, Object> outcome = new LinkedHashMap<>((Map<String, Object>) item);
         if ((caseId + "-A2").equals(outcome.get("assertionId"))) outcome.put("status", "passed");
         outcomes.add(outcome);
      }
      evidence.put("assertions", outcomes);
      byte[] bytes = io.karatelabs.common.Json.toBytes(evidence);
      workspace.replaceAtomic(path, bytes);
      syncEvidenceArtifactDigest(runId, bytes);
      Map<String, Object> changed = new LinkedHashMap<>(valid.toMap());
      changed.put("scenarioStableId", caseId + "-S2"); changed.put("assertionId", caseId + "-A2");
      List<Map<String, Object>> refs = new ArrayList<>();
      for (Object item : (List<?>) changed.get("evidence")) {
         Map<String, Object> ref = new LinkedHashMap<>((Map<String, Object>) item);
         ref.put("sha256", Sha256.a(bytes)); refs.add(ref);
      }
      changed.put("evidence", refs);
      BugDraft wrong = BugDraft.fromMap(changed);
      var issues = bugs.verifySaved(workspace, wrong);
      assertTrue(issues.toString(), issues.stream().anyMatch(issue -> "bug.run.outcome".equals(issue.code())));
      assertFalse(issues.toString(), issues.stream().anyMatch(issue -> "bug.assertion-scenario.not-approved".equals(issue.code())));
      org.junit.Assert.assertThrows(IllegalArgumentException.class, () -> bugs.save(workspace, wrong));
      workspace.replaceAtomic(BugDraftService.BUGS_FILE, io.karatelabs.common.Json.toBytes(
         Map.of("schema", BugDraftService.BUGS_SCHEMA, "bugs", List.of(changed))));
      service.export(FLOW_ID, "reports");
      var json = MAPPER.readTree(workspace.resolve("reports/test-report.json"));
      assertEquals(0, json.get("bugs").size());
      assertFalse(json.get("cases").toString().contains(wrong.bugId()));
   }

   private BugEvidence pairBugEvidence(String caseId, String runId, boolean wrongPair)
      throws Exception {
      installPairRun(caseId, runId, wrongPair);
      String evidenceRef = "runs/" + runId + "/testflow-run-evidence.json";
      byte[] evidenceBytes = Files.readAllBytes(workspace.resolve(evidenceRef));
      RunEvidence evidence = MAPPER.readValue(evidenceBytes, RunEvidence.class);
      CanonicalCase approved = canonicalCase(caseId);
      String scriptRef = "automation/features/" + caseId + ".feature";
      AutomationManifest manifest = new AutomationManifest(caseId, evidence.approvedCaseDigest(),
         scriptRef, List.of(caseId + "-S1", caseId + "-S2"),
         approved.metadataStrings("requirementCriteria"), List.of(caseId + "-A1", caseId + "-A2"),
         evidence.sourceDigest(), AutomationManifest.IMPLEMENTED,
         AutomationManifest.VALIDATED_PRODUCT_RED, evidenceRef, List.of(), List.of(),
         AutomationManifest.RunProjection.empty());
      FailureAnalysis diagnosis = new FailureDiagnosisService().diagnose(new DiagnosisRequest(caseId,
         DiagnosisRequest.PHASE_FORMAL, runId, evidence, DiagnosisRequest.VERDICT_SUT_BUG,
         List.of("assertion-failure"), new DiagnosisRequest.Corroboration("expected-value",
            "actual-value", caseId + "-A1", manifest.assertionIds(), true, true, false, false,
            false, false, false, false), List.of(evidenceRef)));
      String sha = Sha256.a(evidenceBytes);
      List<BugEvidence.Evidence> required = List.of(
         new BugEvidence.Evidence("EV-EXPECTED", "approved-expectation", "formal_run", runId,
            evidenceRef, sha, "application/json", "approved expected"),
         new BugEvidence.Evidence("EV-ACTUAL", "real-actual", "formal_run", runId, evidenceRef,
            sha, "application/json", "real actual"),
         new BugEvidence.Evidence("EV-ASSERTION", "failed-assertion", "formal_run", runId,
            evidenceRef, sha, "application/json", "failed assertion"),
         new BugEvidence.Evidence("EV-RUN", "terminal-run", "formal_run", runId, evidenceRef,
            sha, "application/json", "terminal run"));
      return new BugEvidence(BugEvidence.SCHEMA, approved, manifest, evidence,
         diagnosis, required, BugEvidence.AuxiliaryView.empty(), "2026-11-10T00:00:00Z",
         "2026-11-10T00:00:00Z", List.of(), List.of(), scriptRef);
   }

   @Test
   public void unproducedReadinessFallbackIsNotImported() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      workspace.replaceAtomic("requirements/readiness.json",
         ("{\"flowId\":\"" + FLOW_ID + "\",\"readiness\":\"READY\"}\n")
            .getBytes(StandardCharsets.UTF_8));
      service.export(FLOW_ID, "reports");
      tools.jackson.databind.JsonNode json = MAPPER.readTree(
         workspace.resolve("reports/test-report.json"));
      assertEquals("", json.get("sections").get("7-coverage").get("readiness").asText());
      assertTrue(json.toString().contains("report.gap.readiness.not-evaluated"));
   }

   @Test
   public void realSaveMergesSeenHistoryAndFingerprint() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      BugDraft first = saveBugFor(caseId, "bug-merge-run");
      Map<String, Object> value = first.toMap();
      value.put("firstSeen", "2030-01-01T00:00:00Z");
      value.put("lastSeen", "2030-01-01T00:00:00Z");
      value.put("regressionHistory", List.of("later-run"));
      BugDraft second = BugDraft.fromMap(value);
      new BugDraftService().save(workspace, second);

      Map<String, Object> document = readObject(workspace.resolve(BugDraftService.BUGS_FILE));
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> bugs = (List<Map<String, Object>>) document.get("bugs");
      assertEquals(1, bugs.size());
      Map<String, Object> merged = bugs.get(0);
      assertEquals(first.fingerprint(), merged.get("fingerprint"));
      assertEquals(first.bugId(), merged.get("bugId"));
      assertEquals(first.firstSeen(), merged.get("firstSeen"));
      assertEquals("2030-01-01T00:00:00Z", merged.get("lastSeen"));
      assertTrue(String.valueOf(merged.get("regressionHistory")).contains("later-run"));
   }

   @Test
   public void directServiceExportsSerializeIntoOneCompleteReportSet() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      ExecutionReportService reports = new ExecutionReportService();
      ReportRequest request = reports.load(workspace, "reports-direct");
      java.util.concurrent.ExecutorService pool =
         java.util.concurrent.Executors.newFixedThreadPool(2);
      try {
         java.util.concurrent.Future<ExecutionReportService.Exported> first =
            pool.submit(() -> reports.exportWithReport(request));
         java.util.concurrent.Future<ExecutionReportService.Exported> second =
            pool.submit(() -> reports.exportWithReport(request));
         assertEquals("PASS", first.get().report().testVerdict());
         assertEquals("PASS", second.get().report().testVerdict());
      } finally {
         pool.shutdownNow();
      }
      tools.jackson.databind.JsonNode json = MAPPER.readTree(
         workspace.resolve("reports-direct/test-report.json"));
      assertEquals("PASS", json.get("testVerdict").asText());
      assertTrue(Files.isRegularFile(workspace.resolve("reports-direct/test-report.md")));
   }

   @Test
   public void directBugSaveConcurrencyKeepsOneMergedRecord() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      BugDraft bug = saveBugFor(caseId, "bug-concurrent-run");
      BugDraft copy = BugDraft.fromMap(bug.toMap());
      BugDraftService bugs = new BugDraftService();
      java.util.concurrent.ExecutorService pool =
         java.util.concurrent.Executors.newFixedThreadPool(2);
      try {
         java.util.concurrent.Future<?> first = pool.submit(() -> bugs.save(workspace, bug));
         java.util.concurrent.Future<?> second = pool.submit(() -> bugs.save(workspace, copy));
         first.get();
         second.get();
      } finally {
         pool.shutdownNow();
      }
      Map<String, Object> document = readObject(workspace.resolve(BugDraftService.BUGS_FILE));
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> records = (List<Map<String, Object>>) document.get("bugs");
      assertEquals(1, records.size());
      assertEquals(bug.bugId(), records.get(0).get("bugId"));
   }

   @Test
   public void directBugSaveRejectsUntrustedIndexShapes() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      BugDraft bug = saveBugFor(caseId, "bug-index-shapes-run");
      Path index = workspace.resolve(BugDraftService.BUGS_FILE);
      workspace.replaceAtomic(BugDraftService.BUGS_FILE,
         "not-json\n".getBytes(StandardCharsets.UTF_8));
      org.junit.Assert.assertThrows(RuntimeException.class,
         () -> new BugDraftService().save(workspace, bug));

      Files.delete(index);
      Files.createDirectories(index);
      org.junit.Assert.assertThrows(RuntimeException.class,
         () -> new BugDraftService().save(workspace, bug));

      Files.delete(index);
      Path outside = temp.newFolder("outside-direct-bug-index").toPath().resolve("bugs.json");
      Files.writeString(outside, "{\"schema\":\"karate-test-flow-bugs/v1\",\"bugs\":[]}\n",
         StandardCharsets.UTF_8);
      Files.createSymbolicLink(index, outside);
      org.junit.Assert.assertThrows(RuntimeException.class,
         () -> new BugDraftService().save(workspace, bug));
   }

   @Test
   public void durableDiagnosisMustBindTheExactApprovedAssertionScenarioPair() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installPairRun(caseId, "pair-wrong-run", true);
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      Map<String, tools.jackson.databind.JsonNode> cases = reportCases();
      assertEquals("待定", cases.get(caseId).get("executionResult").asText());
      assertTrue(result.integrityIssues().toString()
         .contains("diagnosis.outcome.binding:pair-wrong-run"));
   }

   @Test
   public void exactApprovedAssertionScenarioPairStillAuthorizesProductFail() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installPairRun(caseId, "pair-correct-run", false);
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("FAIL", result.testVerdict());
      Map<String, tools.jackson.databind.JsonNode> cases = reportCases();
      assertEquals("不通过", cases.get(caseId).get("executionResult").asText());
   }

   @Test
   public void failureSidecarClassificationVariantUsesTheCanonicalParser() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      Map<String, Object> run = installFailedRun(caseId, "failure-variant-run",
         "expected-value", "actual-value", "match response.code == 0", true);
      writeDiagnosisFields(caseId, "failure-variant-run", " Product-Defect-Candidate ",
         caseId + "-A1", "expected-value", "actual-value",
         List.of("runs/failure-variant-run/testflow-run-evidence.json"));
      writeChecklist(Map.of(caseId, "formal-eligible-product-red"), 0, 1, 0, 0, 1);
      writeBatch(1, 1, 0, 0, List.of(run));
      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("FAIL", result.testVerdict());
      assertEquals("不通过", reportCases().get(caseId).get("executionResult").asText());
   }

   @Test
   public void requirementsRevisionPlusMissingSourceStaysApprovalRequired() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Files.writeString(workspace.resolve("requirements/ledger.md"),
         "\nREQ-999 post-approval requirements revision\n", StandardCharsets.UTF_8,
         java.nio.file.StandardOpenOption.APPEND);
      Files.delete(workspace.resolve("source/source-manifest.json"));
      org.junit.Assert.assertThrows(
         io.karatelabs.ext.testflow.core.ApprovalRequiredException.class,
         () -> service.export(FLOW_ID, "reports"));
   }

   @Test
   public void caseRevisionDriftPlusMissingSourceStaysApprovalRequired() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Map<String, Object> revisions = new LinkedHashMap<>();
      revisions.put("schema",
         io.karatelabs.ext.testflow.design.CaseRevisionService.REVISIONS_SCHEMA);
      revisions.put("flowId", FLOW_ID);
      revisions.put("revisionId", "revision-post-approval");
      revisions.put("previousDigest", "a".repeat(64));
      revisions.put("canonicalDigest", "b".repeat(64));
      revisions.put("mappings", List.of());
      revisions.put("history", List.of());
      workspace.replaceAtomic("design/case-revisions.json",
         (io.karatelabs.common.Json.of(revisions).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      Files.delete(workspace.resolve("source/source-manifest.json"));
      org.junit.Assert.assertThrows(
         io.karatelabs.ext.testflow.core.ApprovalRequiredException.class,
         () -> service.export(FLOW_ID, "reports"));
   }

   @Test
   public void selectedCaseDriftPlusMissingSourceStaysApprovalRequired() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      ApprovalRecord approval = service.approvals().casesApproval(FLOW_ID);
      Path record = workspace.resolve("approvals/cases-" + approval.approvalId() + ".json");
      Map<String, Object> value = readObject(record);
      String other = formalCaseIds().stream().filter(id -> !id.equals(caseId)).findFirst()
         .orElseThrow();
      value.put("selectedCaseIds", List.of(other));
      workspace.replaceAtomic("approvals/cases-" + approval.approvalId() + ".json",
         (io.karatelabs.common.Json.of(value).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      Files.delete(workspace.resolve("source/source-manifest.json"));
      org.junit.Assert.assertThrows(
         io.karatelabs.ext.testflow.core.ApprovalRequiredException.class,
         () -> service.export(FLOW_ID, "reports"));
   }

   @Test
   public void executionPolicyDriftPlusMissingSourceStaysApprovalRequired() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      ApprovalRecord approval = service.approvals().casesApproval(FLOW_ID);
      Map<String, Object> value = readObject(
         workspace.resolve("approvals/cases-" + approval.approvalId() + ".json"));
      @SuppressWarnings("unchecked")
      Map<String, Object> policy = (Map<String, Object>) value.get("executionPolicy");
      policy.put("targetEnvironment", "post-approval-environment");
      workspace.replaceAtomic("approvals/cases-" + approval.approvalId() + ".json",
         (io.karatelabs.common.Json.of(value).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
      Files.delete(workspace.resolve("source/source-manifest.json"));
      org.junit.Assert.assertThrows(
         io.karatelabs.ext.testflow.core.ApprovalRequiredException.class,
         () -> service.export(FLOW_ID, "reports"));
   }

   @Test
   public void tamperedRunEvidenceCannotAuthorizeBugMandatoryEvidence() throws Exception {
      String caseId = formalCaseIds().get(0);
      String runId = "bug-tampered-evidence";
      approveSelected(List.of(caseId));
      BugDraft bug = saveBugFor(caseId, runId);
      byte[] fake = "{\"fake\":true}\n".getBytes(StandardCharsets.UTF_8);
      String fakePath = "runs/" + runId + "/fake-expected.json";
      workspace.replaceAtomic(fakePath, fake);
      Path evidencePath = workspace.resolve("runs/" + runId
         + "/testflow-run-evidence.json");
      Map<String, Object> evidence = readObject(evidencePath);
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> artifacts = new ArrayList<>(
         (List<Map<String, Object>>) (List<?>) evidence.get("artifacts"));
      artifacts.add(Map.of("path", fakePath, "sha256", Sha256.a(fake), "size", fake.length));
      evidence.put("artifacts", artifacts);
      workspace.replaceAtomic("runs/" + runId + "/testflow-run-evidence.json",
         (io.karatelabs.common.Json.of(evidence).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));

      Map<String, Object> forged = bug.toMap();
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> mandatory = (List<Map<String, Object>>) forged.get("evidence");
      mandatory.get(0).put("relativePath", fakePath);
      mandatory.get(0).put("sha256", Sha256.a(fake));
      BugDraft unverified = BugDraft.fromMap(forged);
      List<io.karatelabs.ext.testflow.core.ValidationIssue> receiptIssues =
         new BugDraftService().verifySaved(workspace, unverified);
      assertTrue(receiptIssues.toString(),
         receiptIssues.stream().anyMatch(issue -> issue.code().startsWith("bug.receipt")));
      org.junit.Assert.assertThrows(IllegalArgumentException.class,
         () -> new BugDraftService().save(workspace, unverified));
   }

   @Test
   public void linkSchemaFailureCannotSupplyAProductDiagnosis() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      Map<String, Object> run = installFailedRun(caseId, "link-schema-run", "expected-value",
         "actual-value", "match response.code == 0", true);
      writeDiagnosis(caseId, "link-schema-run", "product-defect-candidate");
      writeChecklist(Map.of(caseId, "formal-eligible-product-red"), 0, 1, 0, 0, 1);
      writeBatch(1, 1, 0, 0, List.of(run));
      Path link = workspace.resolve("execution/formal/link-schema-run.json");
      Map<String, Object> document = readObject(link);
      document.put("schema", "tampered-link-schema");
      workspace.replaceAtomic("execution/formal/link-schema-run.json",
         (io.karatelabs.common.Json.of(document).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
   }

   @Test
   public void linkEvidenceRefOutsideTheRunDirectoryIsRejected() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      String evidence = Files.readString(
         workspace.resolve("runs/formal-it-1/testflow-run-evidence.json"),
         StandardCharsets.UTF_8);
      workspace.replaceAtomic("runs/foreign/testflow-run-evidence.json",
         evidence.getBytes(StandardCharsets.UTF_8));
      Path link = workspace.resolve("execution/formal/formal-it-1.json");
      Map<String, Object> document = readObject(link);
      document.put("evidenceRef", "runs/foreign/testflow-run-evidence.json");
      workspace.replaceAtomic("execution/formal/formal-it-1.json",
         (io.karatelabs.common.Json.of(document).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().toString()
         .contains("integrity.link.evidence-ref:formal-it-1"));
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
   }

   @Test
   public void linkCaseUnitMismatchIsRejected() throws Exception {
      String caseId = formalCaseIds().get(0);
      approveSelected(List.of(caseId));
      installGreenFormalEvidence(List.of(caseId));
      Path path = workspace.resolve("runs/formal-it-1/testflow-run-evidence.json");
      Map<String, Object> evidence = readObject(path);
      for (String key : List.of("selectedUnits", "executedUnits")) {
         @SuppressWarnings("unchecked")
         List<Map<String, Object>> units = (List<Map<String, Object>>) evidence.get(key);
         for (Map<String, Object> unit : units) {
            unit.put("caseId", "ANOTHER-CASE");
         }
      }
      byte[] bytes = (io.karatelabs.common.Json.of(evidence).toStringPretty() + "\n")
         .getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic("runs/formal-it-1/testflow-run-evidence.json", bytes);
      syncEvidenceArtifactDigest("formal-it-1", bytes);

      TestFlowService.ExportResult result = service.export(FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().toString()
         .contains("integrity.link.case-unit:formal-it-1"));
      assertEquals("待定", reportCases().get(caseId).get("executionResult").asText());
   }

   private Map<String, Object> installPairRun(String caseId, String runId, boolean wrongPair)
      throws Exception {
      CanonicalCase approved = canonicalCase(caseId);
      String scriptRef = "automation/features/" + caseId + ".feature";
      String scenarioOne = caseId + "-S1";
      String scenarioTwo = caseId + "-S2";
      String assertionOne = caseId + "-A1";
      String assertionTwo = caseId + "-A2";
      List<String> criteria = approved.metadataStrings("requirementCriteria");
      String criterionOne = criteria.isEmpty() ? "REQ-001/c1" : criteria.get(0);
      String criterionTwo = criteria.size() > 1 ? criteria.get(1) : criterionOne;
      String source = "Feature: pair\n\n"
         + "  @scenario=" + scenarioOne + "\n"
         + "  @assertion=" + assertionOne + " @assertion=" + caseId + "-A3 @assertion=" + caseId + "-A4\n"
         + "  @req=" + criterionOne + "\n"
         + "  Scenario: first\n    * url 'https://api.example.test/" + caseId + "'\n"
         + "    * method get\n    * status 200\n"
         + "    * match response.code == 0\n    * match response.value == 'ok'\n"
         + "  @scenario=" + scenarioTwo + "\n"
         + "  @assertion=" + assertionTwo + " @assertion=" + caseId + "-A5 @assertion=" + caseId + "-A6\n"
         + "  @req=" + criterionTwo + "\n"
         + "  Scenario: second\n    * url 'https://api.example.test/" + caseId + "'\n"
         + "    * method get\n    * status 200\n"
         + "    * match response.code == 0\n    * match response.value == 'ok'\n";
      byte[] sourceBytes = source.getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic(scriptRef, sourceBytes);
      String sourceDigest = Sha256.a(sourceBytes);
      String approvedCaseDigest = AutomationManifest.caseDigest(approved);
      writeManifest(caseId, sourceDigest, List.of(scenarioOne, scenarioTwo),
         List.of(assertionOne, caseId + "-A3", caseId + "-A4", assertionTwo, caseId + "-A5", caseId + "-A6"));
      installConsumerAuthoringProof(caseId);
      recordEligibility(caseId, "formal-eligible-product-red");
      ArtifactRef metaArtifact = writeRunMeta(runId);
      ArtifactRef nativeArtifact = writeNativeArtifact(runId);
      String url = "https://api.example.test/" + caseId;
      List<RunEvidence.Unit> units = List.of(
         new RunEvidence.Unit(caseId, scenarioOne, true, true,
            List.of(assertionOne, caseId + "-A3", caseId + "-A4"), "failed"),
         new RunEvidence.Unit(caseId, scenarioTwo, true, true,
            List.of(assertionTwo, caseId + "-A5", caseId + "-A6"), "failed"));
      String failedScenario = wrongPair ? scenarioTwo : scenarioOne;
      List<RunEvidence.AssertionOutcome> outcomes = List.of(
         new RunEvidence.AssertionOutcome(assertionOne, caseId, failedScenario,
            RunEvidence.KIND_ASSERTION, RunEvidence.STATUS_FAILED, true, "expected-value",
            "actual-value", "match response.code == 0", ""),
         new RunEvidence.AssertionOutcome(assertionTwo, caseId, scenarioTwo,
            RunEvidence.KIND_ASSERTION, RunEvidence.STATUS_FAILED, true, "second-expected",
            "second-actual", "match second", ""));
      RunEvidence evidence = new RunEvidence(RunEvidence.SCHEMA, runId,
         RunEvidence.ORIGIN_FORMAL, "formal", RunEvidence.STATUS_FAILED, true, false, false,
         true, false, sourceDigest, approvedCaseDigest,
         new RunEvidence.TargetEvidence("staging", url, "rest", true, url, "fixture"),
         units, units, outcomes, List.of(metaArtifact, nativeArtifact),
         Map.of("channel", "integration-fixture", "browser", "chrome-120",
            "protocol", "rest", "configVersion", "cfg-it", "environment", "staging",
            "provider", "rest", "target", url));
      writeDiagnosisFields(caseId, runId, "product-defect-candidate", assertionOne,
         "expected-value", "actual-value",
         List.of("runs/" + runId + "/testflow-run-evidence.json"));
      Map<String, Object> run = persistRun(caseId, runId, scriptRef, sourceDigest,
         approvedCaseDigest, evidence);
      writeBatch(1, 1, 0, 0, List.of(run));
      return run;
   }

   private Map<String, Object> persistRun(String caseId, String runId, String scriptRef,
                                           String sourceDigest, String approvedCaseDigest,
                                           RunEvidence evidence) throws Exception {
      String evidencePath = "runs/" + runId + "/testflow-run-evidence.json";
      byte[] bytes = RunFixtures.evidenceBytes(evidence);
      workspace.replaceAtomic(evidencePath, bytes);
      ArtifactRef evidenceArtifact = new ArtifactRef(evidencePath, Sha256.a(bytes),
         bytes.length);
      List<ArtifactRef> artifacts = new ArrayList<>(evidence.artifacts());
      artifacts.add(evidenceArtifact);
      boolean passed = RunEvidence.STATUS_PASSED.equals(evidence.terminalStatus());
      boolean failed = RunEvidence.STATUS_FAILED.equals(evidence.terminalStatus());
      RunRecord record = new RunRecord(runId, RunRecord.TYPE_SUITE,
         io.karatelabs.ext.testflow.execution.SuiteRequest.ORIGIN_FORMAL,
         io.karatelabs.ext.testflow.execution.SuiteRequest.MODE_FORMAL, "staging", "rest",
         "staging", "cfg-it", "none", "chrome-120", "rest", sourceDigest, true,
         evidence.terminalStatus(), false, passed ? 1 : 0, failed ? 1 : 0, 1, artifacts,
         Map.of("formal", true));
      ExecutionEvidenceLinker.Linked linked = new ExecutionEvidenceLinker().link(workspace,
         caseId, record, evidence, approvedCaseDigest, sourceDigest);
      Map<String, Object> run = new LinkedHashMap<>();
      run.put("caseId", caseId);
      run.put("scriptRef", scriptRef);
      run.put("eligibility", "formal-eligible-product-red");
      run.put("runId", runId);
      run.put("terminalStatus", evidence.terminalStatus());
      run.put("settled", true);
      run.put("observed", linked.observed());
      run.put("confirmationKeyed", false);
      run.put("confirmationState", "consumed");
      run.put("evidenceRef", linked.evidenceRef());
      run.put("issues", linked.issues());
      run.put("incomplete", false);
      return run;
   }

   private void writeOwnedCoverageProjection(List<String> runIds) throws Exception {
      writeOwnedCoverageProjection(runIds, FLOW_ID, null);
   }

   private void writeOwnedCoverageProjection(List<String> runIds, String ownershipFlowId,
                                              String digestOverride) throws Exception {
      writeOwnedCoverageProjection(runIds, runIds, ownershipFlowId, digestOverride);
   }

   private void writeOwnedCoverageProjection(List<String> projectionRunIds,
                                              List<String> ownershipRunIds,
                                              String ownershipFlowId,
                                              String digestOverride) throws Exception {
      Map<String, Object> coverage = new LinkedHashMap<>();
      coverage.put("flowId", FLOW_ID);
      coverage.put("nodes", List.of());
      coverage.put("edges", List.of());
      List<Map<String, Object>> executions = new ArrayList<>();
      for (String runId : projectionRunIds) {
         executions.add(Map.of("id", "test:" + runId, "runId", runId,
            "lifecycle", "completed"));
      }
      coverage.put("executions", executions);
      Path reportDir = workspace.resolve("reports");
      CoverageSnapshotPublisher.a(reportDir, coverage, false, false, 1L);
      byte[] bytes = Files.readAllBytes(reportDir.resolve("ext/coverage/coverage-data.json"));
      ApprovalRecord approval = service.approvals().casesApproval(FLOW_ID);
      ApprovalRecord requirements = service.approvals().requirementsApproval(FLOW_ID);
      List<Map<String, Object>> runs = new ArrayList<>();
      for (String runId : ownershipRunIds) {
         Path evidencePath = workspace.resolve(
            "runs/" + runId + "/testflow-run-evidence.json");
         String digest = Files.isRegularFile(evidencePath)
            ? Sha256.a(Files.readAllBytes(evidencePath)) : "a".repeat(64);
         runs.add(Map.of("runId", runId, "evidenceSha256", digest));
      }
      Map<String, Object> ownership = new LinkedHashMap<>();
      ownership.put("schema", "karate-test-flow-coverage-ownership/v1");
      ownership.put("flowId", ownershipFlowId);
      ownership.put("approvalId", approval.approvalId());
      ownership.put("approvalDigest", approval.digest());
      ownership.put("requirementsApprovalId", requirements.approvalId());
      ownership.put("requirementsDigest", requirements.digest());
      ownership.put("coverageSha256", digestOverride == null
         ? Sha256.a(bytes) : digestOverride);
      ownership.put("coverageSize", bytes.length);
      ownership.put("runs", runs);
      workspace.replaceAtomic("reports/ext/coverage/coverage-ownership.json",
         (io.karatelabs.common.Json.of(ownership).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
   }

   private void writeInterruptedLink(String caseId, String runId, String recordedAt)
      throws Exception {
      RunEvidence evidence = new RunEvidence(RunEvidence.SCHEMA, runId,
         RunEvidence.ORIGIN_FORMAL, "formal", RunEvidence.STATUS_INTERRUPTED, false, false,
         false, false, false, "a".repeat(64), "b".repeat(64),
         RunEvidence.TargetEvidence.none(), List.of(), List.of(), List.of(), List.of(),
         Map.of("channel", "integration-fixture", "browser", "chrome-120",
            "protocol", "https", "configVersion", "cfg-it"));
      String evidenceRef = "runs/" + runId + "/testflow-run-evidence.json";
      workspace.replaceAtomic(evidenceRef, RunFixtures.evidenceBytes(evidence));
      Map<String, Object> link = new LinkedHashMap<>();
      link.put("caseId", caseId);
      link.put("runId", runId);
      link.put("terminalStatus", RunEvidence.STATUS_INTERRUPTED);
      link.put("observed", false);
      link.put("sourceDigest", "a".repeat(64));
      link.put("approvedCaseDigest", "b".repeat(64));
      link.put("evidenceRef", evidenceRef);
      link.put("artifacts", List.of());
      link.put("issues", List.of());
      link.put("recordedAt", recordedAt);
      workspace.replaceAtomic("execution/formal/" + runId + ".json",
         (io.karatelabs.common.Json.of(link).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
   }

   private void appendFailedAssertion(String caseId, String runId, String assertionId,
                                      String scenarioId, String expected, String actual)
      throws Exception {
      rewriteRunAssertions(caseId, runId, assertions -> assertions.add(
         assertionMap(assertionId, caseId, scenarioId, expected, actual)));
   }

   private void prependFailedAssertion(String caseId, String runId, String assertionId,
                                       String scenarioId, String expected, String actual)
      throws Exception {
      rewriteRunAssertions(caseId, runId, assertions -> assertions.add(0,
         assertionMap(assertionId, caseId, scenarioId, expected, actual)));
   }

   private Map<String, Object> assertionMap(String assertionId, String caseId, String scenarioId,
                                            String expected, String actual) {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("assertionId", assertionId);
      value.put("caseId", caseId);
      value.put("scenarioStableId", scenarioId);
      value.put("kind", RunEvidence.KIND_ASSERTION);
      value.put("status", RunEvidence.STATUS_FAILED);
      value.put("executed", true);
      value.put("actualAssertion", true);
      value.put("expected", expected);
      value.put("actual", actual);
      value.put("failedStep", "match response.code == 0");
      value.put("message", "");
      return value;
   }

   private interface AssertionMutation {
      void apply(List<Map<String, Object>> assertions);
   }

   private void rewriteRunAssertions(String caseId, String runId, AssertionMutation mutation)
      throws Exception {
      Path path = workspace.resolve("runs/" + runId + "/testflow-run-evidence.json");
      Map<String, Object> evidence = readObject(path);
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> assertions = new ArrayList<>(
         (List<Map<String, Object>>) (List<?>) evidence.get("assertions"));
      mutation.apply(assertions);
      evidence.put("assertions", assertions);
      byte[] bytes = (io.karatelabs.common.Json.of(evidence).toStringPretty() + "\n")
         .getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic("runs/" + runId + "/testflow-run-evidence.json", bytes);
      syncEvidenceArtifactDigest(runId, bytes);
   }

   private void syncEvidenceArtifactDigest(String runId, byte[] bytes) throws Exception {
      Path link = workspace.resolve("execution/formal/" + runId + ".json");
      if (!Files.isRegularFile(link)) {
         return;
      }
      Map<String, Object> document = readObject(link);
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> artifacts = new ArrayList<>(
         (List<Map<String, Object>>) (List<?>) document.get("artifacts"));
      for (Map<String, Object> artifact : artifacts) {
         if (("runs/" + runId + "/testflow-run-evidence.json")
            .equals(String.valueOf(artifact.get("path")))) {
            artifact.put("sha256", Sha256.a(bytes));
            artifact.put("size", bytes.length);
         }
      }
      document.put("artifacts", artifacts);
      workspace.replaceAtomic("execution/formal/" + runId + ".json",
         (io.karatelabs.common.Json.of(document).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
   }

   private String repairableFeature(String caseId) {
      CanonicalCase approved = canonicalCaseUnchecked(caseId);
      StringBuilder text = new StringBuilder("Feature: ").append(caseId).append('\n');
      text.append("  @scenario=").append(caseId).append("-main\n");
      for (String assertion : consumerAssertions(caseId)) {
         text.append("  @assertion=").append(assertion).append('\n');
      }
      for (String criterion : approved.metadataStrings("requirementCriteria")) {
         text.append("  @req=").append(criterion).append('\n');
      }
      text.append("  Scenario: repaired flow\n");
      text.append("    * url 'https://api.example.test/").append(caseId).append("'\n");
      text.append("    * method get\n");
      text.append("    * status 200\n");
      text.append("    * match response.code == 0\n");
      text.append("    * match response.value == 'ok'\n");
      return text.toString();
   }

   private List<String> consumerAssertions(String caseId) {
      return List.of(caseId + "-A1", caseId + "-A2", caseId + "-A3");
   }

   private List<RunEvidence.AssertionOutcome> consumerPassedAssertions(String caseId,
                                                                       String scenario,
                                                                       List<String> assertions) {
      List<RunEvidence.AssertionOutcome> outcomes = new ArrayList<>();
      List<String> expected = List.of("200", "0", "ok");
      for (int i = 0; i < assertions.size(); i++) {
         outcomes.add(new RunEvidence.AssertionOutcome(assertions.get(i), caseId, scenario,
            RunEvidence.KIND_ASSERTION, RunEvidence.STATUS_PASSED, true,
            expected.get(i), expected.get(i), "", ""));
      }
      return outcomes;
   }

   private CanonicalCase canonicalCaseUnchecked(String caseId) {
      try {
         return canonicalCase(caseId);
      } catch (Exception e) {
         throw new IllegalStateException(e);
      }
   }

   private String newestRepairAttempt(String caseId) throws Exception {
      Path directory = workspace.resolve("analyses/repairs");
      try (Stream<Path> files = Files.walk(directory, 2)) {
         return files.filter(Files::isRegularFile)
            .filter(path -> path.getFileName().toString().endsWith(".json"))
            .map(path -> workspace.root().relativize(path).toString().replace('\\', '/'))
            .filter(path -> path.contains("attempt"))
            .sorted().reduce((first, second) -> second)
            .orElseThrow();
      }
   }

   private static int sum(tools.jackson.databind.JsonNode node) {
      int total = 0;
      for (tools.jackson.databind.JsonNode value : node) {
         total += value.asInt();
      }
      return total;
   }

   /** Define the consumer's REST cases before T, retaining the design's case/coverage identity. */
   private void installConsumerApiDesign() throws Exception {
      var document = MAPPER.readTree(workspace.resolve("design/canonical-cases.json"));
      for (var value : document.get("cases")) {
         if (!CanonicalCase.FORMAL.equals(value.get("caseSet").asText())) continue;
         var testCase = (tools.jackson.databind.node.ObjectNode) value;
         String request = "GET https://api.example.test/" + value.get("caseId").asText();
         testCase.put("steps", request);
         testCase.put("expectedResult", "status 200\nbusiness.code 0\nbody.value ok");
         var metadata = (tools.jackson.databind.node.ObjectNode) value.get("metadata");
         ((tools.jackson.databind.node.ObjectNode) metadata.get("automation")).put("layer", "api");
         metadata.put("protocol", "rest");
         metadata.put("surface", "api");
         metadata.putArray("assertionPlan").add(request).add("status 200")
            .add("business.code 0").add("body.value ok");
      }
      byte[] canonical = (MAPPER.writeValueAsString(document) + "\n").getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic("design/canonical-cases.json", canonical);
      io.karatelabs.ext.testflow.design.DesignBinding.create(workspace,
         DesignFixtures.approvals().requirementsApproval(FLOW_ID), "synthetic-report-consumer",
         canonical).write(workspace);
      assertTrue(DesignFixtures.refreshAudit().admissible());
   }

   private List<String> approveSelectedFormalCases() throws Exception {
      List<String> selected = formalCaseIds();
      approveSelected(selected);
      return selected;
   }

   private List<String> formalCaseIds() throws Exception {
      List<CanonicalCase> canonical = new CanonicalCaseValidator().read(MAPPER.readTree(
         Files.readAllBytes(workspace.resolve("design/canonical-cases.json"))));
      TreeSet<String> selected = new TreeSet<>();
      for (CanonicalCase value : canonical) {
         if (value.formal()) {
            selected.add(value.caseId());
         }
      }
      return new ArrayList<>(selected);
   }

   private void approveSelected(List<String> selected) throws Exception {
      List<CanonicalCase> canonical = new CanonicalCaseValidator().read(MAPPER.readTree(
         Files.readAllBytes(workspace.resolve("design/canonical-cases.json"))));
      List<String> candidates = new ArrayList<>();
      for (CanonicalCase value : canonical) {
         if (value.candidate()) {
            candidates.add(value.caseId());
         }
      }
      CaseAudit audit = CaseAudit.from(readObject(workspace.resolve("design/case-audit.json")));
      CaseApprovalRequest.ExecutionPolicy policy = ApprovalFixtures.validPolicy();
      String digest = service.approvals().currentCasesDigest(FLOW_ID, selected, policy);
      service.approvals().approveCases(FLOW_ID, new CaseApprovalRequest("tester", "cli",
         digest, audit.nonBlockingFindingIds(), candidates, selected, policy,
         "explicit T approval for saved-evidence export integration"));
   }

   private void installGreenFormalEvidence(List<String> selected) throws Exception {
      List<Map<String, Object>> runs = new ArrayList<>();
      int index = 0;
      for (String caseId : selected) {
         index++;
         CanonicalCase approved = canonicalCase(caseId);
         String scriptRef = "automation/features/" + caseId + ".feature";
         byte[] source = repairableFeature(caseId).getBytes(StandardCharsets.UTF_8);
         workspace.replaceAtomic(scriptRef, source);
         String sourceDigest = Sha256.a(source);
         String approvedCaseDigest = AutomationManifest.caseDigest(approved);
         String scenario = caseId + "-main";
         List<String> assertions = consumerAssertions(caseId);
         writeManifest(caseId, sourceDigest, List.of(scenario), assertions);
         installConsumerAuthoringProof(caseId);
         recordEligibility(caseId, "formal-eligible-green");
         String url = "https://api.example.test/" + caseId;
         String runId = "formal-it-" + index;
         ArtifactRef metaArtifact = writeRunMeta(runId);
         ArtifactRef nativeArtifact = writeNativeArtifact(runId);
         RunEvidence evidence = new RunEvidence(RunEvidence.SCHEMA, runId,
            RunEvidence.ORIGIN_FORMAL, "formal", RunEvidence.STATUS_PASSED, true, false, false,
            true, false, sourceDigest, approvedCaseDigest,
            new RunEvidence.TargetEvidence("staging", url, "rest", true, url, "fixture"),
            List.of(new RunEvidence.Unit(caseId, scenario, true, true, assertions, "passed")),
            List.of(new RunEvidence.Unit(caseId, scenario, true, true, assertions, "passed")),
            consumerPassedAssertions(caseId, scenario, assertions),
            List.of(metaArtifact, nativeArtifact),
            Map.of("channel", "integration-fixture", "browser", "chrome-120",
               "protocol", "rest", "configVersion", "cfg-it", "environment", "staging",
               "provider", "rest", "target", url));
         byte[] evidenceBytes = RunFixtures.evidenceBytes(evidence);
         String evidencePath = "runs/" + runId + "/testflow-run-evidence.json";
         workspace.replaceAtomic(evidencePath, evidenceBytes);
         ArtifactRef evidenceArtifact = new ArtifactRef(evidencePath,
            Sha256.a(evidenceBytes), evidenceBytes.length);
         RunRecord record = new RunRecord(runId, RunRecord.TYPE_SUITE,
            io.karatelabs.ext.testflow.execution.SuiteRequest.ORIGIN_FORMAL,
            io.karatelabs.ext.testflow.execution.SuiteRequest.MODE_FORMAL, "staging", "rest",
            "staging", "cfg-it", "none", "chrome-120", "rest", sourceDigest, true,
            RunEvidence.STATUS_PASSED, false, 1, 0, 1,
            List.of(metaArtifact, nativeArtifact, evidenceArtifact),
            Map.of("formal", true));
         ExecutionEvidenceLinker.Linked linked = new ExecutionEvidenceLinker().link(workspace,
            caseId, record, evidence, approvedCaseDigest, sourceDigest);
         Map<String, Object> run = new LinkedHashMap<>();
         run.put("caseId", caseId);
         run.put("scriptRef", scriptRef);
         run.put("eligibility", "formal-eligible-green");
         run.put("runId", runId);
         run.put("terminalStatus", "passed");
         run.put("settled", true);
         run.put("observed", linked.observed());
         run.put("confirmationKeyed", false);
         run.put("confirmationState", "");
         run.put("evidenceRef", linked.evidenceRef());
         run.put("issues", linked.issues());
         run.put("incomplete", false);
         runs.add(run);
      }
      Map<String, Object> batch = new LinkedHashMap<>();
      batch.put("schema", "karate-test-flow-formal-run-batch/v1");
      batch.put("batchId", "formal-batch-it-1");
      batch.put("recordedAt", "2026-11-11T00:00:01Z");
      batch.put("runType", "formal");
      batch.put("approvedCases", selected.size());
      batch.put("executed", selected.size());
      batch.put("blocked", 0);
      batch.put("unimplemented", 0);
      batch.put("scenarioCount", selected.size());
      batch.put("stepCount", selected.size());
      batch.put("uniqueCaseCount", selected.size());
      batch.put("incomplete", false);
      batch.put("runs", runs);
      batch.put("issues", List.of());
      workspace.replaceAtomic("execution/formal/batches/formal-batch-it-1.json",
         (io.karatelabs.common.Json.of(batch).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
   }

   private CanonicalCase canonicalCase(String caseId) throws Exception {
      for (CanonicalCase value : new CanonicalCaseValidator().read(MAPPER.readTree(
            Files.readAllBytes(workspace.resolve("design/canonical-cases.json"))))) {
         if (value.caseId().equals(caseId)) {
            return value;
         }
      }
      throw new IllegalStateException("missing canonical case: " + caseId);
   }

   private Map<String, Object> installFailedRun(String caseId, String runId, String expected,
                                                String actual, String failedStep,
                                                boolean navigationReached) throws Exception {
      return installFailedRunWithSource(caseId, runId, repairableFeature(caseId), expected,
         actual, failedStep, navigationReached);
   }

   private Map<String, Object> installFailedRunWithSource(String caseId, String runId,
                                                           String sourceText, String expected,
                                                           String actual, String failedStep,
                                                           boolean navigationReached)
      throws Exception {
      CanonicalCase approved = canonicalCase(caseId);
      String scriptRef = "automation/features/" + caseId + ".feature";
      byte[] source = sourceText.getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic(scriptRef, source);
      String sourceDigest = Sha256.a(source);
      String approvedCaseDigest = AutomationManifest.caseDigest(approved);
      String scenario = caseId + "-main";
      String assertion = caseId + "-A1";
      writeManifest(caseId, sourceDigest, List.of(scenario), consumerAssertions(caseId));
      installConsumerAuthoringProof(caseId);
      recordEligibility(caseId, "formal-eligible-product-red");
      ArtifactRef metaArtifact = writeRunMeta(runId);
      ArtifactRef nativeArtifact = writeNativeArtifact(runId);
      RunEvidence evidence = failedEvidence(caseId, runId, sourceDigest, approvedCaseDigest,
         expected, actual, failedStep, navigationReached,
         List.of(metaArtifact, nativeArtifact));
      byte[] evidenceBytes = RunFixtures.evidenceBytes(evidence);
      String evidencePath = "runs/" + runId + "/testflow-run-evidence.json";
      workspace.replaceAtomic(evidencePath, evidenceBytes);
      ArtifactRef evidenceArtifact = new ArtifactRef(evidencePath, Sha256.a(evidenceBytes),
         evidenceBytes.length);
      RunRecord record = new RunRecord(runId, RunRecord.TYPE_SUITE,
         io.karatelabs.ext.testflow.execution.SuiteRequest.ORIGIN_FORMAL,
         io.karatelabs.ext.testflow.execution.SuiteRequest.MODE_FORMAL, "staging", "rest",
         "staging", "cfg-it", "none", "chrome-120", "rest", sourceDigest, true,
         RunEvidence.STATUS_FAILED, false, 0, 1, 1,
         List.of(metaArtifact, nativeArtifact, evidenceArtifact),
         Map.of("formal", true));
      ExecutionEvidenceLinker.Linked linked = new ExecutionEvidenceLinker().link(workspace,
         caseId, record, evidence, approvedCaseDigest, sourceDigest);
      Map<String, Object> run = new LinkedHashMap<>();
      run.put("caseId", caseId);
      run.put("scriptRef", scriptRef);
      run.put("eligibility", "formal-eligible-product-red");
      run.put("runId", runId);
      run.put("terminalStatus", "failed");
      run.put("settled", true);
      run.put("observed", linked.observed());
      run.put("confirmationKeyed", false);
      run.put("confirmationState", "consumed");
      run.put("evidenceRef", linked.evidenceRef());
      run.put("issues", linked.issues());
      run.put("incomplete", false);
      return run;
   }

   private RunEvidence failedEvidence(String caseId, String runId, String sourceDigest,
                                      String approvedCaseDigest, String expected, String actual,
                                      String failedStep, boolean navigationReached) {
      return failedEvidence(caseId, runId, sourceDigest, approvedCaseDigest, expected, actual,
         failedStep, navigationReached, List.of());
   }

   private RunEvidence failedEvidence(String caseId, String runId, String sourceDigest,
                                      String approvedCaseDigest, String expected, String actual,
                                      String failedStep, boolean navigationReached,
                                      List<ArtifactRef> artifacts) {
      String scenario = caseId + "-main";
      String assertion = caseId + "-A1";
      String url = "https://api.example.test/" + caseId;
      return new RunEvidence(RunEvidence.SCHEMA, runId, RunEvidence.ORIGIN_FORMAL, "formal",
         RunEvidence.STATUS_FAILED, true, false, false, true, false, sourceDigest,
         approvedCaseDigest,
         new RunEvidence.TargetEvidence("staging", url, "rest", navigationReached,
            navigationReached ? url : "", "fixture"),
         List.of(new RunEvidence.Unit(caseId, scenario, true, true, consumerAssertions(caseId),
            "failed")),
         List.of(new RunEvidence.Unit(caseId, scenario, true, true, List.of(assertion),
            "failed")),
         List.of(new RunEvidence.AssertionOutcome(assertion, caseId, scenario,
            RunEvidence.KIND_ASSERTION, RunEvidence.STATUS_FAILED, true, expected, actual,
            failedStep, "")),
         artifacts, Map.of("channel", "integration-fixture", "browser", "chrome-120",
            "protocol", "rest", "configVersion", "cfg-it", "environment", "staging",
            "provider", "rest", "target", url));
   }

   private void recordEligibility(String caseId, String eligibility) {
      eligibilityByCase.put(caseId, eligibility);
      int green = 0;
      int red = 0;
      int blocked = 0;
      int unimplemented = 0;
      for (String value : eligibilityByCase.values()) {
         if ("formal-eligible-green".equals(value)) {
            green++;
         } else if ("formal-eligible-product-red".equals(value)) {
            red++;
         } else if ("blocked".equals(value)) {
            blocked++;
         } else if ("unimplemented".equals(value)) {
            unimplemented++;
         }
      }
      writeChecklist(new LinkedHashMap<>(eligibilityByCase), green, red, blocked, unimplemented,
         eligibilityByCase.size());
   }

   private void writeManifest(String caseId, String sourceDigest, List<String> scenarios,
                              List<String> assertions) throws Exception {
      CanonicalCase approved = canonicalCase(caseId);
      Map<String, Object> manifest = new LinkedHashMap<>();
      manifest.put("caseId", caseId);
      manifest.put("approvedCaseDigest", AutomationManifest.caseDigest(approved));
      manifest.put("scriptRef", "automation/features/" + caseId + ".feature");
      manifest.put("scenarioStableIds", scenarios);
      manifest.put("requirementCriteria", approved.metadataStrings("requirementCriteria"));
      manifest.put("assertionIds", assertions);
      manifest.put("sourceDigest", sourceDigest);
      manifest.put("automationStatus", AutomationManifest.VERIFIED);
      manifest.put("technicalValidation", AutomationManifest.VERIFIED_GREEN);
      manifest.put("evidenceRef", "automation/evidence/" + caseId + "-consumer-authoring.json");
      manifest.put("authoringRunIds", List.of("consumer-authoring-" + caseId));
      manifest.put("limitations", List.of());
      manifest.put("runProjection", MAPPER.convertValue(AutomationManifest.RunProjection.empty(), Map.class));
      manifests.put(caseId, manifest);
      Map<String, Object> document = new LinkedHashMap<>();
      document.put("schema",
         io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex.MANIFEST_SCHEMA);
      document.put("manifests", new ArrayList<>(manifests.values()));
      workspace.replaceAtomic(io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex
         .MANIFEST_FILE, (io.karatelabs.common.Json.of(document).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
   }

   /** Seed the report consumer's modeled authoring claim; this does not execute the saved feature. */
   private void installConsumerAuthoringProof(String caseId) throws Exception {
      AutomationManifest manifest = MAPPER.convertValue(manifests.get(caseId), AutomationManifest.class);
      CanonicalCase approved = canonicalCase(caseId);
      var source = io.karatelabs.ext.max.apitest.FeatureSource.of(
         Files.readAllBytes(workspace.resolve(manifest.scriptRef())));
      var review = new io.karatelabs.ext.testflow.automation.api.ApiTechnicalReviewGate()
         .review(approved, source);
      assertTrue(review.issues().toString(), review.passed());
      workspace.replaceAtomic(review.reviewArtifactPath(), review.artifactBytes());
      List<RunEvidence.Unit> units = new ArrayList<>();
      List<RunEvidence.AssertionOutcome> outcomes = new ArrayList<>();
      int assertionsPerScenario = manifest.assertionIds().size() / manifest.scenarioStableIds().size();
      for (int i = 0; i < manifest.scenarioStableIds().size(); i++) {
         String scenario = manifest.scenarioStableIds().get(i);
         List<String> assertions = manifest.assertionIds().subList(i * assertionsPerScenario,
            (i + 1) * assertionsPerScenario);
         units.add(new RunEvidence.Unit(caseId, scenario, true, true, assertions, "passed"));
         outcomes.addAll(consumerPassedAssertions(caseId, scenario, assertions));
      }
      String url = "https://api.example.test/" + caseId;
      RunEvidence authoring = new RunEvidence(RunEvidence.SCHEMA,
         manifest.authoringRunIds().getFirst(), RunEvidence.ORIGIN_AUTHORING, "authoring",
         RunEvidence.STATUS_PASSED, true, false, false, true, false, manifest.sourceDigest(),
         manifest.approvedCaseDigest(),
         new RunEvidence.TargetEvidence("staging", url, "rest", true, url, "fixture"),
         units, units, outcomes, List.of(),
         Map.of("channel", "integration-fixture", "fixtureKind", "synthetic-report-consumer-input"));
      workspace.replaceAtomic(manifest.evidenceRef(), RunFixtures.evidenceBytes(authoring));
      var validation = new io.karatelabs.ext.testflow.execution.TechnicalValidationService()
         .validateSaved(workspace, approved, manifest, authoring);
      assertTrue(validation.issues().toString(), validation.formalEligible());
      assertEquals(manifest.technicalValidation(), validation.status());
      assertEquals(manifest.automationStatus(), validation.automationStatus());
   }

   private ArtifactRef writeRunMeta(String runId) {
      Map<String, Object> configuration = new LinkedHashMap<>();
      configuration.put("browser", "chrome-120");
      configuration.put("protocol", "rest");
      configuration.put("configVersion", "cfg-it");
      configuration.put("environment", "staging");
      configuration.put("provider", "rest");
      configuration.put("target", "staging");
      Map<String, Object> meta = new LinkedHashMap<>();
      meta.put("schema", "karate-test-flow-run-meta/v1");
      meta.put("runId", runId);
      meta.put("configuration", configuration);
      String relative = "runs/" + runId + "/meta.json";
      byte[] bytes = (io.karatelabs.common.Json.of(meta).toStringPretty() + "\n")
         .getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic(relative, bytes);
      return new ArtifactRef(relative, Sha256.a(bytes), bytes.length);
   }

   private ArtifactRef writeNativeArtifact(String runId) {
      byte[] bytes = "<!DOCTYPE html><html><body>synthetic report-consumer fixture; not a native Runner execution</body></html>\n"
         .getBytes(StandardCharsets.UTF_8);
      String relative = "runs/" + runId + "/karate-summary.html";
      workspace.replaceAtomic(relative, bytes);
      return new ArtifactRef(relative, Sha256.a(bytes), bytes.length);
   }

   private void writeChecklist(Map<String, String> eligibility, int green, int red, int blocked,
                               int unimplemented, int approvedCases) {
      List<Map<String, Object>> cases = new ArrayList<>();
      for (String caseId : new TreeSet<>(eligibility.keySet())) {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("caseId", caseId);
         value.put("eligibility", eligibility.get(caseId));
         value.put("issues", List.of());
         value.put("units", List.of());
         cases.add(value);
      }
      Map<String, Object> document = new LinkedHashMap<>();
      document.put("schema", io.karatelabs.ext.testflow.execution.StaticEligibility.SCHEMA);
      document.put("approvedCases", approvedCases);
      document.put("formalEligibleGreen", green);
      document.put("formalEligibleProductRed", red);
      document.put("formalEligible", green + red);
      document.put("blocked", blocked);
      document.put("unimplemented", unimplemented);
      document.put("cases", cases);
      workspace.replaceAtomic("automation/validation/static-checklist.json",
         (io.karatelabs.common.Json.of(document).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
   }

   private void writeBatch(int approved, int executed, int blocked, int unimplemented,
                           List<Map<String, Object>> runs) {
      Map<String, Object> batch = new LinkedHashMap<>();
      batch.put("schema", "karate-test-flow-formal-run-batch/v1");
      batch.put("batchId", "formal-batch-it-exact");
      batch.put("recordedAt", "2026-11-11T00:00:02Z");
      batch.put("runType", "formal");
      batch.put("approvedCases", approved);
      batch.put("executed", executed);
      batch.put("blocked", blocked);
      batch.put("unimplemented", unimplemented);
      batch.put("scenarioCount", runs.size());
      batch.put("stepCount", runs.size());
      batch.put("uniqueCaseCount", runs.size());
      batch.put("incomplete", blocked + unimplemented > 0);
      batch.put("runs", runs);
      batch.put("issues", List.of());
      workspace.replaceAtomic("execution/formal/batches/formal-batch-it-exact.json",
         (io.karatelabs.common.Json.of(batch).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
   }

   private void writeDiagnosis(String caseId, String runId, String classification) throws Exception {
      writeDiagnosis(caseId, runId, classification, "expected-value", "actual-value");
   }

   private void writeDiagnosis(String caseId, String runId, String classification,
                               String expected, String actual) throws Exception {
      writeDiagnosisFields(caseId, runId, classification, caseId + "-A1", expected, actual,
         List.of("runs/" + runId + "/testflow-run-evidence.json"));
   }

   private void writeDiagnosisFields(String caseId, String runId, String classification,
                                     String failedAssertionId, String expected, String actual,
                                     List<String> evidenceRefs) throws Exception {
      CanonicalCase approved = canonicalCase(caseId);
      Path script = workspace.resolve("automation/features/" + caseId + ".feature");
      String sourceDigest = Files.isRegularFile(script) ? Sha256.a(Files.readAllBytes(script)) : "";
      Map<String, Object> diagnosis = new LinkedHashMap<>();
      diagnosis.put("schema", FailureAnalysis.SCHEMA);
      diagnosis.put("caseId", caseId);
      diagnosis.put("runId", runId);
      diagnosis.put("phase", DiagnosisRequest.PHASE_FORMAL);
      diagnosis.put("classification", classification);
      diagnosis.put("rationale", "durable exact-run diagnosis fixture");
      diagnosis.put("expected", expected);
      diagnosis.put("actual", actual);
      diagnosis.put("failedAssertionId", failedAssertionId);
      diagnosis.put("approvedCaseDigest", AutomationManifest.caseDigest(approved));
      diagnosis.put("sourceDigest", sourceDigest);
      diagnosis.put("origin", "formal");
      diagnosis.put("corroboratingEvidence", List.of("approved-expected-vs-real-actual",
         "target-provider.provenance"));
      diagnosis.put("missingEvidence", List.of());
      diagnosis.put("evidenceRefs", evidenceRefs);
      workspace.replaceAtomic("failures/" + runId + ".json",
         (io.karatelabs.common.Json.of(diagnosis).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
   }

   private void writeRepairAttempt(String caseId, String runId, String classification)
      throws Exception {
      writeRepairAttemptFields(caseId, runId, classification, caseId + "-A1",
         "expected-value", "actual-value",
         List.of("runs/" + runId + "/testflow-run-evidence.json"));
   }

   private void writeRepairAttemptFields(String caseId, String runId, String classification,
                                         String failedAssertionId, String expected,
                                         String actual, List<String> evidenceRefs)
      throws Exception {
      Map<String, Object> attempt = new LinkedHashMap<>();
      attempt.put("schema", "karate-test-flow-repair-attempt/v1");
      attempt.put("attemptId", "attempt-it-1");
      attempt.put("caseId", caseId);
      attempt.put("scriptRef", "automation/features/" + caseId + ".feature");
      attempt.put("phase", "formal");
      attempt.put("classification", classification);
      attempt.put("decision", "accepted");
      attempt.put("accepted", true);
      attempt.put("complete", false);
      attempt.put("budgetConsumed", true);
      attempt.put("diagnosisRunId", runId);
      Path script = workspace.resolve("automation/features/" + caseId + ".feature");
      String sourceDigest = Files.isRegularFile(script)
         ? Sha256.a(Files.readAllBytes(script)) : "";
      attempt.put("beforeSourceDigest", sourceDigest);
      attempt.put("afterSourceDigest", sourceDigest);
      attempt.put("failedAssertionId", failedAssertionId);
      attempt.put("expected", expected);
      attempt.put("actual", actual);
      attempt.put("evidenceRefs", evidenceRefs);
      attempt.put("issues", List.of());
      attempt.put("followUps", List.of());
      attempt.put("disclosures", List.of());
      workspace.replaceAtomic("analyses/repairs/" + caseId + "/attempt-it-1.json",
         (io.karatelabs.common.Json.of(attempt).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
   }

   private BugDraft saveBugFor(String caseId, String runId) throws Exception {
      return saveBugFor(caseId, runId, "expected-value", "actual-value",
         "match response.code == 0");
   }

   private BugDraft saveBugFor(String caseId, String runId, String expected, String actual,
                               String failedStep) throws Exception {
      CanonicalCase approved = canonicalCase(caseId);
      String scriptRef = "automation/features/" + caseId + ".feature";
      byte[] source = repairableFeature(caseId).getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic(scriptRef, source);
      String sourceDigest = Sha256.a(source);
      String approvedCaseDigest = AutomationManifest.caseDigest(approved);
      String scenario = caseId + "-main";
      String assertion = caseId + "-A1";
      String evidenceRef = "runs/" + runId + "/testflow-run-evidence.json";
      ArtifactRef metaArtifact = writeRunMeta(runId);
      ArtifactRef nativeArtifact = writeNativeArtifact(runId);
      RunEvidence evidence = failedEvidence(caseId, runId, sourceDigest, approvedCaseDigest,
         expected, actual, failedStep, true, List.of(metaArtifact, nativeArtifact));
      byte[] evidenceBytes = RunFixtures.evidenceBytes(evidence);
      workspace.replaceAtomic(evidenceRef, evidenceBytes);
      ArtifactRef evidenceArtifact = new ArtifactRef(evidenceRef, Sha256.a(evidenceBytes),
         evidenceBytes.length);
      RunRecord record = new RunRecord(runId, RunRecord.TYPE_SUITE,
         io.karatelabs.ext.testflow.execution.SuiteRequest.ORIGIN_FORMAL,
         io.karatelabs.ext.testflow.execution.SuiteRequest.MODE_FORMAL, "staging", "rest",
         "staging", "cfg-it", "none", "chrome-120", "rest", sourceDigest, true,
         RunEvidence.STATUS_FAILED, false, 0, 1, 1,
         List.of(metaArtifact, nativeArtifact, evidenceArtifact), Map.of("formal", true));
      new ExecutionEvidenceLinker().link(workspace, caseId, record, evidence,
         approvedCaseDigest, sourceDigest);
      writeManifest(caseId, sourceDigest, List.of(scenario), consumerAssertions(caseId));
      installConsumerAuthoringProof(caseId);
      recordEligibility(caseId, "formal-eligible-product-red");
      AutomationManifest manifest = new AutomationManifest(caseId, approvedCaseDigest,
         scriptRef, List.of(scenario), approved.metadataStrings("requirementCriteria"),
         List.of(assertion), sourceDigest, AutomationManifest.IMPLEMENTED,
         AutomationManifest.VALIDATED_PRODUCT_RED, evidenceRef, List.of(), List.of(),
         AutomationManifest.RunProjection.empty());
      DiagnosisRequest request = new DiagnosisRequest(caseId,
         DiagnosisRequest.PHASE_FORMAL, runId, evidence, DiagnosisRequest.VERDICT_SUT_BUG,
         List.of("assertion-failure"), new DiagnosisRequest.Corroboration(expected,
            actual, assertion, List.of(assertion), true, true, false, false, false,
            false, false, false), List.of(evidenceRef));
      FailureAnalysis diagnosis = new FailureDiagnosisService().diagnose(request);
      assertEquals(FailureClassification.PRODUCT_DEFECT_CANDIDATE, diagnosis.classification());
      String sha = Sha256.a(evidenceBytes);
      List<BugEvidence.Evidence> required = List.of(
         new BugEvidence.Evidence("EV-EXPECTED", "approved-expectation", "formal_run", runId,
            evidenceRef, sha, "application/json", "approved expected"),
         new BugEvidence.Evidence("EV-ACTUAL", "real-actual", "formal_run", runId, evidenceRef,
            sha, "application/json", "real actual"),
         new BugEvidence.Evidence("EV-ASSERTION", "failed-assertion", "formal_run", runId,
            evidenceRef, sha, "application/json", "failed assertion"),
         new BugEvidence.Evidence("EV-RUN", "terminal-run", "formal_run", runId, evidenceRef,
            sha, "application/json", "terminal run"));
      BugEvidence bugEvidence = new BugEvidence(BugEvidence.SCHEMA, approved, manifest,
         evidence, diagnosis, required, BugEvidence.AuxiliaryView.empty(),
         "2026-11-10T00:00:00Z", "2026-11-10T00:00:00Z", List.of(), List.of(), scriptRef);
      BugDraftService bugService = new BugDraftService();
      BugDraft draft = bugService.createTrusted(workspace, bugEvidence).orElseThrow();
      bugService.save(workspace, draft);
      return draft;
   }

   private Map<String, tools.jackson.databind.JsonNode> reportCases() throws Exception {
      tools.jackson.databind.JsonNode json = MAPPER.readTree(
         workspace.resolve("reports/test-report.json"));
      Map<String, tools.jackson.databind.JsonNode> cases = new LinkedHashMap<>();
      for (tools.jackson.databind.JsonNode value : json.get("cases")) {
         cases.put(value.get("caseId").asText(), value);
      }
      return cases;
   }
   private String firstRunId() {
      return "formal-it-1";
   }

   private Map<String, String> runFiles() throws Exception {
      Map<String, String> values = new TreeMap<>();
      Path runs = workspace.resolve("runs");
      if (!Files.isDirectory(runs)) {
         return values;
      }
      try (Stream<Path> files = Files.walk(runs)) {
         for (Path file : files.filter(Files::isRegularFile).toList()) {
            values.put(workspace.root().relativize(file).toString().replace('\\', '/'),
               Sha256.a(Files.readAllBytes(file)));
         }
      }
      return values;
   }

   private long countApprovalFiles() throws Exception {
      Path approvals = workspace.resolve("approvals");
      try (Stream<Path> files = Files.list(approvals)) {
         return files.filter(Files::isRegularFile).count();
      }
   }

   private static Map<String, Object> readObject(Path path) throws Exception {
      Object parsed = io.karatelabs.common.Json.parseStrict(
         Files.readString(path, StandardCharsets.UTF_8));
      Map<String, Object> values = new LinkedHashMap<>();
      ((Map<?, ?>) parsed).forEach((key, value) -> values.put(String.valueOf(key), value));
      return values;
   }
}
