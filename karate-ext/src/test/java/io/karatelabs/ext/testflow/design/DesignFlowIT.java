package io.karatelabs.ext.testflow.design;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.StartRequest;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.clarification.ClarificationFixtures;
import io.karatelabs.ext.testflow.core.ApprovalFixtures;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalRequest;
import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.StaleApprovalException;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.export.DesignExportRequest;
import io.karatelabs.ext.testflow.export.DesignExportService;
import io.karatelabs.ext.testflow.report.ExecutionReportService;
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
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end R → Design → Audit → review-ready → T-gate progression through the real service.
 *
 * <p>The stage executor is a deterministic restricted double: it writes a clarification report
 * and a design candidate and cannot approve, revise, run commands, use the network or write a
 * formal run. It is explicitly not a live-model semantic evaluation; the live-model outcomes
 * remain NOT_RUN/EVALUATION_UNAVAILABLE.</p>
 */
public class DesignFlowIT {

   private static final String FLOW_ID = "flow-design-it";

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path projectRoot;
   private DeterministicStageExecutor executor;
   private TestFlowService service;

   @Before
   public void setUp() throws Exception {
      projectRoot = temp.newFolder("project-" + System.nanoTime()).toPath();
      Path document = projectRoot.resolve("docs/prd.md");
      Files.createDirectories(document.getParent());
      Files.writeString(document, String.join("\n",
         "# Orders",
         "",
         "## Delete",
         "",
         "Supervisors delete pending orders.",
         "",
         "THE SYSTEM SHALL allow supervisors to delete pending orders.",
         "",
         "Failure returns an error."), StandardCharsets.UTF_8);
      executor = new DeterministicStageExecutor();
      service = new TestFlowService(projectRoot, executor);
   }

   @Test
   public void approvedRequirementsReachTheCaseGateThroughDesignAuditAndExportWithoutExecution()
      throws Exception {
      Workspace workspace = startToDesignGateAfterDesign();

      assertEquals(TestFlowState.AUDITING, service.resume(FLOW_ID).state());
      assertEquals(1, executor.designExecutions());
      assertFalse("the review handoff must not publish a formal run",
         Files.exists(workspace.resolve("runs/formal")));
      assertEquals(TestFlowState.AWAITING_CASE_REVIEW, service.resume(FLOW_ID).state());

      TestFlowService.Status reviewReady = service.resume(FLOW_ID);
      assertEquals(TestFlowState.AWAITING_CASE_APPROVAL, reviewReady.state());
      assertNotNull(reviewReady.caseAuditAdmission());
      assertEquals(CaseAudit.ADMISSIBLE, reviewReady.caseAuditAdmission());
      assertNull("the review-ready handoff is not a T approval",
         service.approvals().casesApproval(FLOW_ID));

      for (String artifact : List.of(
         "reports/design/design-report.json",
         "reports/design/design-report.md",
         "reports/design/test-cases.html",
         "reports/design/test-cases.xlsx",
         "reports/design/xmind-outline.md",
         "reports/design/mindmap.xmind",
         "reports/design/mindmap.mm",
         "reports/design/mindmap.html")) {
         assertTrue(artifact, Files.isRegularFile(workspace.resolve(artifact)));
      }
      String html = Files.readString(workspace.resolve("reports/design/test-cases.html"));
      assertTrue(html, html.contains("GEN-FORMAL-001"));
      assertFalse("static HTML must not restore execution results from storage",
         html.contains("localStorage.getItem('executionResult')"));
      assertFalse(html.contains("sessionStorage"));
      String xlsx = "reports/design/test-cases.xlsx";
      assertTrue(Files.size(workspace.resolve(xlsx)) > 0);
      assertFalse("export never creates formal execution evidence",
         Files.exists(workspace.resolve("runs/formal")));

      long settled = service.status(FLOW_ID).version();
      assertThrows(ApprovalRequiredException.class, () -> service.resume(FLOW_ID));
      assertEquals(TestFlowState.AWAITING_CASE_APPROVAL, service.status(FLOW_ID).state());
      assertEquals("a settled gate is idempotent", settled,
         service.status(FLOW_ID).version());
      assertEquals(1, executor.designExecutions());
      assertFalse(Files.exists(workspace.resolve("runs/formal")));

      CaseAudit audit = readAudit(workspace);
      service.approvals().approveCases(FLOW_ID, tRequest(audit, workspace));
      assertEquals(TestFlowState.AUTHORING, service.resume(FLOW_ID).state());
      assertFalse("external T authorizes authoring, never a formal execution",
         Files.exists(workspace.resolve("runs/formal")));
      assertFalse(Files.exists(workspace.resolve("runs/execution-results.json")));
   }

   @Test
   public void failedDesignRetryKeepsPreviousEvidenceArchivedAndNeverPublishesAStaleSummary()
      throws Exception {
      Workspace workspace = startToDesignGateAfterDesign();
      assertEquals(TestFlowState.AUDITING, service.resume(FLOW_ID).state());
      assertEquals(TestFlowState.AWAITING_CASE_REVIEW, service.resume(FLOW_ID).state());
      assertEquals(TestFlowState.AWAITING_CASE_APPROVAL, service.resume(FLOW_ID).state());
      String previousHtml = Sha256Hex.of(workspace.resolve("reports/design/test-cases.html"));
      Map<String, Object> previousBinding = readObject(
         workspace.resolve("design/design-binding.json"));

      // A requirements change invalidates R and must archive the current design/report evidence
      // instead of leaving it as a current-looking summary.
      Files.writeString(workspace.resolve("requirements/ledger.md"),
         Files.readString(workspace.resolve("requirements/ledger.md"))
            .replace("主管可以删除任何待处理订单", "主管可以删除所有待处理订单")
            .replace("Supervisors", "Managers"),
         StandardCharsets.UTF_8);
      assertThrows(ApprovalRequiredException.class, () -> service.resume(FLOW_ID));
      assertEquals(TestFlowState.CLARIFYING, service.status(FLOW_ID).state());
      // The next controlled resume archives the invalidated attempt before returning to the R
      // gate; the old report set is no longer a current-looking summary.
      assertEquals(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL,
         service.resume(FLOW_ID).state());
      assertFalse(Files.exists(workspace.resolve("design/design-binding.json")));
      assertFalse("a stale current report set must not remain current",
         Files.exists(workspace.resolve("reports/design")));
      assertTrue(archived(workspace, "canonical-cases.json"));
      assertTrue(archived(workspace, "test-cases.html"));
      assertTrue(archivedAttemptHasHashes(workspace));
      assertTrue(archivedReportMatches(workspace, previousHtml));

      // Re-approve requirements, then force the design stage to fail.
      TestFlowService.Status awaiting = service.status(FLOW_ID);
      service.approvals().approveRequirements(FLOW_ID,
         new ApprovalRequest("tester", "cli", awaiting.requirementsDigest(),
            List.of(), List.of(), "re-approved after the definition change"));
      assertEquals(TestFlowState.DESIGNING, service.resume(FLOW_ID).state());

      executor.failDesign(true);
      assertThrows(IllegalStateException.class, () -> service.resume(FLOW_ID));
      assertEquals(TestFlowState.DESIGNING, service.status(FLOW_ID).state());
      assertFalse(Files.exists(workspace.resolve("design/design-binding.json")));
      assertFalse(Files.exists(workspace.resolve("design/canonical-cases.json")));
      assertFalse(Files.exists(workspace.resolve("reports/design")));
      assertFalse(Files.exists(workspace.resolve("runs/formal")));
      assertNull(flowData(workspace).get("designExport"));

      // Retry uses the same durable attempt but only a successful stage publishes new evidence.
      executor.failDesign(false);
      assertEquals(TestFlowState.AUDITING, service.resume(FLOW_ID).state());
      assertTrue(Files.isRegularFile(workspace.resolve("design/design-binding.json")));
      assertTrue(Files.isRegularFile(workspace.resolve("design/canonical-cases.json")));
      Map<String, Object> retriedBinding = readObject(
         workspace.resolve("design/design-binding.json"));
      assertNotEquals(previousBinding.get("attemptId"), retriedBinding.get("attemptId"));
      assertNotEquals(previousBinding.get("requirementsDigest"),
         retriedBinding.get("requirementsDigest"));
      assertEquals(Sha256Hex.of(workspace.resolve("design/canonical-cases.json")),
         retriedBinding.get("canonicalSha256"));
      assertFalse(Files.exists(workspace.resolve("reports/design")));
      assertFalse(Files.exists(workspace.resolve("runs/formal")));

      assertEquals(TestFlowState.AWAITING_CASE_REVIEW, service.resume(FLOW_ID).state());
      assertEquals(TestFlowState.AWAITING_CASE_APPROVAL, service.resume(FLOW_ID).state());
      assertTrue(Files.isRegularFile(workspace.resolve("reports/design/test-cases.html")));
      assertFalse(Files.exists(workspace.resolve("runs/formal")));
   }

   @Test
   public void tamperedBindingCanonicalAndAuditFailClosedInsteadOfBeingConsumed()
      throws Exception {
      // Tampered binding.
      Workspace bindingFlow = startToAuditing();
      Path bindingPath = bindingFlow.resolve("design/design-binding.json");
      Map<String, Object> binding = readObject(bindingPath);
      binding.put("canonicalSha256", "f".repeat(64));
      writeObject(bindingPath, binding);
      assertThrows(IllegalStateException.class, () -> service.resume(FLOW_ID));
      assertEquals(TestFlowState.AUDITING, service.status(FLOW_ID).state());
      assertFalse(Files.exists(bindingFlow.resolve("reports/design")));

      // A fresh project: tampered canonical bytes under an otherwise valid binding.
      setUp();
      Workspace canonicalFlow = startToAuditing();
      Path canonicalPath = canonicalFlow.resolve("design/canonical-cases.json");
      Map<String, Object> canonical = readObject(canonicalPath);
      @SuppressWarnings("unchecked")
      Map<String, Object> first = (Map<String, Object>)
         ((List<?>) canonical.get("cases")).get(0);
      first.put("title", "tampered after design");
      writeObject(canonicalPath, canonical);
      assertThrows(IllegalStateException.class, () -> service.resume(FLOW_ID));
      assertEquals(TestFlowState.AUDITING, service.status(FLOW_ID).state());
      assertFalse(Files.exists(canonicalFlow.resolve("reports/design")));

      // A fresh project: tamper the persisted audit at review-ready.
      setUp();
      Workspace auditFlow = startToAuditing();
      assertEquals(TestFlowState.AWAITING_CASE_REVIEW, service.resume(FLOW_ID).state());
      Path auditPath = auditFlow.resolve("design/case-audit.json");
      Map<String, Object> audit = readObject(auditPath);
      audit.put("admission", CaseAudit.NOT_ADMISSIBLE);
      writeObject(auditPath, audit);
      assertThrows(IllegalStateException.class, () -> service.resume(FLOW_ID));
      assertEquals(TestFlowState.AWAITING_CASE_REVIEW, service.status(FLOW_ID).state());
      assertFalse(Files.exists(auditFlow.resolve("reports/design")));
   }

   @Test
   public void staleRequirementsAtTheCaseApprovalGateFailClosedAndWriteNoCaseApproval()
      throws Exception {
      Workspace workspace = startToDesignGateAfterDesign();
      assertEquals(TestFlowState.AUDITING, service.resume(FLOW_ID).state());
      assertEquals(TestFlowState.AWAITING_CASE_REVIEW, service.resume(FLOW_ID).state());
      assertEquals(TestFlowState.AWAITING_CASE_APPROVAL, service.resume(FLOW_ID).state());

      Files.writeString(workspace.resolve("requirements/ledger.md"),
         Files.readString(workspace.resolve("requirements/ledger.md"))
            + "\n\nA changed accepted requirement.\n",
         StandardCharsets.UTF_8);

      assertThrows(ApprovalRequiredException.class, () -> service.resume(FLOW_ID));
      assertEquals(TestFlowState.CLARIFYING, service.status(FLOW_ID).state());
      assertNull(service.approvals().casesApproval(FLOW_ID));
      assertFalse(Files.exists(workspace.resolve("runs/formal")));
   }

   @Test
   public void everyPublishedFormatIsRevalidatedAfterExternalTAndRestorable() throws Exception {
      for (String file : List.of(
         "design-report.json", "design-report.md", "test-cases.html", "test-cases.xlsx",
         "xmind-outline.md", "mindmap.xmind", "mindmap.mm", "mindmap.html")) {
         for (boolean missing : List.of(false, true)) {
            setUp();
            ApprovedT approved = reachApprovedT();
            Path artifact = approved.workspace().resolve("reports/design/" + file);
            byte[] original = Files.readAllBytes(artifact);
            if (missing) {
               Files.delete(artifact);
            } else {
               byte[] tampered = original.clone();
               tampered[tampered.length / 2] ^= 0x5a;
               Files.write(artifact, tampered);
            }
            long settled = service.status(FLOW_ID).version();

            assertThrows(StaleApprovalException.class, () -> service.resume(FLOW_ID));

            assertEquals(TestFlowState.AWAITING_CASE_APPROVAL,
               service.status(FLOW_ID).state());
            assertEquals("report damage must not advance or rewrite the flow",
               settled, service.status(FLOW_ID).version());
            assertTrue("report damage alone must not invalidate current T",
               service.approvals().isCurrent(approved.caseApproval()));
            assertArrayEquals("report damage must not rewrite canonical cases",
               approved.canonical(), Files.readAllBytes(
                  approved.workspace().resolve("design/canonical-cases.json")));
            assertFalse(Files.exists(approved.workspace().resolve("runs/formal")));
            assertFalse(Files.exists(
               approved.workspace().resolve("runs/execution-results.json")));

            Files.write(artifact, original);
            assertEquals(TestFlowState.AUTHORING, service.resume(FLOW_ID).state());
            assertFalse(Files.exists(approved.workspace().resolve("runs/formal")));
         }
      }
   }

   @Test
   public void revisedPlanSurvivesDesignExportAndApprovedExecutionReportReload() throws Exception {
      Workspace workspace = startToAuditing();
      Path canonical = workspace.resolve(TestCaseDesigner.CANONICAL_PATH);
      String before = CaseRevisionService.definitionDigest(workspace);
      var document = (tools.jackson.databind.node.ObjectNode) readNode(canonical);
      var metadata = CanonicalCaseFixtures.metadataAt(document, 0);
      metadata.putArray("requirementCriteria").add("A").add("B");
      metadata.putArray("assertionPlan").add("check permission").add("check denial");
      var links = metadata.putArray("traceLinks");
      for (String point : List.of("TP-MODULE-订单管理", "TP-GEN-MAIN", "TP-GEN-NEG", "TP-GEN-BOUNDARY")) {
         boolean negative = point.equals("TP-GEN-NEG");
         links.addObject().put("requirementCriterion", negative ? "B" : "A").put("testPointId", point)
            .putArray("plannedAssertions").add(negative ? "check denial" : "check permission");
      }
      CanonicalCase replacement = new CanonicalCaseValidator().read(document).getFirst();
      var revision = new RevisionRequest.CaseRevision(replacement.caseId(), replacement.caseId(),
         replacement, "record planned assertions per test point");
      new CaseRevisionService().revise(new RevisionRequest(workspace, "tester", "cli", before,
         List.of(revision), "reviewed plan", ""));
      assertNotEquals(before, CaseRevisionService.definitionDigest(workspace));
      assertEquals(links, readNode(canonical).at("/cases/0/metadata/traceLinks"));
      assertEquals(TestFlowState.AWAITING_CASE_REVIEW, service.resume(FLOW_ID).state());
      assertEquals(TestFlowState.AWAITING_CASE_APPROVAL, service.resume(FLOW_ID).state());
      var design = readNode(workspace.resolve("reports/design/design-report.json"));
      assertEquals(links, design.at("/cases/0/traceability"));
      for (String file : List.of("design-report.md", "xmind-outline.md", "mindmap.html")) {
         assertTrue(file, Files.readString(workspace.resolve("reports/design/" + file))
            .contains("B / TP-GEN-NEG / check denial"));
      }
      String html = Files.readString(workspace.resolve("reports/design/test-cases.html"));
      assertTrue(html, html.contains("<td>B</td><td>TP-GEN-NEG</td><td>check denial</td>"));

      service.approvals().approveCases(FLOW_ID, tRequest(readAudit(workspace), workspace));
      ExecutionReportService reports = new ExecutionReportService();
      reports.export(reports.load(workspace, "reports"));
      var trace = readNode(workspace.resolve("reports/traceability/traceability.json"));
      assertEquals(1, trace.get("rows").size());
      assertEquals(links, trace.at("/rows/0/designTraceability"));
      assertTrue(trace.at("/rows/0/assertionIds").isEmpty());
      var summary = readNode(workspace.resolve("reports/test-report.json"));
      assertEquals(links, summary.at("/sections/6-traceability/links/0/designTraceability"));
      assertTrue(Files.readString(workspace.resolve("reports/traceability/traceability.html"))
         .contains("B / TP-GEN-NEG / check denial"));
      assertTrue(Files.readString(workspace.resolve("reports/traceability/traceability.csv"))
         .contains("\"\"plannedAssertions\"\":[\"\"check denial\"\""));
   }

   @Test
   public void missingArtifactCanBeReExportedWithoutRewritingCanonicalOrInvalidatingT()
      throws Exception {
      ApprovedT approved = reachApprovedT();
      Path artifact = approved.workspace().resolve("reports/design/test-cases.xlsx");
      byte[] original = Files.readAllBytes(artifact);
      Files.delete(artifact);
      assertThrows(StaleApprovalException.class, () -> service.resume(FLOW_ID));

      DesignExportService exports = new DesignExportService();
      exports.export(DesignExportRequest.all(approved.workspace(),
         service.approvals().requirementsApproval(FLOW_ID)));

      assertArrayEquals(original, Files.readAllBytes(artifact));
      assertArrayEquals(approved.canonical(), Files.readAllBytes(
         approved.workspace().resolve("design/canonical-cases.json")));
      assertTrue(service.approvals().isCurrent(approved.caseApproval()));
      assertEquals(TestFlowState.AUTHORING, service.resume(FLOW_ID).state());
      assertFalse(Files.exists(approved.workspace().resolve("runs/formal")));
   }

   @Test
   public void missingOrAlteredDesignExportMetadataBlocksAuthoringWithoutInvalidatingT()
      throws Exception {
      for (String mutation : List.of("missing", "attempt", "artifact")) {
         setUp();
         ApprovedT approved = reachApprovedT();
         Workspace workspace = approved.workspace();
         FlowStore store = new FlowStore(workspace);
         Map<String, Object> original = deepCopy(store.load().data().get("designExport"));
         Map<String, Object> data = new LinkedHashMap<>(store.load().data());
         if ("missing".equals(mutation)) {
            data.remove("designExport");
         } else {
            Map<String, Object> export = deepCopy(original);
            if ("attempt".equals(mutation)) {
               export.put("attemptId", "other-attempt");
            } else {
               @SuppressWarnings("unchecked")
               List<Map<String, Object>> artifacts =
                  (List<Map<String, Object>>) export.get("artifacts");
               artifacts.get(0).put("sha256", "0".repeat(64));
            }
            data.put("designExport", export);
         }
         store.update(flow -> flow.withData(data));

         assertThrows(StaleApprovalException.class, () -> service.resume(FLOW_ID));
         assertEquals(TestFlowState.AWAITING_CASE_APPROVAL,
            service.status(FLOW_ID).state());
         assertTrue(service.approvals().isCurrent(approved.caseApproval()));
         assertArrayEquals(approved.canonical(), Files.readAllBytes(
            workspace.resolve("design/canonical-cases.json")));
         assertFalse(Files.exists(workspace.resolve("runs/formal")));

         store.update(flow -> {
            Map<String, Object> restored = new LinkedHashMap<>(flow.data());
            restored.put("designExport", original);
            return flow.withData(restored);
         });
         assertEquals(TestFlowState.AUTHORING, service.resume(FLOW_ID).state());
      }
   }

   @Test
   public void repeatedNonAdmissibleAuditResumeIsVersionAndContentIdempotent()
      throws Exception {
      Path root = temp.newFolder("non-admissible-" + System.nanoTime()).toPath();
      DesignFixtures.installNonAdmissibleAuditing(root);
      Workspace workspace = DesignFixtures.workspace();
      TestFlowService flow = new TestFlowService(root);

      TestFlowService.Status first = flow.resume(DesignFixtures.FLOW_ID);
      assertEquals(TestFlowState.AUDITING, first.state());
      assertEquals(CaseAudit.REVISION_ADMISSIBLE, first.caseAuditAdmission());
      long version = first.version();
      Map<String, Object> audit = deepCopy(
         new FlowStore(workspace).load().data().get("designAudit"));

      TestFlowService.Status second = flow.resume(DesignFixtures.FLOW_ID);

      assertEquals(TestFlowState.AUDITING, second.state());
      assertEquals("a repeated non-admissible resume must not bump the version",
         version, second.version());
      assertEquals(audit, deepCopy(
         new FlowStore(workspace).load().data().get("designAudit")));
   }

   @Test
   public void flowLevelLaterFormatExportFailureStaysAtReviewWithNoReferencesOrRun()
      throws Exception {
      Workspace workspace = startToDesignGateAfterDesign();
      assertEquals(TestFlowState.AUDITING, service.resume(FLOW_ID).state());
      assertEquals(TestFlowState.AWAITING_CASE_REVIEW, service.resume(FLOW_ID).state());
      Path directory = workspace.resolve("reports/design");
      Files.createDirectories(directory);
      Files.createDirectory(directory.resolve("mindmap.html"));

      assertThrows(IllegalStateException.class, () -> service.resume(FLOW_ID));

      assertEquals(TestFlowState.AWAITING_CASE_REVIEW, service.status(FLOW_ID).state());
      assertNull("a failed export must not publish a current reference",
         new FlowStore(workspace).load().data().get("designExport"));
      assertFalse(Files.exists(directory.resolve("design-report.json")));
      assertFalse(Files.exists(directory.resolve("test-cases.xlsx")));
      assertFalse(Files.exists(workspace.resolve("runs/formal")));

      Files.delete(directory.resolve("mindmap.html"));
      assertEquals(TestFlowState.AWAITING_CASE_APPROVAL, service.resume(FLOW_ID).state());
      assertTrue(Files.isRegularFile(directory.resolve("mindmap.html")));
      assertFalse(Files.exists(workspace.resolve("runs/formal")));
   }

   @Test
   public void invalidationSurfacesArchiveFailureWhileRemainingFailClosed() throws Exception {
      Workspace workspace = startToDesignGateAfterDesign();
      assertEquals(TestFlowState.AUDITING, service.resume(FLOW_ID).state());
      assertEquals(TestFlowState.AWAITING_CASE_REVIEW, service.resume(FLOW_ID).state());
      Files.writeString(workspace.resolve("requirements/ledger.md"),
         Files.readString(workspace.resolve("requirements/ledger.md"))
            + "\n\nA changed accepted requirement.\n",
         StandardCharsets.UTF_8);

      DesignAttemptArchive.TEST_MOVE_OBSERVER = (index, source, target) -> {
         throw new IllegalStateException("forced archive failure");
      };
      try {
         assertThrows(IllegalStateException.class, () -> service.resume(FLOW_ID));
      } finally {
         DesignAttemptArchive.TEST_MOVE_OBSERVER = null;
      }

      assertEquals(TestFlowState.CLARIFYING, service.status(FLOW_ID).state());
      assertNull("R must already be invalidated even when cleanup fails",
         service.approvals().requirementsApproval(FLOW_ID));
      assertFalse(Files.exists(workspace.resolve("runs/formal")));

      // Retrying the controlled transition archives the restored current attempt without
      // duplicate history and proceeds to the R gate.
      assertEquals(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL,
         service.resume(FLOW_ID).state());
      assertFalse(Files.exists(workspace.resolve("design/design-binding.json")));
      assertFalse(Files.exists(workspace.resolve("reports/design")));
      try (var stream = Files.list(workspace.resolve("design/attempts"))) {
         assertEquals(1, stream.count());
      }
   }

   @Test
   public void exactReportSetRowsAreEnforcedAtTHandoffAndRecoverable() throws Exception {
      for (String mutation : List.of("missing-row-file", "missing-row", "extra-ref",
         "duplicate-ref", "unexpected-format")) {
         setUp();
         ApprovedT approved = reachApprovedT();
         Workspace workspace = approved.workspace();
         FlowStore store = new FlowStore(workspace);
         Map<String, Object> original = deepCopy(store.load().data().get("designExport"));
         Map<String, Object> data = new LinkedHashMap<>(store.load().data());
         Map<String, Object> export = deepCopy(original);
         @SuppressWarnings("unchecked")
         List<Map<String, Object>> rows = (List<Map<String, Object>>) export.get("artifacts");
         assertEquals(8, rows.size());
         Path reportDirectory = workspace.resolve("reports/design");
         switch (mutation) {
            case "missing-row-file" -> {
               Map<String, Object> removed = rows.remove(3);
               Files.delete(reportDirectory.resolve(
                  Path.of(String.valueOf(removed.get("path"))).getFileName().toString()));
            }
            case "missing-row" -> rows.remove(3);
            case "extra-ref" -> {
               Path extra = reportDirectory.resolve("evil.txt");
               byte[] bytes = "evil".getBytes(StandardCharsets.UTF_8);
               Files.write(extra, bytes);
               rows.add(Map.of("path", "reports/design/evil.txt",
                  "sha256", io.karatelabs.ext.common.Sha256.a(bytes),
                  "size", bytes.length));
            }
            case "duplicate-ref" -> rows.add(deepCopy(rows.get(0)));
            case "unexpected-format" -> {
               Path extra = reportDirectory.resolve("extra.json");
               byte[] bytes = "{}".getBytes(StandardCharsets.UTF_8);
               Files.write(extra, bytes);
               rows.add(Map.of("path", "reports/design/extra.json",
                  "sha256", io.karatelabs.ext.common.Sha256.a(bytes),
                  "size", bytes.length));
            }
            default -> throw new IllegalStateException(mutation);
         }
         data.put("designExport", export);
         store.update(flow -> flow.withData(data));
         long settled = service.status(FLOW_ID).version();

         assertThrows(mutation, StaleApprovalException.class,
            () -> service.resume(FLOW_ID));

         assertEquals(TestFlowState.AWAITING_CASE_APPROVAL,
            service.status(FLOW_ID).state());
         assertEquals("state/version must not move on report-set damage",
            settled, service.status(FLOW_ID).version());
         assertTrue(service.approvals().isCurrent(approved.caseApproval()));
         assertArrayEquals(approved.canonical(), Files.readAllBytes(
            workspace.resolve("design/canonical-cases.json")));
         assertFalse(Files.exists(workspace.resolve("runs/formal")));

         deleteRecursively(reportDirectory);
         new DesignExportService().export(DesignExportRequest.all(workspace,
            service.approvals().requirementsApproval(FLOW_ID)));
         store.update(flow -> {
            Map<String, Object> restored = new LinkedHashMap<>(flow.data());
            restored.put("designExport", original);
            return flow.withData(restored);
         });
         assertEquals(TestFlowState.AUTHORING, service.resume(FLOW_ID).state());
      }
   }

   @Test
   public void auditAdmissionPrefersTheNewCurrentAuditOverTheInvalidationMarker()
      throws Exception {
      Workspace workspace = startToDesignGateAfterDesign();
      assertEquals(TestFlowState.AUDITING, service.resume(FLOW_ID).state());
      assertEquals(TestFlowState.AWAITING_CASE_REVIEW, service.resume(FLOW_ID).state());
      assertEquals(CaseAudit.ADMISSIBLE, service.status(FLOW_ID).caseAuditAdmission());

      Files.writeString(workspace.resolve("requirements/ledger.md"),
         Files.readString(workspace.resolve("requirements/ledger.md"))
            .replace("主管可以删除任何待处理订单", "主管可以删除所有待处理订单"),
         StandardCharsets.UTF_8);
      assertEquals(TestFlowState.CLARIFYING, service.status(FLOW_ID).state());
      assertEquals("with no current audit the invalidation marker is the fallback",
         CaseAudit.ADMISSIBLE, service.status(FLOW_ID).caseAuditAdmission());
      assertFalse("the invalidation archive must leave no current audit",
         Files.exists(workspace.resolve("design/case-audit.json")));

      assertEquals(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL,
         service.resume(FLOW_ID).state());
      TestFlowService.Status awaiting = service.status(FLOW_ID);
      service.approvals().approveRequirements(FLOW_ID,
         new ApprovalRequest("tester", "cli", awaiting.requirementsDigest(),
            List.of(), List.of(), "re-approved after invalidation"));
      assertEquals(TestFlowState.DESIGNING, service.resume(FLOW_ID).state());

      executor.nonAdmissibleDesign(true);
      assertEquals(TestFlowState.AUDITING, service.resume(FLOW_ID).state());
      TestFlowService.Status audited = service.resume(FLOW_ID);

      assertEquals(TestFlowState.AUDITING, audited.state());
      assertEquals(CaseAudit.REVISION_ADMISSIBLE, audited.caseAuditAdmission());
      assertFalse("a new audit must clear the stale invalidation marker",
         new FlowStore(workspace).load().data().containsKey("designAuditInvalidated"));
   }

   private void deleteRecursively(Path directory) throws IOException {
      if (!Files.exists(directory)) {
         return;
      }
      try (var stream = Files.walk(directory)) {
         for (Path path : stream.sorted(java.util.Comparator.reverseOrder()).toList()) {
            Files.deleteIfExists(path);
         }
      }
   }

   private ApprovedT reachApprovedT() throws Exception {
      Workspace workspace = startToDesignGateAfterDesign();
      assertEquals(TestFlowState.AUDITING, service.resume(FLOW_ID).state());
      assertEquals(TestFlowState.AWAITING_CASE_REVIEW, service.resume(FLOW_ID).state());
      assertEquals(TestFlowState.AWAITING_CASE_APPROVAL, service.resume(FLOW_ID).state());
      CaseAudit audit = readAudit(workspace);
      ApprovalRecord approval = service.approvals().approveCases(FLOW_ID,
         tRequest(audit, workspace));
      assertTrue(service.approvals().isCurrent(approval));
      return new ApprovedT(workspace, approval,
         Files.readAllBytes(workspace.resolve("design/canonical-cases.json")));
   }

   private static Map<String, Object> deepCopy(Object value) {
      @SuppressWarnings("unchecked")
      Map<String, Object> copy = (Map<String, Object>) Json.parseStrict(
         Json.of(value).toStringPretty());
      return copy;
   }

   private record ApprovedT(Workspace workspace, ApprovalRecord caseApproval,
                            byte[] canonical) {
   }

   private Workspace startToAuditing() throws Exception {
      startToDesignGateAfterDesign();
      Workspace workspace = Workspace.open(projectRoot, FLOW_ID);
      assertEquals(TestFlowState.AUDITING, service.resume(FLOW_ID).state());
      assertTrue(Files.isRegularFile(workspace.resolve("design/design-binding.json")));
      return workspace;
   }

   private Workspace startToDesignGateAfterDesign() throws Exception {
      TestFlowService.Status started = service.start(
         new StartRequest(FLOW_ID, List.of(Path.of("docs/prd.md")), List.of(), null));
      assertEquals(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL, started.state());
      assertEquals(1, executor.clarifyExecutions());

      ApprovalRecord approval = service.approvals().approveRequirements(FLOW_ID,
         new ApprovalRequest("tester", "cli", started.requirementsDigest(),
            List.of(), List.of(), "accepted the current definition"));
      assertTrue(service.approvals().isCurrent(approval));
      assertEquals(TestFlowState.DESIGNING, service.resume(FLOW_ID).state());
      assertEquals(0, executor.designExecutions());
      return Workspace.open(projectRoot, FLOW_ID);
   }

   private CaseApprovalRequest tRequest(CaseAudit audit, Workspace workspace) {
      List<String> selected = new ArrayList<>();
      List<String> candidates = new ArrayList<>();
      for (CanonicalCase value : new CanonicalCaseValidator().read(readNode(
         workspace.resolve("design/canonical-cases.json")))) {
         if (value.formal()) {
            selected.add(value.caseId());
         } else {
            candidates.add(value.caseId());
         }
      }
      CaseApprovalRequest.ExecutionPolicy policy = ApprovalFixtures.validPolicy();
      String digest;
      try {
         digest = service.approvals().currentCasesDigest(FLOW_ID, selected, policy);
      } catch (ApprovalRequiredException e) {
         throw new IllegalStateException(e);
      }
      return new CaseApprovalRequest("tester", "cli", digest,
         audit.nonBlockingFindingIds(), candidates, selected, policy,
         "explicit T approval of the actual candidate gaps and execution policy");
   }

   private CaseAudit readAudit(Workspace workspace) {
      return CaseAudit.from(readObject(workspace.resolve("design/case-audit.json")));
   }

   private Map<String, Object> flowData(Workspace workspace) {
      return new FlowStore(workspace).load().data();
   }

   private boolean archived(Workspace workspace, String fileName) throws IOException {
      Path attempts = workspace.resolve("design/attempts");
      Path reports = workspace.resolve("reports/history");
      if (Files.isDirectory(attempts)) {
         try (var stream = Files.walk(attempts)) {
            if (stream.anyMatch(path -> path.getFileName().toString().equals(fileName))) {
               return true;
            }
         }
      }
      if (Files.isDirectory(reports)) {
         try (var stream = Files.walk(reports)) {
            return stream.anyMatch(path -> path.getFileName().toString().equals(fileName));
         }
      }
      return false;
   }

   private boolean archivedAttemptHasHashes(Workspace workspace) throws IOException {
      Path attempts = workspace.resolve("design/attempts");
      if (!Files.isDirectory(attempts)) {
         return false;
      }
      try (var stream = Files.walk(attempts)) {
         for (Path path : stream.filter(Files::isRegularFile).toList()) {
            if (!path.getFileName().toString().equals("attempt.json")) {
               continue;
            }
            Map<String, Object> value = readObject(path);
            if (value.get("canonicalSha256") instanceof String sha
               && sha.matches("[0-9a-f]{64}")) {
               return true;
            }
         }
      }
      return false;
   }

   private boolean archivedReportMatches(Workspace workspace, String expectedHtmlSha)
      throws IOException {
      for (Path root : List.of(workspace.resolve("reports/history"),
         workspace.resolve("design/attempts"))) {
         if (!Files.isDirectory(root)) {
            continue;
         }
         try (var stream = Files.walk(root)) {
            for (Path path : stream.filter(Files::isRegularFile).toList()) {
               if (path.getFileName().toString().equals("test-cases.html")) {
                  return expectedHtmlSha.equals(Sha256Hex.of(path));
               }
            }
         }
      }
      return false;
   }

   private static tools.jackson.databind.JsonNode readNode(Path path) {
      try {
         return tools.jackson.databind.json.JsonMapper.builder().build()
            .readTree(Files.readAllBytes(path));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static Map<String, Object> readObject(Path path) {
      try {
         //noinspection unchecked
         return new LinkedHashMap<>((Map<String, Object>) Json.parseStrict(
            Files.readString(path, StandardCharsets.UTF_8)));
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

   private static final class Sha256Hex {
      private Sha256Hex() {
      }

      static String of(Path file) {
         try {
            return io.karatelabs.ext.common.Sha256.a(Files.readAllBytes(file));
         } catch (IOException e) {
            throw new UncheckedIOException(e);
         }
      }
   }

   /**
    * Deterministic, restricted stage double. It writes the two declared stage outputs and does
    * nothing else; it is not a model, network client, approval or execution engine.
    */
   private static final class DeterministicStageExecutor implements TestFlowStageExecutor {
      private final AtomicInteger clarify = new AtomicInteger();
      private final AtomicInteger design = new AtomicInteger();
      private volatile boolean failDesign;
      private volatile boolean nonAdmissibleDesign;

      int clarifyExecutions() {
         return clarify.get();
      }

      int designExecutions() {
         return design.get();
      }

      void failDesign(boolean fail) {
         this.failDesign = fail;
      }

      void nonAdmissibleDesign(boolean nonAdmissible) {
         this.nonAdmissibleDesign = nonAdmissible;
      }

      @Override
      public StageResult execute(StageContext context) {
         try {
            if ("design".equals(context.policy().stage())) {
               design.incrementAndGet();
               if (failDesign) {
                  return new StageResult(context.flowId(), context.stageRunId(),
                     StageResult.Status.FAILED, null, null, "deterministic design failure",
                     List.of(), null, context.stageOutputDir(), List.of(), List.of());
               }
               byte[] candidate = DesignFixtures.candidateJson("L2", List.of(
                  DesignFixtures.formalCase("GEN-FORMAL-001", "订单管理", "functional",
                     "TP-MODULE-订单管理", "TP-GEN-MAIN", "TP-GEN-NEG", "TP-GEN-BOUNDARY",
                     nonAdmissibleDesign ? "TP-UNKNOWN" : "TP-GEN-MAIN"),
                  DesignFixtures.candidateCase("GEN-CAND-001", "订单管理",
                     "等待产品确认金额阈值与提示文案", "TP-GEN-MAIN")))
                  .getBytes(StandardCharsets.UTF_8);
               Path output = context.stageOutputDir().resolve("design-candidate.json");
               Files.createDirectories(output.getParent());
               Files.write(output, candidate);
               return new StageResult(context.flowId(), context.stageRunId(),
                  StageResult.Status.COMPLETED, "design", "deterministic", null,
                  List.of(new ArtifactRef("design-candidate.json",
                     io.karatelabs.ext.common.Sha256.a(candidate), candidate.length)),
                  null, context.stageOutputDir(), List.of(), List.of());
            }
            clarify.incrementAndGet();
            Map<String, Object> report = ClarificationFixtures.confirmedP0();
            @SuppressWarnings("unchecked")
            Map<String, Object> confirmed = (Map<String, Object>)
               ((List<?>) report.get("confirmed_items")).get(0);
            confirmed.put("source", "docs/prd.md#L7");
            byte[] bytes = (Json.of(report).toStringPretty() + "\n")
               .getBytes(StandardCharsets.UTF_8);
            Path output = context.stageOutputDir().resolve("clarification-report.json");
            Files.createDirectories(output.getParent());
            Files.write(output, bytes);
            return new StageResult(context.flowId(), context.stageRunId(),
               StageResult.Status.COMPLETED, "clarification", "deterministic", null,
               List.of(new ArtifactRef("clarification-report.json",
                  io.karatelabs.ext.common.Sha256.a(bytes), bytes.length)),
               null, context.stageOutputDir(), List.of(), List.of());
         } catch (IOException e) {
            throw new UncheckedIOException(e);
         }
      }
   }
}
