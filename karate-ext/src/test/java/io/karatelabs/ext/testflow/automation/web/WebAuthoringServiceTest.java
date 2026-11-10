package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.ext.testflow.automation.AuthoringResult;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import java.nio.file.Files;
import java.nio.file.Path;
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
 * The normal post-T authoring service path must open a channel-owned driver, wire the restricted
 * Web extension and publish a real canonical check + replay evidence without any caller-supplied
 * driver asset.
 */
public class WebAuthoringServiceTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   @Test
   public void authoringServicePublishesThroughTheChannelOwnedSession() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("service").toPath());
      FakeWebDriverSession session = FakeWebDriverSession.valid();
      WebAuthoringService service = new WebAuthoringService(fixture.projectRoot(),
         projectRoot -> session);

      WebAuthoringService.Summary summary = service.author(WebFixtures.FLOW_ID);

      assertEquals(1, summary.results().size());
      AuthoringResult result = summary.results().get(0);
      assertEquals(AutomationManifest.IMPLEMENTED, result.manifest().automationStatus());
      assertEquals(WebFixtures.CHECK_REF, result.manifest().scriptRef());
      assertEquals(WebFixtures.finalSourceDigest(), result.manifest().sourceDigest());
      assertTrue(Files.isRegularFile(fixture.workspace().resolve(WebFixtures.CHECK_REF)));
      assertEquals(WebFixtures.directCheckSource(),
         Files.readString(fixture.workspace().resolve(WebFixtures.CHECK_REF)));
      Map<String, Object> evidence = parse(WebFixtures.read(fixture.workspace(),
         result.manifest().evidenceRef()));
      assertEquals(RunEvidence.ORIGIN_AUTHORING, evidence.get("origin"));
      assertEquals(Boolean.TRUE, evidence.get("cleanReset"));
      assertEquals("passed", evidence.get("terminalStatus"));
      assertEquals("wired: " + session.domReads(), 1, session.domReads());
      assertFalse(summary.anyBlocked());
   }

   @Test
   public void authoringServiceRequiresThePersistedAuthoringState() throws Exception {
      Path root = temp.newFolder("not-authoring").toPath();
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(root);
      // Move the flow back to design-audit territory by changing the persisted state.
      io.karatelabs.ext.testflow.core.FlowStore store =
         new io.karatelabs.ext.testflow.core.FlowStore(fixture.workspace());
      store.update(flow -> flow.withState(
         io.karatelabs.ext.testflow.core.TestFlowState.AUDITING));
      WebAuthoringService service = new WebAuthoringService(fixture.projectRoot(),
         projectRoot -> FakeWebDriverSession.valid());

      org.junit.Assert.assertThrows(SecurityException.class,
         () -> service.author(WebFixtures.FLOW_ID));
   }

   @Test
   public void authoringServiceReusesOneOwnedSessionAcrossAMultiCaseBatchAndClosesIt()
      throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installTwoCaseAuthoringWorkspace(
         temp.newFolder("multi-case").toPath());
      CountingProvider provider = new CountingProvider(FakeWebDriverSession.valid());

      WebAuthoringService.Summary summary = new WebAuthoringService(fixture.projectRoot(),
         provider).author(WebFixtures.FLOW_ID);

      assertEquals(2, summary.results().size());
      for (AuthoringResult result : summary.results()) {
         assertEquals(AutomationManifest.IMPLEMENTED, result.manifest().automationStatus());
      }
      assertEquals("one owned browser for the batch", 1, provider.opens);
      assertEquals("the owned browser is cleaned up exactly once", 1, provider.closes);
      assertFalse(summary.anyBlocked());
   }

   @Test
   public void authoringServiceIsolatesOneCaseFailureAsABlockedResult() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installTwoCaseAuthoringWorkspace(
         temp.newFolder("isolated-failure").toPath());
      CountingProvider provider = new CountingProvider(
         FakeWebDriverSession.failingTarget(WebFixtures.PAGE_URL_2));

      WebAuthoringService.Summary summary = new WebAuthoringService(fixture.projectRoot(),
         provider).author(WebFixtures.FLOW_ID);

      assertEquals(2, summary.results().size());
      assertEquals(AutomationManifest.IMPLEMENTED,
         summary.results().get(0).manifest().automationStatus());
      assertEquals(WebFixtures.CASE_ID, summary.results().get(0).manifest().caseId());
      assertEquals(AutomationManifest.NOT_IMPLEMENTED,
         summary.results().get(1).manifest().automationStatus());
      assertEquals(WebFixtures.CASE_ID_2, summary.results().get(1).manifest().caseId());
      assertEquals(AuthoringResult.CANDIDATE_BLOCKED,
         summary.results().get(1).automationCandidate());
      assertEquals(1, provider.closes);
      assertTrue(summary.anyBlocked());
      assertTrue(Files.isRegularFile(
         fixture.workspace().resolve(WebFixtures.CHECK_REF)));
      assertFalse(Files.exists(
         fixture.workspace().resolve("automation/checks/" + WebFixtures.CASE_ID_2 + ".js")));
   }

   @Test
   public void authoringServiceChecksEligibilityBeforeOpeningABrowser() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspaceWithoutEligibleWebCase(
         temp.newFolder("no-web-case").toPath());
      CountingProvider provider = new CountingProvider(FakeWebDriverSession.valid());

      WebAuthoringService.Summary summary = new WebAuthoringService(fixture.projectRoot(),
         provider).author(WebFixtures.FLOW_ID);

      assertEquals(0, summary.results().size());
      assertEquals("no eligible Web case means no browser startup", 0, provider.opens);
      assertEquals(0, provider.closes);
   }

   @Test
   public void authoringServiceRoutesARecordingRunIdThroughTheActionDrivenGenerator()
      throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("service-recording").toPath());
      String runId = WebFixtures.validRecording(fixture.workspace());
      FakeWebDriverSession session = FakeWebDriverSession.valid();
      CountingProvider provider = new CountingProvider(session);

      WebAuthoringService.Summary summary = new WebAuthoringService(fixture.projectRoot(),
         provider).author(WebFixtures.FLOW_ID, runId);

      assertEquals(1, summary.results().size());
      AuthoringResult result = summary.results().get(0);
      assertTrue(result.usedRecording());
      assertEquals(AutomationManifest.IMPLEMENTED, result.manifest().automationStatus());
      assertEquals(WebFixtures.CHECK_REF, result.manifest().scriptRef());
      assertEquals(1, provider.opens);
      assertEquals(1, provider.closes);
      assertTrue("recorded actions must be executed through the channel-owned driver",
         session.actedActions().contains("click #order-status"));
      Map<String, Object> evidence = parse(WebFixtures.read(fixture.workspace(),
         result.manifest().evidenceRef()));
      assertEquals(RunEvidence.ORIGIN_RECORDING, evidence.get("origin"));
      List<?> recordedActions = (List<?>) ((Map<?, ?>) evidence.get("attributes"))
         .get("recordedActions");
      assertTrue(recordedActions.stream()
         .anyMatch(action -> "#order-status".equals(((Map<?, ?>) action).get("locator"))));
   }

   @Test
   public void authoringServiceFailsClosedForAGenericUnboundRecording() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("service-unbound").toPath());
      String runId = WebFixtures.fullySelfConsistentFabricatedRecording(fixture.workspace());
      CountingProvider provider = new CountingProvider(FakeWebDriverSession.valid());

      WebAuthoringService.Summary summary = new WebAuthoringService(fixture.projectRoot(),
         provider).author(WebFixtures.FLOW_ID, runId);

      assertEquals(1, summary.results().size());
      assertEquals(AuthoringResult.CANDIDATE_BLOCKED,
         summary.results().get(0).automationCandidate());
      assertEquals(AutomationManifest.NOT_IMPLEMENTED,
         summary.results().get(0).manifest().automationStatus());
      assertEquals("an unbound recording must be rejected before browser startup", 0, provider.opens);
      assertEquals(0, provider.closes);
      assertFalse(Files.exists(fixture.workspace().resolve(WebFixtures.CHECK_REF)));
   }

   @Test
   public void blankRecordingRunIdCannotSilentlyFallBackToDirectAuthoring() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("blank-recording").toPath());
      WebAuthoringService service = new WebAuthoringService(fixture.projectRoot(),
         projectRoot -> FakeWebDriverSession.valid());

      assertThrows(IllegalArgumentException.class, () -> service.author(WebFixtures.FLOW_ID, " "));
      assertFalse(Files.exists(fixture.workspace().resolve(WebFixtures.CHECK_REF)));
   }

   @Test
   public void ownedBrowserScratchIsRemovedWhileForeignRunsArePreserved() throws Exception {
      Path runs = temp.newFolder("runs").toPath();
      Path owned = runs.resolve("web-authoring-browser-batch-x");
      Files.createDirectories(owned.resolve("profile"));
      Files.writeString(owned.resolve("profile/prefs.json"), "{}");
      Path foreign = runs.resolve("unrelated-run");
      Files.createDirectories(foreign);
      Files.writeString(foreign.resolve("meta.json"), "{}");

      WebDriverSessionProvider.deleteOwnedScratch(owned);

      assertFalse(Files.exists(owned));
      WebDriverSessionProvider.deleteOwnedScratch(foreign);
      assertTrue("only provider-owned scratch directories may be removed", Files.exists(foreign));
   }

   private static final class CountingProvider implements WebDriverSessionProvider {
      private final WebDriverSession session;
      private int opens;
      private int closes;

      private CountingProvider(WebDriverSession session) {
         this.session = session;
      }

      @Override
      public WebDriverSession open(Path projectRoot) {
         opens++;
         return session;
      }

      @Override
      public WebDriverSession open(Path projectRoot, String batchId) {
         opens++;
         return session;
      }

      @Override
      public void close(Path projectRoot, String batchId, WebDriverSession value) {
         closes++;
         if (value != null) {
            value.close();
         }
      }
   }

   private static Map<String, Object> parse(byte[] bytes) {
      Object parsed = io.karatelabs.common.Json.parseStrict(
         new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
      java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
      ((Map<?, ?>) parsed).forEach((key, value) -> map.put(String.valueOf(key), value));
      return map;
   }
}
