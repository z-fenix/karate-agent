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
         assertEnvironment(flow, AcceptanceSupport.manifest(flow).authoringRunIds().getLast(), "authoring");
         AcceptanceSupport.summary(flow, "authoring-environment", "environment-blocker", List.of("authenticated native attempted request/typed refusal; business remains incomplete"));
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
         assertEnvironment(flow, batch.runs().getFirst().runId(), "formal");
         assertNoBug(flow);
         assertPending(flow);
         AcceptanceSupport.summary(flow, "formal-environment", "environment-blocker", List.of("real native typed connection refusal; authenticated diagnostic only, no business observation"));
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

   @Test public void changedOriginalMarkdownOrImageRejectsCurrentRTBeforeAnyStage() throws Exception {
      originalReceiptDrift("changed", "requirements.md");
   }

   @Test public void changedRequiredImageRejectsCurrentRTBeforeAnyStage() throws Exception {
      originalReceiptDrift("changed", "prototype.png");
   }

   @Test public void deletedOriginalMarkdownOrImageRejectsCurrentRTBeforeAnyStage() throws Exception {
      originalReceiptDrift("deleted", "requirements.md");
   }

   @Test public void deletedRequiredImageRejectsCurrentRTBeforeAnyStage() throws Exception {
      originalReceiptDrift("deleted", "prototype.png");
   }

   @Test public void aliasedOriginalMarkdownOrImageRejectsCurrentRTBeforeAnyStage() throws Exception {
      originalReceiptDrift("symlink", "requirements.md");
   }

   @Test public void aliasedRequiredImageRejectsCurrentRTBeforeAnyStage() throws Exception {
      originalReceiptDrift("symlink", "prototype.png");
   }

   @Test public void oversizedOriginalMarkdownOrImageRejectsCurrentRTBeforeAnyStage() throws Exception {
      originalReceiptDrift("oversized", "requirements.md");
   }

   @Test public void oversizedRequiredImageRejectsCurrentRTBeforeAnyStage() throws Exception {
      originalReceiptDrift("oversized", "prototype.png");
   }

   private void originalReceiptDrift(String fault, String name) throws Exception {
         String row = "original-" + fault + "-" + name.replace('.', '-');
         try (FlowProbe flow = AcceptanceSupport.approvedApi(row, "API-RED")) {
            // Real intake, image delivery, R, design/audit and T; no live work yet.
            assertTrue(flow.service.status(FlowProbe.FLOW_ID).requirementsApprovalCurrent());
            assertTrue(flow.service.status(FlowProbe.FLOW_ID).casesApprovalCurrent());
            var approvals = AcceptanceSupport.inventory(flow.workspace().resolve("approvals"));
            var sourceReceipts = AcceptanceSupport.inventory(flow.workspace().resolve("source"));
            int modelRequests = flow.model.receipts().size();
            assertEquals(0, flow.sut.requests().size());
            var original = flow.project.resolve("docs/" + name);
            byte[] bytes = Files.readAllBytes(original);
            switch (fault) {
               case "changed" -> {
                  byte[] changed = bytes.clone();
                  changed[changed.length - 1] ^= 1;
                  Files.write(original, changed); // same size; only original bytes drift
               }
               case "deleted" -> Files.delete(original);
               case "symlink" -> {
                  var exactCopy = flow.retained.resolve("owned-original-" + name);
                  Files.write(exactCopy, bytes);
                  Files.delete(original);
                  Files.createSymbolicLink(original, exactCopy);
               }
               case "oversized" -> {
                  long maximum = name.endsWith(".png") ? ArtifactLimits.DEFAULT_MAX_IMAGE_BYTES
                     : ArtifactLimits.DEFAULT_MAX_STAGE_OUTPUT_BYTES;
                  try (var channel = java.nio.channels.FileChannel.open(original,
                     java.nio.file.StandardOpenOption.WRITE)) {
                     channel.position(maximum);
                     channel.write(java.nio.ByteBuffer.wrap(new byte[] { 0 }));
                  }
               }
               default -> throw new AssertionError(fault);
            }
            assertEquals("APPROVAL_REQUIRED", flow.call("resume", FlowProbe.FLOW_ID).get("code"));
            assertEquals(TestFlowState.CLARIFYING, flow.state());
            assertFalse(flow.service.status(FlowProbe.FLOW_ID).requirementsApprovalCurrent());
            assertFalse(flow.service.status(FlowProbe.FLOW_ID).casesApprovalCurrent());
            assertEquals("no new model/stage work under stale R/T", modelRequests, flow.model.receipts().size());
            assertEquals("no SUT/browser work under stale R/T", 0, flow.sut.requests().size());
            assertEquals(approvals, AcceptanceSupport.inventory(flow.workspace().resolve("approvals")));
            assertEquals(sourceReceipts, AcceptanceSupport.inventory(flow.workspace().resolve("source")));
            assertFalse(Files.exists(flow.workspace().resolve("automation/manifest.json")));
            assertNoBug(flow);
            AcceptanceSupport.summary(flow, row, "original-receipt-gate", List.of(
               "only original " + name + " " + fault + "; immutable approvals/source metadata unchanged; no stage or live work"));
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

   private void assertEnvironment(FlowProbe flow, String runId, String phase) throws Exception {
      var path = flow.workspace().resolve("failures/" + runId + ".json");
      assertTrue("actual authenticated unavailable-target diagnosis must be persisted", Files.isRegularFile(path));
      var diagnosis = FlowProbe.read(path);
      var manifest = AcceptanceSupport.manifest(flow);
      assertEquals("environment-blocker", diagnosis.get("classification"));
      assertEquals(phase, diagnosis.get("phase"));
      assertEquals(runId, diagnosis.get("runId"));
      assertEquals(manifest.sourceDigest(), diagnosis.get("sourceDigest"));
      assertEquals(manifest.approvedCaseDigest(), diagnosis.get("approvedCaseDigest"));
      assertEquals(flow.service.approvals().casesApproval(FlowProbe.FLOW_ID).approvalId(), diagnosis.get("approvalId"));
      assertEquals("", diagnosis.get("expected")); assertEquals("", diagnosis.get("actual"));
      assertEquals("", diagnosis.get("failedAssertionId"));
      assertEquals(true, diagnosis.get("diagnosticOnly"));
      var transportReceipt = FlowProbe.read(flow.workspace().resolve("runs/" + runId + "/testflow-native-transport.json"));
      assertEquals(diagnosis.get("approvalId"), transportReceipt.get("approvalId"));
      assertEquals(FlowProbe.FLOW_ID, transportReceipt.get("flowId"));
      assertEquals(List.of("API-BOUNDARY"), transportReceipt.get("selectedCaseIds"));
      assertTrue(((List<?>) diagnosis.get("evidenceRefs")).contains("runs/" + runId + "/testflow-native-transport.json"));
      var reports = new ExecutionReportService();
      var report = reports.build(reports.load(flow.workspace(), null));
      assertFalse(report.integrityIssues().toString(), report.integrityIssues().stream().anyMatch(i -> i.startsWith("diagnosis.")));
      assertFalse(report.integrityIssues().toString(), report.integrityIssues().contains("integrity.digest:runs/" + runId + "/testflow-run-evidence.json"));
      assertFalse("readable native transport facts are not unreadable business evidence",
         tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(report).contains("evidence.unreadable"));
      if (phase.equals("formal")) assertTrue(report.integrityIssues().toString(),
         report.integrityIssues().stream().anyMatch(i -> i.startsWith("integrity.batch.incomplete")));
      assertEquals(1, ((List<?>) FlowProbe.map(report.sections().get("9-failures-repairs")).get("transportDiagnostics")).size());
      int requests = flow.sut.requests().size();
      var before = AcceptanceSupport.inventory(flow.project.resolve("runs"));
      flow.service.export(FlowProbe.FLOW_ID);
      var restarted = new TestFlowService(flow.project, new io.karatelabs.ext.testflow.stage.TestFlowStageRunner(flow.model));
      restarted.resume(FlowProbe.FLOW_ID); restarted.resume(FlowProbe.FLOW_ID);
      assertEquals(requests, flow.sut.requests().size());
      assertEquals(before, AcceptanceSupport.inventory(flow.project.resolve("runs")));
      assertEquals(diagnosis, FlowProbe.read(path));
      assertFalse(Files.exists(flow.workspace().resolve("analyses/repairs")));
      if (phase.equals("formal")) {
         var batch = AcceptanceSupport.batch(flow);
         assertThrows(SecurityException.class, () -> FormalExecutionService.readOwnedHistory(flow.workspace(), batch.batchId()));
         var diagnostic = FormalExecutionService.readDiagnosticHistory(flow.workspace(), batch.batchId());
         assertTrue(diagnostic.incomplete()); assertFalse(diagnostic.runs().getFirst().observed());
         var originalReceipt = flow.project.resolve("runs/" + runId + "/testflow-native-transport.json");
         byte[] originalBytes = Files.readAllBytes(originalReceipt);
         try {
            Files.writeString(originalReceipt, "{}");
            assertThrows(SecurityException.class, () -> FormalExecutionService.readDiagnosticHistory(flow.workspace(), batch.batchId()));
            assertTrue(NativeTransportProof.find(flow.workspace(), manifest, runId, phase).isEmpty());
            var issues = new java.util.ArrayList<String>();
            assertTrue(NativeTransportProof.readHistory(flow.workspace(), issues).isEmpty());
            assertTrue(issues.toString(), issues.stream().anyMatch(i -> i.startsWith("diagnosis.transport.invalid:")));
            assertTransportReportRefused(flow, runId);
         } finally { Files.write(originalReceipt, originalBytes); }
         for (var changedPath : List.of(flow.workspace().resolve(manifest.scriptRef()),
            flow.workspace().resolve("execution/formal/" + runId + ".json"))) {
            byte[] saved = Files.readAllBytes(changedPath);
            try {
               Files.writeString(changedPath, new String(saved, java.nio.charset.StandardCharsets.UTF_8) + "\n ");
               assertTransportReportRefused(flow, runId);
            } finally { Files.write(changedPath, saved); }
         }
      } else {
         rejectTransportReceiptVariants(flow, manifest, runId);
      }
      var ledger = flow.workspace().resolve("requirements/ledger.md"); byte[] original = Files.readAllBytes(ledger);
      try {
         Files.writeString(ledger, new String(original, java.nio.charset.StandardCharsets.UTF_8) + "\nChanged current requirement\n");
         assertTrue(NativeTransportProof.find(flow.workspace(), manifest, runId, phase).isEmpty());
         if (phase.equals("formal")) assertThrows(io.karatelabs.ext.testflow.core.ApprovalRequiredException.class,
            () -> reports.load(flow.workspace(), null));
      } finally { Files.write(ledger, original); }
      assertTrue(NativeTransportProof.find(flow.workspace(), manifest, runId, phase).isPresent());
      assertEquals(before, AcceptanceSupport.inventory(flow.project.resolve("runs")));
   }

   private static void assertTransportReportRefused(FlowProbe flow, String runId) throws Exception {
      var reports = new ExecutionReportService();
      var report = reports.build(reports.load(flow.workspace(), null));
      assertEquals("INCOMPLETE", report.testVerdict());
      assertEquals(0, report.failedCount());
      assertTrue(report.bugs().isEmpty());
      assertTrue(report.integrityIssues().toString(), report.integrityIssues().contains(
         "integrity.digest:runs/" + runId + "/testflow-run-evidence.json"));
      assertTrue(((List<?>) FlowProbe.map(report.sections().get("9-failures-repairs")).get("transportDiagnostics")).isEmpty());
   }

   /** Negative-only re-signing challenges semantic authentication, not merely stale digests. */
   private void rejectTransportReceiptVariants(FlowProbe flow, AutomationManifest manifest, String runId) throws Exception {
      var json = tools.jackson.databind.json.JsonMapper.builder().build();
      String relative = "runs/" + runId + "/testflow-native-transport.json";
      var nativePath = flow.project.resolve(relative); var mirror = flow.workspace().resolve(relative);
      var ownerPath = flow.workspace().resolve("runs/" + runId + "/original-authoring-record.json");
      byte[] receiptBytes = Files.readAllBytes(mirror), ownerBytes = Files.readAllBytes(ownerPath);
      var store = new FlowStore(flow.workspace()); var owners = new java.util.LinkedHashMap<>(FlowProbe.map(store.load().data().get("nativeAuthoringRuns")));
      int requests = flow.sut.requests().size();
      for (String variant : List.of("missing-receipt", "original-tamper", "no-cause", "no-attempt", "foreign-source", "foreign-run", "foreign-target", "foreign-case", "foreign-config", "foreign-approval", "foreign-flow", "foreign-selection", "foreign-purpose", "response", "generic-error", "timeout-chain", "base-connect", "contradictory-cause", "foreign-client")) {
         try {
            if (variant.equals("missing-receipt")) Files.delete(mirror);
            else if (variant.equals("original-tamper")) Files.writeString(nativePath, "{}");
            else {
               var altered = new java.util.LinkedHashMap<>(FlowProbe.read(mirror));
               switch (variant) {
                  case "no-cause" -> altered.put("causeTypes", List.of());
                  case "no-attempt" -> altered.put("sequence", List.of("ERROR", "FEATURE_EXIT", "SUITE_EXIT"));
                  case "foreign-source" -> altered.put("sourceDigest", "0".repeat(64));
                  case "foreign-run" -> altered.put("runId", "foreign-run");
                  case "foreign-target" -> altered.put("url", "http://127.0.0.1:1/foreign");
                  case "foreign-case" -> altered.put("approvedCaseDigest", "0".repeat(64));
                  case "foreign-config" -> altered.put("configVersion", "0".repeat(64));
                  case "foreign-approval" -> altered.put("approvalId", "foreign-approval");
                  case "foreign-flow" -> altered.put("flowId", "foreign-flow");
                  case "foreign-selection" -> altered.put("selectedCaseIds", List.of("API-RED"));
                  case "foreign-purpose" -> altered.put("purpose", "formal");
                  case "response" -> altered.put("sequence", List.of("HTTP_ENTER", "HTTP_EXIT", "ERROR", "FEATURE_EXIT", "SUITE_EXIT"));
                  case "generic-error" -> altered.put("causeTypes", List.of("java.lang.RuntimeException"));
                  case "timeout-chain" -> {
                     var timeout = new org.apache.hc.client5.http.ConnectTimeoutException("negative native fixture");
                     timeout.initCause(new java.net.ConnectException("negative native fixture"));
                     altered.put("causeTypes", List.of(RuntimeException.class.getName(), timeout.getClass().getName(), timeout.getCause().getClass().getName()));
                  }
                  case "base-connect" -> altered.put("causeTypes", List.of(RuntimeException.class.getName(), java.net.ConnectException.class.getName()));
                  case "contradictory-cause" -> altered.put("causeTypes", List.of(RuntimeException.class.getName(), org.apache.hc.client5.http.HttpHostConnectException.class.getName(), java.net.SocketTimeoutException.class.getName()));
                  case "foreign-client" -> altered.put("httpClientClass", "caller.FakeClient");
                  default -> throw new AssertionError(variant);
               }
               byte[] changed = json.writeValueAsBytes(altered); Files.write(mirror, changed); Files.write(nativePath, changed);
               var owner = new java.util.LinkedHashMap<>(FlowProbe.read(ownerPath));
               var artifacts = ((List<?>) owner.get("artifacts")).stream().map(FlowProbe::map).map(a ->
                  relative.equals(a.get("path")) ? java.util.Map.of("path", relative, "sha256", io.karatelabs.ext.common.Sha256.a(changed), "size", changed.length) : a).toList();
               owner.put("artifacts", artifacts); byte[] modifiedOwner = json.writeValueAsBytes(owner); Files.write(ownerPath, modifiedOwner);
               var modifiedOwners = new java.util.LinkedHashMap<>(owners);
               modifiedOwners.put(runId, java.util.Map.of("path", "runs/" + runId + "/original-authoring-record.json", "sha256", io.karatelabs.ext.common.Sha256.a(modifiedOwner), "size", modifiedOwner.length));
               store.update(f -> { var data = new java.util.LinkedHashMap<>(f.data()); data.put("nativeAuthoringRuns", modifiedOwners); return f.withData(data); });
            }
            assertTrue(variant, NativeTransportProof.find(flow.workspace(), manifest, runId, "authoring").isEmpty());
            var issues = new java.util.ArrayList<String>();
            assertTrue(variant, NativeTransportProof.readHistory(flow.workspace(), issues).isEmpty());
            assertTrue(variant + issues, issues.stream().anyMatch(i -> i.startsWith("diagnosis.transport.invalid:")));
         } finally {
            Files.write(mirror, receiptBytes); Files.write(nativePath, receiptBytes); Files.write(ownerPath, ownerBytes);
            store.update(f -> { var data = new java.util.LinkedHashMap<>(f.data()); data.put("nativeAuthoringRuns", owners); return f.withData(data); });
         }
         assertTrue(variant, NativeTransportProof.find(flow.workspace(), manifest, runId, "authoring").isPresent());
         assertEquals(requests, flow.sut.requests().size());
      }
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
