package io.karatelabs.ext.testflow.e2e;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.max.TestFlowCommand;
import io.karatelabs.ext.max.jsapi.TestFlow;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.design.CaseAudit;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import io.karatelabs.ext.testflow.intake.ImageInspectionLedger;
import io.karatelabs.ext.testflow.stage.TestFlowStageRunner;
import io.karatelabs.js.Engine;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import picocli.CommandLine;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.Assert.*;

/** Drives only shipped control operations; never seeds flow/approvals/manifests/run evidence. */
final class FlowProbe implements AutoCloseable {
   static final String FLOW_ID = "local-api-web";
   final Path retained;
   final Path project;
   final LocalShowcaseSut sut;
   final ScriptedStageModel model;
   final TestFlowService service;
   final Engine js = new Engine();
   final List<Map<String, Object>> operations = new ArrayList<>();
   private String milestone = "FIXTURE_SETUP";
   private boolean acceptanceMeasured;
   private List<String> repairObservations = List.of();
   private Map<String, String> approvalHashes = Map.of();

   static FlowProbe open(String scenario) throws Exception {
      return open(scenario, null);
   }

   static FlowProbe open(String scenario, io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider sessions) throws Exception {
      Path directory = Path.of("target/test-flow-e2e", scenario, "run-" + UUID.randomUUID()).toAbsolutePath();
      Files.createDirectories(directory.resolve("project/docs"));
      for (String name : List.of("requirements.md", "prototype.png")) {
         try (var in = FlowProbe.class.getResourceAsStream("/test-flow-e2e/" + name)) {
            if (in == null) throw new IOException("missing fixture resource " + name);
            Files.copy(in, directory.resolve("project/docs/" + name));
         }
      }
      LocalShowcaseSut sut = new LocalShowcaseSut();
      try {
         Path document = directory.resolve("project/docs/requirements.md");
         Files.writeString(document, Files.readString(document).replace("{{ORIGIN}}", sut.origin()));
         return new FlowProbe(directory, sut, sessions);
      } catch (Throwable failure) {
         sut.close();
         throw failure;
      }
   }

   private FlowProbe(Path retained, LocalShowcaseSut sut, io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider sessions) {
      this.retained = retained;
      this.project = retained.resolve("project");
      this.sut = sut;
      model = new ScriptedStageModel(sut.origin());
      service = sessions == null ? new TestFlowService(project, new TestFlowStageRunner(model))
         : io.karatelabs.ext.testflow.ResumeSessionFixture.service(project, new TestFlowStageRunner(model), sessions);
      js.put("TestFlow", new TestFlow(service));
   }

   Workspace workspace() { return Workspace.open(project, FLOW_ID); }
   TestFlowState state() { return service.status(FLOW_ID).state(); }

   void start() throws Exception {
      ok(call("start", Map.of("flowId", FLOW_ID, "documents", List.of("docs/requirements.md"))));
      milestone = "R_STOP";
      assertNull(service.approvals().requirementsApproval(FLOW_ID));
      assertNull(service.approvals().casesApproval(FLOW_ID));
      assertTrue(new ImageInspectionLedger(workspace()).inspected("EV-001", Sha256.a(Files.readAllBytes(project.resolve("docs/prototype.png")))));
      assertTrue("shipped skills must actually reach the consuming model request",
         model.receipts().stream().allMatch(receipt -> !((List<?>) receipt.get("packagedResources")).isEmpty()));
      assertTrue("actual Markdown must be delivered, not merely its path",
         model.receipts().stream().anyMatch(receipt -> Boolean.TRUE.equals(receipt.get("sourceMarkdownDelivered"))));
      String digest = Sha256.a(Files.readAllBytes(project.resolve("docs/prototype.png")));
      assertTrue("real prototype bytes must reach the model artifact channel",
         model.receipts().stream().anyMatch(receipt -> ((List<?>) receipt.get("deliveredImages")).contains(digest)));
      assertEquals("actual CLI status must read the same durable flow without a provider call", 0,
         new CommandLine(new TestFlowCommand()).execute("status", FLOW_ID, "--root", project.toString()));
   }

   void assertNoExecution() throws Exception {
      assertEquals("no live fixture request before T", List.of(), sut.requests());
      try (var paths = Files.walk(workspace().resolve("automation"))) {
         assertFalse("empty workspace scaffolding is allowed, pre-T automation artifacts are not",
            paths.anyMatch(Files::isRegularFile));
      }
      for (String path : List.of("runs/formal", "runs/execution-results.json")) {
         assertFalse("no pre-T execution: " + path, Files.exists(workspace().resolve(path)));
      }
   }

   void assertDesignRefusedWithoutR() throws Exception {
      assertEquals("APPROVAL_REQUIRED", call("resume", FLOW_ID).get("code"));
      assertEquals(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL, state());
      assertFalse(Files.exists(workspace().resolve("design/canonical-cases.json")));
   }

   private Map<String, Object> rOptions() {
      return Map.of("actor", "e2e-product-human", "origin", "cli", "expectedDigest", service.status(FLOW_ID).requirementsDigest(),
         "acceptedRiskIds", List.of(), "acceptedExclusionIds", List.of(), "comments", "Explicit external R action over the reviewed local fixture scope");
   }

   void assertP0BlocksApproval() throws Exception {
      assertEquals("APPROVAL_REQUIRED", call("approve", FLOW_ID, rOptions()).get("code"));
      assertNull(service.approvals().requirementsApproval(FLOW_ID));
   }

   void resolveAndConfirmP0() throws Exception {
      String before = service.status(FLOW_ID).requirementsDigest();
      ok(call("resolve", FLOW_ID, Map.of("action", "answer", "questionId", "Q001", "productAnswer", "HTTP 400 and JSON error missing", "actor", "e2e-product-human")));
      assertP0BlocksApproval();
      ok(call("resolve", FLOW_ID, Map.of("action", "confirm", "questionId", "Q001", "productAnswer", "HTTP 400 and JSON error missing",
         "basis", "Reviewed local product contract requirements.md API missing-input rule", "actor", "e2e-product-human")));
      assertNotEquals("answer/confirmation must change the R definition digest", before, service.status(FLOW_ID).requirementsDigest());
      assertNull("confirmation is not approval", service.approvals().requirementsApproval(FLOW_ID));
   }

   void approveR() throws Exception {
      ok(call("approve", FLOW_ID, rOptions()));
      assertTrue(service.approvals().isCurrent(service.approvals().requirementsApproval(FLOW_ID)));
   }

   void designAndAudit() throws Exception {
      assertState(TestFlowState.DESIGNING, call("resume", FLOW_ID));
      assertState(TestFlowState.AUDITING, call("resume", FLOW_ID));
      assertState(TestFlowState.AWAITING_CASE_REVIEW, call("resume", FLOW_ID));
      milestone = "HUMAN_CASE_REVIEW";
   }

   private Map<String, Object> revisionOptions(boolean human) {
      Map<String, Object> replacement = map(Json.parseStrict(DesignFixtures.toNode(ScriptedStageModel.cases(sut.origin()).get(1)).toString()));
      replacement.put("title", "Zero lower boundary, reviewed");
      Map<String, Object> options = new LinkedHashMap<>();
      if (human) {
         options.put("actor", "e2e-case-reviewer");
         options.put("origin", "cli");
      }
      options.put("expectedDigest", service.status(FLOW_ID).canonicalCasesDigest());
      options.put("reason", "Reviewer clarifies title without changing approved expectations");
      options.put("revisions", List.of(Map.of("oldCaseId", "API-BOUNDARY", "newCaseId", "API-BOUNDARY", "replacement", replacement,
         "changeReason", "Explicit human title refinement; source links and assertion plan retained")));
      return options;
   }

   void assertRevisionRefusedWithoutHuman() throws Exception {
      String before = Sha256.a(Files.readAllBytes(workspace().resolve("design/canonical-cases.json")));
      assertEquals("BAD_REQUEST", call("revise", FLOW_ID, revisionOptions(false)).get("code"));
      assertEquals(before, Sha256.a(Files.readAllBytes(workspace().resolve("design/canonical-cases.json"))));
   }

   void reviseAsReviewer() throws Exception {
      assertState(TestFlowState.AUDITING, call("revise", FLOW_ID, revisionOptions(true)));
      assertState(TestFlowState.AWAITING_CASE_REVIEW, call("resume", FLOW_ID));
      assertState(TestFlowState.AWAITING_CASE_APPROVAL, call("resume", FLOW_ID));
      for (String name : List.of("test-cases.html", "test-cases.xlsx", "design-report.json")) {
         assertTrue(Files.size(workspace().resolve("reports/design/" + name)) > 0);
      }
      assertNull(service.approvals().casesApproval(FLOW_ID));
      milestone = "T_STOP";
   }

   void assertAuthoringRefusedWithoutT() throws Exception {
      assertEquals("APPROVAL_REQUIRED", call("resume", FLOW_ID).get("code"));
      assertThrows(SecurityException.class, () -> service.authorWeb(FLOW_ID));
      assertEquals(TestFlowState.AWAITING_CASE_APPROVAL, state());
   }

   void approveT() throws Exception { approveT(ExecutionPolicy.SELECTED); }

   void approveT(List<String> selected) throws Exception {
      var policy = ExecutionPolicy.localApiAndWeb(sut.origin());
      String digest = service.approvals().currentCasesDigest(FLOW_ID, selected, policy);
      CaseAudit audit = CaseAudit.from(read(workspace().resolve("design/case-audit.json")));
      ok(call("approve", FLOW_ID, Map.of("actor", "e2e-case-reviewer", "origin", "cli", "expectedDigest", digest,
         "acceptedAuditFindingIds", audit.nonBlockingFindingIds(), "acceptedCandidateCaseIds", List.of("MOBILE-DEFERRED"),
         "selectedCaseIds", selected, "executionPolicy", ExecutionPolicy.toMap(policy),
         "comments", "Explicit T action; local read-only HTTP + isolated desktop Chrome; no recording, secrets or external calls")));
      assertTrue(service.approvals().isCurrent(service.approvals().casesApproval(FLOW_ID)));
      approvalHashes = hashes(workspace().resolve("approvals"));
      milestone = "T_APPROVED";
   }

   void assertBrowserLaunchPreconditions() {
      assertTrue("UNMET_BROWSER_PREREQUISITE: existing local Chrome required; no download or install is allowed",
         Files.isExecutable(Path.of("/usr/bin/google-chrome")));
      String display = System.getenv("DISPLAY");
      assertTrue("UNMET_BROWSER_PREREQUISITE: desktop DISPLAY is required; this is not a skip or product Bug",
         display != null && !display.isBlank());
      String attach = System.getenv("KARATE_CDP_URL");
      assertTrue("UNMET_OWNED_BROWSER_PREREQUISITE: attaching to an existing browser is prohibited",
         attach == null || attach.isBlank());
   }

   FlowResult resumeToCompletionWithoutFurtherHumanAction() throws Exception {
      // Only resume, never a test-side chain of authoring/validation/formal/diagnosis/export helpers.
      // Ten steps bound the expected seven technical phases; stop immediately on a stalled state.
      for (int step = 0; step < 10 && !state().isTerminal(); step++) {
         long before = service.status(FLOW_ID).version();
         ok(call("resume", FLOW_ID));
         if (state() == TestFlowState.BLOCKED || service.status(FLOW_ID).version() == before) break;
      }
      assertEquals("unattended progression must not manufacture or rewrite approvals", approvalHashes,
         hashes(workspace().resolve("approvals")));
      milestone = state() == TestFlowState.COMPLETED ? "COMPLETED_PENDING_EVIDENCE_ASSERTIONS" : "PRODUCT_POST_T_STALLED";
      writeSummary();
      return new FlowResult(state(), workspace(), sut.requests());
   }

   Map<String, Object> call(String operation, Object... arguments) throws Exception {
      String array = JsonMapper.builder().build().writeValueAsString(arguments);
      Object output = js.eval("JSON.stringify(TestFlow." + operation + "(" + array.substring(1, array.length() - 1) + "))");
      Map<String, Object> value = map(Json.parseStrict(String.valueOf(output)));
      operations.add(Map.of("operation", operation, "result", value));
      return value;
   }

   static Map<String, Object> map(Object value) {
      if (!(value instanceof Map<?, ?> source)) throw new IllegalArgumentException("expected JSON object");
      Map<String, Object> result = new LinkedHashMap<>();
      source.forEach((key, entry) -> result.put(String.valueOf(key), entry));
      return result;
   }

   static Map<String, Object> read(Path path) throws IOException { return map(Json.parseStrict(Files.readString(path))); }
   static void ok(Map<String, Object> response) { assertFalse(response.toString(), response.containsKey("error")); }
   private static void assertState(TestFlowState expected, Map<String, Object> response) {
      ok(response);
      assertEquals(response.toString(), expected.name(), response.get("state"));
   }

   private static Map<String, String> hashes(Path root) throws IOException {
      Map<String, String> hashes = new LinkedHashMap<>();
      if (!Files.isDirectory(root)) return hashes;
      try (var paths = Files.walk(root)) {
         for (Path path : paths.filter(Files::isRegularFile).sorted().toList()) {
            hashes.put(root.relativize(path).toString(), Sha256.a(Files.readAllBytes(path)));
         }
      }
      return hashes;
   }

   void recordMeasuredAcceptance() throws IOException {
      acceptanceMeasured = true;
      milestone = "ACTUAL_API_WEB_EVIDENCE_ASSERTED";
      writeSummary();
   }

   void recordRepairObservation(List<String> observations) throws IOException {
      repairObservations = List.copyOf(observations);
      milestone = "CONTROLLED_REAL_HOST_REPAIR_SLICE_ASSERTED";
      writeSummary();
   }

   private void writeSummary() throws IOException {
      Map<String, Object> summary = new LinkedHashMap<>();
      summary.put("schema", "test-flow-local-e2e-observation/v1");
      summary.put("acceptance", acceptanceMeasured ? "MEASURED_E2E_PASS_PENDING_INDEPENDENT_REVIEW"
         : repairObservations.isEmpty() ? "UNMET" : "MEASURED_REPAIR_SLICE_PENDING_INDEPENDENT_REVIEW");
      summary.put("milestone", milestone);
      summary.put("state", Files.exists(workspace().resolve("flow.json")) ? state().name() : "NOT_CREATED");
      summary.put("origin", sut.origin());
      summary.put("actualSutRequests", sut.requests());
      summary.put("operations", operations);
      summary.put("model", Map.of("kind", "recorded LlmClient stage candidate outputs only", "quality", "NOT_MEASURED", "requests", model.receipts()));
      summary.put("browserPrerequisiteReconnaissance", Map.of("executable", "/usr/bin/google-chrome", "executablePresent", Files.isExecutable(Path.of("/usr/bin/google-chrome")),
         "displayConfigured", System.getenv("DISPLAY") != null, "startup", Files.isRegularFile(workspace().resolve("runs/web-capture-WEB-001/dom.html")) ? "ACTUAL_OWNED_BROWSER_OBSERVED" : "NOT_OBSERVED",
         "ownership", "production launch-only isolated scratch profile; recording=false; no ambient attachment"));
      summary.put("unmeasured", acceptanceMeasured
         ? List.of("main-flow automation repair branch (no automation defect occurred)", "formal Web failed-step branch (Web passed)", "live skill marginal effect: Task5 EVALUATION_UNAVAILABLE / 92 NOT_RUN")
         : List.of("complete API+Web acceptance: evidence assertions not completed", "bounded repair orchestration", "live skill marginal effect"));
      if (acceptanceMeasured) summary.put("measured", List.of("exact saved REST and Web authoring plus independent formal runs", "4 selected/executed cases, 4 scenarios, 10 assertion outcomes, 3 passed/1 product-red failed",
         "native REST Runner HTML/JSONL byte receipts (not Web Check output)", "real Web DOM/PNG at capture and independent formal replay", "trusted product-red Bug JSON/Markdown", "HTML/XLSX/coverage/RTM export", "owned browser scratch removed"));
      if (!repairObservations.isEmpty()) {
         summary.put("measured", repairObservations);
         summary.put("faultInjection", "controlled real-host session-scoped CDP node replacement on owned local fixture; not a naturally observed product bug");
         summary.put("unmeasured", List.of("full four-case API+Web main acceptance is a separate fixture", "live model/skill quality", "broader Task6b failure matrix", "overall Task6a acceptance requires independent review"));
      }
      summary.put("mobile", "DEFERRED; candidate only, no native mobile execution");
      summary.put("humanControl", "Explicit test-driver R/T and P0/revision actions via shipped JS facade; no stage-manufactured approvals");
      summary.put("artifactSha256", hashes(project));
      Files.writeString(retained.resolve("summary.json"), Json.of(summary).toStringPretty() + "\n");
   }

   @Override public void close() throws Exception {
      try { writeSummary(); }
      finally { sut.close(); }
   }
}
