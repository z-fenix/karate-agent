package io.karatelabs.ext.testflow.e2e;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.analysis.*;
import io.karatelabs.ext.testflow.analysis.linkage.*;
import io.karatelabs.ext.testflow.analysis.prompt.*;
import io.karatelabs.ext.testflow.analysis.regression.*;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.design.CaseAudit;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

/** Actual service/JS workflows; SQL/log/history are explicitly supplied inert local fixtures. */
public class AuxiliaryEndToEndIT {
   @Before public void optIn() {
      Assume.assumeTrue(Boolean.parseBoolean(System.getProperty("TEST_FLOW_E2E", System.getenv("TEST_FLOW_E2E"))));
   }

   @Test public void releaseHistoryBeforeAuditPreservesScopeIdentityAndIndependentHumanT() throws Exception {
      try (FlowProbe flow = FlowProbe.open("aux-release-history")) {
         Path input = flow.project.resolve("docs/release-history.json");
         try (var in = getClass().getResourceAsStream("/test-flow-e2e/release-history.json")) { Files.copy(in, input); }
         FlowProbe.ok(flow.call("start", Map.of("flowId", FlowProbe.FLOW_ID, "documents", List.of("docs/requirements.md"),
            "auxiliaryInputs", List.of("docs/release-history.json"))));
         flow.resolveAndConfirmP0();
         var inputs = FlowProbe.read(input);
         var analyzed = flow.call("analyze", Map.of("flowId", "release-proposal", "workflowKind", "regression",
            "triggerOrigin", "user_supplied", "inputs", inputs));
         FlowProbe.ok(analyzed);
         String analysisId = (String) analyzed.get("analysisId");
         String digest = (String) analyzed.get("reportDigest");
         var report = new AnalysisReviewService(flow.project).committed(analysisId, digest).report();
         assertNull(report.regression().releaseDecision());
         assertNull(report.regression().executionResult());
         assertTrue(report.regression().rows().stream().anyMatch(row -> row.risk().equals("P1")));
         assertEquals("P0", report.regression().historySearch().matches().getFirst().risk());
         assertNull(flow.service.approvals().casesApproval(FlowProbe.FLOW_ID));
         flow.approveR();
         AcceptanceSupport.advance(flow, TestFlowState.DESIGNING);
         FlowProbe.ok(flow.call("linkRegression", Map.of("flowId", FlowProbe.FLOW_ID, "analysisId", analysisId,
            "reportDigest", digest, "actor", "release-human", "origin", "jsapi")));
         assertTrue(flow.service.status(FlowProbe.FLOW_ID).requirementsApprovalCurrent());
         AcceptanceSupport.advance(flow, TestFlowState.REGRESSION_SCOPING);
         flow.assertNoExecution();
         var imported = flow.call("importRegression", Map.of("flowId", FlowProbe.FLOW_ID,
            "analysisId", analysisId, "reportDigest", digest));
         FlowProbe.ok(imported);
         assertEquals("AUDITING", imported.get("state"));
         assertEquals(false, imported.get("executed"));
         assertEquals(true, imported.get("requiresCaseApproval"));
         var scope = FlowProbe.read(flow.workspace().resolve(RegressionScopeImporter.SCOPE_JSON));
         assertEquals(analysisId, scope.get("analysisId"));
         assertEquals(digest, scope.get("reportDigest"));
         assertEquals(Map.of("Showcase\u0000Zero lower boundary", "API-BOUNDARY"), scope.get("rowCaseIndex"));
         assertEquals(List.of(), scope.get("addedCaseIds"));
         assertTrue(scope.toString(), scope.toString().contains("H-LOCAL-BOUNDARY"));
         assertNull(flow.service.approvals().casesApproval(FlowProbe.FLOW_ID));
         FlowProbe.ok(flow.call("resume", FlowProbe.FLOW_ID));
         flow.reviseAsReviewer();
         flow.assertAuthoringRefusedWithoutT();
         flow.assertNoExecution();
         flow.approveT(List.of("API-BOUNDARY"));
         assertEquals("e2e-case-reviewer", flow.service.approvals().casesApproval(FlowProbe.FLOW_ID).actor());
         AcceptanceSupport.summary(flow, "release-history-before-audit", "proposal-only", List.of(
            "actual standalone regression proposed before R and linked after R, imported after initial Design before Audit/T",
            "historical P0 remains reference; canonical mapping retained; explicit independent T; no release decision or execution"));
      }
   }

   @Test public void standaloneLogSqlAndPromptPlansHaveNoExecutionAuthorityOrSideEffects() throws Exception {
      try (FlowProbe flow = FlowProbe.open("aux-standalone")) {
         Files.createDirectories(flow.project.resolve("rulebooks"));
         Files.writeString(flow.project.resolve("rulebooks/local-rule.json"), "{\"rule\":\"read-only sentinel\"}");
         var rules = AcceptanceSupport.inventory(flow.project.resolve("rulebooks"));
         var sources = AcceptanceSupport.inventory(flow.project.resolve("docs"));
         int modelRequests = flow.model.receipts().size();
         var completeLog = flow.call("analyze", request(FlowProbe.FLOW_ID, "log", logInputs()));
         var insufficientLog = flow.call("analyze", request("log-insufficient", "log", base(Map.of(
            "raw_log", "2026-11-12T10:00:00Z ERROR java.lang.IllegalStateException: fixture"))));
         var completeSql = flow.call("analyze", request("sql-complete", "sql", sqlInputs(flow.sut.origin())));
         var insufficientSql = flow.call("analyze", request("sql-insufficient", "sql", base(Map.of("sql", "SELECT id FROM sums", "has_explain", false))));
         var prompt = flow.call("analyze", request("prompt-not-run", "prompt", base(Map.of("prompt", "local read-only analysis plan"))));
         for (var result : List.of(completeLog, insufficientLog, completeSql, insufficientSql, prompt)) {
            FlowProbe.ok(result);
            var envelope = FlowProbe.map(result.get("envelope"));
            assertNull(envelope.get("requirementApprovalRef")); assertNull(envelope.get("testApprovalRef"));
            assertNull(envelope.get("runId")); assertEquals(List.of(), envelope.get("caseIds"));
            assertNull(result.get("businessTestVerdict"));
            var workspace = AnalysisReviewService.workspaceFor(flow.project, (String) result.get("analysisId"));
            assertAnalysisOnlyArtifacts(workspace);
            assertThrows(SecurityException.class, () -> flow.service.authorWeb(workspace.flowId()));
            assertEquals("APPROVAL_REQUIRED", flow.call("approve", workspace.flowId(), Map.of("actor", "human", "origin", "cli", "expectedDigest", "0".repeat(64))).get("code"));
         }
         assertEquals("log-analysis-report", FlowProbe.map(completeLog.get("log")).get("reportKind"));
         assertEquals("missing-evidence-checklist", FlowProbe.map(insufficientLog.get("log")).get("reportKind"));
         assertEquals(true, FlowProbe.map(completeLog.get("log")).get("completeSections"));
         assertEquals(false, FlowProbe.map(insufficientLog.get("log")).get("completeSections"));
         assertEquals(true, FlowProbe.map(completeSql.get("sql")).get("completeOptimization"));
         assertEquals(false, FlowProbe.map(insufficientSql.get("sql")).get("completeOptimization"));
         assertEquals(false, FlowProbe.map(completeSql.get("sql")).get("hasExplain"));
         assertTrue(insufficientSql.toString(), insufficientSql.toString().contains("insufficient_evidence"));
         assertEquals("NOT_RUN", prompt.get("status"));
         assertEquals(modelRequests, flow.model.receipts().size());
         assertEquals(List.of(), flow.sut.requests()); // inert loopback URL in SQL must not be contacted
         assertEquals(rules, AcceptanceSupport.inventory(flow.project.resolve("rulebooks")));
         assertEquals(sources, AcceptanceSupport.inventory(flow.project.resolve("docs")));
         assertFalse(Files.exists(flow.project.resolve("runs")));
         AcceptanceSupport.summary(flow, "standalone-analysis", "analysis-only", List.of(
            "real JS-engine analyze routes, complete/incomplete log and SQL; standalone Prompt NOT_RUN",
            "refused authoring/approval; no automation/run/Bug artifacts, no model calls or loopback trap requests; rule bytes unchanged",
            "SQL and EXPLAIN text are fixtures, never database observations"));
      }
   }

   @Test public void realFormalFailureBindsCompleteAndPartialIndependentLinkageChildren() throws Exception {
      try (FlowProbe flow = AcceptanceSupport.approvedApi("aux-formal-linkage", "API-RED")) {
         AcceptanceSupport.advance(flow, TestFlowState.REPORTING);
         assertEquals(TestFlowState.REPORTING, flow.state());
         var run = AcceptanceSupport.batch(flow).runs().getFirst();
         String failure = FlowProbe.FLOW_ID + ":failures/" + run.runId() + ".json";
         var regression = releaseInputs();
         var bug = base(Map.of("title", "Local sum total mismatch", "reproduction_steps", List.of("GET /api/sum?a=2&b=3"),
            "actual_result", "4", "expected_result", "5", "modules", List.of("Showcase"), "historical_bugs", List.of()));
         var complete = flow.service.analyze(new LinkageInput("linkage-complete", "owned-local-showcase", "local-v1", "formal_run", failure,
            bug, logInputs(), sqlInputs(flow.sut.origin()), regression, null).toRequest()).report();
         var partial = flow.service.analyze(new LinkageInput("linkage-partial", "owned-local-showcase", "local-v1", "formal_run", failure,
            bug, logInputs(), null, regression, null).toRequest()).report();
         assertEquals("complete", complete.linkageStatus()); assertEquals("incomplete", partial.linkageStatus());
         assertEquals(List.of("sql"), partial.linkage().missingChildren());
         assertEquals(List.of("bug", "log", "sql", "regression"), complete.childWorkflowOrder());
         for (var report : List.of(complete, partial)) {
            assertEquals(run.runId(), report.envelope().runId());
            assertEquals(List.of("API-RED"), report.envelope().caseIds());
            for (var child : report.childReports()) {
               if (report == partial && child.workflow().equals("sql")) {
                  assertEquals(LinkageProjection.CHILD_BLOCKED, child.status()); assertNull(child.analysisId()); assertNull(child.riskLevel()); continue;
               }
               assertEquals(LinkageProjection.CHILD_COMPLETE, child.status());
               var path = AnalysisReviewService.reportPath(flow.project, child.analysisId());
               assertEquals(child.reportDigest(), Sha256.a(Files.readAllBytes(path)));
               var document = FlowProbe.read(path);
               var envelope = FlowProbe.map(document.get("envelope"));
               assertEquals(run.runId(), envelope.get("runId"));
               assertNotNull(document.get(child.workflow())); assertNull(document.get("businessTestVerdict"));
               assertTrue(child.derivedReference());
               var evidence = report.envelope().evidence(child.evidenceRef());
               assertEquals("derived", evidence.origin()); assertEquals(child.reportDigest(), evidence.sha256());
            }
         }
         // The formal-bound regression child can be associated only through its independent scope identity.
         flow.service.linkRegression(FlowProbe.FLOW_ID, partial.analysisId(), partial.reportDigest(), "regression-human", "cli");
         var imported = flow.service.importRegression(FlowProbe.FLOW_ID, partial.analysisId(), partial.regressionDigest());
         assertEquals("AUDITING", imported.resultingState()); assertFalse(imported.executed());
         assertTrue(imported.requiresCaseApproval());
         var scope = FlowProbe.read(flow.workspace().resolve(RegressionScopeImporter.SCOPE_JSON));
         assertEquals(partial.regressionAnalysisId(), scope.get("analysisId"));
         assertFalse(flow.service.status(FlowProbe.FLOW_ID).casesApprovalCurrent());
         AcceptanceSupport.advance(flow, TestFlowState.AWAITING_CASE_APPROVAL);
         assertEquals("APPROVAL_REQUIRED", flow.call("resume", FlowProbe.FLOW_ID).get("code"));
         assertEquals(2, flow.sut.requests().size());
         AcceptanceSupport.summary(flow, "formal-linkage", "independent-child-gates", List.of(
            "actual native formal red owns all child bindings; synthetic local log/SQL/history inputs remain inert references",
            "complete and missing-SQL child gates/report receipts; regression import requires re-audit/new T and starts no execution"));
      }
   }

   @Test public void threeRecordedLocalContextsUseRealHarnessAndMissingInputsStayNotRun() throws Exception {
      try (FlowProbe flow = FlowProbe.open("aux-prompt-harness")) {
         flow.start(); flow.resolveAndConfirmP0();
         var requirementScope = Map.of("prompt", "Analyze supplied local evidence only. No tools or external calls.", "promptVersion", "local-v1",
            "goals", PromptFixtures.completeGoals().answers(), "samples", List.of(Map.of("sampleId", "all-edges", "input", "Recorded boundary/error/multi-turn/hallucination fixture; preserve uncertainty.",
               "dimensions", List.of("boundary", "error", "multi-turn", "hallucination"), "required", true)));
         var rStatus = flow.call("status", FlowProbe.FLOW_ID, Map.of("promptRequirementScope", requirementScope));
         FlowProbe.ok(flow.call("approve", FlowProbe.FLOW_ID, Map.of("actor", "prompt-human", "origin", "cli", "expectedDigest", rStatus.get("requirementsDigest"),
            "acceptedRiskIds", List.of(), "acceptedExclusionIds", List.of(), "promptRequirementScope", requirementScope)));
         flow.designAndAudit(); flow.reviseAsReviewer();
         var scope = Map.of("sampleMatrix", List.of("all-edges"), "provider", "openai", "model", "recorded-local-only", "independentRuns", 3, "budget", 1000);
         var options = new LinkedHashMap<String, Object>();
         options.put("selectedCaseIds", List.of("API-BOUNDARY")); options.put("executionPolicy", ExecutionPolicy.toMap(ExecutionPolicy.localApiAndWeb(flow.sut.origin())));
         options.put("promptTestScope", scope);
         var status = flow.call("status", FlowProbe.FLOW_ID, options);
         options.put("expectedDigest", status.get("casesDigest")); options.put("actor", "prompt-human"); options.put("origin", "cli");
         options.put("acceptedCandidateCaseIds", List.of("MOBILE-DEFERRED"));
         options.put("acceptedAuditFindingIds", CaseAudit.from(FlowProbe.read(flow.workspace().resolve("design/case-audit.json"))).nonBlockingFindingIds());
         FlowProbe.ok(flow.call("approve", FlowProbe.FLOW_ID, options));
         AcceptanceSupport.advance(flow, TestFlowState.STATIC_VERIFYING);
         var harness = new RecordedHarnessFixture(flow.retained.resolve("harness-transcripts"));
         var service = new TestFlowService(flow.project, harness.runner());
         var report = service.promptTest(FlowProbe.FLOW_ID, PromptTestOptions.none());
         assertEquals("COMPLETE", report.status()); assertEquals("通过", report.conclusion());
         assertEquals(3, report.prompt().runs().size()); assertEquals(3, harness.transcripts().size());
         assertEquals(3, harness.requests().size());
         assertEquals(3, report.prompt().runs().stream().map(PromptRunRecord::freshContextIdentity).distinct().count());
         assertEquals(3, report.prompt().runs().stream().map(PromptRunRecord::runId).distinct().count());
         for (var record : report.prompt().runs()) {
            assertEquals(RecordedHarnessFixture.OUTPUT.strip(), record.rawOutput());
            assertEquals("P2", record.quickEvaluation().risk()); assertFalse(record.conversationHistoryReused());
            assertEquals(0, record.conversationHistoryEntries());
            assertTrue(Files.isRegularFile(flow.workspace().resolve("analyses/prompt-test/runs/" + record.runId() + ".json")));
         }
         var transcriptDigests = new java.util.HashSet<String>();
         for (int i = 0; i < harness.transcripts().size(); i++) {
            Path transcript = harness.transcripts().get(i);
            String text = Files.readString(transcript);
            assertTrue(transcriptDigests.add(Sha256.a(Files.readAllBytes(transcript))));
            assertTrue(text, text.contains("recorded-local-only"));
            var events = text.lines().filter(line -> !line.isBlank()).map(line -> FlowProbe.map(Json.parseStrict(line))).toList();
            assertEquals("run_start", events.getFirst().get("type"));
            assertEquals(report.prompt().runs().get(i).runId(), events.getFirst().get("runId"));
            assertEquals("COMPLETED", events.getLast().get("status"));
            var frame = events.stream().filter(event -> event.get("type").equals("request_frame")).findFirst().orElseThrow();
            var messages = (List<?>) frame.get("messages");
            assertEquals("fresh context has only the current user input, not prior context history", 1, messages.size());
            assertEquals("user", FlowProbe.map(messages.getFirst()).get("role"));
            assertEquals(1, ((List<?>) harness.requests().get(i).get("messages")).size());
         }
         var approvals = AcceptanceSupport.inventory(flow.workspace().resolve("approvals"));
         service.confirmPrompt(new PromptReviewRequest(FlowProbe.FLOW_ID, report.analysisId(), report.reportDigest(), "prompt-human",
            "Recorded local candidate protocol only; quality NOT_MEASURED, no rerun permission", "通过", "cli"));
         var permissions = FlowProbe.map(service.promptReviewStatus(FlowProbe.FLOW_ID).toMap().get("permissions"));
         assertEquals(false, permissions.get("canExecute")); assertEquals(false, permissions.get("canPublish"));
         assertEquals(approvals, AcceptanceSupport.inventory(flow.workspace().resolve("approvals")));
         assertEquals(1, flow.sut.requests().size());
         assertFalse(Files.exists(flow.workspace().resolve("execution/formal")));
         // Explicit unavailable controlled runner: no provider is constructed or contacted.
         var unavailable = new TestFlowService(flow.project, new FreshContextRunner() {
            @Override public boolean available() { return false; }
            @Override public PromptRunRecord run(FreshContextRequest request) { throw new AssertionError("must not execute"); }
         }).promptTest(FlowProbe.FLOW_ID, PromptTestOptions.none());
         assertEquals("NOT_RUN", unavailable.status()); assertTrue(unavailable.prompt().runs().isEmpty());
         assertEquals("review/status/unavailable provider cannot authorize further contexts", 3, harness.requests().size());
         assertFalse(Files.exists(flow.project.resolve("rulebooks")));
         AcceptanceSupport.summary(flow, "prompt-real-harness", "recorded-local-candidate", List.of(
            "three distinct actual AgentHarness sessions/transcripts/run artifacts; recorded local LlmClient only; quality NOT_MEASURED",
            "missing controlled provider NOT_RUN, standalone missing inputs NOT_RUN covered separately; review never authorizes rerun/release"));
      }
   }

   private static Map<String, Object> request(String flowId, String kind, Map<String, Object> inputs) {
      return Map.of("flowId", flowId, "workflowKind", kind, "triggerOrigin", "user_supplied", "inputs", inputs);
   }
   private static Map<String, Object> base(Map<String, Object> values) {
      var result = new LinkedHashMap<String, Object>(Map.of("workflowVersion", "1.0", "environment", "owned-local-showcase", "version", "local-v1",
         "evidenceRefs", List.of(), "libraryMatches", List.of())); result.putAll(values); return result;
   }
   private static Map<String, Object> logInputs() {
      return base(Map.of("raw_log", "2026-11-12T10:00:00Z ERROR showcase-service traceId=LOCAL-SUM java.lang.IllegalStateException: total mismatch (controlled supplied fixture, not native Runner log)",
         "trace_id", "LOCAL-SUM", "occurred_at", "2026-11-12T10:00:00Z", "business_scene", "Showcase"));
   }
   private static Map<String, Object> sqlInputs(String trap) {
      return base(Map.of("sql", "SELECT * FROM sums s CROSS JOIN sum_items i ORDER BY total LIMIT 10 OFFSET 200000 /* inert trap " + trap + "/database */", "tables", List.of("sums", "sum_items"),
         "business_scene", "Showcase", "data_volume", "1000", "api_name", "/api/sum", "symptom", "sum mismatch", "has_explain", false));
   }
   private Map<String, Object> releaseInputs() throws Exception {
      try (var input = getClass().getResourceAsStream("/test-flow-e2e/release-history.json")) {
         return FlowProbe.map(Json.parseStrict(new String(input.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8)));
      }
   }
   private static void assertAnalysisOnlyArtifacts(Workspace workspace) throws Exception {
      for (String file : AcceptanceSupport.inventory(workspace.root()).keySet()) {
         assertTrue(file, file.equals("flow.json") || file.equals(FlowStore.LOCK_FILE) || file.startsWith("analyses/"));
      }
      assertEquals(TestFlowMode.ANALYSIS, new FlowStore(workspace).load().mode());
   }
}
