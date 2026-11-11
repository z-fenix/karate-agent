package io.karatelabs.ext.testflow.e2e;

import io.karatelabs.ext.testflow.automation.web.StaleWaitFaultSessions;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.report.ExecutionReportService;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.common.Json;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

/** Resume-only integration using real intake/R/T, canonical source, owned Robot and native CDP fault. */
public class StaleWaitRepairIT {
   @Test public void authenticatedNativeStaleWaitReachesRestrictedRepairFromResume() throws Exception {
      completedHelperRepair(false);
   }

   @Test public void settledNativeHelperCrashRecoversOriginalOwnerRepairsAndReportsWithoutReplay() throws Exception {
      completedHelperRepair(true);
   }

   private void completedHelperRepair(boolean recover) throws Exception {
      var sessions = new StaleWaitFaultSessions(false);
      try (FlowProbe flow = FlowProbe.open(recover ? "stale-wait-recovery" : "stale-wait-repair", sessions)) {
         flow.start(); flow.resolveAndConfirmP0(); flow.approveR(); flow.designAndAudit();
         flow.reviseAsReviewer(); flow.approveT(List.of("WEB-001"));
         for (int i=0; i<8 && flow.state()!=TestFlowState.EXECUTING; i++) flow.call("resume", FlowProbe.FLOW_ID);
         assertEquals(TestFlowState.EXECUTING, flow.state());
         String original = Files.readString(flow.workspace().resolve("automation/checks/WEB-001.js"));
         assertTrue(original, original.contains("bot.wait(\"#total\");"));
         String canonical = Sha256.a(Files.readAllBytes(flow.workspace().resolve("design/canonical-cases.json")));
         Map<String,Object> manifestBefore = manifest(flow);
         assertEquals("verified-green", manifestBefore.get("technicalValidation"));
         assertFalse(((List<?>)manifestBefore.get("authoringRunIds")).isEmpty());
         assertEquals(Sha256.a(original), manifestBefore.get("sourceDigest"));
         var approvals = new io.karatelabs.ext.testflow.core.ApprovalService(flow.project);
         var approval = approvals.casesApproval(FlowProbe.FLOW_ID);
         byte[] approvedBytes = Files.readAllBytes(flow.workspace().resolve(approval.snapshot().path()));
         String recoveredStage = null;
         String originalOperation = null;
         if (recover) {
            assertThrows(io.karatelabs.ext.testflow.automation.PostApprovalCrashFixture.SettledCrash.class,
               () -> io.karatelabs.ext.testflow.automation.PostApprovalCrashFixture.resumeAndCrashAfterFormal(
                  flow.workspace(), new io.karatelabs.ext.testflow.stage.TestFlowStageRunner(flow.model), sessions));
            assertEquals(TestFlowState.EXECUTING, flow.state());
            assertEquals(1, sessions.formalSessions); assertEquals(1, sessions.faultInvocations);
            var crashedData = FlowProbe.map(FlowProbe.read(flow.workspace().resolve("flow.json")).get("data"));
            originalOperation = String.valueOf(crashedData.get("postApprovalStage"));
            assertEquals("running", FlowProbe.read(flow.workspace().resolve("journal/" + originalOperation + ".json")).get("status"));
            var owned = FlowProbe.map(FlowProbe.map(crashedData.get("formalOperations")).get(originalOperation));
            assertEquals("completed", owned.get("status"));
            var settled = jsonFiles(flow.workspace().resolve("execution/formal/batches"));
            assertEquals(1, settled.size());
            String batchHash = Sha256.a(Files.readAllBytes(settled.getFirst()));
            String runId = String.valueOf(failedRun(flow).get("runId"));
            List<String> requests = flow.sut.requests();
            flow.call("resume", FlowProbe.FLOW_ID);
            assertEquals(requests, flow.sut.requests());
            assertEquals(1, sessions.formalSessions);
            assertEquals(batchHash, Sha256.a(Files.readAllBytes(settled.getFirst())));
            assertEquals(runId, failedRun(flow).get("runId"));
            var recoveredData = FlowProbe.map(FlowProbe.read(flow.workspace().resolve("flow.json")).get("data"));
            var recoveryFiles = jsonFiles(flow.workspace().resolve("journal")).stream().filter(path -> {
               try { return FlowProbe.map(FlowProbe.read(path).get("inputs")).containsKey("reconciledOperation"); }
               catch (Exception failure) { throw new AssertionError(failure); }
            }).toList();
            assertEquals(1, recoveryFiles.size());
            var receipt = FlowProbe.read(recoveryFiles.getFirst());
            recoveredStage = String.valueOf(receipt.get("id"));
            assertEquals("completed", receipt.get("status"));
            assertEquals(originalOperation, FlowProbe.map(receipt.get("inputs")).get("reconciledOperation"));
            assertEquals("interrupted", FlowProbe.read(flow.workspace().resolve("journal/" + originalOperation + ".json")).get("status"));
            assertFalse(FlowProbe.map(recoveredData.get("formalOperations")).containsKey(recoveredStage));
            Files.writeString(flow.retained.resolve("recovery-observation.json"), Json.of(Map.of(
               "originalOperation", originalOperation, "recoveryJournal", recoveredStage, "batchId", owned.get("batchId"),
               "batchSha256", batchHash, "originalRunId", runId, "formalSessions", sessions.formalSessions,
               "sutRequestsUnchanged", requests.equals(flow.sut.requests()))).toStringPretty());
         } else flow.call("resume", FlowProbe.FLOW_ID);
         assertEquals(TestFlowState.DIAGNOSING, flow.state());
         Map<String,Object> failedRun = failedRun(flow);
         assertEquals(Boolean.TRUE, failedRun.get("observed"));
         assertEquals(Boolean.FALSE, failedRun.get("incomplete"));
         assertTrue(((List<?>)failedRun.get("issues")).isEmpty());
         Map<String,Object> failedEvidence = FlowProbe.map(failedRun.get("evidence"));
         assertTrue("helper failure cannot invent business assertion outcomes", ((List<?>)failedEvidence.get("assertions")).isEmpty());
         assertEquals(Boolean.FALSE, FlowProbe.map(((List<?>)failedEvidence.get("selectedUnits")).getFirst()).get("executed"));
         String failedId = String.valueOf(failedRun.get("runId"));
         Path receiptPath = flow.workspace().resolve("runs/" + failedId + "/wait-failure.json");
         Map<String,Object> receipt = FlowProbe.read(receiptPath);
         assertEquals("DOM.scrollIntoViewIfNeeded", FlowProbe.map(receipt.get("request")).get("method"));
         assertEquals("Node is detached from document", FlowProbe.map(FlowProbe.map(receipt.get("response")).get("error")).get("message"));
         assertEquals("#total", receipt.get("selector"));
         assertEquals(2, ((List<?>)receipt.get("observations")).size());
         assertEquals(2, ((List<?>)receipt.get("redundantWaitLines")).size());
         assertInventoried(flow, failedRun, "runs/" + failedId + "/wait-failure.json");
         assertInventoried(flow, failedRun, "runs/" + failedId + "/check.js");
         assertInventoried(flow, failedRun, "runs/" + failedId + "/dom.html");
         var reports = new ExecutionReportService();
         var beforeReport = reports.build(reports.load(io.karatelabs.ext.testflow.core.Workspace.open(flow.project, FlowProbe.FLOW_ID), null));
         assertEquals(0, beforeReport.failedCount());
         assertEquals(1, beforeReport.pendingCount());
         assertEquals(0, beforeReport.assertionCount());
         assertTrue(beforeReport.bugs().isEmpty());
         flow.call("resume", FlowProbe.FLOW_ID);
         assertEquals("authenticated native helper failure must enter repair without a supplied classifier flag", TestFlowState.REPAIRING, flow.state());
         assertEquals(1, sessions.faultInvocations);
         assertEquals(original, Files.readString(flow.workspace().resolve("automation/checks/WEB-001.js")));
         String repaired = original.replace("bot.wait(\"#total\");\n", "");
         flow.model.repairCandidate(repaired);
         flow.call("resume", FlowProbe.FLOW_ID);
         assertEquals("bounded completion must return an already executed regression for adoption", TestFlowState.EXECUTING, flow.state());
         assertEquals("fault dependency remains active for the new-source formal regression", 2, sessions.formalSessions);
         assertEquals(1, sessions.faultInvocations);
         assertEquals(repaired, Files.readString(flow.workspace().resolve("automation/checks/WEB-001.js")));
         var attemptFiles = jsonFiles(flow.workspace().resolve("analyses/repairs"));
         assertEquals(2, attemptFiles.size());
         Map<String,Object> attempt = FlowProbe.read(attemptFiles.stream().filter(p -> !p.toString().endsWith(".completion.json")).findFirst().orElseThrow());
         Map<String,Object> completion = FlowProbe.read(attemptFiles.stream().filter(p -> p.toString().endsWith(".completion.json")).findFirst().orElseThrow());
         assertEquals(Boolean.TRUE, attempt.get("budgetConsumed"));
         assertEquals(1, ((Number)attempt.get("repairsUsed")).intValue());
         assertEquals(Sha256.a(original), attempt.get("beforeSourceDigest"));
         assertEquals(Sha256.a(repaired), attempt.get("afterSourceDigest"));
         assertEquals(failedId, attempt.get("diagnosisRunId"));
         assertEquals(Boolean.TRUE, completion.get("complete"));
         assertEquals("verified-green", completion.get("validationStatus"));
         assertEquals(Boolean.FALSE, completion.get("regressionIncomplete"));
         assertEquals(2, jsonFiles(flow.workspace().resolve("execution/formal/batches")).size());
         var regression = FlowProbe.read(flow.workspace().resolve("execution/formal/batches/" + completion.get("regressionBatchId") + ".json"));
         Map<String,Object> repairedRun = FlowProbe.map(((List<?>)regression.get("runs")).getFirst());
         assertEquals(completion.get("formalRunId"), repairedRun.get("runId"));
         Map<String,Object> repairedEvidence = FlowProbe.map(repairedRun.get("evidence"));
         assertEquals(Sha256.a(repaired), repairedEvidence.get("sourceDigest"));
         assertEquals(1, ((List<?>)repairedEvidence.get("assertions")).size());
         Map<String,Object> assertion = FlowProbe.map(((List<?>)repairedEvidence.get("assertions")).getFirst());
         assertEquals("ASSERT-TOTAL", assertion.get("assertionId"));
         assertEquals("Total: 5", assertion.get("expected"));
         assertEquals("Total: 5", assertion.get("actual"));
         assertEquals("passed", assertion.get("status"));
         assertEquals("verified-green", manifest(flow).get("technicalValidation"));
         assertNotEquals(manifestBefore.get("authoringRunIds"), manifest(flow).get("authoringRunIds"));
         assertTrue(approvals.isCurrentCases(approval));
         assertArrayEquals(approvedBytes, Files.readAllBytes(flow.workspace().resolve(approval.snapshot().path())));
         assertEquals(canonical, Sha256.a(Files.readAllBytes(flow.workspace().resolve("design/canonical-cases.json"))));
         flow.call("resume", FlowProbe.FLOW_ID);
         assertEquals(TestFlowState.DIAGNOSING, flow.state());
         assertEquals("adopting completion must not launch another formal session", 2, sessions.formalSessions);
         flow.call("resume", FlowProbe.FLOW_ID);
         assertEquals(TestFlowState.REPORTING, flow.state());
         flow.call("resume", FlowProbe.FLOW_ID);
         assertEquals(TestFlowState.COMPLETED, flow.state());
         assertEquals(1, flow.model.repairRequests());
         flow.call("resume", FlowProbe.FLOW_ID);
         flow.service.export(FlowProbe.FLOW_ID);
         assertEquals(2, sessions.formalSessions);
         assertEquals(1, sessions.faultInvocations);
         assertEquals(2, jsonFiles(flow.workspace().resolve("execution/formal/batches")).size());
         var report = FlowProbe.read(flow.workspace().resolve("reports/test-report.json"));
         List<?> reportIssues = (List<?>)report.get("integrityIssues");
         assertFalse("authentic helper history must not require a fabricated failed assertion: " + reportIssues,
            reportIssues.stream().anyMatch(value -> value.toString().startsWith("diagnosis.binding.repair:")
               || value.toString().startsWith("diagnosis.persistence.outcome:")));
         var history = (List<?>)FlowProbe.map(FlowProbe.map(report.get("sections")).get("9-failures-repairs")).get("helperHistory");
         assertEquals(1, history.size());
         var helper = FlowProbe.map(history.getFirst());
         assertEquals("stale-wait-helper", helper.get("kind"));
         assertEquals(failedId, helper.get("runId"));
         assertEquals(attempt.get("attemptId"), helper.get("attemptId"));
         assertEquals(attempt.get("beforeSourceDigest"), helper.get("beforeSourceDigest"));
         assertEquals(attempt.get("afterSourceDigest"), helper.get("afterSourceDigest"));
         assertEquals(completion.get("formalRunId"), helper.get("repairedRunId"));
         assertEquals(completion.get("regressionBatchId"), helper.get("regressionBatchId"));
         assertEquals(1, ((Number)helper.get("repairsUsed")).intValue());
         assertEquals(0, ((Number)helper.get("assertionCount")).intValue());
         assertEquals("PENDING", helper.get("businessResult"));
         assertTrue(((List<?>)report.get("disclosures")).contains("report.gap.readiness.not-evaluated"));
         assertTrue(((List<?>)report.get("disclosures")).contains("report.gap.regression-scope"));
         assertTrue(((List<?>)report.get("bugs")).isEmpty());
         assertEquals(1, ((Number)FlowProbe.map(report.get("counts")).get("passed")).intValue());
         assertEquals(0, ((Number)FlowProbe.map(report.get("counts")).get("failed")).intValue());
         // Business counts and genuine report gaps are asserted separately. Eliminating false
         // metadata errors must not invent a gap just to force an INCOMPLETE business verdict.
         assertTrue(((List<?>)report.get("disclosures")).contains("report.gap.not-asserted.unavailable"));
         assertTrue(((List<?>)FlowProbe.map(((List<?>)report.get("cases")).getFirst()).get("disclosures")).contains("count.gap.steps"));
         reportHistoryNegatives(flow, sessions, failedId,
            attemptFiles.stream().filter(p -> !p.toString().endsWith(".completion.json")).findFirst().orElseThrow(),
            attemptFiles.stream().filter(p -> p.toString().endsWith(".completion.json")).findFirst().orElseThrow());
         if (recover) recoveryHistoryNegatives(flow, sessions, recoveredStage, originalOperation);
         flow.recordRepairObservation(List.of("controlled real-host stale wait; canonical original and immutable R/T",
            recover ? "genuine settled-before-journal crash; production recovery links original durable owner and reuses exact batch/run without replay; 13 recovery-link negatives"
               : "direct completed execution journal; eight existing report authentication negatives",
            "original runtime complete, zero business assertions and PENDING business result",
            "authenticated native detached-node request and same-session stable unique replacement",
            "one shared-budget repair; only two redundant wait lines removed",
            "real final-source authoring/static/formal regression, returned batch adopted without rerun",
            "actual ASSERT-TOTAL passed; no Bug; authenticated nonbusiness helper history; genuine coverage/readiness gaps retained"));
      }
   }

   @Test public void stableReplacementCannotAuthorizeDroppingAnUnrelatedScreenshot() throws Exception {
      var sessions = new StaleWaitFaultSessions(false);
      try (FlowProbe flow = FlowProbe.open("stale-wait-protected-candidate", sessions)) {
         flow.start(); flow.resolveAndConfirmP0(); flow.approveR(); flow.designAndAudit();
         flow.reviseAsReviewer(); flow.approveT(List.of("WEB-001"));
         for (int i=0; i<8 && flow.state()!=TestFlowState.EXECUTING; i++) flow.call("resume", FlowProbe.FLOW_ID);
         String original=Files.readString(flow.workspace().resolve("automation/checks/WEB-001.js"));
         flow.call("resume", FlowProbe.FLOW_ID); flow.call("resume", FlowProbe.FLOW_ID);
         assertEquals(TestFlowState.REPAIRING, flow.state());
         String bad=original.replace("bot.wait(\"#total\");\n", "").replaceAll("(?m)^bot\\.screenshot\\([^\\n]*\\);\\n", "");
         assertNotEquals(original.replace("bot.wait(\"#total\");\n", ""),bad);
         flow.model.repairCandidate(bad);
         flow.call("resume", FlowProbe.FLOW_ID);
         assertEquals("only authenticated wait bytes may be removed",TestFlowState.BLOCKED,flow.state());
         assertEquals(original,Files.readString(flow.workspace().resolve("automation/checks/WEB-001.js")));
         assertEquals(1,sessions.formalSessions);
         var data = FlowProbe.map(FlowProbe.read(flow.workspace().resolve("flow.json")).get("data"));
         assertEquals("candidate must remove only authenticated redundant waits", data.get("postApprovalFailure"));
         assertTrue(jsonFiles(flow.workspace().resolve("analyses/repairs")).isEmpty());
         flow.recordRepairObservation(List.of("real stable replacement entered REPAIRING", "screenshot-dropping proposal rejected by exact wait-only byte guard before source mutation or budget consumption"));
      }
   }

   @Test public void nonuniqueSameSelectorLeavesActualNativeFailureInconclusive() throws Exception {
      var sessions = new StaleWaitFaultSessions(true);
      try (FlowProbe flow = ready("stale-wait-nonunique", sessions)) {
         flow.call("resume", FlowProbe.FLOW_ID);
         Map<String,Object> run = failedRun(flow);
         var receipt = FlowProbe.read(flow.workspace().resolve("runs/" + run.get("runId") + "/wait-failure.json"));
         assertEquals("Node is detached from document", FlowProbe.map(FlowProbe.map(receipt.get("response")).get("error")).get("message"));
         for (Object value : (List<?>)receipt.get("observations")) assertEquals(2, ((Number)FlowProbe.map(value).get("count")).intValue());
         flow.call("resume", FlowProbe.FLOW_ID);
         assertEquals(TestFlowState.REPORTING, flow.state());
         assertEquals("inconclusive", FlowProbe.read(flow.workspace().resolve("failures/" + run.get("runId") + ".json")).get("classification"));
         assertEquals(0, flow.model.repairRequests());
         assertEquals(1, sessions.formalSessions);
         assertTrue(jsonFiles(flow.workspace().resolve("analyses/repairs")).isEmpty());
         flow.call("resume", FlowProbe.FLOW_ID);
         assertEquals(TestFlowState.COMPLETED, flow.state());
         var report = FlowProbe.read(flow.workspace().resolve("reports/test-report.json"));
         assertEquals(1, ((Number)FlowProbe.map(report.get("counts")).get("pending")).intValue());
         assertTrue(((List<?>)report.get("bugs")).isEmpty());
         flow.recordRepairObservation(List.of("same actual native detached-node failure but identical selector resolves two nodes", "INCONCLUSIVE; no candidate, no repair budget, no Bug; business PENDING"));
      }
   }

   @Test public void changedOrMissingOriginalReceiptCannotAuthorizeCandidate() throws Exception {
      // Every variant starts from an independently produced owning receipt. No altered receipt
      // is installed as positive evidence or re-inventoried: the formal owner must reject it.
      for (String variant : List.of("missing", "runId", "sourceDigest", "schema")) {
         var sessions = new StaleWaitFaultSessions(false);
         try (FlowProbe flow = ready("stale-wait-tamper-" + variant, sessions)) {
            flow.call("resume", FlowProbe.FLOW_ID);
            var run = failedRun(flow);
            Path receiptPath = flow.workspace().resolve("runs/" + run.get("runId") + "/wait-failure.json");
            byte[] original = Files.readAllBytes(receiptPath);
            try {
               if (variant.equals("missing")) Files.delete(receiptPath);
               else {
                  var changed = FlowProbe.read(receiptPath);
                  changed.put(variant, "foreign-or-unsupported-" + variant);
                  Files.writeString(receiptPath, Json.of(changed).toStringPretty());
                  Files.writeString(flow.retained.resolve("tampered-receipt.json"), Json.of(changed).toStringPretty());
               }
               flow.call("resume", FlowProbe.FLOW_ID);
               assertEquals(variant, TestFlowState.BLOCKED, flow.state());
               assertEquals(0, flow.model.repairRequests());
               assertEquals(1, sessions.formalSessions);
               assertTrue(jsonFiles(flow.workspace().resolve("analyses/repairs")).isEmpty());
               flow.recordRepairObservation(List.of("actual inventoried native receipt " + variant + " altered or absent", "formal-owner reconciliation blocked diagnosis; no candidate or replay"));
            } finally {
               // Preserve authentic original host artifacts after negative observation. The
               // blocked flow is never resumed/replayed after restoration.
               Files.write(receiptPath, original);
            }
         }
      }
   }

   private static void reportHistoryNegatives(FlowProbe flow, StaleWaitFaultSessions sessions,
                                             String failedId, Path attemptPath, Path completionPath) throws Exception {
      List<String> requests = flow.sut.requests();
      String attemptHash = Sha256.a(Files.readAllBytes(attemptPath));
      String completionHash = Sha256.a(Files.readAllBytes(completionPath));
      for (String variant : List.of("wrong-run", "source", "receipt", "repair-binding", "completion", "budget", "formal-history", "product-no-assertion")) {
         Path input = switch (variant) {
            case "source" -> flow.workspace().resolve("runs/" + failedId + "/check.js");
            case "receipt" -> flow.workspace().resolve("runs/" + failedId + "/wait-failure.json");
            case "repair-binding", "budget" -> attemptPath;
            case "completion" -> completionPath;
            case "formal-history" -> flow.workspace().resolve("flow.json");
            default -> flow.workspace().resolve("failures/" + failedId + ".json");
         };
         byte[] original = Files.readAllBytes(input);
         try {
            if (variant.equals("source")) Files.writeString(input, "// changed historical source copy\n");
            else {
               var value = FlowProbe.read(input);
               switch (variant) {
                  case "wrong-run" -> value.put("runId", "foreign-run");
                  case "receipt" -> value.put("schema", "unsupported-helper-proof");
                  case "repair-binding" -> value.put("beforeSourceDigest", "0".repeat(64));
                  case "completion" -> value.put("formalRunId", "foreign-regression");
                  case "budget" -> { value.put("repairsUsed", 2); value.put("repairsRemaining", 0); }
                  case "formal-history" -> {
                     var data = FlowProbe.map(value.get("data"));
                     var entries = new java.util.ArrayList<Object>((List<?>)data.get("formalBatchHistory"));
                     var originalHistory = FlowProbe.map(entries.getFirst());
                     originalHistory.put("batchSha256", "0".repeat(64));
                     entries.set(0, originalHistory);
                     data.put("formalBatchHistory", entries);
                     value.put("data", data);
                  }
                  case "product-no-assertion" -> value.put("classification", "product-defect-candidate");
                  default -> throw new AssertionError(variant);
               }
               Files.writeString(input, Json.of(value).toStringPretty());
            }
            Files.write(flow.retained.resolve("report-tampered-" + variant + ".txt"), Files.readAllBytes(input));
            flow.service.export(FlowProbe.FLOW_ID);
            var report = FlowProbe.read(flow.workspace().resolve("reports/test-report.json"));
            var issues = (List<?>)report.get("integrityIssues");
            assertTrue(variant + ": " + issues, issues.stream().anyMatch(value -> value.toString().startsWith("diagnosis.helper-history.invalid:")));
            var history = (List<?>)FlowProbe.map(FlowProbe.map(report.get("sections")).get("9-failures-repairs")).get("helperHistory");
            assertTrue(variant, history.isEmpty());
            assertEquals("INCOMPLETE", report.get("testVerdict"));
            assertTrue(((List<?>)report.get("bugs")).isEmpty());
            if (variant.equals("product-no-assertion"))
               assertTrue(issues.toString(), issues.contains("diagnosis.persistence.outcome:" + failedId));
            assertEquals(2, sessions.formalSessions);
            assertEquals(1, sessions.faultInvocations);
            assertEquals(1, flow.model.repairRequests());
            assertEquals(2, jsonFiles(flow.workspace().resolve("execution/formal/batches")).size());
            assertEquals(requests, flow.sut.requests());
            Files.writeString(flow.retained.resolve("report-negative-" + variant + ".json"), Json.of(Map.of(
               "variant", variant, "integrityIssues", issues, "helperHistory", history,
               "formalSessions", sessions.formalSessions, "faultInvocations", sessions.faultInvocations)).toStringPretty());
         } finally { Files.write(input, original); }
      }
      flow.service.export(FlowProbe.FLOW_ID);
      var finalReport = FlowProbe.read(flow.workspace().resolve("reports/test-report.json"));
      assertTrue(((List<?>)finalReport.get("integrityIssues")).toString(), ((List<?>)finalReport.get("integrityIssues")).isEmpty());
      assertEquals(1, ((List<?>)FlowProbe.map(FlowProbe.map(finalReport.get("sections")).get("9-failures-repairs")).get("helperHistory")).size());
      assertEquals(attemptHash, Sha256.a(Files.readAllBytes(attemptPath)));
      assertEquals(completionHash, Sha256.a(Files.readAllBytes(completionPath)));
      assertEquals(2, sessions.formalSessions);
      assertEquals(1, sessions.faultInvocations);
      assertEquals(1, flow.model.repairRequests());
   }

   private static void recoveryHistoryNegatives(FlowProbe flow, StaleWaitFaultSessions sessions,
                                                String recoveryId, String originalId) throws Exception {
      Path recovery = flow.workspace().resolve("journal/" + recoveryId + ".json");
      Path original = flow.workspace().resolve("journal/" + originalId + ".json");
      Path flowPath = flow.workspace().resolve("flow.json");
      byte[] recoveredBytes = Files.readAllBytes(recovery), originalBytes = Files.readAllBytes(original);
      byte[] flowBytes = Files.readAllBytes(flowPath);
      Path duplicate = flow.workspace().resolve("journal/post-executing-duplicate.json");
      List<String> requests = flow.sut.requests();
      String foreignId = jsonFiles(flow.workspace().resolve("journal")).stream().map(path -> {
         try { return FlowProbe.read(path); } catch (Exception failure) { throw new AssertionError(failure); }
      }).filter(value -> "post-EXECUTING".equals(value.get("stage"))
         && !originalId.equals(value.get("id")) && !recoveryId.equals(value.get("id")))
         .map(value -> String.valueOf(value.get("id"))).findFirst().orElseThrow();
      for (String variant : List.of("foreign-link", "missing-original", "self-cycle", "cyclic-original",
         "foreign-approval", "wrong-digest", "wrong-source", "wrong-batch", "missing-owner",
         "ambiguous-owner", "ambiguous-receipt", "shadow-input", "corrupt-original-id")) {
         try {
            var recovered = FlowProbe.read(recovery); var prior = FlowProbe.read(original);
            var state = FlowProbe.read(flowPath);
            var inputs = FlowProbe.map(recovered.get("inputs"));
            var priorInputs = FlowProbe.map(prior.get("inputs"));
            var data = FlowProbe.map(state.get("data"));
            var operations = FlowProbe.map(data.get("formalOperations"));
            var owner = FlowProbe.map(operations.get(originalId));
            switch (variant) {
               case "foreign-link" -> inputs.put("reconciledOperation", foreignId);
               case "missing-original" -> Files.delete(original);
               case "self-cycle" -> inputs.put("reconciledOperation", recoveryId);
               case "cyclic-original" -> priorInputs.put("reconciledOperation", recoveryId);
               case "foreign-approval" -> priorInputs.put("approvalId", "foreign-T");
               case "wrong-digest" -> priorInputs.put("approvalDigest", "0".repeat(64));
               case "wrong-source" -> priorInputs.put("sources", Map.of("automation/checks/WEB-001.js", "0".repeat(64)));
               case "wrong-batch" -> { owner.put("batchId", "foreign-batch"); operations.put(originalId, owner); }
               case "missing-owner" -> operations.remove(originalId);
               case "ambiguous-owner" -> operations.put("post-executing-duplicate-owner", owner);
               case "ambiguous-receipt" -> {
                  var copy = FlowProbe.read(recovery); copy.put("id", "post-executing-duplicate");
                  Files.writeString(duplicate, Json.of(copy).toStringPretty());
               }
               case "shadow-input" -> inputs.put("approvalDigest", priorInputs.get("approvalDigest"));
               case "corrupt-original-id" -> prior.put("id", "post-executing-foreign");
               default -> throw new AssertionError(variant);
            }
            recovered.put("inputs", inputs); prior.put("inputs", priorInputs);
            data.put("formalOperations", operations); state.put("data", data);
            Files.writeString(recovery, Json.of(recovered).toStringPretty());
            if (!variant.equals("missing-original")) Files.writeString(original, Json.of(prior).toStringPretty());
            Files.writeString(flowPath, Json.of(state).toStringPretty());
            flow.service.export(FlowProbe.FLOW_ID);
            var report = FlowProbe.read(flow.workspace().resolve("reports/test-report.json"));
            var issues = (List<?>)report.get("integrityIssues");
            var history = (List<?>)FlowProbe.map(FlowProbe.map(report.get("sections")).get("9-failures-repairs")).get("helperHistory");
            assertTrue(variant + ": " + issues, issues.stream().anyMatch(value -> value.toString().startsWith("diagnosis.helper-history.invalid:")));
            assertTrue(variant, history.isEmpty()); assertEquals("INCOMPLETE", report.get("testVerdict"));
            assertTrue(((List<?>)report.get("bugs")).isEmpty());
            assertEquals(2, sessions.formalSessions); assertEquals(1, sessions.faultInvocations);
            assertEquals(1, flow.model.repairRequests()); assertEquals(requests, flow.sut.requests());
            assertEquals(2, jsonFiles(flow.workspace().resolve("execution/formal/batches")).size());
            Files.writeString(flow.retained.resolve("recovery-negative-" + variant + ".json"), Json.of(Map.of(
               "variant", variant, "recovery", recovered, "original", prior, "originalMissing", !Files.exists(original),
               "operations", operations, "integrityIssues", issues, "helperHistory", history)).toStringPretty());
         } finally {
            Files.write(recovery, recoveredBytes); Files.write(original, originalBytes); Files.write(flowPath, flowBytes);
            Files.deleteIfExists(duplicate);
         }
      }
      flow.service.export(FlowProbe.FLOW_ID);
      var report = FlowProbe.read(flow.workspace().resolve("reports/test-report.json"));
      assertTrue(((List<?>)report.get("integrityIssues")).toString(), ((List<?>)report.get("integrityIssues")).isEmpty());
      assertEquals(1, ((List<?>)FlowProbe.map(FlowProbe.map(report.get("sections")).get("9-failures-repairs")).get("helperHistory")).size());
      assertEquals(requests, flow.sut.requests());
   }

   private static FlowProbe ready(String scenario, StaleWaitFaultSessions sessions) throws Exception {
      FlowProbe flow = FlowProbe.open(scenario, sessions);
      try {
         flow.start(); flow.resolveAndConfirmP0(); flow.approveR(); flow.designAndAudit();
         flow.reviseAsReviewer(); flow.approveT(List.of("WEB-001"));
         for (int i=0; i<8 && flow.state()!=TestFlowState.EXECUTING; i++) flow.call("resume", FlowProbe.FLOW_ID);
         assertEquals(TestFlowState.EXECUTING, flow.state());
         return flow;
      } catch (Exception | AssertionError failure) { flow.close(); throw failure; }
   }

   private static List<Path> jsonFiles(Path root) throws Exception {
      if (!Files.isDirectory(root)) return List.of();
      try (var files = Files.walk(root)) { return files.filter(p -> p.toString().endsWith(".json")).sorted().toList(); }
   }

   private static Map<String,Object> failedRun(FlowProbe flow) throws Exception {
      for (Path file : jsonFiles(flow.workspace().resolve("execution/formal/batches"))) {
         for (Object value : (List<?>)FlowProbe.read(file).get("runs")) {
            var run = FlowProbe.map(value);
            if ("failed".equals(run.get("terminalStatus"))) return run;
         }
      }
      throw new AssertionError("actual failed formal run missing");
   }

   private static Map<String,Object> manifest(FlowProbe flow) throws Exception {
      return FlowProbe.map(((List<?>)FlowProbe.read(flow.workspace().resolve("automation/manifest.json")).get("manifests")).getFirst());
   }

   private static void assertInventoried(FlowProbe flow, Map<String,Object> run, String path) throws Exception {
      var recordRefs = (List<?>)FlowProbe.map(run.get("record")).get("artifacts");
      var evidenceRefs = (List<?>)FlowProbe.map(run.get("evidence")).get("artifacts");
      var ref = recordRefs.stream().map(FlowProbe::map).filter(value -> path.equals(value.get("path"))).findFirst().orElseThrow();
      assertTrue(evidenceRefs.contains(ref));
      byte[] bytes = Files.readAllBytes(flow.workspace().resolve(path));
      assertEquals(Sha256.a(bytes), ref.get("sha256"));
      assertEquals(bytes.length, ((Number)ref.get("size")).intValue());
   }
}
