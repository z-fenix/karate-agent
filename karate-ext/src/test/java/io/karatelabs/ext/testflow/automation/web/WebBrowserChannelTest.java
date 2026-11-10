package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.max.run.MaxWorkspace;
import io.karatelabs.ext.testflow.automation.AuthoringContext;
import io.karatelabs.ext.testflow.automation.AuthoringResult;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.AutomationManifestValidator;
import io.karatelabs.ext.testflow.automation.ChannelCapabilities;
import io.karatelabs.ext.testflow.automation.ChannelContext;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Direct and recording-backed desktop Web authoring: driver DOM/text evidence, deterministic saved
 * checks, current-T revalidation, confined writes and honest evidence.
 */
public class WebBrowserChannelTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   @Test
   public void directDesignAuthorsRealDomCheckWithoutFabricatedRecording() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("direct").toPath());
      WebBrowserChannel webChannel = new WebBrowserChannel();

      AuthoringResult result = webChannel.author(fixture.context());

      assertFalse(result.usedRecording());
      assertTrue(Files.exists(fixture.workspace().resolve(result.manifest().scriptRef())));
      assertEquals(WebFixtures.finalSourceDigest(), result.manifest().sourceDigest());
      assertEquals(WebFixtures.CHECK_REF, result.manifest().scriptRef());
      assertEquals(AutomationManifest.IMPLEMENTED, result.manifest().automationStatus());
      assertEquals(AutomationManifest.NOT_VALIDATED, result.manifest().technicalValidation());
      assertEquals(AuthoringResult.CANDIDATE_YES, result.automationCandidate());
      assertTrue("manifest must validate",
         new AutomationManifestValidator().validate(result.manifest()).isEmpty());
      assertEquals(WebFixtures.SCENARIO_ID, result.manifest().scenarioStableIds().get(0));
      assertEquals(List.of(WebFixtures.ASSERTION_1, WebFixtures.ASSERTION_2),
         result.manifest().assertionIds());
      assertEquals(List.of(WebFixtures.CRITERION_1, WebFixtures.CRITERION_2),
         result.manifest().requirementCriteria());
   }

   @Test
   public void robotStepOrStaticPrototypeButtonIsNotAnAssertion() throws Exception {
      assertTrue(new RobotEvidenceMapper()
         .map(WebFixtures.approvedCase(), WebFixtures.stepOnlyCheck(), WebFixtures.greenRun())
         .missingAssertionIds().contains("ASSERT-001"));
      AuthoringContext prototype = WebFixtures.staticPrototypeWithoutRealDom(
         temp.newFolder("prototype").toPath());
      assertEquals(AuthoringResult.CANDIDATE_BLOCKED,
         new WebBrowserChannel().author(prototype).automationCandidate());
   }

   @Test
   public void staticPrototypeWithoutDriverCaptureIsBlocked() throws Exception {
      AuthoringContext context = WebFixtures.staticPrototypeWithoutRealDom(
         temp.newFolder("static").toPath());

      AuthoringResult result = new WebBrowserChannel().author(context);

      assertEquals(AuthoringResult.CANDIDATE_BLOCKED, result.automationCandidate());
      assertEquals(AutomationManifest.NOT_IMPLEMENTED, result.manifest().automationStatus());
      assertTrue(result.manifest().scriptRef().isEmpty());
      assertTrue(result.manifest().limitations().toString(),
         result.manifest().limitations().toString().contains("capture"));
      assertEquals(List.of(), WebFixtures.fileNames(
         context.workspace().root().resolve("automation/checks")));
   }

   @Test
   public void missingStableLocatorBlocksInsteadOfSubstitutingMarkup() throws Exception {
      AuthoringContext context = WebFixtures.missingStableLocator(
         temp.newFolder("locator").toPath());

      AuthoringResult result = new WebBrowserChannel().author(context);

      assertEquals(AuthoringResult.CANDIDATE_BLOCKED, result.automationCandidate());
      assertEquals(AutomationManifest.NOT_IMPLEMENTED, result.manifest().automationStatus());
      assertTrue(result.manifest().limitations().toString(),
         result.manifest().limitations().toString().contains("ASSERT-002"));
      assertEquals(List.of(), WebFixtures.fileNames(
         context.workspace().root().resolve("automation/checks")));
   }

   @Test
   public void domTextAndContradictoryCallerTextsCannotFabricateAGreenAssertion()
      throws Exception {
      AuthoringContext context = WebFixtures.captureWithContradictoryTexts(
         temp.newFolder("dom-contradiction").toPath());

      AuthoringResult result = new WebBrowserChannel().author(context);

      assertEquals(AuthoringResult.CANDIDATE_BLOCKED, result.automationCandidate());
      assertEquals(AutomationManifest.NOT_IMPLEMENTED, result.manifest().automationStatus());
      assertEquals(List.of(), WebFixtures.fileNames(
         context.workspace().root().resolve("automation/checks")));
   }

   @Test
   public void capturedDomTextDrivesActualsEvenWhenItDisagreesWithTheApprovedValue()
      throws Exception {
      AuthoringContext context = WebFixtures.captureWithRefundedText(
         temp.newFolder("dom-actual").toPath());
      WebFixtures.Fixture fixture = new WebFixtures.Fixture(context.workspace(), null,
         context.approval(), context.executionPolicy(), context);

      AuthoringResult result = new WebBrowserChannel().author(context);

      assertEquals(AutomationManifest.IMPLEMENTED, result.manifest().automationStatus());
      assertEquals(AutomationManifest.NOT_VALIDATED, result.manifest().technicalValidation());
      Map<String, Object> run = evidenceMap(fixture, result.manifest().evidenceRef());
      assertEquals(RunEvidence.ORIGIN_CAPTURED, run.get("origin"));
      assertEquals(RunEvidence.STATUS_CAPTURED, run.get("terminalStatus"));
      assertEquals(Boolean.FALSE, run.get("settled"));
      assertEquals(Boolean.FALSE, run.get("cleanReset"));
      assertEquals(Boolean.TRUE, run.get("simulated"));
      List<?> assertions = (List<?>) run.get("assertions");
      Map<?, ?> first = (Map<?, ?>) assertions.get(0);
      assertEquals("Refunded", first.get("actual"));
      assertEquals("failed", first.get("status"));
      assertEquals(Boolean.FALSE, first.get("executed"));
      assertTrue(((List<?>) run.get("executedUnits")).isEmpty());
   }

   @Test
   public void nonPngScreenshotEvidenceIsBlocked() throws Exception {
      AuthoringContext context = WebFixtures.captureWithNonPngScreenshot(
         temp.newFolder("non-png").toPath());

      AuthoringResult result = new WebBrowserChannel().author(context);

      assertEquals(AuthoringResult.CANDIDATE_BLOCKED, result.automationCandidate());
      assertEquals(List.of(), WebFixtures.fileNames(
         context.workspace().root().resolve("automation/checks")));
   }

   @Test
   public void navigationMissIsBlockedBeforePublication() throws Exception {
      AuthoringContext context = WebFixtures.captureWithNavigationMiss(
         temp.newFolder("nav-miss").toPath());

      AuthoringResult result = new WebBrowserChannel().author(context);

      assertEquals(AuthoringResult.CANDIDATE_BLOCKED, result.automationCandidate());
      assertEquals(List.of(), WebFixtures.fileNames(
         context.workspace().root().resolve("automation/checks")));
   }

   @Test
   public void directDesignIsDeterministicAndWritesReadBackEvidenceAndScreenshots()
      throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("deterministic").toPath());
      WebBrowserChannel channel = new WebBrowserChannel();

      AuthoringResult first = channel.author(fixture.context());
      AuthoringResult second = channel.author(fixture.context());

      assertEquals(first.manifest().sourceDigest(), second.manifest().sourceDigest());
      byte[] saved = WebFixtures.read(fixture.workspace(), first.manifest().scriptRef());
      assertEquals(WebFixtures.finalSourceDigest(), Sha256.a(saved));
      assertEquals(WebFixtures.directCheckSource(), new String(saved, StandardCharsets.UTF_8));
      assertFalse(first.manifest().evidenceRef().isEmpty());

      byte[] evidenceBytes = WebFixtures.read(fixture.workspace(),
         first.manifest().evidenceRef());
      assertTrue(first.artifacts().stream().anyMatch(artifact -> artifact.path()
         .equals(first.manifest().evidenceRef())
         && artifact.sha256().equals(Sha256.a(evidenceBytes))));
      Map<String, Object> evidence = evidenceMap(fixture, first.manifest().evidenceRef());
      assertEquals(RunEvidence.ORIGIN_CAPTURED, evidence.get("origin"));
      assertEquals(WebFixtures.finalSourceDigest(), evidence.get("sourceDigest"));
      assertEquals(Boolean.FALSE, evidence.get("settled"));
      assertEquals(Boolean.TRUE, evidence.get("simulated"));

      assertTrue("check artifact must be published",
         first.artifacts().stream().anyMatch(artifact -> artifact.path()
            .equals(first.manifest().scriptRef()) && artifact.sha256()
            .equals(first.manifest().sourceDigest())));
      assertTrue("screenshot artifacts must be published",
         first.artifacts().stream().anyMatch(artifact ->
            artifact.path().equals(WebFixtures.SCREENSHOT_1)));
      assertTrue(Files.isRegularFile(fixture.workspace().resolve(WebFixtures.SCREENSHOT_1)));
   }

   @Test
   public void authoringReReadsPersistedTAndCurrentCaseBeforeWriting() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("stale-case").toPath());
      WebFixtures.changeCurrentExpectedResult(fixture.workspace(), "1. 订单状态显示 Refunded");

      assertThrows(SecurityException.class, () -> new WebBrowserChannel().author(fixture.context()));
      assertEquals(List.of(), WebFixtures.fileNames(
         fixture.workspace().root().resolve("automation/checks")));
   }

   @Test
   public void aConstructedApprovalIsNotAuthorization() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("forged").toPath());
      ApprovalRecord forged = new ApprovalRecord("forged-approval", ApprovalRecord.KIND_CASES,
         "qa", "cli", "2026-11-10T00:00:00Z", "f".repeat(64), fixture.approval().snapshot());
      AuthoringContext forgedContext = new AuthoringContext(fixture.workspace(), forged,
         List.of(WebFixtures.CASE_ID), fixture.policy(), WebFixtures.approvedCase(),
         AutomationManifest.caseDigest(WebFixtures.approvedCase()),
         fixture.context().channelContext());

      assertThrows(SecurityException.class,
         () -> new WebBrowserChannel().author(forgedContext));
      assertEquals(List.of(), WebFixtures.fileNames(
         fixture.workspace().root().resolve("automation/checks")));
   }

   @Test
   public void pageOutsideTheExecutionPolicyIsRejectedBeforeWriting() throws Exception {
      AuthoringContext context = WebFixtures.pageOutsideExecutionPolicy(
         temp.newFolder("target").toPath());

      assertThrows(SecurityException.class, () -> new WebBrowserChannel().author(context));
      assertEquals(List.of(), WebFixtures.fileNames(
         context.workspace().root().resolve("automation/checks")));
   }

   @Test
   public void recordingAdapterRejectsFabricatedStaleUnboundAndUnstableRecordings()
      throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("recordings").toPath());
      RecordingAuthoringAdapter adapter = RecordingAuthoringAdapter.of(fixture.context());

      assertTrue(adapter.canAuthor(WebFixtures.validRecording(fixture.workspace())));
      assertFalse(adapter.canAuthor(WebFixtures.fabricatedRecording(fixture.workspace())));
      assertFalse(adapter.canAuthor(
         WebFixtures.fullySelfConsistentFabricatedRecording(fixture.workspace())));
      assertFalse(adapter.canAuthor("does-not-exist"));
      assertFalse(adapter.canAuthor("../escape"));

      WebFixtures.Fixture unstable = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("unstable").toPath());
      String unstableId = WebFixtures.unstableLocatorRecording(unstable.workspace());
      assertFalse(RecordingAuthoringAdapter.of(unstable.context()).bind(unstableId));
      assertFalse(RecordingAuthoringAdapter.of(unstable.context()).canAuthor(unstableId));

      WebFixtures.Fixture navOnly = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("nav-only").toPath());
      String navOnlyId = WebFixtures.navOnlyRecording(navOnly.workspace());
      assertFalse(RecordingAuthoringAdapter.of(navOnly.context()).bind(navOnlyId));
      assertFalse(RecordingAuthoringAdapter.of(navOnly.context()).canAuthor(navOnlyId));

      WebFixtures.Fixture wrongTarget = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("wrong-target").toPath());
      String wrongTargetId = WebFixtures.wrongTargetRecording(wrongTarget.workspace());
      assertFalse(RecordingAuthoringAdapter.of(wrongTarget.context()).bind(wrongTargetId));

      WebFixtures.Fixture count = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("count").toPath());
      String countId = WebFixtures.countMismatchRecording(count.workspace());
      assertFalse(RecordingAuthoringAdapter.of(count.context()).bind(countId));
   }

   @Test
   public void staleAndUnboundRecordingEvidenceFailsClosed() throws Exception {
      WebFixtures.Fixture stale = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("stale-record").toPath());
      String staleId = WebFixtures.staleRecording(stale.workspace());
      assertFalse(RecordingAuthoringAdapter.of(stale.context()).canAuthor(staleId));

      WebFixtures.Fixture unbound = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("unbound-record").toPath());
      String unboundId = WebFixtures.unboundRecording(unbound.workspace());
      assertFalse(RecordingAuthoringAdapter.of(unbound.context()).canAuthor(unboundId));
   }

   @Test
   public void validRecordingUsesTheHarnessAuthorJsapiAndHonestProvenance()
      throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("recording-author").toPath());
      String runId = WebFixtures.validRecording(fixture.workspace());
      HarnessAuthorGateway gateway = (recordingRunId, options) -> {
         assertEquals(Boolean.FALSE, options.get("overwrite"));
         Path checks = MaxWorkspace.checksDir(fixture.workspace().root());
         try {
            Files.createDirectories(checks);
            Files.writeString(checks.resolve(WebFixtures.CASE_ID + ".js"),
               WebFixtures.directCheckSource(), StandardCharsets.UTF_8);
         } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
         }
         return Map.of("runId", recordingRunId, "status", "completed", "changed", true,
            "check", WebFixtures.CASE_ID + ".js");
      };
      AuthoringContext context = WebFixtures.withRecording(fixture.context(), runId);

      AuthoringResult result = new WebBrowserChannel(gateway).author(context);

      assertTrue(result.usedRecording());
      assertEquals(WebFixtures.CHECK_REF, result.manifest().scriptRef());
      assertEquals(WebFixtures.finalSourceDigest(), result.manifest().sourceDigest());
      assertEquals(new String(WebFixtures.read(fixture.workspace(),
         result.manifest().scriptRef()), StandardCharsets.UTF_8),
         WebFixtures.directCheckSource());
      assertFalse("the staged harness check must not remain",
         Files.exists(MaxWorkspace.checksDir(fixture.workspace().root())
            .resolve(WebFixtures.CASE_ID + ".js")));
      Map<String, Object> evidence = evidenceMap(fixture, result.manifest().evidenceRef());
      assertEquals(RunEvidence.ORIGIN_RECORDING, evidence.get("origin"));
      assertEquals(Boolean.TRUE, evidence.get("modelInvoked"));
      assertEquals(Boolean.FALSE, evidence.get("cleanReset"));
      assertEquals("rec-001", evidence.get("runId"));
   }

   @Test
   public void harnessFailedOrUnchangedOutputIsBlockedWithoutResidue() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("harness-failed").toPath());
      String runId = WebFixtures.validRecording(fixture.workspace());
      Path staged = MaxWorkspace.checksDir(fixture.workspace().root())
         .resolve(WebFixtures.CASE_ID + ".js");
      Files.createDirectories(staged.getParent());
      Files.writeString(staged, WebFixtures.directCheckSource(), StandardCharsets.UTF_8);
      HarnessAuthorGateway gateway = (recordingRunId, options) ->
         Map.of("status", "failed", "changed", false);
      AuthoringContext context = WebFixtures.withRecording(fixture.context(), runId);

      AuthoringResult result = new WebBrowserChannel(gateway).author(context);

      assertEquals(AuthoringResult.CANDIDATE_BLOCKED, result.automationCandidate());
      assertEquals(AutomationManifest.NOT_IMPLEMENTED, result.manifest().automationStatus());
      assertEquals(List.of(), WebFixtures.fileNames(
         context.workspace().root().resolve("automation/checks")));
   }

   @Test
   public void genericHarnessOutputWithoutTestFlowOracleIsBlocked() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("generic-harness").toPath());
      String runId = WebFixtures.validRecording(fixture.workspace());
      String generic = """
         bot.go("https://app.example.test/orders/ORD-001");
         bot.act("#order-status", "click");
         Robot.step("clicked", "pass");
         """;
      HarnessAuthorGateway gateway = (recordingRunId, options) -> {
         Path checks = MaxWorkspace.checksDir(fixture.workspace().root());
         try {
            Files.createDirectories(checks);
            Files.writeString(checks.resolve(WebFixtures.CASE_ID + ".js"), generic,
               StandardCharsets.UTF_8);
         } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
         }
         return Map.of("runId", recordingRunId, "status", "completed", "changed", true,
            "check", WebFixtures.CASE_ID + ".js");
      };
      AuthoringContext context = WebFixtures.withRecording(fixture.context(), runId);

      AuthoringResult result = new WebBrowserChannel(gateway).author(context);

      assertEquals(AuthoringResult.CANDIDATE_BLOCKED, result.automationCandidate());
      assertEquals(List.of(), WebFixtures.fileNames(
         context.workspace().root().resolve("automation/checks")));
   }

   @Test
   public void recordingOnlyUnauthorizedNavigationIsBlocked() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("evil-recording").toPath());
      String runId = WebFixtures.validRecording(fixture.workspace());
      String evil = WebFixtures.directCheckSource()
         .replace("var pageUrl = \"" + WebFixtures.PAGE_URL + "\";",
            "var pageUrl = \"https://evil.example.test/orders/ORD-001\";")
         .replace("bot.go(pageUrl);",
            "bot.go(\"https://evil.example.test/orders/ORD-001\");");
      HarnessAuthorGateway gateway = (recordingRunId, options) -> {
         Path checks = MaxWorkspace.checksDir(fixture.workspace().root());
         try {
            Files.createDirectories(checks);
            Files.writeString(checks.resolve(WebFixtures.CASE_ID + ".js"), evil,
               StandardCharsets.UTF_8);
         } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
         }
         return Map.of("runId", recordingRunId, "status", "completed", "changed", true,
            "check", WebFixtures.CASE_ID + ".js");
      };
      AuthoringContext context = WebFixtures.withRecording(fixture.context(), runId);

      AuthoringResult result = new WebBrowserChannel(gateway).author(context);

      assertEquals(AuthoringResult.CANDIDATE_BLOCKED, result.automationCandidate());
      assertEquals(List.of(), WebFixtures.fileNames(
         context.workspace().root().resolve("automation/checks")));
   }

   @Test
   public void aDifferentScenarioIdOrCommentedNavigationCannotBePublished() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("scenario").toPath());
      String otherScenario = WebFixtures.directCheckSource()
         .replace("@scenario: WEB-001-main", "@scenario: OTHER-main");
      assertFalse(publishCandidate(fixture.context(), otherScenario).manifest()
         .automationStatus().equals(AutomationManifest.IMPLEMENTED));

      String commentedNavigation = WebFixtures.directCheckSource()
         .replace("bot.go(pageUrl);", "// bot.go(pageUrl);");
      assertFalse(publishCandidate(fixture.context(), commentedNavigation).manifest()
         .automationStatus().equals(AutomationManifest.IMPLEMENTED));
   }

   @Test
   public void rawSecretInSourceIsBlocked() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("secret").toPath());
      String secret = WebFixtures.directCheckSource()
         .replace("\"Paid\"", "\"AIzaSyD-1234567890abcdef\"");
      AuthoringResult result = publishCandidate(fixture.context(), secret);
      assertEquals(AutomationManifest.NOT_IMPLEMENTED, result.manifest().automationStatus());
   }

   @Test
   public void screenshotEvidenceOutsideTheCaptureRunIsBlocked() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("escape").toPath());
      Map<String, Object> meta = parse(WebFixtures.read(fixture.workspace(),
         WebFixtures.CAPTURE_META));
      meta.put("screenshots", List.of(Map.of(
         "path", "../escape.png", "sha256", "0".repeat(64), "size", 1)));
      fixture.workspace().replaceAtomic(WebFixtures.CAPTURE_META,
         (Json.of(meta).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8));

      AuthoringResult result = new WebBrowserChannel().author(fixture.context());

      assertEquals(AuthoringResult.CANDIDATE_BLOCKED, result.automationCandidate());
      assertEquals(List.of(), WebFixtures.fileNames(
         fixture.workspace().root().resolve("automation/checks")));
   }

   @Test
   public void symlinkedCaptureArtifactOutsideTheWorkspaceIsRejected() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("symlink").toPath());
      Path outside = temp.newFile("outside-dom.html").toPath();
      Files.writeString(outside, WebFixtures.defaultDom(), StandardCharsets.UTF_8);
      Path dom = fixture.workspace().resolve(WebFixtures.CAPTURE_DOM);
      Files.delete(dom);
      Files.createSymbolicLink(dom, outside);

      AuthoringResult result = new WebBrowserChannel().author(fixture.context());
      assertEquals(AuthoringResult.CANDIDATE_BLOCKED, result.automationCandidate());
      assertEquals(List.of(), WebFixtures.fileNames(
         fixture.workspace().root().resolve("automation/checks")));
   }

   @Test
   public void stageExtensionBindsOnlyWebAndValidatesRestrictedCandidates() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("extension").toPath());
      WebAuthoringExtension extension = new WebAuthoringExtension(fixture.context());

      Map<String, Object> bindings = extension.bindings();
      assertTrue(bindings.containsKey("Web"));
      assertFalse("the stage extension must not bind Robot/bot", bindings.containsKey("Robot"));
      assertFalse(bindings.containsKey("bot"));
      assertFalse(bindings.containsKey("Harness"));
      assertFalse(bindings.containsKey("Shell"));

      io.karatelabs.js.SimpleObject web = (io.karatelabs.js.SimpleObject) bindings.get("Web");
      Object valid = ((io.karatelabs.js.JavaInvokable) web.jsGet("validateCandidate"))
         .invoke(new Object[]{WebFixtures.directCheckSource()});
      assertEquals(Boolean.TRUE, ((Map<?, ?>) valid).get("passed"));

      Object stepOnly = ((io.karatelabs.js.JavaInvokable) web.jsGet("validateCandidate"))
         .invoke(new Object[]{"bot.go(\"https://app.example.test/orders/ORD-001\");\n"
            + "bot.act(\"#order-status\", \"click\");\n"});
      assertEquals(Boolean.FALSE, ((Map<?, ?>) stepOnly).get("passed"));
   }

   @Test
   public void nativeMobileAndApiCasesAreNotEligibleForTheWebChannel() {
      WebBrowserChannel channel = new WebBrowserChannel();
      CanonicalCase mobile = mobileCase();
      assertFalse(channel.supports(mobile));
      assertFalse(channel.supports(WebFixtures.withMetadata(WebFixtures.approvedCase(),
         Map.of("caseType", "api", "surface", "api", "protocol", "rest"))));
      assertTrue(channel.supports(WebFixtures.approvedCase()));
   }

   @Test
   public void capabilitiesDeclareDesktopAuthoringWithoutExecution() {
      ChannelCapabilities capabilities = new WebBrowserChannel()
         .capabilities(ChannelContext.empty());
      assertEquals(WebBrowserChannel.CHANNEL_ID, capabilities.channelId());
      assertEquals("web", capabilities.protocol());
      assertTrue(capabilities.authoring());
      assertFalse(capabilities.execution());
   }

   // ---- helpers ----

   private static AuthoringResult publishCandidate(AuthoringContext context, String source) {
      return new WebBrowserChannel().authorCandidate(context, source);
   }

   private static CanonicalCase mobileCase() {
      return WebFixtures.withMetadata(WebFixtures.approvedCase(), Map.of(
         "caseType", "ui", "surface", "native-mobile", "protocol", "mobile"));
   }

   private static Map<String, Object> evidenceMap(WebFixtures.Fixture fixture, String relative) {
      return parse(WebFixtures.read(fixture.workspace(), relative));
   }

   private static Map<String, Object> parse(byte[] bytes) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      Map<String, Object> map = new LinkedHashMap<>();
      ((Map<?, ?>) parsed).forEach((key, value) -> map.put(String.valueOf(key), value));
      return map;
   }
}
