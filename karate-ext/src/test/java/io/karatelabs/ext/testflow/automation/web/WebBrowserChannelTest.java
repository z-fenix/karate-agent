package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AuthoringContext;
import io.karatelabs.ext.testflow.automation.AuthoringResult;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.AutomationManifestValidator;
import io.karatelabs.ext.testflow.automation.ChannelCapabilities;
import io.karatelabs.ext.testflow.automation.ChannelContext;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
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
 * Direct and recording-backed desktop Web authoring: real DOM/locator evidence, deterministic
 * saved checks, current-T revalidation, confined writes and honest evidence.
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
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("prototype").toPath());

      assertTrue(new RobotEvidenceMapper()
         .map(WebFixtures.approvedCase(), WebFixtures.stepOnlyCheck(), WebFixtures.greenRun())
         .missingAssertionIds().contains("ASSERT-001"));
      AuthoringContext prototype = WebFixtures.withPageEvidence(fixture.context(),
         fixture.workspace() == null ? Map.of() : prototypeEvidence(fixture));
      assertEquals(AuthoringResult.CANDIDATE_BLOCKED,
         new WebBrowserChannel().author(prototype).automationCandidate());
   }

   @Test
   public void staticPrototypeWithoutRealDomIsBlockedInsteadOfGuessed() throws Exception {
      AuthoringContext context = WebFixtures.staticPrototypeWithoutRealDom(
         temp.newFolder("static").toPath());

      AuthoringResult result = new WebBrowserChannel().author(context);

      assertEquals(AuthoringResult.CANDIDATE_BLOCKED, result.automationCandidate());
      assertEquals(AutomationManifest.NOT_IMPLEMENTED, result.manifest().automationStatus());
      assertTrue(result.manifest().scriptRef().isEmpty());
      assertTrue(result.manifest().limitations().toString(),
         result.manifest().limitations().toString().contains("live-dom"));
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
   public void directDesignIsDeterministicAndWritesRealEvidenceAndScreenshots() throws Exception {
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

      Map<String, Object> evidence = evidenceMap(fixture, first.manifest().evidenceRef());
      assertEquals(RunEvidence.ORIGIN_AUTHORING, evidence.get("origin"));
      assertEquals(WebFixtures.finalSourceDigest(), evidence.get("sourceDigest"));
      assertEquals(Boolean.TRUE, evidence.get("settled"));
      assertEquals(Boolean.FALSE, evidence.get("dryRun"));
      assertEquals(Boolean.FALSE, evidence.get("modelInvoked"));
      assertTrue(evidence.get("assertions") instanceof List<?> assertions
         && assertions.size() == 2);

      assertTrue("check artifact must be published",
         first.artifacts().stream().anyMatch(artifact -> artifact.path()
            .equals(first.manifest().scriptRef()) && artifact.sha256()
            .equals(first.manifest().sourceDigest())));
      assertTrue("authoring evidence artifact must be published",
         first.artifacts().stream().anyMatch(artifact -> artifact.path()
            .equals(first.manifest().evidenceRef())));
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
         AutomationManifest.caseDigest(WebFixtures.approvedCase()), fixture.context().channelContext());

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
   public void productRedReplayRemainsImplementedAndNotValidated() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("product-red").toPath());
      Map<String, Object> evidence = new LinkedHashMap<>(
         WebFixtures.pageEvidence(fixture.workspace()));
      evidence.put("observedText", Map.of(WebFixtures.ASSERTION_1, "Refunded",
         WebFixtures.ASSERTION_2, WebFixtures.EXPECTED_2));
      AuthoringContext context = WebFixtures.withPageEvidence(fixture.context(), evidence);

      AuthoringResult result = new WebBrowserChannel().author(context);

      assertEquals(AutomationManifest.IMPLEMENTED, result.manifest().automationStatus());
      assertEquals(AutomationManifest.NOT_VALIDATED, result.manifest().technicalValidation());
      Map<String, Object> run = evidenceMap(fixture, result.manifest().evidenceRef());
      assertEquals("failed", run.get("terminalStatus"));
      assertTrue(run.get("assertions") instanceof List<?>);
      assertTrue(run.get("executedUnits") instanceof List<?> units && units.size() == 1);
      Map<?, ?> executed = (Map<?, ?>) ((List<?>) run.get("executedUnits")).get(0);
      assertEquals(List.of(WebFixtures.ASSERTION_1), executed.get("assertionIds"));
   }

   @Test
   public void recordingAdapterRejectsFabricatedStaleAndUnboundRecordings() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("recordings").toPath());
      RecordingAuthoringAdapter adapter = RecordingAuthoringAdapter.of(fixture.context());

      assertTrue(adapter.canAuthor(WebFixtures.validRecording(fixture.workspace())));
      assertFalse(adapter.canAuthor(WebFixtures.fabricatedRecording(fixture.workspace())));
      assertFalse(adapter.canAuthor("does-not-exist"));
      assertFalse(adapter.canAuthor("../escape"));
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
   public void validRecordingUsesTheHarnessAuthorJsapiThenPublishesWorkspaceBytes()
      throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("recording-author").toPath());
      String runId = WebFixtures.validRecording(fixture.workspace());
      HarnessAuthorGateway gateway = (recordingRunId, options) -> {
         Path checks = io.karatelabs.ext.max.run.MaxWorkspace.checksDir(fixture.projectRoot());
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
   }

   @Test
   public void invalidRecordingIsBlockedWithoutCallingTheHarness() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("bad-record").toPath());
      String runId = WebFixtures.fabricatedRecording(fixture.workspace());
      HarnessAuthorGateway gateway = (recordingRunId, options) -> {
         throw new AssertionError("the harness must not run for a fabricated recording");
      };
      AuthoringContext context = WebFixtures.withRecording(fixture.context(), runId);

      AuthoringResult result = new WebBrowserChannel(gateway).author(context);

      assertEquals(AuthoringResult.CANDIDATE_BLOCKED, result.automationCandidate());
      assertEquals(AutomationManifest.NOT_IMPLEMENTED, result.manifest().automationStatus());
   }

   @Test
   public void screenshotEvidenceOutsideTheWorkspaceIsBlocked() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("escape").toPath());
      Map<String, Object> evidence = new LinkedHashMap<>(
         WebFixtures.pageEvidence(fixture.workspace()));
      evidence.put("screenshots", List.of(Map.of(
         "path", "../escape.png", "sha256", "0".repeat(64), "size", 1)));
      AuthoringContext context = WebFixtures.withPageEvidence(fixture.context(), evidence);

      AuthoringResult result = new WebBrowserChannel().author(context);

      assertEquals(AuthoringResult.CANDIDATE_BLOCKED, result.automationCandidate());
      assertEquals(List.of(), WebFixtures.fileNames(
         context.workspace().root().resolve("automation/checks")));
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

   private static Map<String, Object> prototypeEvidence(WebFixtures.Fixture fixture) {
      Map<String, Object> evidence = new LinkedHashMap<>(
         WebFixtures.pageEvidence(fixture.workspace()));
      evidence.put("source", "prototype-markup");
      evidence.remove("navigationReached");
      return evidence;
   }

   private static CanonicalCase mobileCase() {
      return WebFixtures.withMetadata(WebFixtures.approvedCase(), Map.of(
         "caseType", "ui", "surface", "native-mobile", "protocol", "mobile"));
   }

   private static Map<String, Object> evidenceMap(WebFixtures.Fixture fixture, String relative) {
      byte[] bytes = WebFixtures.read(fixture.workspace(), relative);
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      Map<String, Object> map = new LinkedHashMap<>();
      ((Map<?, ?>) parsed).forEach((key, value) -> map.put(String.valueOf(key), value));
      return map;
   }
}
