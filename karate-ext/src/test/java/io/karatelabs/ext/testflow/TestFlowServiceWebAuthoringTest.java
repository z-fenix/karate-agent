package io.karatelabs.ext.testflow;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.web.WebAuthoringService;
import io.karatelabs.ext.testflow.automation.web.WebFixtures;
import io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.ext.testflow.stage.TestFlowStageRunner;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * The normal {@link TestFlowService} surface reaches the production Web authoring route with a
 * package-private provider seam (no reflection and no real browser). Both the direct entry and the
 * recording-run-id entry are exercised.
 */
public class TestFlowServiceWebAuthoringTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   @Test
   public void authorWebDelegatesThroughTheRealServiceToTheOwnedBrowserRoute() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("service-direct").toPath());
      TestFlowService service = new TestFlowService(fixture.projectRoot(),
         new TestFlowStageRunner(),
         projectRoot -> WebFixtures.validSession());

      WebAuthoringService.Summary summary = service.authorWeb(WebFixtures.FLOW_ID);

      assertEquals(1, summary.results().size());
      assertEquals(AutomationManifest.IMPLEMENTED,
         summary.results().get(0).manifest().automationStatus());
      assertTrue(Files.isRegularFile(
         fixture.workspace().resolve(WebFixtures.CHECK_REF)));
   }

   @Test
   public void authorWebAcceptsARecordingRunIdForTheApprovedCase() throws Exception {
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(
         temp.newFolder("service-recording").toPath());
      String runId = WebFixtures.validRecording(fixture.workspace());
      TestFlowService service = new TestFlowService(fixture.projectRoot(),
         new TestFlowStageRunner(),
         projectRoot -> WebFixtures.validSession());

      WebAuthoringService.Summary summary = service.authorWeb(WebFixtures.FLOW_ID, runId);

      assertEquals(1, summary.results().size());
      assertTrue(summary.results().get(0).usedRecording());
      assertEquals(AutomationManifest.IMPLEMENTED,
         summary.results().get(0).manifest().automationStatus());
      Map<String, Object> evidence = parse(WebFixtures.read(fixture.workspace(),
         summary.results().get(0).manifest().evidenceRef()));
      assertEquals(RunEvidence.ORIGIN_RECORDING, evidence.get("origin"));
   }

   private static Map<String, Object> parse(byte[] bytes) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      Map<String, Object> map = new LinkedHashMap<>();
      ((Map<?, ?>) parsed).forEach((key, value) -> map.put(String.valueOf(key), value));
      return map;
   }
}
