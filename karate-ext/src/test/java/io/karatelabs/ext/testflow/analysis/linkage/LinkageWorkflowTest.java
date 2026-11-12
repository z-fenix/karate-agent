package io.karatelabs.ext.testflow.analysis.linkage;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.jsonschema.validation.CompiledSchema;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.analysis.AnalysisFixtures;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisReviewService;
import io.karatelabs.ext.testflow.analysis.AnalysisReviewStaleException;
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
   public void preparedLinkageRetainsTheExactTightenedPolicy() {
      var original = LinkageFixtures.completeFormalFailure("tightened-linkage").toRequest();
      var limits = new io.karatelabs.ext.testflow.core.ArtifactLimits(900, 1000000, 1000000,
         1000000, 90, 1000000, 100);
      var request = new io.karatelabs.ext.testflow.analysis.AnalysisRequest(original.flowId(),
         original.workflowKind(), original.inputs(), original.triggerOrigin(), original.formalFailureRef(), limits);
      assertEquals(limits, LinkageWorkflow.prepare(projectRoot, request).request().limits());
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
   public void partialLinkageRiskUsesOnlyAvailableChildren() {
      var report = linkage.analyze(LinkageFixtures.missingRegression("partial-risk"));
      var unavailable = child(report, "regression");
      assertEquals(LinkageProjection.CHILD_BLOCKED, unavailable.status());
      assertNull(unavailable.riskLevel());
      assertNull(unavailable.analysisId());
      assertEquals(List.of("regression"), report.linkage().missingChildren());
      // The omitted regression input would have supplied historical P0. It is not available.
      assertEquals("P1", child(report, "bug").riskLevel());
      assertEquals("P1", child(report, "log").riskLevel());
      assertEquals("P1", child(report, "sql").riskLevel());
      var risk = report.linkage().consistencyFindings().stream()
         .filter(finding -> "risk.incomplete".equals(finding.code())).findFirst().orElseThrow();
      assertEquals(List.of("P1"), risk.riskLevels());
      assertFalse(risk.riskLevels().contains("P0"));
      assertEquals(3, risk.evidenceRefs().size());
      assertFalse(risk.evidenceRefs().toString().contains("child-regression"));
      assertEquals("incomplete", report.linkageStatus());
   }

   @Test
   public void optionalPromptIsOnlyAFifthBranchAndCannotSkipOrCompleteChildren() {
      AnalysisReport complete = linkage.analyze(LinkageFixtures
         .withOptionalPromptBranch("linkage-prompt-complete"));
      assertEquals(List.of("bug", "log", "sql", "regression"),
         complete.childWorkflowOrder());
      assertEquals("complete", complete.linkageStatus());
      LinkageProjection.PromptBranch prompt = complete.linkage().optionalPrompt();
      assertNotNull("the optional Prompt branch must be recorded", prompt);
      assertFalse(prompt.mandatory());
      assertEquals("bug-analysis-prompt", prompt.purpose());
      assertNotNull("the Prompt fifth branch must really execute its standalone plan",
         prompt.analysisId());
      assertNotNull(prompt.reportDigest());
      assertEquals("NOT_RUN", prompt.status());

      Map<String, Object> promptDocument = parse(read(
         AnalysisReviewService.reportPath(projectRoot, prompt.analysisId())));
      Map<String, Object> typed = object(promptDocument.get("prompt"));
      assertEquals("NOT_RUN", typed.get("status"));
      assertEquals(List.of(), typed.get("productBugIds"));
      assertNull(promptDocument.get("businessTestVerdict"));
      List<String> promptFiles = files(AnalysisReviewService.workspaceFor(projectRoot,
         prompt.analysisId()).root());
      for (String file : promptFiles) {
         assertTrue("the prompt child writes only analysis artifacts: " + file,
            file.equals(FlowStore.FLOW_FILE) || file.equals(FlowStore.LOCK_FILE)
               || file.startsWith("analyses/"));
      }

      AnalysisReport incomplete = linkage.analyze(LinkageFixtures
         .missingSqlWithPrompt("linkage-prompt-incomplete"));
      assertEquals("incomplete", incomplete.linkageStatus());
      assertNotNull(incomplete.linkage().optionalPrompt());
      assertNotNull(incomplete.linkage().optionalPrompt().analysisId());
      assertEquals("NOT_RUN", incomplete.linkage().optionalPrompt().status());
      assertEquals(LinkageProjection.CHILD_BLOCKED, child(incomplete, "sql").status());
      assertEquals("incomplete", incomplete.linkageStatus());
   }

   @Test
   public void promptPurposeMismatchIsRejectedAndNeverMandatory() {
      AnalysisReport report = linkage.analyze(LinkageFixtures.withForeignPromptBranch());
      LinkageProjection.PromptBranch prompt = report.linkage().optionalPrompt();
      assertNotNull(prompt);
      assertEquals("REJECTED", prompt.status());
      assertNull(prompt.analysisId());
      assertFalse(prompt.mandatory());
      assertEquals("bug-analysis-prompt", prompt.purpose());
      assertEquals("complete", report.linkageStatus());
   }

   @Test
   public void linkageRequiresOneGenuinelyFormalFailure() {
      assertThrows(IllegalArgumentException.class, () -> new LinkageInput(
         "bad-linkage", "staging", "2.1.0", "user_supplied", null,
         LinkageFixtures.bugInputs(), LinkageFixtures.logInputs(),
         LinkageFixtures.sqlInputs(), LinkageFixtures.regressionInputs(), null));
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
   public void tamperedChildRegressionReportBlocksLinkageImportAndWritesNothing()
      throws Exception {
      AnalysisReport report = linkage.analyze(
         LinkageFixtures.completeFormalFailure("linkage-tamper-child"));
      RegressionFixtures.MainFlow main = LinkageFixtures.installRegressionMainFlow();
      TestFlowService service = TestFlowService.at(projectRoot);
      service.linkRegression(main.flowId(), report.analysisId(), report.reportDigest(),
         "tester", "cli");

      Path childReport = AnalysisReviewService.reportPath(projectRoot,
         report.regressionAnalysisId());
      byte[] original = read(childReport);
      write(childReport, (new String(original, StandardCharsets.UTF_8) + "\n")
         .getBytes(StandardCharsets.UTF_8));

      byte[] flowBefore = read(main.workspace().resolve(FlowStore.FLOW_FILE));
      byte[] canonicalBefore = read(
         main.workspace().resolve("design/canonical-cases.json"));
      assertThrows(AnalysisReviewStaleException.class,
         () -> new RegressionScopeImporter(projectRoot).importIntoMain(main.flowId(),
            report.analysisId(), report.regressionDigest()));
      assertEquals("a failed import must not write flow state", Sha256.a(flowBefore),
         Sha256.a(read(main.workspace().resolve(FlowStore.FLOW_FILE))));
      assertEquals("a failed import must not write canonical cases", Sha256.a(canonicalBefore),
         Sha256.a(read(main.workspace().resolve("design/canonical-cases.json"))));
      assertFalse(Files.exists(
         main.workspace().resolve(RegressionScopeImporter.SCOPE_JSON)));
      assertFalse(Files.exists(
         main.workspace().resolve(RegressionScopeImporter.PENDING_JSON)));
      Files.write(childReport, original);
   }

   @Test
   public void tamperedLinkageIndexDigestAndChildPointerFailClosed() throws Exception {
      AnalysisReport tamperedIndex = linkage.analyze(
         LinkageFixtures.completeFormalFailure("linkage-tamper-index"));
      RegressionFixtures.MainFlow main = LinkageFixtures.installRegressionMainFlow();
      TestFlowService service = TestFlowService.at(projectRoot);

      Path indexPath = AnalysisReviewService.reportPath(projectRoot,
         tamperedIndex.analysisId());
      Map<String, Object> document = readJson(indexPath);
      Map<String, Object> linkageMap = object(document.get("linkage"));
      linkageMap.put("regressionDigest", ZERO);
      document.put("linkage", linkageMap);
      byte[] rewritten = pretty(document);
      write(indexPath, rewritten);
      String rewrittenDigest = Sha256.a(rewritten);
      commitAnalysisPointer(tamperedIndex.analysisId(), rewrittenDigest);

      assertThrows(AnalysisReviewStaleException.class,
         () -> service.linkRegression(main.flowId(), tamperedIndex.analysisId(),
            rewrittenDigest, "tester", "cli"));
      assertNull(main.data().get(RegressionScopeImporter.ASSOCIATION_KEY));
      assertFalse(Files.exists(main.workspace().resolve(
         RegressionScopeImporter.SCOPE_JSON)));

      AnalysisReport missingPointer = linkage.analyze(
         LinkageFixtures.completeFormalFailure("linkage-tamper-pointer"));
      Workspace child = AnalysisReviewService.workspaceFor(projectRoot,
         missingPointer.regressionAnalysisId());
      new FlowStore(child).update(current -> {
         Map<String, Object> data = new LinkedHashMap<>(current.data());
         data.remove("analysis");
         return current.withData(data);
      });
      assertThrows(AnalysisReviewStaleException.class,
         () -> service.linkRegression(main.flowId(), missingPointer.analysisId(),
            missingPointer.reportDigest(), "tester", "cli"));
      assertNull(main.data().get(RegressionScopeImporter.ASSOCIATION_KEY));
   }

   @Test
   public void gateBlockedAndIncompleteChildrenAreRecordedTruthfully() throws Exception {
      AnalysisReport invalidSql = linkage.analyze(LinkageFixtures.invalidSql());
      assertEquals("incomplete", invalidSql.linkageStatus());
      assertEquals(LinkageProjection.CHILD_BLOCKED, child(invalidSql, "sql").status());
      assertEquals(List.of("sql"), invalidSql.linkage().missingChildren());
      assertTrue(invalidSql.linkage().consistencyFindings().stream()
         .anyMatch(finding -> "child.missing".equals(finding.code())
            && finding.detail().contains("sql")));
      for (String workflow : List.of("bug", "log", "regression")) {
         assertEquals(LinkageProjection.CHILD_COMPLETE,
            child(invalidSql, workflow).status());
      }

      AnalysisReport missingRegression = linkage.analyze(
         LinkageFixtures.missingRegression("linkage-no-regression-child"));
      assertEquals("incomplete", missingRegression.linkageStatus());
      assertEquals(LinkageProjection.CHILD_BLOCKED,
         child(missingRegression, "regression").status());
      assertTrue(missingRegression.linkage().missingChildren().contains("regression"));
      assertNull(missingRegression.regressionAnalysisId());
      assertNull(missingRegression.regressionDigest());

      AnalysisReport vagueRegression = linkage.analyze(
         LinkageFixtures.vagueRegression("linkage-vague-regression-child"));
      assertEquals("incomplete", vagueRegression.linkageStatus());
      assertEquals(LinkageProjection.CHILD_INCOMPLETE,
         child(vagueRegression, "regression").status());
      assertTrue(vagueRegression.linkage().missingChildren().contains("regression"));
      assertNotNull(vagueRegression.regressionAnalysisId());

      RegressionFixtures.MainFlow main = LinkageFixtures.installRegressionMainFlow();
      RegressionScopeImporter importer = new RegressionScopeImporter(projectRoot);
      assertThrows(IllegalStateException.class, () -> importer.importIntoMain(
         main.flowId(), missingRegression.analysisId(), missingRegression.reportDigest()));
      assertThrows(IllegalStateException.class, () -> importer.importIntoMain(
         main.flowId(), vagueRegression.analysisId(), vagueRegression.regressionDigest()));
      assertFalse(Files.exists(
         main.workspace().resolve(RegressionScopeImporter.SCOPE_JSON)));

      TestFlowService.at(projectRoot).linkRegression(main.flowId(),
         invalidSql.analysisId(), invalidSql.reportDigest(), "tester", "cli");
      RegressionImport imported = importer.importIntoMain(main.flowId(),
         invalidSql.analysisId(), invalidSql.regressionDigest());
      assertEquals("AUDITING", imported.resultingState());
      assertFalse(imported.executedNewScope());
      assertTrue(imported.requiresAudit());
   }

   @Test
   public void linkageMarkdownCarriesUncheckedHumanReviewChecklist() {
      AnalysisReport report = linkage.analyze(
         LinkageFixtures.completeFormalFailure("linkage-markdown-checklist"));
      Path markdown = AnalysisReviewService.reportPath(projectRoot, report.analysisId())
         .getParent().resolve("report.md");
      String text = new String(read(markdown), StandardCharsets.UTF_8);
      assertTrue(text, text.contains("## 人工复核清单"));
      assertTrue(text, text.contains("- [ ]"));
   }

   @Test
   public void shippedSchemaForbidsLinkageProjectionForNonLinkageWorkflows() throws Exception {
      AnalysisReport standalone = RegressionFixtures.regression().analyze(
         RegressionFixtures.repeatCallbackWithHistoricalP0("schema-standalone-regression"));
      AnalysisReport linkageReport = linkage.analyze(
         LinkageFixtures.completeFormalFailure("schema-linkage"));
      Object schema = Json.parseStrict(new String(
         getClass().getClassLoader().getResourceAsStream(
            "META-INF/karate/test-flow/analysis-report.schema.json").readAllBytes(),
         StandardCharsets.UTF_8));
      CompiledSchema compiled = CompiledSchema.compile(schema);

      Map<String, Object> withProjection = new LinkedHashMap<>(
         AnalysisFixtures.reportDocument(standalone.analysisId()));
      withProjection.put("linkage", linkageReport.linkageDocument());
      withProjection.put("linkageStatus", "complete");
      assertFalse("schema-only consumers must reject linkage on a regression report",
         compiled.validate(withProjection).valid);

      Map<String, Object> withStatus = new LinkedHashMap<>(
         AnalysisFixtures.reportDocument(standalone.analysisId()));
      withStatus.put("linkageStatus", "incomplete");
      assertFalse("schema-only consumers must reject linkageStatus on a regression report",
         compiled.validate(withStatus).valid);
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

   private static final String ZERO =
      "0000000000000000000000000000000000000000000000000000000000000000";

   private static Map<String, Object> readJson(Path path) {
      return parse(read(path));
   }

   private static byte[] pretty(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private static void write(Path path, byte[] bytes) {
      try {
         Files.write(path, bytes);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static void commitAnalysisPointer(String analysisId, String reportDigest) {
      Workspace workspace = AnalysisReviewService.workspaceFor(
         LinkageFixtures.projectRoot(), analysisId);
      new FlowStore(workspace).update(current -> {
         Map<String, Object> data = new LinkedHashMap<>(current.data());
         Map<String, Object> pointer = new LinkedHashMap<>(
            (Map<String, Object>) data.get("analysis"));
         pointer.put("reportDigest", reportDigest);
         data.put("analysis", pointer);
         return current.withData(data);
      });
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
