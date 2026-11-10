package io.karatelabs.ext.testflow;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.bug.BugDraft;
import io.karatelabs.ext.testflow.bug.BugDraftService;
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

   private List<String> approveSelectedFormalCases() throws Exception {
      List<CanonicalCase> canonical = new CanonicalCaseValidator().read(MAPPER.readTree(
         Files.readAllBytes(workspace.resolve("design/canonical-cases.json"))));
      List<String> selected = new ArrayList<>();
      List<String> candidates = new ArrayList<>();
      for (CanonicalCase value : canonical) {
         if (value.formal()) {
            selected.add(value.caseId());
         } else {
            candidates.add(value.caseId());
         }
      }
      CaseAudit audit = CaseAudit.from(readObject(workspace.resolve("design/case-audit.json")));
      CaseApprovalRequest.ExecutionPolicy policy = ApprovalFixtures.validPolicy();
      String digest = service.approvals().currentCasesDigest(FLOW_ID, selected, policy);
      service.approvals().approveCases(FLOW_ID, new CaseApprovalRequest("tester", "cli",
         digest, audit.nonBlockingFindingIds(), candidates, selected, policy,
         "explicit T approval for saved-evidence export integration"));
      return selected;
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
