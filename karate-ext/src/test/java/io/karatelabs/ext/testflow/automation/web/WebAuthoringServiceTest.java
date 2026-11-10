package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.ext.testflow.automation.AuthoringResult;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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

   private static Map<String, Object> parse(byte[] bytes) {
      Object parsed = io.karatelabs.common.Json.parseStrict(
         new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
      java.util.Map<String, Object> map = new java.util.LinkedHashMap<>();
      ((Map<?, ?>) parsed).forEach((key, value) -> map.put(String.valueOf(key), value));
      return map;
   }
}
