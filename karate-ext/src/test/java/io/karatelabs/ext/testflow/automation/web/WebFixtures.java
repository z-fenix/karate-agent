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
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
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
   public static final String CASE_ID_2 = "WEB-002";
   public static final String CRITERION_1 = "REQ-002/criterion-1";
   public static final String CRITERION_2 = "REQ-002/criterion-2";
   public static final String ASSERTION_1 = "ASSERT-001";
   public static final String ASSERTION_2 = "ASSERT-002";
   public static final String PAGE_URL = "https://app.example.test/orders/ORD-001";
   public static final String PAGE_URL_2 = "https://app.example.test/orders/ORD-002";
   public static final String LOCATOR_1 = "#order-status";
   public static final String LOCATOR_2 = "[data-testid=order-total]";
   public static final String EXPECTED_1 = "Paid";
   public static final String EXPECTED_2 = "$124.00";
   public static final String SCENARIO_ID = "WEB-001-main";
   public static final String CHECK_REF = "automation/checks/WEB-001.js";
   public static final String EVIDENCE_REF = "automation/evidence/WEB-001-authoring-evidence.json";
   public static final String CAPTURE_RUN_ID = "capture-001";
   public static final String SCREENSHOT_1 =
      "runs/" + CAPTURE_RUN_ID + "/screenshots/ASSERT-001.png";
   public static final String SCREENSHOT_2 =
      "runs/" + CAPTURE_RUN_ID + "/screenshots/ASSERT-002.png";
   public static final String CAPTURE_DOM = "runs/" + CAPTURE_RUN_ID + "/dom.html";
   public static final String CAPTURE_META = "runs/" + CAPTURE_RUN_ID + "/meta.json";
   public static final String CAPTURE_PROVENANCE = "runs/" + CAPTURE_RUN_ID
      + "/capture-provenance.json";

   /** Minimal valid 1x1 PNG used by local controlled screenshot fixtures. */
   private static final byte[] PNG = Base64.getDecoder().decode(
      "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   /** Package-private test channel/session registry; the channel constructor is the only seam. */
   private static final Map<AuthoringContext, WebDriverSession> SESSIONS =
      java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());

   private WebFixtures() {
   }

   /** Controlled driver session for service-level tests outside this package. */
   public static WebDriverSession validSession() {
      return FakeWebDriverSession.valid();
   }

   /**
    * Controlled local driver provider for production formal-replay wiring tests. The production
    * service still uses the same {@link WebDriverSessionProvider} seam as the real Robot provider;
    * only the browser process is replaced by the deterministic local session.
    */
   public static WebDriverSessionProvider formalProvider() {
      return new WebDriverSessionProvider() {
         @Override
         public WebDriverSession open(Path projectRoot) {
            return FakeWebDriverSession.valid();
         }

         @Override
         public WebDriverSession open(Path projectRoot, String batchId) {
            return FakeWebDriverSession.valid();
         }
      };
   }

   /** A controlled driver that fails when asked to reach the supplied target. */
   public static WebDriverSession failingAtTarget(String target) {
      return FakeWebDriverSession.failingTarget(target);
   }

   /**
    * A controlled product-red driver that deletes the exact saved check after the replay
    * navigation. Every navigation increments {@code navigations}, proving the driver action ran.
    */
   public static WebDriverSession productRedDeletingCheck(Workspace workspace, String relative,
                                                          AtomicInteger navigations) {
      return FakeWebDriverSession.productRedDeletingCheck(workspace.resolve(relative),
         navigations);
   }

   /** A controlled driver that records every driver {@code act} invocation. */
   public static WebDriverSession recordingActionsSession() {
      return FakeWebDriverSession.valid();
   }

   /** A channel backed by the fixture's package-private test session (never ChannelContext). */
   public static WebBrowserChannel channel(AuthoringContext context) {
      return new WebBrowserChannel(SESSIONS.get(context));
   }

   public static WebBrowserChannel channel(HarnessAuthorGateway gateway,
                                           RecordingAuthoringAdapter recordings,
                                           AuthoringContext context) {
      return new WebBrowserChannel(gateway, recordings, SESSIONS.get(context));
   }

   public static WebBrowserChannel channel(HarnessAuthorGateway gateway,
                                           AuthoringContext context) {
      return new WebBrowserChannel(gateway, null, SESSIONS.get(context));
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
         ASSERTION_1 + " text \"" + EXPECTED_1 + "\" at \"" + LOCATOR_1 + "\"",
         ASSERTION_2 + " text \"" + EXPECTED_2 + "\" at \"" + LOCATOR_2 + "\"",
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

   /** A second T-approved Web case with its own target and scenario. */
   public static CanonicalCase secondApprovedCase() {
      Map<String, Object> metadata = new LinkedHashMap<>(approvedCase().metadata());
      metadata.put("target", PAGE_URL_2);
      metadata.put("sourceCitations", List.of(citation()));
      return new CanonicalCase(CASE_ID_2, "订单", "订单列表", "已登录用户",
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

   /** Exact canonical source for validRecording's two clicks after its leading navigation. */
   public static String recordingCheckSource() {
      String navigation = "Robot.step(\"Reached approved page: " + PAGE_URL + "\", \"pass\");\n";
      String actions = "bot.wait(\"#order-status\");\n"
         + "bot.act(\"#order-status\", \"click\");\n"
         + "bot.wait(\"[data-testid=order-total]\");\n"
         + "bot.act(\"[data-testid=order-total]\", \"click\");\n";
      return directCheckSource().replace(navigation, navigation + actions);
   }

   // ---- page evidence ----

   public static Fixture installAuthoringWorkspace(Path root) {
      return installAuthoringWorkspace(root, List.of(approvedCase()));
   }

   /** Two independently T-approved desktop Web cases for multi-case batch/resource tests. */
   public static Fixture installTwoCaseAuthoringWorkspace(Path root) {
      return installAuthoringWorkspace(root, List.of(approvedCase(), secondApprovedCase()));
   }

   /** A T-approved flow with no desktop Web candidate: no browser may be opened. */
   public static Fixture installAuthoringWorkspaceWithoutEligibleWebCase(Path root) {
      return installAuthoringWorkspace(root, List.of());
   }

   /**
    * Installs the full post-T AUTHORING fixture for the supplied desktop Web cases (the general
    * API cases are approved too but are not Web-eligible).
    */
   public static Fixture installAuthoringWorkspace(Path root, List<CanonicalCase> webCases) {
      return installAuthoringWorkspace(root, webCases, defaultPolicy());
   }

   /** Full post-T flux with an explicit T execution policy for formal-execution wiring tests. */
   public static Fixture installAuthoringWorkspace(Path root, List<CanonicalCase> webCases,
                                                   CaseApprovalRequest.ExecutionPolicy policy) {
      return installAuthoringWorkspace(root, webCases, policy, false);
   }

   /**
    * A post-T flux whose selection contains only the supplied Web cases, so a complete Web formal
    * report can be exported without unrelated unexecuted API cases.
    */
   public static Fixture installWebOnlyAuthoringWorkspace(Path root) {
      return installAuthoringWorkspace(root, List.of(approvedCase()), defaultPolicy(), true);
   }

   private static Fixture installAuthoringWorkspace(Path root, List<CanonicalCase> webCases,
                                                    CaseApprovalRequest.ExecutionPolicy policy,
                                                    boolean webOnlySelection) {
      Path projectRoot = root.toAbsolutePath().normalize();
      DesignFixtures.installCaseReview(projectRoot);
      Workspace workspace = DesignFixtures.workspace();
      ApprovalService approvals = new ApprovalService(projectRoot);

      List<CanonicalCase> cases = new ArrayList<>(DesignFixtures.generalCases());
      cases.addAll(webCases);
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
      java.util.Set<String> webCaseIds = new java.util.LinkedHashSet<>();
      for (CanonicalCase value : webCases) {
         webCaseIds.add(value.caseId());
      }
      for (CanonicalCase value : cases) {
         if (value.formal()) {
            if (!webOnlySelection || webCaseIds.contains(value.caseId())) {
               selected.add(value.caseId());
            }
         } else if (value.candidate()) {
            candidates.add(value.caseId());
         }
      }
      ApprovalRecord approval;
      try {
         String digest = approvals.currentCasesDigest(FLOW_ID, selected, policy);
         CaseApprovalRequest request = new CaseApprovalRequest("tester", "cli", digest,
            audit.nonBlockingFindingIds(), candidates, selected, policy,
            "fixture T approval of the Web authoring case");
         approval = approvals.approveCases(FLOW_ID, request);
         new TestFlowService(projectRoot).resume(FLOW_ID);
      } catch (Exception e) {
         throw new IllegalStateException("cannot install the full Web authoring fixture", e);
      }

      installDefaultCapture(workspace);
      CanonicalCase contextCase = approvedCase();
      if (webCases.isEmpty()) {
         for (CanonicalCase value : cases) {
            if (selected.contains(value.caseId())) {
               contextCase = value;
               break;
            }
         }
      }
      AuthoringContext context = new AuthoringContext(workspace, approval, selected,
         policy, contextCase, AutomationManifest.caseDigest(contextCase),
         ChannelContext.empty());
      SESSIONS.put(context, FakeWebDriverSession.valid());
      return new Fixture(workspace, projectRoot, approval, policy, context);
   }

   public static Map<String, String> defaultTexts() {
      return Map.of(ASSERTION_1, EXPECTED_1, ASSERTION_2, EXPECTED_2);
   }

   public static AuthoringContext withDriverSession(AuthoringContext context,
                                                    WebDriverSession session) {
      Object recording = context.channelContext().protocolAssets().get("recordingRunId");
      Map<String, Object> assets = new LinkedHashMap<>();
      if (recording != null) {
         assets.put("recordingRunId", recording);
      }
      ChannelContext channel = ChannelContext.of(assets, Map.of(), Set.of(), List.of());
      AuthoringContext updated = new AuthoringContext(context.workspace(), context.approval(),
         context.selectedCaseIds(), context.executionPolicy(), context.testCase(),
         context.approvedCaseDigest(), channel);
      SESSIONS.put(updated, session);
      return updated;
   }

   public static CaseApprovalRequest.ExecutionPolicy defaultPolicy() {
      return new CaseApprovalRequest.ExecutionPolicy("staging",
         List.of("app.example.test"), List.of("https"), List.of("cdp"), List.of("qa"),
         List.of(), List.of(), List.of(), "none", 0, 2);
   }

   public static Map<String, Object> pageEvidence(Workspace workspace) {
      installDefaultCapture(workspace);
      return Map.of("captureRunId", CAPTURE_RUN_ID);
   }

   public static AuthoringContext approvedDirectDesignContext(Path root) {
      return installAuthoringWorkspace(root).context();
   }

   /** A context whose "capture" is static prototype markup, not a driver DOM capture. */
   public static AuthoringContext staticPrototypeWithoutRealDom(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      return withDriverSession(fixture.context(), null);
   }

   /** Driver DOM, but one approved assertion has no stable locator: must block, never guess. */
   public static AuthoringContext missingStableLocator(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      return withDriverSession(fixture.context(), FakeWebDriverSession.missingSecondElement());
   }

   /** Capture evidence for a host outside the persisted T execution policy. */
   public static AuthoringContext pageOutsideExecutionPolicy(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      return withDriverSession(fixture.context(), FakeWebDriverSession.appium());
   }

   public static AuthoringContext withRecording(AuthoringContext context, String runId) {
      Map<String, Object> assets = new LinkedHashMap<>(
         context.channelContext().protocolAssets());
      assets.put("recordingRunId", runId);
      ChannelContext channel = ChannelContext.of(assets, Map.of(), Set.of(), List.of());
      AuthoringContext updated = new AuthoringContext(context.workspace(), context.approval(),
         context.selectedCaseIds(), context.executionPolicy(), context.testCase(),
         context.approvedCaseDigest(), channel);
      SESSIONS.put(updated, SESSIONS.get(context));
      return updated;
   }

   /** Capture DOM whose visible text contradicts the approved expected values. */
   public static AuthoringContext captureWithRefundedText(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      return withDriverSession(fixture.context(),
         FakeWebDriverSession.actualText(ASSERTION_1, "Refunded"));
   }

   /** Capture DOM says Paid, while a caller-supplied text map claims something else. */
   public static AuthoringContext captureWithContradictoryTexts(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      return withDriverSession(fixture.context(), FakeWebDriverSession.actualText(
         ASSERTION_1, "Refunded"));
   }

   public static AuthoringContext captureWithEscapingScreenshot(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      return withDriverSession(fixture.context(), FakeWebDriverSession.escapingScreenshot());
   }

   public static AuthoringContext captureWithNavigationMiss(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      return withDriverSession(fixture.context(), FakeWebDriverSession.navigationMiss());
   }

   public static AuthoringContext captureWithNonPngScreenshot(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      return withDriverSession(fixture.context(), FakeWebDriverSession.nonPng());
   }

   /** Capture meta/dom with no channel-owned provenance file. */
   public static AuthoringContext captureWithoutProvenance(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      try {
         Files.deleteIfExists(fixture.workspace().resolve(CAPTURE_PROVENANCE));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
      return fixture.context();
   }

   /** Capture whose harness meta is bound to another flow. */
   public static AuthoringContext captureBoundToAnotherFlow(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      Map<String, Object> meta = parseObject(WebFixtures.read(fixture.workspace(), CAPTURE_META));
      meta.put("flowId", "some-other-flow");
      fixture.workspace().replaceAtomic(CAPTURE_META, pretty(meta));
      return fixture.context();
   }

   /** Driver screenshot path pointing at a different capture run's PNG. */
   public static AuthoringContext captureWithForeignScreenshot(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      return withDriverSession(fixture.context(), FakeWebDriverSession.foreignScreenshot());
   }

   public static AuthoringContext captureWithThrowingReset(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      return withDriverSession(fixture.context(), FakeWebDriverSession.throwingReset());
   }

   public static AuthoringContext captureWithDynamicPage(Path root) {
      Fixture fixture = installAuthoringWorkspace(root);
      return withDriverSession(fixture.context(), FakeWebDriverSession.dynamicPage());
   }

   /** A context whose ChannelContext claims a driver session; it must be ignored. */
   public static AuthoringContext contextWithInjectedSession(Path root,
                                                             WebDriverSession injected) {
      Fixture fixture = installAuthoringWorkspace(root);
      ChannelContext channel = ChannelContext.of(
         Map.of("driverSession", injected), Map.of(), Set.of(), List.of());
      AuthoringContext context = new AuthoringContext(fixture.workspace(), fixture.approval(),
         fixture.context().selectedCaseIds(), fixture.policy(), fixture.context().testCase(),
         fixture.context().approvedCaseDigest(), channel);
      SESSIONS.put(context, null);
      return context;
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
      return checkFile("web-real-", directCheckSource());
   }

   public static Path oneCriterionCheck() {
      return checkFile("web-one-criterion-", directCheckSource().replace(
         "// @req: REQ-002/criterion-1, REQ-002/criterion-2",
         "// @req: REQ-002/criterion-1"));
   }

   private static Path checkFile(String prefix, String source) {
      try {
         Path directory = Files.createTempDirectory(prefix);
         Path check = directory.resolve("real.js");
         Files.writeString(check, source, StandardCharsets.UTF_8);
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
      RunEvidence base = run(realCheck(), "failed", List.of(
         assertion(ASSERTION_1, "failed", EXPECTED_1, "Refunded", ASSERTION_1 + " WEB-001")),
         false, List.of(unit(true, "failed", List.of(ASSERTION_1))));
      return new RunEvidence(base.schema(), base.runId(), base.origin(), base.mode(),
         base.terminalStatus(), base.settled(), base.dryRun(), base.modelInvoked(),
         base.cleanReset(), base.simulated(), base.sourceDigest(), base.approvedCaseDigest(),
         base.target(),
         List.of(unit(false, "failed", List.of(ASSERTION_1, ASSERTION_2))),
         base.executedUnits(), base.assertions(), base.artifacts(), base.attributes());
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
         base.cleanReset(), base.simulated(), "f".repeat(64), base.approvedCaseDigest(),
         base.target(), base.selectedUnits(), base.executedUnits(), base.assertions(),
         base.artifacts(), base.attributes());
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
         true, false, digest, AutomationManifest.caseDigest(approvedCase()),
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
    * Writes a real replayable transcript and harness-produced run metadata, then lets the adapter's
    * trusted binder publish the flow-scoped binding. No caller-authored sidecar is accepted.
    */
   public static String validRecording(Workspace workspace) {
      String runId = "rec-001";
      writeTranscript(workspace, runId, """
         {"type":"human_action","action":"nav","url":"https://app.example.test/orders/ORD-001","locator":""}
         {"type":"human_action","action":"click","locator":"#order-status","url":"https://app.example.test/orders/ORD-001"}
         {"type":"human_action","action":"click","locator":"[data-testid=order-total]","url":"https://app.example.test/orders/ORD-001"}
         """);
      writeRecordingMeta(workspace, runId, PAGE_URL,
         AutomationManifest.caseDigest(approvedCase()), 3);
      writeRecordingCatalog(workspace, runId, "cdp", PAGE_URL);
      RecordingAuthoringAdapter adapter = recordingAdapter(workspace,
         AutomationManifest.caseDigest(approvedCase()));
      if (!adapter.canAuthor(runId)) {
         throw new IllegalStateException("the valid recording fixture did not bind");
      }
      return runId;
   }

   /** A validated recording whose distinct click targets the captured page's second element. */
   public static String recordingWithDistinctActions(Workspace workspace) {
      return validRecording(workspace);
   }

   /** A recording whose click changes the approved status from Pending to Paid. */
   public static String stateChangingRecording(Workspace workspace) {
      String runId = "rec-state-changing";
      writeTranscript(workspace, runId, """
         {"type":"human_action","action":"nav","url":"https://app.example.test/orders/ORD-001","locator":""}
         {"type":"human_action","action":"click","locator":"#reveal","url":"https://app.example.test/orders/ORD-001"}
         """);
      writeRecordingMeta(workspace, runId, PAGE_URL,
         AutomationManifest.caseDigest(approvedCase()), 2);
      writeRecordingCatalog(workspace, runId, "cdp", PAGE_URL);
      return runId;
   }

   /** A trusted recording with a recognized raw secret in one replayable action field. */
   public static String recordingWithActionSecret(Workspace workspace, String field) {
      String secret = "sk-proj-1234567890abcdef";
      String runId = "rec-secret-" + field;
      String action = switch (field) {
         case "value" -> "{\"type\":\"human_action\",\"action\":\"type\","
            + "\"locator\":\"#order-status\",\"value\":\"" + secret + "\",\"url\":\"" + PAGE_URL
            + "\"}";
         case "key" -> "{\"type\":\"human_action\",\"action\":\"key\","
            + "\"locator\":\"#order-status\",\"key\":\"" + secret + "\",\"url\":\"" + PAGE_URL
            + "\"}";
         case "url" -> "{\"type\":\"human_action\",\"action\":\"click\","
            + "\"locator\":\"#order-status\",\"url\":\"" + PAGE_URL + "?token=" + secret + "\"}";
         default -> throw new IllegalArgumentException("unsupported secret action field: " + field);
      };
      writeTranscript(workspace, runId, action + "\n");
      writeRecordingMeta(workspace, runId, PAGE_URL,
         AutomationManifest.caseDigest(approvedCase()), 1);
      writeRecordingCatalog(workspace, runId, "cdp", PAGE_URL);
      return runId;
   }

   /**
    * A complete, otherwise valid recording whose recorded action targets a stable locator that is
    * absent from the captured page. The channel must reject it rather than inventing an oracle.
    */
   public static String recordingWithActionOutsideDom(Workspace workspace) {
      String runId = "rec-bad-action";
      writeTranscript(workspace, runId, """
         {"type":"human_action","action":"nav","url":"https://app.example.test/orders/ORD-001","locator":""}
         {"type":"human_action","action":"click","locator":"#not-on-the-page","url":"https://app.example.test/orders/ORD-001"}
         """);
      writeRecordingMeta(workspace, runId, PAGE_URL,
         AutomationManifest.caseDigest(approvedCase()), 2);
      writeRecordingCatalog(workspace, runId, "cdp", PAGE_URL);
      return runId;
   }

   /** A file that merely claims to be a recording: no meta and no replayable human_action rows. */
   public static String fabricatedRecording(Workspace workspace) {
      String runId = "rec-fake";
      writeTranscript(workspace, runId, """
         {"type":"annotation","text":"pretend this is a recording"}
         {"type":"model_note","action":"click","locator":"#order-status"}
         """);
      return runId;
   }

   /**
    * A fully self-consistent caller-authored transcript plus old sidecar: no harness meta.json and
    * no trusted flow binding, so it must not authorize the harness.
    */
   public static String fullySelfConsistentFabricatedRecording(Workspace workspace) {
      String runId = "rec-self";
      writeTranscript(workspace, runId, """
         {"type":"human_action","action":"nav","url":"https://app.example.test/orders/ORD-001","locator":""}
         {"type":"human_action","action":"click","locator":"#order-status","url":"https://app.example.test/orders/ORD-001"}
         """);
      return runId;
   }

   /** A real transcript whose trusted binding no longer matches the current bytes. */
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

   /** Harness meta bound to a different approved case digest. */
   public static String unboundRecording(Workspace workspace) {
      String runId = "rec-unbound";
      writeTranscript(workspace, runId, """
         {"type":"human_action","action":"click","locator":"#order-status","url":"https://app.example.test/orders/ORD-001"}
         """);
      writeRecordingMeta(workspace, runId, PAGE_URL, "0".repeat(64), 1);
      return runId;
   }

   /** A replayable transcript whose click locator is not a stable id/attribute. */
   public static String unstableLocatorRecording(Workspace workspace) {
      String runId = "rec-unstable";
      writeTranscript(workspace, runId, """
         {"type":"human_action","action":"click","locator":"[garbage","url":"https://app.example.test/orders/ORD-001"}
         """);
      writeRecordingMeta(workspace, runId, PAGE_URL,
         AutomationManifest.caseDigest(approvedCase()), 1);
      writeRecordingCatalog(workspace, runId, "cdp", PAGE_URL);
      return runId;
   }

   /** Nav-only transcript is not a replayable recording for authoring. */
   public static String navOnlyRecording(Workspace workspace) {
      String runId = "rec-nav-only";
      writeTranscript(workspace, runId, """
         {"type":"human_action","action":"nav","url":"https://app.example.test/orders/ORD-001","locator":""}
         """);
      writeRecordingMeta(workspace, runId, PAGE_URL,
         AutomationManifest.caseDigest(approvedCase()), 1);
      writeRecordingCatalog(workspace, runId, "cdp", PAGE_URL);
      return runId;
   }

   /** Meta whose target is not the exact approved target. */
   public static String wrongTargetRecording(Workspace workspace) {
      String runId = "rec-wrong-target";
      writeTranscript(workspace, runId, """
         {"type":"human_action","action":"click","locator":"#order-status","url":"https://app.example.test/orders/OTHER"}
         """);
      writeRecordingMeta(workspace, runId, "https://app.example.test/orders/OTHER",
         AutomationManifest.caseDigest(approvedCase()), 1);
      writeRecordingCatalog(workspace, runId, "cdp",
         "https://app.example.test/orders/OTHER");
      return runId;
   }

   /** Meta declares a replayable-action count that does not match the transcript. */
   public static String countMismatchRecording(Workspace workspace) {
      String runId = "rec-count";
      writeTranscript(workspace, runId, """
         {"type":"human_action","action":"click","locator":"#order-status","url":"https://app.example.test/orders/ORD-001"}
         """);
      writeRecordingMeta(workspace, runId, PAGE_URL,
         AutomationManifest.caseDigest(approvedCase()), 999);
      writeRecordingCatalog(workspace, runId, "cdp", PAGE_URL);
      return runId;
   }

   /** A fabricated meta with an arbitrary schema must not bind. */
   public static String fabricatedMetaRecording(Workspace workspace) {
      String runId = "rec-made-up-meta";
      writeTranscript(workspace, runId, """
         {"type":"human_action","action":"click","locator":"#order-status","url":"https://app.example.test/orders/ORD-001"}
         """);
      Map<String, Object> meta = new LinkedHashMap<>();
      meta.put("schema", "totally-made-up");
      meta.put("runId", runId);
      meta.put("flowId", FLOW_ID);
      meta.put("caseId", CASE_ID);
      meta.put("approvedCaseDigest", AutomationManifest.caseDigest(approvedCase()));
      meta.put("kind", "record");
      meta.put("status", "completed");
      meta.put("finishedMs", 2L);
      meta.put("provider", "cdp");
      meta.put("target", PAGE_URL);
      meta.put("startUrl", PAGE_URL);
      meta.put("replayableActions", 1);
      workspace.replaceAtomic("runs/" + runId + "/meta.json", pretty(meta));
      return runId;
   }

   public static RecordingAuthoringAdapter recordingAdapter(Workspace workspace,
                                                            String approvedDigest) {
      return new RecordingAuthoringAdapter(workspace, FLOW_ID, CASE_ID, approvedDigest, PAGE_URL,
         defaultPolicy(), new RunStoreRecordingCatalog(workspace, FLOW_ID, CASE_ID, approvedDigest,
            PAGE_URL, defaultPolicy()));
   }

   public static RecordingAuthoringAdapter recordingAdapter(Workspace workspace, String flowId,
                                                            String caseId, String approvedDigest) {
      return new RecordingAuthoringAdapter(workspace, flowId, caseId, approvedDigest, PAGE_URL,
         defaultPolicy(), new RunStoreRecordingCatalog(workspace, flowId, caseId, approvedDigest,
            PAGE_URL, defaultPolicy()));
   }

   private static void writeTranscript(Workspace workspace, String runId, String transcript) {
      workspace.replaceAtomic("runs/" + runId + "/transcript.jsonl",
         transcript.getBytes(StandardCharsets.UTF_8));
   }

   private static void writeRecordingMeta(Workspace workspace, String runId, String target,
                                          String approvedDigest, int declaredReplayable) {
      Map<String, Object> meta = new LinkedHashMap<>();
      meta.put("schema", "karate-test-flow-web-recording/v1");
      meta.put("runId", runId);
      meta.put("flowId", FLOW_ID);
      meta.put("caseId", CASE_ID);
      meta.put("approvedCaseDigest", approvedDigest);
      meta.put("kind", "record");
      meta.put("mode", "live");
      // A real Recording.stop marker is written while the parent live run is still running.
      meta.put("status", "running");
      meta.put("startedMs", 1L);
      meta.put("provider", "cdp");
      meta.put("target", target);
      meta.put("startUrl", target);
      meta.put("replayableActions", declaredReplayable);
      workspace.replaceAtomic("runs/" + runId + "/meta.json", pretty(meta));
   }

   private static void writeRecordingCatalog(Workspace workspace, String runId, String provider,
                                             String startUrl) {
      byte[] transcript = read(workspace, "runs/" + runId + "/transcript.jsonl");
      byte[] meta = read(workspace, "runs/" + runId + "/meta.json");
      int replayable = 0;
      for (String line : new String(transcript, StandardCharsets.UTF_8).split("\\R")) {
         if (line.isBlank() || !line.contains("\"human_action\"")) {
            continue;
         }
         replayable++;
      }
      Map<String, Object> catalog = new LinkedHashMap<>();
      catalog.put("schema", RunStoreRecordingCatalog.CATALOG_SCHEMA);
      catalog.put("producer", RunStoreRecordingCatalog.CATALOG_PRODUCER);
      catalog.put("runId", runId);
      catalog.put("status", RunStoreRecordingCatalog.STATUS_STOPPED);
      catalog.put("recordingStatus", RunStoreRecordingCatalog.STATUS_STOPPED);
      catalog.put("stoppedMs", 2L);
      catalog.put("flowId", FLOW_ID);
      catalog.put("caseId", CASE_ID);
      catalog.put("approvedCaseDigest", AutomationManifest.caseDigest(approvedCase()));
      catalog.put("provider", provider);
      catalog.put("startUrl", startUrl);
      catalog.put("replayableActions", replayable);
      catalog.put("transcript", Map.of("sha256", Sha256.a(transcript), "size",
         (long) transcript.length));
      Map<String, Object> metaBinding = new LinkedHashMap<>();
      metaBinding.put("sha256", Sha256.a(meta));
      metaBinding.put("size", (long) meta.length);
      metaBinding.put("bindingSha256",
         io.karatelabs.ext.common.RecordingMetadata.bindingSha256(parseObject(meta)));
      catalog.put("meta", metaBinding);
      workspace.replaceAtomic("runs/" + runId + "/recording-catalog.json", pretty(catalog));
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

   public static void installDefaultCapture(Workspace workspace) {
      installCapture(workspace, "capture", PAGE_URL, defaultDom(), defaultLocators(), null,
         true, "cdp");
   }

   public static String defaultDom() {
      return "<html><body><h1>Order ORD-001</h1>"
         + "<span id=\"order-status\">Paid</span>"
         + "<span data-testid=\"order-total\">$124.00</span></body></html>";
   }

   public static Map<String, String> defaultLocators() {
      return Map.of(ASSERTION_1, LOCATOR_1, ASSERTION_2, LOCATOR_2);
   }

   /**
    * Writes one real, structurally validated capture run. Production capture is produced by the
    * authorized desktop driver; these fixtures model the same persisted layout locally.
    */
   public static void installCapture(Workspace workspace, String kind, String target, String dom,
                                     Map<String, String> locators, Map<String, String> texts,
                                     boolean navigationReached, String provider) {
      workspace.replaceAtomic("runs/" + CAPTURE_RUN_ID + "/dom.html",
         dom.getBytes(StandardCharsets.UTF_8));
      List<ArtifactRef> screenshots = new ArrayList<>();
      for (String relative : List.of(SCREENSHOT_1, SCREENSHOT_2)) {
         workspace.replaceAtomic(relative, PNG);
         screenshots.add(screenshot(workspace, relative));
      }
      Map<String, Object> meta = new LinkedHashMap<>();
      meta.put("schema", "karate-test-flow-web-capture/v1");
      meta.put("runId", CAPTURE_RUN_ID);
      meta.put("flowId", FLOW_ID);
      meta.put("caseId", CASE_ID);
      meta.put("approvedCaseDigest", AutomationManifest.caseDigest(approvedCase()));
      meta.put("kind", kind);
      meta.put("status", "completed");
      meta.put("startedMs", 1L);
      meta.put("finishedMs", 2L);
      meta.put("provider", provider);
      meta.put("target", target);
      meta.put("startUrl", target);
      meta.put("navigation", Map.of("to", target, "reached", navigationReached,
         "title", "Order ORD-001"));
      meta.put("dom", artifactMap(screenshot(workspace, CAPTURE_DOM)));
      meta.put("locators", locators);
      if (texts != null) {
         meta.put("texts", texts);
      }
      List<Map<String, Object>> screenshotMaps = new ArrayList<>();
      for (ArtifactRef artifact : screenshots) {
         screenshotMaps.add(artifactMap(artifact));
      }
      meta.put("screenshots", screenshotMaps);
      workspace.replaceAtomic(CAPTURE_META, pretty(meta));
      WebCaptureRecorder.record(workspace, CAPTURE_RUN_ID, approvedCase(), provider, target, dom,
         "Order ORD-001", locators, texts, navigationReached, screenshots);
   }

   public static void writeNonPngScreenshot(Workspace workspace) {
      workspace.replaceAtomic(SCREENSHOT_1, "not an image".getBytes(StandardCharsets.UTF_8));
      Map<String, Object> meta = parseObject(read(workspace, CAPTURE_META));
      List<Map<String, Object>> screenshots = new ArrayList<>();
      for (String relative : List.of(SCREENSHOT_1, SCREENSHOT_2)) {
         screenshots.add(artifactMap(screenshot(workspace, relative)));
      }
      meta.put("screenshots", screenshots);
      workspace.replaceAtomic(CAPTURE_META, pretty(meta));
      List<ArtifactRef> refs = new ArrayList<>();
      for (String relative : List.of(SCREENSHOT_1, SCREENSHOT_2)) {
         refs.add(screenshot(workspace, relative));
      }
      WebCaptureRecorder.record(workspace, CAPTURE_RUN_ID, approvedCase(), "cdp", PAGE_URL,
         defaultDom(), "Order ORD-001", defaultLocators(), null, true, refs);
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
