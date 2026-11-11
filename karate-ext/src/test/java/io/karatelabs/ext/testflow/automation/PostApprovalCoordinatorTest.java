package io.karatelabs.ext.testflow.automation;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.repair.RepairProductionFixtures;
import java.nio.file.Files;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class PostApprovalCoordinatorTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();

   private static CaseApprovalRequest.ExecutionPolicy policy() {
      return new CaseApprovalRequest.ExecutionPolicy("owned-loopback", java.util.List.of("127.0.0.1"),
         java.util.List.of("http", "rest"), java.util.List.of(), java.util.List.of(), java.util.List.of(),
         java.util.List.of(), java.util.List.of(), "none", 0, 2);
   }

   @Test public void resumeAuthorsRestAndRetainsTheWholeApprovedDenominatorWithoutExecutingIt() throws Exception {
      var requests = new AtomicInteger();
      var server = RepairProductionFixtures.server(requests, RepairProductionFixtures.redBody());
      server.start();
      try {
         var root = temp.newFolder().toPath();
         var fixture = ApiFixtures.installAuthoringWorkspace(root,
            RepairProductionFixtures.restCaseFor(RepairProductionFixtures.target(server)), policy());
         var status = new TestFlowService(root).resume(ApiFixtures.FLOW_ID);
         assertEquals(new FlowStore(fixture.workspace()).load().data().toString(), TestFlowState.VALIDATING_AUTHORING, status.state());
         var inventory = ApprovedAuthoring.map(Json.parseStrict(Files.readString(fixture.workspace().resolve("automation/manifest.json"))));
         var manifests = (java.util.List<?>) inventory.get("manifests");
         assertEquals(ApiFixtures.currentSelectedCaseIds(fixture.workspace()).size(), manifests.size());
         assertTrue(Files.isRegularFile(fixture.workspace().resolve("automation/features/USR-001.feature")));
         assertEquals(0, requests.get());
      } finally { server.stop(0); }
   }

   @Test public void savedSourceValidationRunsRealAuthoringAndStaticAccountingKeepsBlockedCases() throws Exception {
      var requests = new AtomicInteger();
      var server = RepairProductionFixtures.server(requests, RepairProductionFixtures.redBody());
      server.start();
      try {
         var root = temp.newFolder().toPath();
         var fixture = ApiFixtures.installAuthoringWorkspace(root,
            RepairProductionFixtures.restCaseFor(RepairProductionFixtures.target(server)), policy());
         var service = new TestFlowService(root);
         assertEquals(TestFlowState.VALIDATING_AUTHORING, service.resume(ApiFixtures.FLOW_ID).state());
         assertEquals(TestFlowState.STATIC_VERIFYING, service.resume(ApiFixtures.FLOW_ID).state());
         assertEquals(1, requests.get());
         var manifest = manifests(fixture.workspace()).stream().filter(value -> value.caseId().equals("USR-001")).findFirst().orElseThrow();
         assertEquals(Files.readString(fixture.workspace().resolve("automation/validation/USR-001/technical-validation.json")), AutomationManifest.VALIDATED_PRODUCT_RED, manifest.technicalValidation());
         var evidence = tools.jackson.databind.json.JsonMapper.builder().build().convertValue(
            Json.parseStrict(Files.readString(fixture.workspace().resolve(manifest.evidenceRef()))),
            io.karatelabs.ext.testflow.execution.RunEvidence.class);
         assertEquals("authoring", evidence.origin());
         assertEquals(manifest.sourceDigest(), evidence.sourceDigest());
         assertEquals(java.util.List.of(evidence.runId()), manifest.authoringRunIds());
         assertEquals(TestFlowState.EXECUTING, service.resume(ApiFixtures.FLOW_ID).state());
         assertEquals(1, requests.get());
      } finally { server.stop(0); }
   }

   private static java.util.List<AutomationManifest> manifests(Workspace workspace) throws Exception {
      var document = ApprovedAuthoring.map(Json.parseStrict(Files.readString(workspace.resolve("automation/manifest.json"))));
      return ((java.util.List<?>) document.get("manifests")).stream().map(value ->
         tools.jackson.databind.json.JsonMapper.builder().build().convertValue(value, AutomationManifest.class)).toList();
   }

   @Test public void settledFormalBatchSurvivesCrashBeforeStageCompletionWithoutReplayingGreenOrRed() throws Exception {
      for (String body : java.util.List.of(RepairProductionFixtures.greenBody(), RepairProductionFixtures.redBody())) {
         var requests = new AtomicInteger();
         var server = RepairProductionFixtures.server(requests, body); server.start();
         try {
            var root = temp.newFolder().toPath();
            var fixture = ApiFixtures.installAuthoringWorkspace(root,
               RepairProductionFixtures.restCaseFor(RepairProductionFixtures.target(server)), policy());
            var service = new TestFlowService(root);
            service.resume(ApiFixtures.FLOW_ID); service.resume(ApiFixtures.FLOW_ID); service.resume(ApiFixtures.FLOW_ID);
            assertEquals(1, requests.get());
            var coordinator = new PostApprovalCoordinator(fixture.workspace(), context -> { throw new AssertionError("no model expected"); },
               java.util.function.UnaryOperator.identity(), (phase, workspace) -> { throw new SimulatedCrash(); });
            boolean crashed = false;
            try { coordinator.resume(); } catch (SimulatedCrash expected) { crashed = true; }
            assertTrue(new FlowStore(fixture.workspace()).load().data().get("blockers") + "", crashed);
            assertEquals(2, requests.get());
            assertEquals(TestFlowState.DIAGNOSING, service.resume(ApiFixtures.FLOW_ID).state());
            assertEquals("settled exact batch must be reused, not even green units replayed", 2, requests.get());
         } finally { server.stop(0); }
      }
   }

   @Test public void regressionRetainsAuthenticatedConsumedRedWithoutNewRunOrLedgerReset() throws Exception {
      var requests = new AtomicInteger();
      var server = RepairProductionFixtures.server(requests, RepairProductionFixtures.redBody()); server.start();
      try {
         var root = temp.newFolder().toPath();
         var fixture = ApiFixtures.installAuthoringWorkspace(root,
            RepairProductionFixtures.restCaseFor(RepairProductionFixtures.target(server)), policy());
         var service = new TestFlowService(root);
         for (int i = 0; i < 4; i++) service.resume(ApiFixtures.FLOW_ID);
         assertEquals(2, requests.get());
         var ledger = Files.readAllBytes(fixture.workspace().resolve("execution/confirmation-ledger.json"));
         var current = manifests(fixture.workspace());
         var batch = io.karatelabs.ext.testflow.execution.FormalExecutionService.at(root).execute(
            io.karatelabs.ext.testflow.execution.ExecutionRequest.builder().workspace(fixture.workspace()).manifests(current).configVersion(fixture.approval().snapshot().sha256()).build());
         assertEquals(1, batch.runs().size());
         assertTrue(batch.runs().getFirst().confirmationKeyed());
         assertEquals(2, requests.get());
         assertArrayEquals(ledger, Files.readAllBytes(fixture.workspace().resolve("execution/confirmation-ledger.json")));
         // Reconciliation must also fail closed if original receipts disappear.
         Files.delete(fixture.workspace().resolve(batch.runs().getFirst().evidenceRef()));
         var missing = io.karatelabs.ext.testflow.execution.FormalExecutionService.at(root).execute(
            io.karatelabs.ext.testflow.execution.ExecutionRequest.builder().workspace(fixture.workspace()).manifests(current).configVersion(fixture.approval().snapshot().sha256()).build());
         assertTrue(missing.runs().isEmpty());
         assertTrue(missing.incomplete());
         assertEquals(2, requests.get());
         assertArrayEquals(ledger, Files.readAllBytes(fixture.workspace().resolve("execution/confirmation-ledger.json")));
         var source = fixture.workspace().resolve("automation/features/USR-001.feature");
         Files.writeString(source, Files.readString(source) + "# changed saved bytes without new validation\n");
         var stale = io.karatelabs.ext.testflow.execution.FormalExecutionService.at(root).execute(
            io.karatelabs.ext.testflow.execution.ExecutionRequest.builder().workspace(fixture.workspace()).manifests(current)
               .configVersion(fixture.approval().snapshot().sha256()).build());
         assertTrue(stale.runs().isEmpty()); assertTrue(stale.incomplete());
         assertEquals(2, requests.get());
         assertArrayEquals(ledger, Files.readAllBytes(fixture.workspace().resolve("execution/confirmation-ledger.json")));
      } finally { server.stop(0); }
   }

   @Test public void actualFormalDiagnosisBugAndReportRetryNeverExecuteAgain() throws Exception {
      var requests = new AtomicInteger();
      var server = RepairProductionFixtures.server(requests, RepairProductionFixtures.redBody()); server.start();
      try {
         var root = temp.newFolder().toPath();
         var fixture = ApiFixtures.installAuthoringWorkspace(root,
            RepairProductionFixtures.restCaseFor(RepairProductionFixtures.target(server)), policy());
         var service = new TestFlowService(root);
         for (int i = 0; i < 4; i++) service.resume(ApiFixtures.FLOW_ID);
         assertEquals(TestFlowState.REPORTING, service.resume(ApiFixtures.FLOW_ID).state());
         assertEquals(2, requests.get());
         var obstructed = fixture.workspace().resolve("reports/test-report.json");
         Files.createDirectories(obstructed);
         assertThrows(RuntimeException.class, () -> service.resume(ApiFixtures.FLOW_ID));
         assertEquals(TestFlowState.REPORTING, service.status(ApiFixtures.FLOW_ID).state());
         assertEquals(2, requests.get());
         Files.delete(obstructed);
         assertEquals(TestFlowState.COMPLETED, service.resume(ApiFixtures.FLOW_ID).state());
         assertTrue(Files.isRegularFile(fixture.workspace().resolve("bugs/bugs.json")));
         var bugs = Files.readString(fixture.workspace().resolve("bugs/bugs.json"));
         assertTrue(bugs, bugs.contains("bob")); assertTrue(bugs, bugs.contains("alice"));
         assertTrue(Files.size(fixture.workspace().resolve("reports/test-report.xlsx")) > 100);
         assertEquals(TestFlowState.COMPLETED, service.resume(ApiFixtures.FLOW_ID).state());
         service.export(ApiFixtures.FLOW_ID);
         assertEquals(2, requests.get());
      } finally { server.stop(0); }
   }

   @Test public void completedStageJournalCannotReplaceMissingFormalOwnerReceipt() throws Exception {
      var requests = new AtomicInteger();
      var server = RepairProductionFixtures.server(requests, RepairProductionFixtures.redBody()); server.start();
      try {
         var root = temp.newFolder().toPath();
         var fixture = ApiFixtures.installAuthoringWorkspace(root,
            RepairProductionFixtures.restCaseFor(RepairProductionFixtures.target(server)), policy());
         var service = new TestFlowService(root);
         for (int i = 0; i < 3; i++) service.resume(ApiFixtures.FLOW_ID);
         var coordinator = new PostApprovalCoordinator(fixture.workspace(), context -> { throw new AssertionError(); },
            java.util.function.UnaryOperator.identity(), (phase, workspace) -> { throw new SimulatedCrash(); });
         assertThrows(SimulatedCrash.class, coordinator::resume);
         var store = new FlowStore(fixture.workspace());
         var flow = store.load();
         var history = io.karatelabs.ext.testflow.execution.FormalRunBatch.BatchHistory.fromMap(
            ApprovedAuthoring.map(((java.util.List<?>) flow.data().get("formalBatchHistory")).getFirst()));
         var sources = new java.util.LinkedHashMap<String, String>();
         for (var manifest : manifests(fixture.workspace())) if (!manifest.scriptRef().isBlank()) sources.put(manifest.scriptRef(), manifest.sourceDigest());
         new StageJournal(store).complete((String) flow.data().get("postApprovalStage"), Map.of("nextState", "DIAGNOSING", "sources", sources,
            "artifacts", java.util.List.of(Map.of("path", history.batchPath(), "sha256", history.batchSha256(), "size", history.batchSize()))));
         store.update(value -> { var data = new java.util.LinkedHashMap<>(value.data()); data.remove("formalOperations"); return value.withData(data); });
         assertEquals(TestFlowState.BLOCKED, service.resume(ApiFixtures.FLOW_ID).state());
         assertEquals(2, requests.get());
      } finally { server.stop(0); }
   }

   @Test public void reportStatusUsesExactCurrentProofAndRejectsStaleOrMissingSidecars() throws Exception {
      var requests = new AtomicInteger();
      var server = RepairProductionFixtures.server(requests, RepairProductionFixtures.greenBody()); server.start();
      try {
         var root = temp.newFolder().toPath();
         var fixture = ApiFixtures.installAuthoringWorkspace(root,
            RepairProductionFixtures.restCaseFor(RepairProductionFixtures.target(server)), policy());
         var service = new TestFlowService(root);
         for (int i = 0; i < 6; i++) service.resume(ApiFixtures.FLOW_ID);
         var workspace = fixture.workspace();
         var reports = new io.karatelabs.ext.testflow.report.ExecutionReportService();
         assertEquals("verified", reports.load(workspace, null).cases().stream()
            .filter(value -> value.approvedCase().caseId().equals("USR-001")).findFirst().orElseThrow().automationStatus());
         byte[] canonical = Files.readAllBytes(workspace.resolve("design/canonical-cases.json"));
         var source = workspace.resolve("automation/features/USR-001.feature");
         byte[] sourceBytes = Files.readAllBytes(source);
         var manifestPath = workspace.resolve("automation/manifest.json");
         byte[] manifestBytes = Files.readAllBytes(manifestPath);
         var manifest = manifests(workspace).stream().filter(value -> value.caseId().equals("USR-001")).findFirst().orElseThrow();
         var withHistoricalRow = new java.util.LinkedHashMap<>(ApprovedAuthoring.map(Json.parseStrict(Files.readString(manifestPath))));
         var rows = new java.util.ArrayList<Object>((java.util.List<?>) withHistoricalRow.get("manifests"));
         rows.add(Map.of("caseId", "UNSELECTED-HISTORY", "authoringRunIds", 42));
         withHistoricalRow.put("manifests", rows);
         Files.writeString(manifestPath, Json.stringifyStrict(withHistoricalRow));
         assertEquals("unselected malformed history cannot change the selected projection", "verified", reports.load(workspace, null).cases().stream()
            .filter(value -> value.approvedCase().caseId().equals("USR-001")).findFirst().orElseThrow().automationStatus());
         Files.write(manifestPath, manifestBytes);
         var proof = workspace.resolve(manifest.evidenceRef());
         byte[] proofBytes = Files.readAllBytes(proof);
         for (String variant : java.util.List.of("source", "case", "missing-proof", "unbound-proof", "unbound-run")) {
            Files.write(source, sourceBytes); Files.write(manifestPath, manifestBytes); Files.write(proof, proofBytes);
            switch (variant) {
               case "source" -> Files.writeString(source, Files.readString(source) + "# changed source\n");
               case "case" -> Files.writeString(manifestPath, Files.readString(manifestPath).replace(manifest.approvedCaseDigest(), "0".repeat(64)));
               case "missing-proof" -> Files.delete(proof);
               case "unbound-proof" -> Files.writeString(proof, Files.readString(proof).replace(manifest.sourceDigest(), "0".repeat(64)));
               case "unbound-run" -> Files.writeString(proof, Files.readString(proof).replace(manifest.authoringRunIds().getFirst(), "unbound-authoring-run"));
            }
            var loaded = reports.load(workspace, null);
            assertEquals(variant, "not_implemented", loaded.cases().stream()
               .filter(value -> value.approvedCase().caseId().equals("USR-001")).findFirst().orElseThrow().automationStatus());
            assertFalse(variant, loaded.integrityIssues().isEmpty());
         }
         Files.write(source, sourceBytes); Files.write(manifestPath, manifestBytes); Files.write(proof, proofBytes);
         assertArrayEquals(canonical, Files.readAllBytes(workspace.resolve("design/canonical-cases.json")));
         assertEquals("read-only status projections cannot execute", 2, requests.get());
      } finally { server.stop(0); }
   }

   @Test public void sameSavedRedSourceCanFormallyPassWithoutLosingImplementationProof() throws Exception {
      independentOutcome(true);
   }

   @Test public void sameSavedGreenSourceCanFormallyFailWithoutLosingImplementationProof() throws Exception {
      independentOutcome(false);
   }

   private void independentOutcome(boolean authorRed) throws Exception {
      var requests = new AtomicInteger();
      var body = new java.util.concurrent.atomic.AtomicReference<>(authorRed
         ? RepairProductionFixtures.redBody() : RepairProductionFixtures.greenBody());
      var server = RepairProductionFixtures.server(requests, body); server.start();
      try {
         var retained = java.nio.file.Path.of("target/test-flow-e2e", authorRed ? "outcome-red-green" : "outcome-green-red",
            "run-" + java.util.UUID.randomUUID()).toAbsolutePath();
         var root = Files.createDirectories(retained.resolve("project"));
         var fixture = ApiFixtures.installAuthoringWorkspace(root,
            RepairProductionFixtures.restCaseFor(RepairProductionFixtures.target(server)), policy());
         var workspace = fixture.workspace();
         byte[] canonical = Files.readAllBytes(workspace.resolve("design/canonical-cases.json"));
         byte[] approval = Files.readAllBytes(workspace.resolve(fixture.approval().snapshot().path()));
         var service = new TestFlowService(root);
         service.resume(ApiFixtures.FLOW_ID); service.resume(ApiFixtures.FLOW_ID); service.resume(ApiFixtures.FLOW_ID);
         assertEquals(TestFlowState.EXECUTING, new FlowStore(workspace).load().state());
         assertEquals(1, requests.get());
         var manifest = manifests(workspace).stream().filter(value -> value.caseId().equals("USR-001")).findFirst().orElseThrow();
         assertEquals(authorRed ? AutomationManifest.VALIDATED_PRODUCT_RED : AutomationManifest.VERIFIED_GREEN,
            manifest.technicalValidation());
         byte[] source = Files.readAllBytes(workspace.resolve(manifest.scriptRef()));
         byte[] inventory = Files.readAllBytes(workspace.resolve("automation/manifest.json"));
         body.set(authorRed ? RepairProductionFixtures.greenBody() : RepairProductionFixtures.redBody());
         service.resume(ApiFixtures.FLOW_ID); service.resume(ApiFixtures.FLOW_ID); service.resume(ApiFixtures.FLOW_ID);
         assertEquals(TestFlowState.COMPLETED, new FlowStore(workspace).load().state());
         var reports = new io.karatelabs.ext.testflow.report.ExecutionReportService();
         var report = reports.build(reports.load(workspace, null));
         assertFalse(report.integrityIssues().toString(), report.integrityIssues().stream()
            .anyMatch(value -> value.startsWith("integrity.automation-status.proof:")));
         var row = report.cases().stream().filter(value -> value.caseId().equals("USR-001")).findFirst().orElseThrow();
         assertEquals(authorRed ? "implemented" : "verified", row.automationStatus());
         assertEquals(authorRed ? 1 : 0, report.passedCount());
         assertEquals(authorRed ? 0 : 1, report.failedCount());
         assertEquals(authorRed ? 0 : 1, report.bugs().size());
         assertEquals(authorRed ? "通过" : "不通过", row.executionResult());
         if (!authorRed) {
            assertEquals("product-defect-candidate", row.failureClassification());
            assertEquals(row.runId(), report.bugs().getFirst().runId());
            assertEquals(manifest.sourceDigest(), report.bugs().getFirst().sourceDigest());
         }
         java.nio.file.Path batchPath;
         try (var batches = Files.list(workspace.resolve("execution/formal/batches"))) {
            var paths = batches.filter(path -> path.toString().endsWith(".json")).toList();
            assertEquals(1, paths.size()); batchPath = paths.getFirst();
         }
         var batchDocument = ApprovedAuthoring.map(Json.parseStrict(Files.readString(batchPath)));
         var batch = io.karatelabs.ext.testflow.execution.FormalExecutionService.readOwnedHistory(workspace,
            String.valueOf(batchDocument.get("batchId")));
         var formalRun = batch.runs().stream().filter(run -> run.caseId().equals("USR-001")).findFirst().orElseThrow();
         assertTrue(formalRun.observed()); assertFalse(formalRun.incomplete());
         assertEquals(row.runId(), formalRun.runId());
         assertEquals(manifest.sourceDigest(), formalRun.evidence().sourceDigest());
         var formalValidation = new io.karatelabs.ext.testflow.execution.TechnicalValidationService()
            .validateSaved(workspace, ApiFixtures.currentCase(workspace), manifest, formalRun.evidence());
         assertTrue(formalValidation.formalEligible());
         assertEquals(authorRed ? AutomationManifest.VERIFIED_GREEN : AutomationManifest.VALIDATED_PRODUCT_RED, formalValidation.status());
         assertTrue(formalRun.evidence().assertions().stream().anyMatch(assertion -> "alice".equals(assertion.expected())
            && (authorRed ? "alice" : "bob").equals(assertion.actual())
            && (authorRed ? "passed" : "failed").equals(assertion.status())));
         assertEquals(ApiFixtures.currentSelectedCaseIds(workspace).size(), report.uniqueApprovedCaseCount());
         assertArrayEquals(source, Files.readAllBytes(workspace.resolve(manifest.scriptRef())));
         assertArrayEquals(inventory, Files.readAllBytes(workspace.resolve("automation/manifest.json")));
         assertArrayEquals(canonical, Files.readAllBytes(workspace.resolve("design/canonical-cases.json")));
         assertArrayEquals(approval, Files.readAllBytes(workspace.resolve(fixture.approval().snapshot().path())));
         service.export(ApiFixtures.FLOW_ID);
         assertEquals("authoring and formal only; diagnosis/report/export never replay", 2, requests.get());
         var summary = new java.util.LinkedHashMap<String, Object>();
         summary.put("schema", "test-flow-local-e2e-observation/v1");
         summary.put("acceptance", "MEASURED_INDEPENDENT_OUTCOME_SLICE_PENDING_INDEPENDENT_REVIEW");
         summary.put("state", new FlowStore(workspace).load().state().name());
         summary.put("savedTechnicalValidation", manifest.technicalValidation());
         summary.put("formalTechnicalValidation", formalValidation.status());
         summary.put("implementationStatus", row.automationStatus());
         summary.put("actualFormalBusinessResult", row.executionResult());
         summary.put("sourceDigest", manifest.sourceDigest());
         summary.put("actualSutRequests", requests.get());
         summary.put("formalRunId", formalRun.runId());
         summary.put("batchId", batch.batchId());
         summary.put("bugs", report.bugs().size());
         summary.put("integrityIssues", report.integrityIssues());
         summary.put("disclosures", report.disclosures());
         summary.put("measured", java.util.List.of("actual saved-source native REST authoring and independent formal on same source",
            "real local HTTP response changes, immutable source/canonical/T, preserved assertion expected/actual",
            "saved proof determines implementation presentation; actual formal outcome determines business result and Bug gate",
            "exactly two SUT requests; report and export do not execute"));
         summary.put("doubles", java.util.List.of("deterministic approved design fixture using real R/T APIs; no product-document intake in this slice"));
         summary.put("unmeasured", java.util.List.of("complete API+Web acceptance is separate main fixture",
            "two other selected fixture cases remain genuinely unimplemented; existing report/config gaps retained",
            "live model/skill quality; Task5 live92 NOT_RUN; Task6b/7 deferred"));
         var hashes = new java.util.LinkedHashMap<String, String>();
         try (var files = Files.walk(root)) {
            for (var path : files.filter(Files::isRegularFile).sorted().toList())
               hashes.put(root.relativize(path).toString(), io.karatelabs.ext.common.Sha256.a(Files.readAllBytes(path)));
         }
         summary.put("artifactSha256", hashes);
         Files.writeString(retained.resolve("summary.json"), Json.of(summary).toStringPretty() + "\n");
      } finally { server.stop(0); }
   }

   private static final class SimulatedCrash extends Error { }

   @Test public void interruptedFormalWithoutOwnedCompletionMustBlock() throws Exception {
      var root = temp.newFolder().toPath();
      var fixture = ApiFixtures.installAuthoringWorkspace(root);
      var store = new FlowStore(fixture.workspace());
      store.update(flow -> flow.withState(TestFlowState.EXECUTING));
      var journal = new StageJournal(store);
      var stage = journal.begin("post-EXECUTING", Map.of("approvalId", fixture.approval().approvalId()));
      store.update(flow -> {
         var data = new java.util.LinkedHashMap<>(flow.data()); data.put("postApprovalStage", stage.id()); return flow.withData(data);
      });
      assertEquals(TestFlowState.BLOCKED, new TestFlowService(root).resume(ApiFixtures.FLOW_ID).state());
      assertFalse(Files.exists(fixture.workspace().resolve("execution/formal/batches")));
   }

   @Test public void completedStageWithMissingOrChangedReceiptBlocksWithoutLiveWork() throws Exception {
      for (String digest : java.util.List.of("0".repeat(64), "1".repeat(64))) {
         var root = temp.newFolder().toPath();
         var fixture = ApiFixtures.installAuthoringWorkspace(root);
         var store = new FlowStore(fixture.workspace());
         var journal = new StageJournal(store);
         var stage = journal.begin("post-AUTHORING", Map.of("approvalId", fixture.approval().approvalId()));
         journal.complete(stage.id(), Map.of("nextState", "VALIDATING_AUTHORING", "sources", Map.of(), "artifacts",
            java.util.List.of(Map.of("path", "automation/manifest.json", "sha256", digest, "size", 4))));
         store.update(flow -> {
            var data = new java.util.LinkedHashMap<>(flow.data()); data.put("postApprovalStage", stage.id()); return flow.withData(data);
         });
         if (digest.startsWith("1")) fixture.workspace().replaceAtomic("automation/manifest.json", "oops".getBytes(java.nio.charset.StandardCharsets.UTF_8));
         assertEquals(TestFlowState.BLOCKED, new TestFlowService(root).resume(ApiFixtures.FLOW_ID).state());
      }
   }

   @Test public void interruptedLiveAuthoringMustBlockInsteadOfTreatingJournalRecoveryAsPermissionToReplay() throws Exception {
      var root = temp.newFolder().toPath();
      var fixture = ApiFixtures.installAuthoringWorkspace(root);
      var store = new FlowStore(fixture.workspace());
      var journal = new StageJournal(store);
      var stage = journal.begin("post-AUTHORING", Map.of("approvalId", fixture.approval().approvalId()));
      store.update(flow -> {
         var data = new java.util.LinkedHashMap<>(flow.data());
         data.put("postApprovalStage", stage.id());
         return flow.withData(data);
      });
      assertEquals(TestFlowState.BLOCKED, new TestFlowService(root).resume(ApiFixtures.FLOW_ID).state());
      assertFalse(Files.exists(fixture.workspace().resolve("automation/manifest.json")));
   }
}
