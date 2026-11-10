package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.automation.AuthoringContext;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.ChannelContext;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.AuditRequest;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import io.karatelabs.ext.testflow.design.CaseAudit;
import io.karatelabs.ext.testflow.design.CaseAuditService;
import io.karatelabs.ext.testflow.design.DesignBinding;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.ext.testflow.export.DesignExportRequest;
import io.karatelabs.ext.testflow.export.DesignExportService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.json.JsonMapper;

/**
 * Deterministic fixtures for approved desktop Web authoring.
 *
 * <p>The approved case pins the business expectations (assertion ids and exact visible text).
 * The page evidence supplies the real DOM, stable locators, navigation, observed text and
 * screenshots captured from the authorized environment. No fixture starts a browser, calls a model
 * or opens a network socket.</p>
 */
public final class WebFixtures {

   public static final String FLOW_ID = "flow-1";
   public static final String CASE_ID = "WEB-001";
   public static final String CRITERION_1 = "REQ-002/criterion-1";
   public static final String CRITERION_2 = "REQ-002/criterion-2";
   public static final String ASSERTION_1 = "ASSERT-001";
   public static final String ASSERTION_2 = "ASSERT-002";
   public static final String PAGE_URL = "https://app.example.test/orders/ORD-001";
   public static final String LOCATOR_1 = "#order-status";
   public static final String LOCATOR_2 = "[data-testid=order-total]";
   public static final String EXPECTED_1 = "Paid";
   public static final String EXPECTED_2 = "$124.00";
   public static final String SCENARIO_ID = "WEB-001-main";
   public static final String CHECK_REF = "automation/checks/WEB-001.js";
   public static final String EVIDENCE_REF = "automation/evidence/WEB-001-authoring-evidence.json";
   public static final String SCREENSHOT_1 =
      "automation/evidence/WEB-001/screenshots/ASSERT-001.png";
   public static final String SCREENSHOT_2 =
      "automation/evidence/WEB-001/screenshots/ASSERT-002.png";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private WebFixtures() {
   }

   // ---- approved case ----

   public static CanonicalCase approvedCase() {
      Map<String, Object> metadata = new LinkedHashMap<>();
      metadata.put("requirementCriteria", List.of(CRITERION_1, CRITERION_2));
      metadata.put("testPointIds", List.of("TP-MODULE-订单", "TP-GEN-MAIN"));
      metadata.put("sourceCitations", List.of(citation()));
      metadata.put("sourceVersions", List.of("v1"));
      metadata.put("changeIds", List.of("CHG-002"));
      metadata.put("priorityRationale", "fixture approved Web priority");
      metadata.put("protocol", "https");
      metadata.put("surface", "web");
      metadata.put("target", PAGE_URL);
      metadata.put("fixtures", List.of("paid order ORD-001"));
      metadata.put("assertionPlan", List.of(
         ASSERTION_1 + " text \"" + EXPECTED_1 + "\"",
         ASSERTION_2 + " text \"" + EXPECTED_2 + "\"",
         CRITERION_1, CRITERION_2));
      metadata.put("oracle", "docs/prd.md#WEB-001");
      metadata.put("mockPolicy", "none");
      metadata.put("destructive", false);
      metadata.put("evidencePlan", List.of("authoring run evidence"));
      metadata.put("caseType", "ui");
      Map<String, Object> automation = new LinkedHashMap<>();
      automation.put("candidate", "yes");
      automation.put("layer", "ui");
      automation.put("status", "not_implemented");
      automation.put("reason", "fixture formal Web case is authorized for automation");
      automation.put("script_ref", "");
      automation.put("evidence_ref", "");
      metadata.put("automation", automation);
      return new CanonicalCase(CASE_ID, "订单", "订单详情", "已登录用户",
         "1. 打开订单详情页",
         "1. 订单状态显示 Paid\n2. 订单总额显示 $124.00", "P1", "未执行",
         CanonicalCase.FORMAL, null, metadata);
   }

   private static Map<String, Object> citation() {
      Map<String, Object> citation = new LinkedHashMap<>();
      citation.put("sourceId", "docs/prd.md");
      citation.put("version", "v1");
      citation.put("section", "WEB-001 订单详情");
      citation.put("changeId", "CHG-002");
      citation.put("rule", "订单详情显示已批准的状态和总额");
      citation.put("effective", true);
      return citation;
   }

   // ---- deterministic direct-design source ----

   /**
    * The exact bytes the direct-design channel must render. It is pinned independently here so a
    * digest assertion is not circular with the production renderer.
    */
   public static String directCheckSource() {
      return "// @title: WEB-001 订单详情\n"
         + "// @description: deterministic desktop web check from approved case and live DOM evidence\n"
         + "// @scenario: WEB-001-main\n"
         + "// @assertion: ASSERT-001, ASSERT-002\n"
         + "// @req: REQ-002/criterion-1, REQ-002/criterion-2\n"
         + "// @provider: cdp\n"
         + "// @ai: test-flow web authoring\n"
         + "var pageUrl = \"https://app.example.test/orders/ORD-001\";\n"
         + "bot.go(pageUrl);\n"
         + "bot.wait(\"#order-status\");\n"
         + "Robot.step(\"Reached approved page: https://app.example.test/orders/ORD-001\", \"pass\");\n"
         + "// ASSERT-001 approved text assertion\n"
         + "bot.wait(\"#order-status\");\n"
         + "match.equals(bot.text(\"#order-status\"), \"Paid\", \"ASSERT-001 WEB-001\");\n"
         + "bot.screenshot(\"ASSERT-001 WEB-001\");\n"
         + "// ASSERT-002 approved text assertion\n"
         + "bot.wait(\"[data-testid=order-total]\");\n"
         + "match.equals(bot.text(\"[data-testid=order-total]\"), \"$124.00\", \"ASSERT-002 WEB-001\");\n"
         + "bot.screenshot(\"ASSERT-002 WEB-001\");\n";
   }

   public static String finalSourceDigest() {
      return Sha256.a(directCheckSource().getBytes(StandardCharsets.UTF_8));
   }

   // ---- page evidence ----

   public static Fixture installAuthoringWorkspace(Path root) {
      Path projectRoot = root.toAbsolutePath().normalize();
      DesignFixtures.installCaseReview(projectRoot);
      Workspace workspace = DesignFixtures.workspace();
      ApprovalService approvals = new ApprovalService(projectRoot);

      List<CanonicalCase> cases = new ArrayList<>(DesignFixtures.generalCases());
      cases.add(approvedCase());
      DesignFixtures.writeCanonicalDocument(cases, "L2", List.of());
      DesignBinding binding = refreshDesignBinding(workspace, approvals);
      CaseAudit audit = new CaseAuditService().audit(AuditRequest.of(workspace, true));
      if (!audit.admissible()) {
         throw new IllegalStateException("Web authoring fixture audit is not admissible: "
            + audit.toMap());
      }
      refreshDesignExport(workspace, approvals, binding, audit);
      List<String> selected = new ArrayList<>();
      List<String> candidates = new ArrayList<>();
      for (CanonicalCase value : cases) {
         if (value.formal()) {
            selected.add(value.caseId());
         } else if (value.candidate()) {
            candidates.add(value.caseId());
         }
      }
      ApprovalRecord approval;
      try {
         CaseApprovalRequest.ExecutionPolicy policy = defaultPolicy();
         String digest = approvals.currentCasesDigest(FLOW_ID, selected, policy);
         CaseApprovalRequest request = new CaseApprovalRequest("tester", "cli", digest,
            audit.nonBlockingFindingIds(), candidates, selected, policy,
            "fixture T approval of the Web authoring case");
         approval = approvals.approveCases(FLOW_ID, request);
         new TestFlowService(projectRoot).resume(FLOW_ID);
      } catch (Exception e) {
         throw new IllegalStateException("cannot install the full Web authoring fixture", e);
      }

      writeScreenshot(workspace, SCREENSHOT_1, "screenshot-001");
      writeScreenshot(workspace, SCREENSHOT_2, "screenshot-002");
      AuthoringContext context = new AuthoringContext(workspace, approval, selected,
         defaultPolicy(), approvedCase(), AutomationManifest.caseDigest(approvedCase()),
         ChannelContext.of(Map.of("pageEvidence", pageEvidence(workspace)), Map.of(), Set.of(),
            List.of()));
      return new Fixture(workspace, projectRoot, approval, defaultPolicy(), context);
   }

   public static CaseApprovalRequest.ExecutionPolicy defaultPolicy() {
      return new CaseApprovalRequest.ExecutionPolicy("staging",
         List.of("app.example.test"), List.of("https"), List.of("cdp"), List.of("qa"),
         List.of(), List.of(), List.of(), "none", 0, 2);
   }

   public static Map<String, Object> pageEvidence(Workspace workspace) {
      Map<String, Object> evidence = new LinkedHashMap<>();
      evidence.put("source", "live-dom");
      evidence.put("url", PAGE_URL);
      evidence.put("provider", "cdp");
      evidence.put("title", "Order ORD-001");
      evidence.put("navigationReached", true);
      evidence.put("dom", "<html><body><h1>Order ORD-001</h1>"
         + "<span id=\"order-status\">Paid</span>"
         + "<span data-testid=\"order-total\">$124.00</span></body></html>");
      evidence.put("locators", Map.of(ASSERTION_1, LOCATOR_1, ASSERTION_2, LOCATOR_2));
      evidence.put("observedText", Map.of(ASSERTION_1, EXPECTED_1, ASSERTION_2, EXPECTED_2));
      evidence.put("screenshots", List.of(
         artifactMap(screenshot(workspace, SCREENSHOT_1)),
         artifactMap(screenshot(workspace, SCREENSHOT_2))));
      return evidence;
   }

   public static AuthoringContext approvedDirectDesignContext(Path root) {
      return installAuthoringWorkspace(root).context();
   }

   /** A context whose only "page" is static prototype markup, not an executable DOM capture. */
   public static AuthoringContext staticPrototypeWithoutRealDom(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      Map<String, Object> evidence = new LinkedHashMap<>(pageEvidence(fixture.workspace()));
      evidence.put("source", "prototype-markup");
      evidence.remove("navigationReached");
      evidence.put("markup", "<button data-testid=\"order-total\">$124.00</button>");
      return withPageEvidence(fixture.context(), evidence);
   }

   /** Live DOM, but one approved assertion has no stable locator: must block, never guess. */
   public static AuthoringContext missingStableLocator(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      Map<String, Object> evidence = new LinkedHashMap<>(pageEvidence(fixture.workspace()));
      evidence.put("locators", Map.of(ASSERTION_1, LOCATOR_1));
      evidence.put("dom", "<html><body><span id=\"order-status\">Paid</span>"
         + "<span>$124.00</span></body></html>");
      return withPageEvidence(fixture.context(), evidence);
   }

   /** Page evidence for a host outside the persisted T execution policy. */
   public static AuthoringContext pageOutsideExecutionPolicy(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      Map<String, Object> evidence = new LinkedHashMap<>(pageEvidence(fixture.workspace()));
      evidence.put("url", "https://evil.example.test/orders/ORD-001");
      return withPageEvidence(fixture.context(), evidence);
   }

   public static AuthoringContext withRecording(AuthoringContext context, String runId) {
      ChannelContext channel = ChannelContext.of(
         Map.of("recordingRunId", runId, "pageEvidence", pageEvidence(context.workspace())),
         Map.of(), Set.of(), List.of());
      return new AuthoringContext(context.workspace(), context.approval(),
         context.selectedCaseIds(), context.executionPolicy(), context.testCase(),
         context.approvedCaseDigest(), channel);
   }

   public static AuthoringContext withPageEvidence(AuthoringContext context,
                                                   Map<String, Object> evidence) {
      ChannelContext channel = ChannelContext.of(Map.of("pageEvidence", evidence), Map.of(),
         Set.of(), List.of());
      return new AuthoringContext(context.workspace(), context.approval(),
         context.selectedCaseIds(), context.executionPolicy(), context.testCase(),
         context.approvedCaseDigest(), channel);
   }

   // ---- saved check and run evidence fixtures ----

   public static Path stepOnlyCheck() {
      try {
         Path directory = Files.createTempDirectory("web-step-only-");
         Path check = directory.resolve("steps.js");
         Files.writeString(check, """
            // @scenario: WEB-001-main
            // @assertion: ASSERT-001, ASSERT-002
            bot.go("https://app.example.test/orders/ORD-001");
            bot.act("#order-status", "click");
            Robot.step("Clicking order status", "pass");
            """, StandardCharsets.UTF_8);
         return check;
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   public static Path realCheck() {
      try {
         Path directory = Files.createTempDirectory("web-real-");
         Path check = directory.resolve("real.js");
         Files.writeString(check, directCheckSource(), StandardCharsets.UTF_8);
         return check;
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   public static RunEvidence greenRun() {
      Path check = stepOnlyCheck();
      return run(check, "passed", List.of(), false,
         List.of(unit(true, "passed", List.of(ASSERTION_1, ASSERTION_2))));
   }

   public static RunEvidence executedGreenRun() {
      return run(realCheck(), "passed", List.of(
         assertion(ASSERTION_1, "passed", EXPECTED_1, EXPECTED_1, null),
         assertion(ASSERTION_2, "passed", EXPECTED_2, EXPECTED_2, null)), false,
         List.of(unit(true, "passed", List.of(ASSERTION_1, ASSERTION_2))));
   }

   public static RunEvidence productRedRun() {
      return run(realCheck(), "failed", List.of(
         assertion(ASSERTION_1, "failed", EXPECTED_1, "Refunded", ASSERTION_1 + " WEB-001")),
         false, List.of(unit(true, "failed", List.of(ASSERTION_1))));
   }

   public static RunEvidence dryRun() {
      return run(realCheck(), "passed", List.of(
         assertion(ASSERTION_1, "passed", EXPECTED_1, EXPECTED_1, null),
         assertion(ASSERTION_2, "passed", EXPECTED_2, EXPECTED_2, null)), true,
         List.of(unit(true, "passed", List.of(ASSERTION_1, ASSERTION_2))));
   }

   public static RunEvidence locatorOnlyRun() {
      return run(realCheck(), "passed", List.of(
         new RunEvidence.AssertionOutcome(ASSERTION_1, CASE_ID, SCENARIO_ID, "step", "passed",
            true, "", "", null, ""),
         new RunEvidence.AssertionOutcome(ASSERTION_2, CASE_ID, SCENARIO_ID, "step", "passed",
            true, "", "", null, "")), false,
         List.of(unit(true, "passed", List.of(ASSERTION_1, ASSERTION_2))));
   }

   public static RunEvidence digestMismatchRun() {
      RunEvidence base = executedGreenRun();
      return new RunEvidence(base.schema(), base.runId(), base.origin(), base.mode(),
         base.terminalStatus(), base.settled(), base.dryRun(), base.modelInvoked(),
         "f".repeat(64), base.approvedCaseDigest(), base.target(), base.selectedUnits(),
         base.executedUnits(), base.assertions(), base.artifacts(), base.attributes());
   }

   private static RunEvidence run(Path check, String terminalStatus,
                                  List<RunEvidence.AssertionOutcome> assertions, boolean dryRun,
                                  List<RunEvidence.Unit> units) {
      String digest;
      try {
         digest = Sha256.a(Files.readAllBytes(check));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
      return new RunEvidence(RunEvidence.SCHEMA, "authoring-run-" + digest.substring(0, 8),
         RunEvidence.ORIGIN_AUTHORING, "web-authoring", terminalStatus, true, dryRun, false,
         digest, AutomationManifest.caseDigest(approvedCase()),
         new RunEvidence.TargetEvidence("staging", PAGE_URL, "cdp", true, PAGE_URL,
            "Order ORD-001"),
         units, units, assertions, List.of(), Map.of("cleanReset", true, "llm", false));
   }

   private static RunEvidence.Unit unit(boolean executed, String status,
                                        List<String> assertionIds) {
      return new RunEvidence.Unit(CASE_ID, SCENARIO_ID, true, executed, assertionIds, status);
   }

   private static RunEvidence.AssertionOutcome assertion(String id, String status,
                                                         String expected, String actual,
                                                         String failedStep) {
      return new RunEvidence.AssertionOutcome(id, CASE_ID, SCENARIO_ID, "assertion", status,
         true, expected, actual, failedStep, "");
   }

   // ---- recording fixtures ----

   public static Fixture recordingFixture(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      return fixture;
   }

   /**
    * Writes a real replayable transcript plus the binding sidecar. The transcript contains genuine
    * human_action events; the sidecar pins the approved case, digest, host and transcript bytes.
    */
   public static String validRecording(Workspace workspace) {
      String runId = "rec-001";
      writeTranscript(workspace, runId, """
         {"type":"human_action","action":"nav","url":"https://app.example.test/orders/ORD-001","locator":""}
         {"type":"human_action","action":"click","locator":"#order-status","url":"https://app.example.test/orders/ORD-001"}
         {"type":"human_action","action":"type","locator":"#search","value":"ORD-001","url":"https://app.example.test/orders/ORD-001"}
         """);
      writeRecordingBinding(workspace, runId, "live-recording", 3,
         "https://app.example.test/orders/ORD-001");
      return runId;
   }

   /** A file that merely claims to be a recording: no replayable human_action events. */
   public static String fabricatedRecording(Workspace workspace) {
      String runId = "rec-fake";
      writeTranscript(workspace, runId, """
         {"type":"annotation","text":"pretend this is a recording"}
         {"type":"model_note","action":"click","locator":"#order-status"}
         """);
      writeRecordingBinding(workspace, runId, "live-recording", 1,
         "https://app.example.test/orders/ORD-001");
      return runId;
   }

   /** A real transcript whose sidecar no longer matches the current bytes. */
   public static String staleRecording(Workspace workspace) {
      String runId = validRecording(workspace);
      Path transcript = workspace.resolve("runs/" + runId + "/transcript.jsonl");
      try {
         Files.writeString(transcript, Files.readString(transcript) + "\n", StandardCharsets.UTF_8);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
      return runId;
   }

   /** A recording bound to a different approved case digest. */
   public static String unboundRecording(Workspace workspace) {
      String runId = "rec-unbound";
      writeTranscript(workspace, runId, """
         {"type":"human_action","action":"click","locator":"#order-status","url":"https://app.example.test/orders/ORD-001"}
         """);
      writeRecordingBinding(workspace, runId, "live-recording", 1,
         "https://app.example.test/orders/ORD-001", "0".repeat(64));
      return runId;
   }

   private static void writeTranscript(Workspace workspace, String runId, String transcript) {
      workspace.replaceAtomic("runs/" + runId + "/transcript.jsonl",
         transcript.getBytes(StandardCharsets.UTF_8));
   }

   private static void writeRecordingBinding(Workspace workspace, String runId, String source,
                                             int replayableActions, String startUrl) {
      writeRecordingBinding(workspace, runId, source, replayableActions, startUrl,
         AutomationManifest.caseDigest(approvedCase()));
   }

   private static void writeRecordingBinding(Workspace workspace, String runId, String source,
                                             int replayableActions, String startUrl,
                                             String approvedDigest) {
      byte[] transcript = read(workspace, "runs/" + runId + "/transcript.jsonl");
      Map<String, Object> binding = new LinkedHashMap<>();
      binding.put("schema", RecordingAuthoringAdapter.BINDING_SCHEMA);
      binding.put("flowId", FLOW_ID);
      binding.put("caseId", CASE_ID);
      binding.put("approvedCaseDigest", approvedDigest);
      binding.put("source", source);
      binding.put("provider", "cdp");
      binding.put("startUrl", startUrl);
      binding.put("replayableActions", replayableActions);
      binding.put("transcript", Map.of(
         "sha256", Sha256.a(transcript), "size", transcript.length));
      workspace.replaceAtomic("runs/" + runId + "/recording-evidence.json", pretty(binding));
   }

   // ---- plumbing ----

   public static CanonicalCase currentCase(Workspace workspace) {
      Map<String, Object> document = parseObject(read(workspace, "design/canonical-cases.json"));
      List<CanonicalCase> cases = new CanonicalCaseValidator().read(MAPPER.valueToTree(document));
      for (CanonicalCase value : cases) {
         if (CASE_ID.equals(value.caseId())) {
            return value;
         }
      }
      throw new IllegalStateException("fixture case is missing from canonical cases");
   }

   public static void changeCurrentExpectedResult(Workspace workspace, String expectedResult) {
      Map<String, Object> changes = new LinkedHashMap<>();
      changes.put("assertionPlan", List.of(
         ASSERTION_1 + " text \"Changed\"", CRITERION_1));
      CanonicalCase changed = withMetadata(approvedCase(), changes);
      List<CanonicalCase> cases = new ArrayList<>(DesignFixtures.generalCases());
      cases.add(changed);
      DesignFixtures.writeCanonicalDocument(cases, "L2", List.of());
   }

   public static CanonicalCase withMetadata(CanonicalCase base, Map<String, Object> changes) {
      Map<String, Object> metadata = new LinkedHashMap<>(base.metadata());
      metadata.putAll(changes);
      return new CanonicalCase(base.caseId(), base.module(), base.title(), base.preconditions(),
         base.steps(), base.expectedResult(), base.priority(), base.executionResult(),
         base.caseSet(), base.gap(), metadata);
   }

   private static DesignBinding refreshDesignBinding(Workspace workspace,
                                                     ApprovalService approvals) {
      ApprovalRecord requirements = approvals.requirementsApproval(FLOW_ID);
      byte[] canonical = read(workspace, "design/canonical-cases.json");
      DesignBinding binding = DesignBinding.create(workspace, requirements,
         "web-authoring-fixture", canonical);
      binding.write(workspace);
      FlowStore store = new FlowStore(workspace);
      store.update(flow -> {
         Map<String, Object> data = new LinkedHashMap<>(flow.data());
         data.put("designBinding", binding.toMap());
         return flow.withData(data);
      });
      return binding;
   }

   private static void refreshDesignExport(Workspace workspace, ApprovalService approvals,
                                           DesignBinding binding, CaseAudit audit) {
      ApprovalRecord requirements = approvals.requirementsApproval(FLOW_ID);
      DesignExportRequest request = DesignExportRequest.all(workspace, requirements);
      List<ArtifactRef> exported = new DesignExportService().export(request);
      FlowStore store = new FlowStore(workspace);
      store.update(flow -> {
         Map<String, Object> data = new LinkedHashMap<>(flow.data());
         data.put("designExport", DesignExportService.exportState(request, binding, audit,
            exported));
         return flow.withData(data);
      });
   }

   private static void writeScreenshot(Workspace workspace, String relative, String content) {
      workspace.replaceAtomic(relative, content.getBytes(StandardCharsets.UTF_8));
   }

   private static ArtifactRef screenshot(Workspace workspace, String relative) {
      byte[] bytes = read(workspace, relative);
      return new ArtifactRef(relative, Sha256.a(bytes), bytes.length);
   }

   private static Map<String, Object> artifactMap(ArtifactRef artifact) {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("path", artifact.path());
      map.put("sha256", artifact.sha256());
      map.put("size", artifact.size());
      return map;
   }

   private static Map<String, Object> parseObject(byte[] bytes) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException("expected a JSON object");
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, value) -> copy.put(String.valueOf(key), value));
      return copy;
   }

   private static byte[] pretty(Object value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   public static byte[] read(Workspace workspace, String relative) {
      try {
         return Files.readAllBytes(workspace.resolve(relative));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   public static List<String> fileNames(Path directory) {
      if (!Files.isDirectory(directory)) {
         return List.of();
      }
      try (var stream = Files.list(directory)) {
         List<String> names = new ArrayList<>();
         stream.forEach(path -> names.add(path.getFileName().toString()));
         names.sort(String::compareTo);
         return List.copyOf(names);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   public record Fixture(Workspace workspace, Path projectRoot, ApprovalRecord approval,
                         CaseApprovalRequest.ExecutionPolicy policy,
                         AuthoringContext context) {
   }
}
