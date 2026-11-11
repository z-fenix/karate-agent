package io.karatelabs.ext.testflow.analysis.regression;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.core.ApprovalFixtures;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import io.karatelabs.ext.testflow.design.CaseAudit;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import io.karatelabs.ext.testflow.stage.StageContext;
import io.karatelabs.ext.testflow.stage.StageResult;
import io.karatelabs.ext.testflow.stage.TestFlowStageExecutor;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end production path for the regression main-flow branch.
 *
 * <p>Starts from a real R approval, links the standalone analysis through
 * {@link TestFlowService#linkRegression}, runs the real initial Design stage, imports through
 * {@code REGRESSION_SCOPING}, requires Audit/T, exports the report from the imported scope and
 * proves a real T approval is invalidated on a changed scope. No test edits {@code flow.json} to
 * create the association and no automation is started.</p>
 */
public class RegressionProductionPathTest {

   private static final String FLOW_ID = ApprovalFixtures.FLOW_ID;

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path projectRoot;
   private TestFlowService service;
   private ApprovalRecord requirements;

   @Before
   public void setUp() throws Exception {
      projectRoot = temp.newFolder("regression-production").toPath();
      ApprovalFixtures.install(projectRoot);
      requirements = ApprovalFixtures.approvals().approveRequirements(FLOW_ID,
         ApprovalFixtures.validRWithDesignEvidence(DesignFixtures.generalDesignEvidence()));
      service = new TestFlowService(projectRoot, new DesignStageExecutor());
      assertEquals(TestFlowState.DESIGNING, service.resume(FLOW_ID).state());
   }

   @Test
   public void linkDesignImportAuditTExportAndChangedScopeAreProductionReachable()
      throws Exception {
      AnalysisReport first = new RegressionWorkflow(projectRoot).analyze(
         RegressionFixtures.repeatCallbackWithHistoricalP0("production-regression-a"));

      RegressionLink link = service.linkRegression(FLOW_ID, first.analysisId(),
         first.reportDigest(), "tester", "cli");
      assertEquals(first.reportDigest(), link.reportDigest());
      assertEquals(requirements.approvalId(), link.requirementsApprovalId());
      // The flow-owned association is present and exact (read from the persisted flow data).
      Map<String, Object> flow = RegressionFixtures.readJson(workspace().resolve("flow.json"));
      Map<String, Object> data = map(flow.get("data"));
      assertNotNull("linkRegression must persist the flow-owned association",
         data.get(RegressionScopeImporter.ASSOCIATION_KEY));
      assertEquals(first.analysisId(),
         map(data.get(RegressionScopeImporter.ASSOCIATION_KEY)).get("analysisId"));

      assertEquals("initial Design with a linked regression enters REGRESSION_SCOPING",
         TestFlowState.REGRESSION_SCOPING, service.resume(FLOW_ID).state());

      RegressionImport imported = service.importRegression(FLOW_ID, first.analysisId(),
         first.reportDigest());
      assertEquals(TestFlowState.AUDITING, service.status(FLOW_ID).state());
      assertFalse(imported.executed());
      assertNull(imported.businessTestVerdict());
      assertTrue(imported.requiresAudit());
      assertTrue(imported.requiresCaseApproval());
      assertTrue(imported.addedCaseIds().size() >= 3);
      assertTrue(Files.isRegularFile(
         workspace().resolve(RegressionScopeImporter.SCOPE_JSON)));
      assertTrue(Files.isRegularFile(
         workspace().resolve(RegressionScopeImporter.SCOPE_MARKDOWN)));

      Map<String, Object> importedScope = RegressionFixtures.readJson(
         workspace().resolve(RegressionScopeImporter.SCOPE_JSON));
      assertFalse(((List<?>) importedScope.get("mustTest")).isEmpty());
      assertFalse(((List<?>) importedScope.get("suggested")).isEmpty());
      assertEquals(3, ((List<?>) importedScope.get("rows")).size());
      assertTrue(importedScope.containsKey("sampled"));
      assertTrue(importedScope.containsKey("unselectedReasons"));
      assertFalse(((List<?>) importedScope.get("ruleCoverage")).isEmpty());
      assertEquals(first.analysisId(), importedScope.get("analysisId"));

      assertEquals(TestFlowState.AWAITING_CASE_REVIEW, service.resume(FLOW_ID).state());
      assertEquals(TestFlowState.AWAITING_CASE_APPROVAL, service.resume(FLOW_ID).state());

      List<CanonicalCase> cases = canonicalCases();
      List<String> formal = new ArrayList<>();
      List<String> candidates = new ArrayList<>();
      for (CanonicalCase value : cases) {
         if (value.formal()) {
            formal.add(value.caseId());
         } else if (value.candidate()) {
            candidates.add(value.caseId());
         }
      }
      assertFalse("imported candidates are merged as candidate-only cases",
         candidates.isEmpty());
      List<String> firstCandidateIds = new ArrayList<>(candidates);
      CaseApprovalRequest.ExecutionPolicy policy = ApprovalFixtures.validPolicy();
      ApprovalRecord approved = approveT(formal, candidates, policy);
      assertTrue(service.approvals().isCurrentCases(approved));

      String candidateId = candidates.get(0);
      assertThrows("a candidate can never be selected or authorized for execution",
         ApprovalRequiredException.class,
         () -> service.approvals().currentCasesDigest(FLOW_ID, List.of(candidateId), policy));

      TestFlowService.ExportResult exported = service.export(FLOW_ID, "reports");
      assertNotNull(exported);
      Map<String, Object> report = RegressionFixtures.readJson(
         workspace().resolve("reports/test-report.json"));
      Map<String, Object> sections = map(report.get("sections"));
      Map<String, Object> auxiliary = map(sections.get("10-auxiliary"));
      List<?> regressionScope = (List<?>) auxiliary.get("regressionScope");
      if (regressionScope == null || regressionScope.isEmpty()) {
         org.junit.Assert.fail("section 10 must contain the imported scope; auxiliary="
            + auxiliary);
      }
      assertNotNull(auxiliary.get("unselectedReasons"));
      Map<String, Object> coverageSection = map(sections.get("7-coverage"));
      List<?> ruleCoverage = (List<?>) coverageSection.get("ruleCoverage");
      if (ruleCoverage == null || ruleCoverage.isEmpty()) {
         org.junit.Assert.fail("rule coverage missing; sections=" + sections);
      }
      String disclosures = String.valueOf(report.get("disclosures"));
      assertFalse(disclosures.contains("report.gap.regression-scope.empty"));
      assertFalse(disclosures.contains("report.gap.rule-coverage"));

      // Canonical-only change with a real T: no new scope rows, but the re-derived mapping/scope
      // digest changes, so T must be invalidated and the prior audit/export cleared.
      RegressionFixtures.MainFlow mainFlow = new RegressionFixtures.MainFlow(FLOW_ID,
         requirements, workspace());
      RegressionFixtures.addCanonicalCandidate(mainFlow, "EXTRA-CAND");
      RegressionImport canonicalOnly = service.importRegression(FLOW_ID,
         first.analysisId(), first.reportDigest());
      assertTrue("a canonical-only change must invalidate the real T",
         canonicalOnly.caseApprovalInvalidated());
      assertEquals(TestFlowState.AUDITING, service.status(FLOW_ID).state());
      assertNull(service.approvals().casesApproval(FLOW_ID));
      assertNull("the prior audit is cleared", workspaceData().get("designAudit"));
      assertNull("the prior export is cleared", workspaceData().get("designExport"));

      assertEquals(TestFlowState.AWAITING_CASE_REVIEW, service.resume(FLOW_ID).state());
      assertEquals(TestFlowState.AWAITING_CASE_APPROVAL, service.resume(FLOW_ID).state());
      List<CanonicalCase> refreshed = canonicalCases();
      List<String> refreshedFormal = new ArrayList<>();
      List<String> refreshedCandidates = new ArrayList<>();
      for (CanonicalCase value : refreshed) {
         if (value.formal()) {
            refreshedFormal.add(value.caseId());
         } else if (value.candidate()) {
            refreshedCandidates.add(value.caseId());
         }
      }
      ApprovalRecord approvedSecond = approveT(refreshedFormal, refreshedCandidates, policy);
      assertTrue(service.approvals().isCurrentCases(approvedSecond));

      AnalysisReport changed = new RegressionWorkflow(projectRoot).analyze(
         RegressionFixtures.noMatchHistory("production-regression-b"));
      service.linkRegression(FLOW_ID, changed.analysisId(), changed.reportDigest(),
         "tester", "cli");
      RegressionImport changedImport = service.importRegression(FLOW_ID,
         changed.analysisId(), changed.reportDigest());

      assertTrue(changedImport.caseApprovalInvalidated());
      assertEquals(TestFlowState.AUDITING, service.status(FLOW_ID).state());
      assertNull("the authoritative T pointer is removed",
         service.approvals().casesApproval(FLOW_ID));
      assertFalse(service.approvals().isCurrentCases(approvedSecond));
      assertNull(workspaceData().get("designAudit"));
      assertNull(workspaceData().get("designExport"));
      Map<String, Object> changedScope = RegressionFixtures.readJson(
         workspace().resolve(RegressionScopeImporter.SCOPE_JSON));
      Map<?, ?> unselected = (Map<?, ?>) changedScope.get("unselectedReasons");
      assertFalse("retired candidates get explicit exclusion reasons",
         unselected.isEmpty());
      List<?> retired = (List<?>) changedScope.get("retiredCaseIds");
      assertTrue("the prior scope candidates are retired",
         retired.containsAll(firstCandidateIds));
      for (String retiredId : firstCandidateIds) {
         assertTrue("retired candidate has an unselected reason: " + retiredId,
            unselected.containsKey(retiredId));
      }
      List<String> remaining = new ArrayList<>();
      for (CanonicalCase value : canonicalCases()) {
         remaining.add(value.caseId());
      }
      for (String retiredId : firstCandidateIds) {
         assertFalse("retired candidate must be removed from canonical: " + retiredId,
            remaining.contains(retiredId));
      }
      assertTrue("the unrelated canonical candidate is preserved",
         remaining.contains("EXTRA-CAND"));
      assertThrows("authoring must be blocked while the flow is back in AUDITING",
         RuntimeException.class, () -> service.authorWeb(FLOW_ID));
   }

   private ApprovalRecord approveT(List<String> formal, List<String> candidates,
                                   CaseApprovalRequest.ExecutionPolicy policy) throws Exception {
      CaseAudit audit = CaseAudit.from(RegressionFixtures.readJson(
         workspace().resolve("design/case-audit.json")));
      String digest = service.approvals().currentCasesDigest(FLOW_ID, formal, policy);
      ApprovalRecord approved = service.approvals().approveCases(FLOW_ID,
         new CaseApprovalRequest("tester", "cli", digest, audit.nonBlockingFindingIds(),
            candidates, formal, policy, "real T approval after regression import"));
      assertNotNull(approved);
      return approved;
   }

   private Map<String, Object> workspaceData() {
      Object data = RegressionFixtures.readJson(workspace().resolve("flow.json")).get("data");
      return map(data);
   }

   private List<CanonicalCase> canonicalCases() {
      try {
         return new CanonicalCaseValidator().read(tools.jackson.databind.json.JsonMapper
            .builder().build().readTree(Files.readAllBytes(
               workspace().resolve("design/canonical-cases.json"))));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private Workspace workspace() {
      return Workspace.open(projectRoot, FLOW_ID);
   }

   private static Map<String, Object> map(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         return Map.of();
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }

   /** Writes the deterministic design candidate for the real DESIGNING stage. */
   private static final class DesignStageExecutor implements TestFlowStageExecutor {
      private final byte[] candidate = DesignFixtures.candidateJson("L2",
         DesignFixtures.generalFormalCases(DesignFixtures.MODULE_ORDER))
         .getBytes(StandardCharsets.UTF_8);

      @Override
      public StageResult execute(StageContext context) {
         if (!"design".equals(context.policy().stage())) {
            return new StageResult(context.flowId(), context.stageRunId(),
               StageResult.Status.FAILED, null, null, "unexpected stage", List.of(), null,
               context.stageOutputDir(), List.of(), List.of());
         }
         try {
            Path output = context.stageOutputDir().resolve("design-candidate.json");
            Files.createDirectories(output.getParent());
            Files.write(output, candidate);
         } catch (IOException e) {
            throw new UncheckedIOException(e);
         }
         return new StageResult(context.flowId(), context.stageRunId(),
            StageResult.Status.COMPLETED, "design", "scripted", null,
            List.of(new ArtifactRef("design-candidate.json", Sha256.a(candidate),
               candidate.length)), null, context.stageOutputDir(), List.of(), List.of());
      }
   }
}
