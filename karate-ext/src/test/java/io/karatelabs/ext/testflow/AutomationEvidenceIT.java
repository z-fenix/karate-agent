package io.karatelabs.ext.testflow;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.bug.BugDraft;
import io.karatelabs.ext.testflow.bug.BugDraftService;
import io.karatelabs.ext.testflow.bug.BugEvidence;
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
 * writes deterministic local formal evidence/link/batch sidecars. No browser, SUT, model, network
 * socket, tracker or database is started.</p>
 */
public class AutomationEvidenceIT {

   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final String FLOW_ID = DesignFixtures.FLOW_ID;

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path projectRoot;
   private Workspace workspace;
   private TestFlowService service;

   @Before
   public void setUp() throws Exception {
      projectRoot = temp.newFolder("project").toPath();
      DesignFixtures.installCaseReview(projectRoot);
      workspace = DesignFixtures.workspace();
      service = new TestFlowService(projectRoot);
   }

   @Test
   public void savedFormalEvidenceExportsWithoutRerunningTestsOrAddingAnApproval() throws Exception {
      List<String> selected = approveSelectedFormalCases();
      installGreenFormalEvidence(selected);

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
      Path evidence = workspace.resolve("runs/" + firstRunId(selected)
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
      Workspace bugWorkspace = Workspace.create(temp.newFolder("bug-project").toPath(),
         "flow-bug-it");
      BugDraft bug = new BugDraftService()
         .create(BugFixtures.completeRealProviderFormalRed()).orElseThrow();
      List<ArtifactRef> written = new BugDraftService().save(bugWorkspace, bug);
      assertEquals(2, written.size());
      String json = Files.readString(bugWorkspace.resolve("bugs/bugs.json"),
         StandardCharsets.UTF_8);
      String markdown = Files.readString(bugWorkspace.resolve("bugs/" + bug.bugId() + ".md"),
         StandardCharsets.UTF_8);
      assertFalse(json.contains(BugFixtures.SECRET_VALUE));
      assertFalse(markdown.contains(BugFixtures.SECRET_VALUE));
      assertTrue(json.contains("draft"));
      assertTrue(json.contains("UNTRIAGED"));
      assertFalse(json.contains("externalTrackerKey\": \""));
      assertTrue(markdown.contains("正式证据"));
      assertTrue(markdown.contains(BugFixtures.FORMAL_RUN_ID));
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
         byte[] source = ("Feature: " + caseId + "\n").getBytes(StandardCharsets.UTF_8);
         workspace.replaceAtomic(scriptRef, source);
         String sourceDigest = Sha256.a(source);
         String approvedCaseDigest = AutomationManifest.caseDigest(approved);
         String scenario = caseId + "-main";
         List<String> assertions = List.of(caseId + "-A1");
         String url = "https://api.example.test/" + caseId;
         String runId = "formal-it-" + index;
         RunEvidence evidence = new RunEvidence(RunEvidence.SCHEMA, runId,
            RunEvidence.ORIGIN_FORMAL, "formal", RunEvidence.STATUS_PASSED, true, false, false,
            true, false, sourceDigest, approvedCaseDigest,
            new RunEvidence.TargetEvidence("staging", url, "rest", true, url, "fixture"),
            List.of(new RunEvidence.Unit(caseId, scenario, true, true, assertions, "passed")),
            List.of(new RunEvidence.Unit(caseId, scenario, true, true, assertions, "passed")),
            List.of(new RunEvidence.AssertionOutcome(assertions.get(0), caseId, scenario,
               RunEvidence.KIND_ASSERTION, RunEvidence.STATUS_PASSED, true, "ok", "ok", "",
               "")),
            List.of(), Map.of("channel", "integration-fixture"));
         workspace.replaceAtomic("runs/" + runId + "/testflow-run-evidence.json",
            RunFixtures.evidenceBytes(evidence));
         RunRecord record = new RunRecord(runId, RunRecord.TYPE_SUITE,
            io.karatelabs.ext.testflow.execution.SuiteRequest.ORIGIN_FORMAL,
            io.karatelabs.ext.testflow.execution.SuiteRequest.MODE_FORMAL, "staging", "rest",
            "staging", "cfg-1", "none", "", "rest", sourceDigest, true,
            RunEvidence.STATUS_PASSED, false, 1, 0, 1, List.of(), Map.of("formal", true));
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
      CanonicalCase approved = canonicalCase(caseId);
      String scriptRef = "automation/features/" + caseId + ".feature";
      byte[] source = ("Feature: " + caseId + "\n").getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic(scriptRef, source);
      String sourceDigest = Sha256.a(source);
      String approvedCaseDigest = AutomationManifest.caseDigest(approved);
      RunEvidence evidence = failedEvidence(caseId, runId, sourceDigest, approvedCaseDigest,
         expected, actual, failedStep, navigationReached);
      workspace.replaceAtomic("runs/" + runId + "/testflow-run-evidence.json",
         RunFixtures.evidenceBytes(evidence));
      RunRecord record = new RunRecord(runId, RunRecord.TYPE_SUITE,
         io.karatelabs.ext.testflow.execution.SuiteRequest.ORIGIN_FORMAL,
         io.karatelabs.ext.testflow.execution.SuiteRequest.MODE_FORMAL, "staging", "rest",
         "staging", "cfg-1", "none", "", "rest", sourceDigest, true,
         RunEvidence.STATUS_FAILED, false, 0, 1, 1, List.of(), Map.of("formal", true));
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
      String scenario = caseId + "-main";
      String assertion = caseId + "-A1";
      String url = "https://api.example.test/" + caseId;
      return new RunEvidence(RunEvidence.SCHEMA, runId, RunEvidence.ORIGIN_FORMAL, "formal",
         RunEvidence.STATUS_FAILED, true, false, false, true, false, sourceDigest,
         approvedCaseDigest,
         new RunEvidence.TargetEvidence("staging", url, "rest", navigationReached,
            navigationReached ? url : "", "fixture"),
         List.of(new RunEvidence.Unit(caseId, scenario, true, true, List.of(assertion),
            "failed")),
         List.of(new RunEvidence.Unit(caseId, scenario, true, true, List.of(assertion),
            "failed")),
         List.of(new RunEvidence.AssertionOutcome(assertion, caseId, scenario,
            RunEvidence.KIND_ASSERTION, RunEvidence.STATUS_FAILED, true, expected, actual,
            failedStep, "")),
         List.of(), Map.of("channel", "integration-fixture"));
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

   private void writeDiagnosis(String caseId, String runId, String classification) {
      Map<String, Object> diagnosis = new LinkedHashMap<>();
      diagnosis.put("schema", FailureAnalysis.SCHEMA);
      diagnosis.put("caseId", caseId);
      diagnosis.put("runId", runId);
      diagnosis.put("phase", DiagnosisRequest.PHASE_FORMAL);
      diagnosis.put("classification", classification);
      diagnosis.put("rationale", "durable exact-run diagnosis fixture");
      diagnosis.put("expected", "expected-value");
      diagnosis.put("actual", "actual-value");
      diagnosis.put("failedAssertionId", caseId + "-A1");
      diagnosis.put("approvedCaseDigest", "");
      diagnosis.put("sourceDigest", "");
      diagnosis.put("origin", "formal");
      diagnosis.put("corroboratingEvidence", List.of("approved-expected-vs-real-actual",
         "target-provider.provenance"));
      diagnosis.put("missingEvidence", List.of());
      diagnosis.put("evidenceRefs", List.of("runs/" + runId
         + "/testflow-run-evidence.json"));
      workspace.replaceAtomic("failures/" + runId + ".json",
         (io.karatelabs.common.Json.of(diagnosis).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
   }

   private void writeRepairAttempt(String caseId, String runId, String classification) {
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
      attempt.put("issues", List.of());
      attempt.put("followUps", List.of());
      attempt.put("disclosures", List.of());
      workspace.replaceAtomic("analyses/repairs/" + caseId + "/attempt-it-1.json",
         (io.karatelabs.common.Json.of(attempt).toStringPretty() + "\n")
            .getBytes(StandardCharsets.UTF_8));
   }

   private BugDraft saveBugFor(String caseId, String runId) throws Exception {
      CanonicalCase approved = canonicalCase(caseId);
      String scriptRef = "automation/features/" + caseId + ".feature";
      byte[] source = ("Feature: " + caseId + "\n").getBytes(StandardCharsets.UTF_8);
      workspace.replaceAtomic(scriptRef, source);
      String sourceDigest = Sha256.a(source);
      String approvedCaseDigest = AutomationManifest.caseDigest(approved);
      String scenario = caseId + "-main";
      String assertion = caseId + "-A1";
      String evidenceRef = "runs/" + runId + "/testflow-run-evidence.json";
      RunEvidence evidence = failedEvidence(caseId, runId, sourceDigest, approvedCaseDigest,
         "expected-value", "actual-value", "match response.code == 0", true);
      workspace.replaceAtomic(evidenceRef, RunFixtures.evidenceBytes(evidence));
      AutomationManifest manifest = new AutomationManifest(caseId, approvedCaseDigest,
         scriptRef, List.of(scenario), approved.metadataStrings("requirementCriteria"),
         List.of(assertion), sourceDigest, AutomationManifest.IMPLEMENTED,
         AutomationManifest.VALIDATED_PRODUCT_RED, evidenceRef, List.of(), List.of(),
         AutomationManifest.RunProjection.empty());
      DiagnosisRequest request = new DiagnosisRequest(caseId,
         DiagnosisRequest.PHASE_FORMAL, runId, evidence, DiagnosisRequest.VERDICT_SUT_BUG,
         List.of("assertion-failure"), new DiagnosisRequest.Corroboration("expected-value",
            "actual-value", assertion, List.of(assertion), true, true, false, false, false,
            false, false, false), List.of(evidenceRef));
      FailureAnalysis diagnosis = new FailureDiagnosisService().diagnose(request);
      assertEquals(FailureClassification.PRODUCT_DEFECT_CANDIDATE, diagnosis.classification());
      String sha = "e".repeat(64);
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
      BugDraft draft = new BugDraftService().create(bugEvidence).orElseThrow();
      new BugDraftService().save(workspace, draft);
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
   private String firstRunId(List<String> selected) {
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
