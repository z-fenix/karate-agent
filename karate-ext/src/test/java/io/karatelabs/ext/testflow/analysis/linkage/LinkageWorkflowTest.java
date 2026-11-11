package io.karatelabs.ext.testflow.analysis.linkage;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.analysis.AnalysisFixtures;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisReviewService;
import io.karatelabs.ext.testflow.analysis.EvidenceRef;
import io.karatelabs.ext.testflow.analysis.regression.RegressionFixtures;
import io.karatelabs.ext.testflow.analysis.regression.RegressionImport;
import io.karatelabs.ext.testflow.analysis.regression.RegressionScopeImporter;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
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
 * Contract tests for the fixed-order linkage composition (§9.10.6).
 *
 * <p>The formal chain, child workflows and main-flow regression import all use production services
 * and persisted artifacts. No test supplies a model, network, database or tracker capability.</p>
 */
public class LinkageWorkflowTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path projectRoot;
   private LinkageWorkflow linkage;

   @Before
   public void setUp() throws Exception {
      projectRoot = temp.newFolder("linkage-" + System.nanoTime()).toPath();
      LinkageFixtures.install(projectRoot);
      linkage = new LinkageWorkflow(projectRoot);
   }

   @Test
   public void linkageKeepsFourIndependentReportsInFixedOrder() {
      AnalysisReport report = linkage.analyze(LinkageFixtures.completeFormalFailure());

      assertEquals(List.of("bug", "log", "sql", "regression"), report.childWorkflowOrder());
      assertEquals(4, report.childReports().size());
      assertEquals("complete", report.linkageStatus());

      List<String> workflows = new ArrayList<>();
      for (LinkageProjection.ChildReport child : report.childReports()) {
         workflows.add(child.workflow());
         assertEquals("each child must produce its own complete report: " + child,
            LinkageProjection.CHILD_COMPLETE, child.status());
         assertTrue("each child reference is derived only", child.derivedReference());
         assertNotNull(child.analysisId());
         assertNotNull(child.reportDigest());
         assertNotNull(child.jsonPath());
         assertNotNull(child.markdownPath());

         Path childReport = AnalysisReviewService.reportPath(projectRoot, child.analysisId());
         byte[] bytes = read(childReport);
         assertEquals("the index digest must bind the exact independent child report",
            child.reportDigest(), Sha256.a(bytes));
         Map<String, Object> document = parse(bytes);
         Map<String, Object> envelope = object(document.get("envelope"));
         assertEquals(child.workflow(), envelope.get("workflow"));
         assertNotNull("the child typed projection must remain independently readable: "
            + child.workflow(), document.get(child.workflow()));
      }
      assertEquals(List.of("bug", "log", "sql", "regression"), workflows);

      Map<String, Object> index = AnalysisFixtures.reportDocument(report.analysisId());
      assertNotNull(index.get("linkage"));
      for (String typed : List.of("bug", "log", "sql", "regression")) {
         assertNull("the linkage index must not replace child reports with " + typed,
            index.get(typed));
      }
      assertNull(index.get("businessTestVerdict"));
   }

   @Test
   public void childReportsAreDerivedReferencesAndNeverEvidenceUpgrades() {
      AnalysisReport report = linkage.analyze(LinkageFixtures.completeFormalFailure());

      int formalRefs = 0;
      for (EvidenceRef evidence : report.envelope().evidenceRefs()) {
         if (EvidenceRef.ORIGIN_FORMAL_RUN.equals(evidence.origin())) {
            formalRefs++;
            assertEquals("the only formal evidence is the exact bound run", "run",
               evidence.ref());
         }
      }
      assertEquals(1, formalRefs);
      for (LinkageProjection.ChildReport child : report.childReports()) {
         EvidenceRef evidence = report.envelope().evidence(child.evidenceRef());
         assertNotNull("each child must be referenced by a derived evidence ref", evidence);
         assertEquals(EvidenceRef.ORIGIN_DERIVED, evidence.origin());
         assertEquals(child.analysisId(), evidence.analysisId());
         assertEquals(child.reportDigest(), evidence.sha256());
         assertEquals(List.of("run"), evidence.parentEvidenceRefs());
         assertEquals("child-" + child.workflow() + ":" + child.analysisId(),
            child.evidenceRef());
      }
      assertTrue(report.envelope().verificationStatus(),
         List.of("pending_verification", "insufficient_evidence")
            .contains(report.envelope().verificationStatus()));
   }

   @Test
   public void missingSqlInputIsIncompleteAndNoChildGateIsSkipped() {
      AnalysisReport report = linkage.analyze(LinkageFixtures.missingSql());

      assertEquals("incomplete", report.linkageStatus());
      assertEquals(4, report.childReports().size());
      LinkageProjection.ChildReport sql = child(report, "sql");
      assertEquals(LinkageProjection.CHILD_BLOCKED, sql.status());
      assertNull(sql.analysisId());
      assertEquals(List.of("sql"), report.linkage().missingChildren());
      for (String workflow : List.of("bug", "log", "regression")) {
         assertEquals("the downstream/sibling gate must not be skipped: " + workflow,
            LinkageProjection.CHILD_COMPLETE, child(report, workflow).status());
      }
   }

   @Test
   public void missingBugInputBlocksOnlyTheBugChildAndKeepsLinkageIncomplete() {
      AnalysisReport report = linkage.analyze(LinkageFixtures.missingBug());

      assertEquals("incomplete", report.linkageStatus());
      assertEquals(LinkageProjection.CHILD_BLOCKED, child(report, "bug").status());
      for (String workflow : List.of("log", "sql", "regression")) {
         assertEquals(LinkageProjection.CHILD_COMPLETE, child(report, workflow).status());
         assertNotNull(child(report, workflow).analysisId());
      }
      assertTrue(report.linkage().missingChildren().contains("bug"));
   }

   @Test
   public void consistencyReportsModulesAndRiskWithoutFabricatingUniformP0() {
      AnalysisReport report = linkage.analyze(LinkageFixtures.completeFormalFailure());

      List<LinkageProjection.ConsistencyFinding> findings =
         report.linkage().consistencyFindings();
      LinkageProjection.ConsistencyFinding risk = findings.stream()
         .filter(finding -> "risk.divergent".equals(finding.code()))
         .findFirst().orElseThrow(() ->
            new AssertionError("expected a real risk divergence finding: " + findings));
      assertTrue("observed risk levels must stay distinct: " + risk.riskLevels(),
         risk.riskLevels().size() > 1);
      assertFalse("the index must not flatten every child to P0",
         risk.riskLevels().size() == 1 && "P0".equals(risk.riskLevels().get(0)));
      assertFalse(risk.detail().toLowerCase().contains("uniform p0"));

      assertTrue("shared modules must be reported across child reports: " + findings,
         findings.stream().anyMatch(finding -> "module.shared".equals(finding.code())
            && finding.modules().contains("支付")));

      // Child risk values are preserved independently; the index does not rewrite them.
      assertEquals("P1", child(report, "bug").riskLevel());
      assertTrue(child(report, "regression").riskLevel() != null);
   }

   @Test
   public void optionalPromptIsOnlyAFifthBranchAndCannotSkipOrCompleteChildren() {
      AnalysisReport complete = linkage.analyze(LinkageFixtures.withOptionalPromptBranch());
      assertEquals(List.of("bug", "log", "sql", "regression"),
         complete.childWorkflowOrder());
      assertEquals("complete", complete.linkageStatus());
      LinkageProjection.PromptBranch prompt = complete.linkage().optionalPrompt();
      assertNotNull("the optional Prompt branch must be recorded", prompt);
      assertFalse(prompt.mandatory());
      assertEquals("bug-analysis-prompt", prompt.purpose());

      if (prompt.analysisId() != null) {
         Map<String, Object> promptDocument = parse(read(
            AnalysisReviewService.reportPath(projectRoot, prompt.analysisId())));
         Map<String, Object> typed = object(promptDocument.get("prompt"));
         assertEquals(List.of(), typed.get("productBugIds"));
      }

      AnalysisReport incomplete = linkage.analyze(LinkageFixtures.missingSqlWithPrompt());
      assertEquals("incomplete", incomplete.linkageStatus());
      assertNotNull(incomplete.linkage().optionalPrompt());
      assertEquals(LinkageProjection.CHILD_BLOCKED, child(incomplete, "sql").status());
   }

   @Test
   public void linkageRequiresOneGenuinelyFormalFailure() {
      assertThrows(IllegalArgumentException.class, () -> new LinkageInput(
         "bad-linkage", "staging", "2.1.0", "user_supplied", null,
         LinkageFixtures.bugInputs(), LinkageFixtures.logInputs(),
         LinkageFixtures.sqlInputs(), LinkageFixtures.regressionInputs(), null, List.of()));
   }

   @Test
   public void missingSqlLinkageImportsItsRegressionScopeOnlyThroughAuditT() throws Exception {
      AnalysisReport report = linkage.analyze(LinkageFixtures.missingSql());
      RegressionFixtures.MainFlow main = LinkageFixtures.installRegressionMainFlow();

      TestFlowService service = TestFlowService.at(projectRoot);
      service.linkRegression(main.flowId(), report.analysisId(), report.reportDigest(),
         "tester", "cli");
      RegressionImport imported = new RegressionScopeImporter(projectRoot).importIntoMain(
         main.flowId(), report.analysisId(), report.regressionDigest());

      assertEquals("AUDITING", imported.resultingState());
      assertFalse(imported.executedNewScope());
      assertFalse(imported.executed());
      assertNull(imported.businessTestVerdict());
      assertTrue(imported.requiresAudit());
      assertTrue(imported.requiresCaseApproval());
      assertEquals(TestFlowState.AUDITING, service.status(main.flowId()).state());
      assertTrue(Files.isRegularFile(
         main.workspace().resolve(RegressionScopeImporter.SCOPE_JSON)));

      Map<String, Object> scope = RegressionFixtures.readJson(
         main.workspace().resolve(RegressionScopeImporter.SCOPE_JSON));
      assertEquals(report.regressionAnalysisId(), scope.get("analysisId"));
      assertNull(scope.get("releaseDecision"));
      assertNull(scope.get("executionResult"));
      assertNull(scope.get("businessTestVerdict"));
   }

   @Test
   public void linkageWritesOnlyAnalysisArtifactsAndNeverMutatesTheFormalMainFlow() {
      byte[] before = AnalysisFixtures.mainFlowBytes();
      Workspace main = Workspace.open(projectRoot, AnalysisFixtures.MAIN_FLOW_ID);
      List<String> mainFilesBefore = files(main.root());
      AnalysisReport report = linkage.analyze(LinkageFixtures.completeFormalFailure());
      assertArrayEquals(before, AnalysisFixtures.mainFlowBytes());
      assertEquals("linkage must not add or remove any main-flow artifact",
         mainFilesBefore, files(main.root()));

      for (LinkageProjection.ChildReport child : report.childReports()) {
         Workspace workspace = AnalysisReviewService.workspaceFor(projectRoot,
            child.analysisId());
         List<String> files = files(workspace.root());
         for (String file : files) {
            assertTrue("unexpected analysis artifact: " + file,
               file.equals(FlowStore.FLOW_FILE) || file.equals(FlowStore.LOCK_FILE)
                  || file.startsWith("analyses/"));
         }
      }
   }

   private static LinkageProjection.ChildReport child(AnalysisReport report, String workflow) {
      for (LinkageProjection.ChildReport child : report.childReports()) {
         if (workflow.equals(child.workflow())) {
            return child;
         }
      }
      throw new AssertionError("missing child report: " + workflow);
   }

   private static List<String> files(Path root) {
      try (Stream<Path> stream = Files.walk(root)) {
         List<String> files = new ArrayList<>();
         stream.filter(Files::isRegularFile).forEach(path ->
            files.add(root.relativize(path).toString().replace('\\', '/')));
         return files;
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static void assertArrayEquals(byte[] expected, byte[] actual) {
      assertEquals(new String(expected, StandardCharsets.UTF_8),
         new String(actual, StandardCharsets.UTF_8));
   }

   private static Map<String, Object> parse(byte[] bytes) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException("expected a JSON object");
      }
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, value) -> values.put(String.valueOf(key), value));
      return values;
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> object(Object value) {
      return new LinkedHashMap<>((Map<String, Object>) value);
   }

   private static byte[] read(Path path) {
      try {
         return Files.readAllBytes(path);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }
}
