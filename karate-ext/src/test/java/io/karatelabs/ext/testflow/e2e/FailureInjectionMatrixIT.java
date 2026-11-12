package io.karatelabs.ext.testflow.e2e;

import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.execution.*;
import io.karatelabs.ext.testflow.report.ExecutionReportService;
import java.nio.file.Files;
import java.util.List;
import org.junit.Before;
import org.junit.Test;
import org.junit.Assume;

import static org.junit.Assert.*;

/** Faults change the owned SUT/source/proof, never approvals or installed execution records. */
public class FailureInjectionMatrixIT {
   @Before public void optIn() {
      Assume.assumeTrue(Boolean.parseBoolean(System.getProperty("TEST_FLOW_E2E", System.getenv("TEST_FLOW_E2E"))));
   }

   @Test public void authoringProductRedNeedsOneIndependentFormalConfirmation() throws Exception {
      try (FlowProbe flow = AcceptanceSupport.approvedApi("authoring-product", "API-RED")) {
         AcceptanceSupport.advance(flow, TestFlowState.VALIDATING_AUTHORING);
         AcceptanceSupport.advance(flow, TestFlowState.STATIC_VERIFYING);
         assertEquals("validated-product-red", AcceptanceSupport.manifest(flow).technicalValidation());
         assertNoBug(flow);
         assertFalse(Files.exists(flow.workspace().resolve("runs/execution-results.json")));
         finishProduct(flow, "validated-product-red", "5", "4");
      }
   }

   @Test public void formalProductFailureDoesNotRewriteVerifiedImplementation() throws Exception {
      try (FlowProbe flow = AcceptanceSupport.approvedApi("formal-product", "API-BOUNDARY")) {
         AcceptanceSupport.advance(flow, TestFlowState.STATIC_VERIFYING);
         assertEquals("verified-green", AcceptanceSupport.manifest(flow).technicalValidation());
         flow.sut.boundaryTotal(1);
         finishProduct(flow, "verified-green", "0", "1");
      }
   }

   @Test public void authoringSourceDriftIsRefusedBeforeAnyChangedSourceExecution() throws Exception {
      sourceDrift("authoring-source-drift", TestFlowState.VALIDATING_AUTHORING);
   }

   @Test public void preformalSourceDriftIsNotAnExecutedProductBug() throws Exception {
      sourceDrift("formal-source-drift", TestFlowState.EXECUTING);
   }

   private void sourceDrift(String row, TestFlowState phase) throws Exception {
      try (FlowProbe flow = AcceptanceSupport.approvedApi(row, "API-BOUNDARY")) {
         AcceptanceSupport.advance(flow, phase);
         var manifest = AcceptanceSupport.manifest(flow);
         int requests = flow.sut.requests().size();
         var source = flow.workspace().resolve(manifest.scriptRef());
         Files.writeString(source, Files.readString(source).replace("response.total == 0", "response.total == 1"));
         assertNotEquals(manifest.sourceDigest(), io.karatelabs.ext.common.Sha256.a(Files.readAllBytes(source)));
         // Production resume owns refusal/accounting. A refusal is not a fictional failed run.
         flow.resumeToCompletionWithoutFurtherHumanAction();
         assertEquals(requests, flow.sut.requests().size());
         assertEquals(TestFlowState.BLOCKED, flow.state());
         var failure = new FlowStore(flow.workspace()).load().data().get("postApprovalFailure");
         assertTrue(String.valueOf(failure), String.valueOf(failure).contains("source") && String.valueOf(failure).contains("changed"));
         assertNoBug(flow);
         var batch = AcceptanceSupport.optionalBatch(flow);
         assertTrue("changed source must never enter formal execution", batch == null || batch.executed() == 0);
         var reports = new ExecutionReportService();
         var report = reports.build(reports.load(flow.workspace(), null));
         assertNotEquals("PASS", report.testVerdict());
         assertEquals(0, report.executedUniqueCaseCount());
         assertEquals(0, report.failedCount());
         AcceptanceSupport.summary(flow, row, "source-drift-refusal", List.of("exact saved source changed; no diagnosis or Bug fabricated"));
      }
   }

   @Test public void authoringEnvironmentInterruptionCannotBecomeGreenOrAProductBug() throws Exception {
      try (FlowProbe flow = AcceptanceSupport.approvedApi("authoring-environment", "API-BOUNDARY")) {
         AcceptanceSupport.advance(flow, TestFlowState.VALIDATING_AUTHORING);
         flow.sut.close();
         flow.resumeToCompletionWithoutFurtherHumanAction();
         assertNotEquals("verified-green", AcceptanceSupport.manifest(flow).technicalValidation());
         var technical = FlowProbe.read(flow.workspace().resolve("automation/validation/API-BOUNDARY/technical-validation.json"));
         assertEquals("not-validated", technical.get("status"));
         assertEquals(false, technical.get("formalEligible"));
         assertEquals("unsupported", technical.get("origin"));
         assertNull(technical.get("businessExecutionResult"));
         var batch = AcceptanceSupport.optionalBatch(flow);
         assertTrue(batch == null || batch.executed() == 0);
         assertNoBug(flow);
         assertPending(flow);
         AcceptanceSupport.summary(flow, "authoring-environment", "environment-interruption", List.of("owned loopback listener stopped before real native technical run"));
      }
   }

   @Test public void formalEnvironmentInterruptionIsIncompleteNotAProductFailure() throws Exception {
      try (FlowProbe flow = AcceptanceSupport.approvedApi("formal-environment", "API-BOUNDARY")) {
         AcceptanceSupport.advance(flow, TestFlowState.EXECUTING);
         assertEquals("verified-green", AcceptanceSupport.manifest(flow).technicalValidation());
         flow.sut.close();
         flow.resumeToCompletionWithoutFurtherHumanAction();
         var batch = AcceptanceSupport.batch(flow);
         assertTrue(batch.incomplete());
         assertEquals(1, batch.runs().size());
         assertFalse(batch.runs().getFirst().evidence().target().navigationReached());
         assertFalse(batch.runs().getFirst().observed());
         assertEquals("failed", batch.runs().getFirst().terminalStatus());
         assertEquals(TestFlowState.BLOCKED, flow.state());
         assertFalse("no authenticated unavailable-target diagnosis exists; disclose this gap", Files.exists(flow.workspace().resolve("failures/" + batch.runs().getFirst().runId() + ".json")));
         assertNoBug(flow);
         assertPending(flow);
         AcceptanceSupport.summary(flow, "formal-environment", "incomplete", List.of("real native connection refusal; no target observation, no product assertion"));
      }
   }

   @Test public void missingAuthoringProofMandatesFormalRefusalWithoutRerunningForGreen() throws Exception {
      try (FlowProbe flow = AcceptanceSupport.approvedApi("authoring-inconclusive", "API-BOUNDARY")) {
         AcceptanceSupport.advance(flow, TestFlowState.STATIC_VERIFYING);
         var manifest = AcceptanceSupport.manifest(flow);
         // Retain the original bytes outside the published proof path; absence, not fabricated proof.
         var proof = flow.workspace().resolve(manifest.evidenceRef());
         Files.move(proof, flow.retained.resolve("withheld-authoring-evidence.json"));
         // The production gateway legitimately retains an independent copy. Withhold that too.
         var nativeRun = flow.project.resolve("runs/" + manifest.authoringRunIds().getLast());
         Files.move(nativeRun, flow.retained.resolve("withheld-native-authoring-run"));
         int requests = flow.sut.requests().size();
         flow.resumeToCompletionWithoutFurtherHumanAction();
         assertEquals(requests, flow.sut.requests().size());
         assertEquals(0, AcceptanceSupport.batch(flow).executed());
         var checklist = FlowProbe.read(flow.workspace().resolve("automation/validation/static-checklist.json"));
         var eligibility = FlowProbe.map(((List<?>) checklist.get("cases")).getFirst());
         assertEquals("blocked", eligibility.get("eligibility"));
         assertEquals(List.of("validation.evidence.empty"), eligibility.get("issues"));
         assertNoBug(flow);
         assertPending(flow);
         AcceptanceSupport.summary(flow, "authoring-inconclusive", "missing-proof", List.of("real authoring evidence withheld before production static/formal gates"));
      }
   }

   @Test public void missingFormalArtifactBlocksDiagnosisAndCannotAuthorizeBugOrReplay() throws Exception {
      try (FlowProbe flow = AcceptanceSupport.approvedApi("formal-inconclusive", "API-RED")) {
         AcceptanceSupport.advance(flow, TestFlowState.DIAGNOSING);
         var run = AcceptanceSupport.batch(flow).runs().getFirst();
         var proof = flow.workspace().resolve("runs/" + run.runId() + "/testflow-run-evidence.json");
         Files.move(proof, flow.retained.resolve("withheld-formal-evidence.json"));
         int requests = flow.sut.requests().size();
         flow.resumeToCompletionWithoutFurtherHumanAction();
         assertEquals(TestFlowState.BLOCKED, flow.state());
         assertNoBug(flow);
         assertPending(flow);
         new TestFlowService(flow.project, new io.karatelabs.ext.testflow.stage.TestFlowStageRunner(flow.model)).resume(FlowProbe.FLOW_ID);
         flow.service.export(FlowProbe.FLOW_ID);
         assertEquals(requests, flow.sut.requests().size());
         AcceptanceSupport.summary(flow, "formal-inconclusive", "incomplete", List.of("independent real red formal settled; missing original proof refuses diagnosis/Bug/replay"));
      }
   }

   @Test public void changedApprovedRequirementReturnsToRInsteadOfWeakeningTheRedOracle() throws Exception {
      semanticsDrift(true);
   }

   @Test public void changedApprovedCaseReturnsToTBeforeAnyFormalConfirmation() throws Exception {
      semanticsDrift(false);
   }

   private void semanticsDrift(boolean requirements) throws Exception {
      try (FlowProbe flow = AcceptanceSupport.approvedApi(requirements ? "semantics-r" : "semantics-t", "API-RED")) {
         AcceptanceSupport.advance(flow, TestFlowState.STATIC_VERIFYING);
         assertEquals("validated-product-red", AcceptanceSupport.manifest(flow).technicalValidation());
         var approvals = AcceptanceSupport.inventory(flow.workspace().resolve("approvals"));
         int requests = flow.sut.requests().size();
         PathChange.change(flow, requirements);
         assertEquals("APPROVAL_REQUIRED", flow.call("resume", FlowProbe.FLOW_ID).get("code"));
         assertEquals(requirements ? TestFlowState.CLARIFYING : TestFlowState.AUDITING, flow.state());
         assertFalse(flow.service.status(FlowProbe.FLOW_ID).casesApprovalCurrent());
         assertEquals(!requirements, flow.service.status(FlowProbe.FLOW_ID).requirementsApprovalCurrent());
         assertEquals(approvals, AcceptanceSupport.inventory(flow.workspace().resolve("approvals")));
         assertEquals(requests, flow.sut.requests().size());
         assertNull(AcceptanceSupport.optionalBatch(flow));
         assertNoBug(flow);
         AcceptanceSupport.summary(flow, requirements ? "semantics-r" : "semantics-t", "requirements-review-gate", List.of(
            "genuine red authoring proof exists, but currently changed definitions invalidate R/T; old proof never authorizes changed semantics"));
      }
   }

   private static final class PathChange {
      static void change(FlowProbe flow, boolean requirements) throws Exception {
         var path = flow.workspace().resolve(requirements ? "requirements/ledger.md" : "design/canonical-cases.json");
         String before = Files.readString(path);
         String after = before.replace(requirements ? "total 5" : "body.total 5", requirements ? "total 4" : "body.total 4");
         assertNotEquals("fault must actually change current definitions", before, after);
         Files.writeString(path, after);
      }
   }

   private void finishProduct(FlowProbe flow, String technical, String expected, String actual) throws Exception {
      flow.resumeToCompletionWithoutFurtherHumanAction();
      assertEquals(TestFlowState.COMPLETED, flow.state());
      var manifest = AcceptanceSupport.manifest(flow);
      assertEquals(technical, manifest.technicalValidation());
      var batch = AcceptanceSupport.batch(flow);
      assertEquals(1, batch.executed());
      assertEquals(1, batch.runs().size());
      var run = batch.runs().getFirst();
      assertTrue(run.evidence().realRun());
      assertEquals("formal", run.evidence().origin());
      assertFalse(manifest.authoringRunIds().contains(run.runId()));
      var diagnosis = FlowProbe.read(flow.workspace().resolve("failures/" + run.runId() + ".json"));
      assertEquals("product-defect-candidate", diagnosis.get("classification"));
      assertEquals(expected, diagnosis.get("expected"));
      assertEquals(actual, diagnosis.get("actual"));
      assertEquals(manifest.sourceDigest(), diagnosis.get("sourceDigest"));
      assertEquals(manifest.approvedCaseDigest(), diagnosis.get("approvedCaseDigest"));
      assertEquals(run.runId(), diagnosis.get("runId"));
      var reports = new ExecutionReportService();
      var report = reports.build(reports.load(flow.workspace(), null));
      assertEquals("FAIL", report.testVerdict());
      assertEquals(1, report.failedCount());
      assertEquals(1, report.bugs().size());
      assertEquals(2, flow.sut.requests().size());
      int requests = flow.sut.requests().size();
      flow.service.export(FlowProbe.FLOW_ID);
      new TestFlowService(flow.project, new io.karatelabs.ext.testflow.stage.TestFlowStageRunner(flow.model)).resume(FlowProbe.FLOW_ID);
      assertEquals(requests, flow.sut.requests().size());
      if (technical.equals("validated-product-red")) {
         var retained = FormalExecutionService.at(flow.project).execute(
            ExecutionRequest.builder().workspace(flow.workspace()).manifests(List.of(manifest))
               .configVersion(flow.service.approvals().casesApproval(FlowProbe.FLOW_ID).snapshot().sha256()).props(java.util.Map.of()).build());
         assertTrue("consumed red may be refused or presented from its original receipt, never executed again: " + retained.issues(),
            retained.executed() == 0 || retained.runs().stream().allMatch(value -> value.runId().equals(run.runId())));
         assertEquals(requests, flow.sut.requests().size());
      }
      AcceptanceSupport.summary(flow, technical.equals("validated-product-red") ? "authoring-product" : "formal-product",
         "product-defect-candidate", List.of("native authoring + independent native formal; exact trusted Bug; report/restart nonexecution"));
   }

   private static void assertNoBug(FlowProbe flow) { assertFalse(Files.exists(flow.workspace().resolve("bugs/bugs.json"))); }
   private static void assertPending(FlowProbe flow) throws Exception {
      var reports = new ExecutionReportService();
      var report = reports.build(reports.load(flow.workspace(), null));
      assertEquals("INCOMPLETE", report.testVerdict());
      assertEquals(0, report.failedCount());
      assertTrue(report.bugs().isEmpty());
   }
}
