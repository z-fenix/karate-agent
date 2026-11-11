package io.karatelabs.ext.testflow.report;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationFixtures;
import io.karatelabs.ext.testflow.bug.BugDraft;
import io.karatelabs.ext.testflow.bug.BugFixtures;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.execution.CaseExecutionResult;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.ext.testflow.execution.RunFixtures;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic report fixtures. Every case keeps its approved canonical definition and its
 * business result separate; blocked, unimplemented, mock-only and product-red inputs never
 * collapse into one another.
 */
public final class ReportFixtures {

   public static final String SOURCE_DIGEST = "a".repeat(64);
   public static final String CASE_DIGEST = "b".repeat(64);

   private ReportFixtures() {
   }

   public static ReportRequest oneGreenOneBlocked() {
      CanonicalCase green = AutomationFixtures.formalApiCase();
      CanonicalCase blocked = secondCase();
      return request(List.of(
         green(green, "run-green-1"),
         blocked(blocked)), List.of(), List.of());
   }

   public static ReportRequest oneGreenOneUnimplemented() {
      CanonicalCase green = AutomationFixtures.formalApiCase();
      CanonicalCase unimplemented = secondCase();
      ReportRequest.CaseInput input = new ReportRequest.CaseInput(unimplemented,
         result(unimplemented.caseId(), CaseExecutionResult.NOT_RUN, "not-implemented", "", 1,
            0, 1), "", List.of(), List.of(), List.of(), "not_implemented", "not-validated",
         false, true, false, "", List.of("no automation was implemented"));
      return request(List.of(green(green, "run-green-1"), input), List.of(), List.of());
   }

   public static ReportRequest withAuxiliaryAndRepair() {
      ReportRequest base = allGreen();
      ReportRequest.RepairSummary repair = new ReportRequest.RepairSummary("attempt-1",
         "USR-001", "automation/features/USR-001.feature", "formal", "accepted", true, false,
         "automation-defect", "run-1", "USR-001-A1", "expected", "actual", List.of(),
         "a".repeat(64), "b".repeat(64),
         List.of("task4.final-source-validation"), List.of("flaky: run-1 disclosed"));
      ReportRequest.AnalysisSummary analysis = new ReportRequest.AnalysisSummary("log-analysis",
         "analyses/log-analysis/report.json", "formal_run", "unreviewed",
         List.of("runs/run-1/testflow-run-evidence.json"), List.of("LOG-1"),
         List.of("evidence.gap:console-log"));
      return new ReportRequest(base.flowId(), base.workspace(), base.outputDir(), base.cases(),
         base.bugs(), base.notCreatedBugs(), base.summary(), List.of(repair), List.of(analysis),
         base.integrityIssues());
   }

   public static ReportRequest allGreen() {
      CanonicalCase green = AutomationFixtures.formalApiCase();
      CanonicalCase second = secondCase();
      return request(List.of(
         green(green, "run-green-1"),
         green(second, "run-green-2")), List.of(), List.of());
   }

   public static ReportRequest oneProductRedWithBug() {
      CanonicalCase red = AutomationFixtures.formalApiCase();
      BugDraft bug = new io.karatelabs.ext.testflow.bug.BugDraftService()
         .create(BugFixtures.completeRealProviderFormalRed()).orElseThrow();
      ReportRequest.CaseInput input = new ReportRequest.CaseInput(red,
         result(red.caseId(), CaseExecutionResult.FAIL, "failed", "run-red-1", 1, 2, 2),
         "automation/features/USR-001.feature", List.of("USR-001-main"),
         List.of("USR-001-A1", "USR-001-A2"), List.of(), "implemented",
         "validated-product-red", false, false, false, bug.bugId(), List.of());
      return request(List.of(input), List.of(bug), List.of());
   }

   public static ReportRequest oneMockOnlyPending() {
      CanonicalCase green = AutomationFixtures.formalApiCase();
      ReportRequest.CaseInput input = new ReportRequest.CaseInput(green,
         result(green.caseId(), CaseExecutionResult.PENDING, "passed", "run-mock-1", 1, 2, 2),
         "automation/features/USR-001.feature", List.of("USR-001-main"),
         List.of("USR-001-A1", "USR-001-A2"), List.of(), "implemented", "verified-green",
         false, false, true, "", List.of("mockOnly technical green is not a business pass"));
      return request(List.of(input), List.of(), List.of());
   }

   /** A caller-labeled green with mock evidence must never become a business pass. */
   public static ReportRequest passWithMockQualifier() {
      CanonicalCase green = AutomationFixtures.formalApiCase();
      CaseExecutionResult claimedPass = new CaseExecutionResult(green.caseId(),
         CaseExecutionResult.PASS, "passed", "mockOnly", "run-mock-2", "formal", SOURCE_DIGEST,
         "", false, 1, 2, 1, List.of());
      ReportRequest.CaseInput input = new ReportRequest.CaseInput(green, claimedPass,
         "automation/features/USR-001.feature", List.of("USR-001-main"),
         List.of("USR-001-A1"), List.of(), "implemented", "verified-green",
         false, false, true, "", List.of("mockOnly technical green"));
      return request(List.of(input), List.of(), List.of());
   }

   public static ReportRequest distinctCounts() {
      CanonicalCase first = AutomationFixtures.formalApiCase();
      CanonicalCase second = secondCase();
      ReportRequest.CaseInput one = new ReportRequest.CaseInput(first,
         result(first.caseId(), CaseExecutionResult.PASS, "passed", "run-green-1", 2, 3, 2),
         "automation/features/USR-001.feature", List.of("USR-001-main", "USR-001-validation"),
         List.of("USR-001-A1", "USR-001-A2"), List.of(), "implemented", "verified-green",
         false, false, false, "", List.of());
      ReportRequest.CaseInput two = new ReportRequest.CaseInput(second,
         result(second.caseId(), CaseExecutionResult.PASS, "passed", "run-green-2", 1, 2, 1),
         "automation/features/USR-002.feature", List.of("USR-002-main"),
         List.of("USR-002-A1"), List.of(), "implemented", "verified-green",
         false, false, false, "", List.of());
      return request(List.of(one, two), List.of(), List.of());
   }

   public static ReportRequest integrityFailure() {
      ReportRequest base = allGreen();
      return new ReportRequest(base.flowId(), base.workspace(), base.outputDir(), base.cases(),
         base.bugs(), base.notCreatedBugs(), base.summary(), base.repairs(), base.analyses(),
         List.of("source-digest.mismatch:source/prd.md"));
   }

   public static ReportRequest untrustedAndSecretBearing() {
      CanonicalCase base = AutomationFixtures.formalApiCase();
      CanonicalCase untrusted = new CanonicalCase(base.caseId(), base.module(),
         "注入<script>alert('x')</script> token=" + BugFixtures.SECRET_VALUE,
         base.preconditions(), base.steps(), base.expectedResult(), base.priority(),
         base.executionResult(), base.caseSet(), base.gap(), base.metadata());
      ReportRequest.CaseInput input = new ReportRequest.CaseInput(untrusted,
         result(untrusted.caseId(), CaseExecutionResult.PASS, "passed", "run-green-1", 1, 2, 2),
         "automation/features/USR-001.feature", List.of("USR-001-main"),
         List.of("USR-001-A1", "USR-001-A2"), List.of(), "implemented", "verified-green",
         false, false, false, "", List.of("log suppression: @report=false"));
      return request(List.of(input), List.of(), List.of());
   }

   /** Exportable request that references real workspace files for digest/link verification. */
   public static ReportRequest exportable(Workspace workspace) {
      return exportable(workspace, "<!DOCTYPE html><html><body>native</body></html>\n".getBytes(StandardCharsets.UTF_8));
   }

   static ReportRequest exportable(Workspace workspace, byte[] nativeBytes) {
      CanonicalCase green = AutomationFixtures.formalApiCase();
      CanonicalCase second = secondCase();
      try {
         ArtifactRef nativeOne = new ArtifactRef("runs/run-green-1/karate-summary.html",
            Sha256.a(nativeBytes), nativeBytes.length);
         ArtifactRef nativeTwo = new ArtifactRef("runs/run-green-2/karate-summary.html",
            Sha256.a(nativeBytes), nativeBytes.length);
         workspace.replaceAtomic(nativeOne.path(), nativeBytes);
         workspace.replaceAtomic(nativeTwo.path(), nativeBytes);
         ArtifactRef first = writeRunEvidence(workspace, "run-green-1", nativeOne);
         ArtifactRef secondRef = writeRunEvidence(workspace, "run-green-2", nativeTwo);
         Files.createDirectories(workspace.resolve("source"));
         byte[] document = "approved source\n".getBytes(StandardCharsets.UTF_8);
         workspace.replaceAtomic("source/prd.md", document);
         ReportRequest.CaseInput one = new ReportRequest.CaseInput(green,
            result(green.caseId(), CaseExecutionResult.PASS, "passed", "run-green-1", 1, 2, 2),
            "automation/features/USR-001.feature", List.of("USR-001-main"),
            List.of("USR-001-A1", "USR-001-A2"), List.of(first, nativeOne), "implemented",
            "verified-green", false, false, false, "", List.of());
         ReportRequest.CaseInput two = new ReportRequest.CaseInput(second,
            result(second.caseId(), CaseExecutionResult.PASS, "passed", "run-green-2", 1, 2, 1),
            "automation/features/USR-002.feature", List.of("USR-002-main"),
            List.of("USR-002-A1"), List.of(secondRef, nativeTwo), "implemented", "verified-green",
            false, false, false, "", List.of());
         ReportRequest.FlowSummary summary = ReportRequest.FlowSummary.empty()
            .withInputs(List.of(new ReportRequest.InputRecord("source/prd.md",
               Sha256.a(document), document.length, "document", "approved PRD")));
         return new ReportRequest(workspace.flowId(), workspace, "reports",
            List.of(one, two), List.of(), List.of(), summary, List.of(), List.of(), List.of());
      } catch (java.io.IOException e) {
         throw new IllegalStateException(e);
      }
   }

   public static ReportRequest.CaseInput green(CanonicalCase approvedCase, String runId) {
      return new ReportRequest.CaseInput(approvedCase,
         result(approvedCase.caseId(), CaseExecutionResult.PASS, "passed", runId, 1, 2, 1),
         "automation/features/" + approvedCase.caseId() + ".feature",
         List.of(approvedCase.caseId() + "-main"),
         List.of(approvedCase.caseId() + "-A1"), List.of(), "implemented", "verified-green",
         false, false, false, "", List.of());
   }

   public static ReportRequest.CaseInput blocked(CanonicalCase approvedCase) {
      return new ReportRequest.CaseInput(approvedCase,
         result(approvedCase.caseId(), CaseExecutionResult.NOT_RUN, "blocked", "", 1, 2, 1),
         "", List.of(), List.of(), List.of(), "not_implemented", "environment-blocker",
         true, false, false, "", List.of("environment blocked the approved case"));
   }

   public static CaseExecutionResult result(String caseId, String executionResult,
                                            String rawStatus, String runId,
                                            int scenarios, int steps, int uniqueCases) {
      return new CaseExecutionResult(caseId, executionResult, rawStatus, "", runId, "formal",
         SOURCE_DIGEST, "", false, scenarios, steps, uniqueCases, List.of());
   }

   private static CanonicalCase secondCase() {
      return AutomationFixtures.formalCase("USR-002", "用户", "api", "rest", "api",
         "user-service", "TP-API-002");
   }

   private static ReportRequest request(List<ReportRequest.CaseInput> cases,
                                        List<BugDraft> bugs,
                                        List<ReportRequest.BugRejection> rejections) {
      return new ReportRequest("flow-report", null, "reports", cases, bugs, rejections,
         ReportRequest.FlowSummary.empty(), List.of(), List.of(), List.of());
   }

   /**
    * Production-shaped run evidence: the native report digest is part of the persisted run
    * inventory, and the evidence artifact itself is recorded so a report can anchor it.
    */
   private static ArtifactRef writeRunEvidence(Workspace workspace, String runId,
                                               ArtifactRef nativeArtifact) {
      RunEvidence evidence = new RunEvidence(RunEvidence.SCHEMA, runId,
         RunEvidence.ORIGIN_FORMAL, "formal", RunEvidence.STATUS_PASSED, true, false, false,
         true, false, SOURCE_DIGEST, CASE_DIGEST, RunEvidence.TargetEvidence.none(),
         List.of(), List.of(), List.of(), List.of(nativeArtifact), Map.of());
      String relative = "runs/" + runId + "/testflow-run-evidence.json";
      byte[] bytes = RunFixtures.evidenceBytes(evidence);
      workspace.replaceAtomic(relative, bytes);
      return new ArtifactRef(relative, Sha256.a(bytes), bytes.length);
   }
}
