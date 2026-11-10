package io.karatelabs.ext.max.jsapi;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.web.RunStoreRecordingCatalog;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.Workspace;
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
import static org.junit.Assert.assertTrue;

/** The real recording-stop marker is written while the parent live run may still be running. */
public class RecordingCatalogMarkerTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   @Test
   public void recordingStopWritesAStoppedBoundMarkerAndIsAuthorizableWhileParentRunContinues()
      throws Exception {
      Path root = temp.newFolder("project").toPath();
      Workspace workspace = Workspace.create(root, "flow-1");
      Path runDir = workspace.root().resolve("runs/rec-x");
      Files.createDirectories(runDir);
      Files.writeString(runDir.resolve("transcript.jsonl"), String.join("\n",
         "{\"type\":\"human_action\",\"action\":\"nav\",\"url\":\"https://app.example.test/orders/ORD-001\",\"locator\":\"\"}",
         "{\"type\":\"human_action\",\"action\":\"click\",\"locator\":\"#order-status\",\"url\":\"https://app.example.test/orders/ORD-001\"}",
         ""), StandardCharsets.UTF_8);
      String digest = "a".repeat(64);
      Map<String, Object> meta = new LinkedHashMap<>();
      meta.put("schema", "karate-test-flow-web-recording/v1");
      meta.put("runId", "rec-x");
      meta.put("flowId", "flow-1");
      meta.put("caseId", "WEB-001");
      meta.put("approvedCaseDigest", digest);
      meta.put("kind", "record");
      meta.put("mode", "live");
      meta.put("status", "running");
      meta.put("provider", "cdp");
      meta.put("target", "https://app.example.test/orders/ORD-001");
      meta.put("startUrl", "https://app.example.test/orders/ORD-001");
      meta.put("replayableActions", 2);
      Files.writeString(runDir.resolve("meta.json"),
         Json.of(meta).toStringPretty() + "\n", StandardCharsets.UTF_8);
      byte[] metaBytes = Files.readAllBytes(runDir.resolve("meta.json"));
      byte[] transcriptBytes = Files.readAllBytes(runDir.resolve("transcript.jsonl"));

      Recording.writeCatalogMarker(runDir, "rec-x", null);

      Map<String, Object> marker = parse(Files.readAllBytes(
         runDir.resolve("recording-catalog.json")));
      assertEquals("stopped", marker.get("status"));
      assertEquals("stopped", marker.get("recordingStatus"));
      assertTrue(marker.get("stoppedMs") instanceof Number);
      assertEquals("flow-1", marker.get("flowId"));
      assertEquals("WEB-001", marker.get("caseId"));
      assertEquals(digest, marker.get("approvedCaseDigest"));
      assertEquals("cdp", marker.get("provider"));
      assertEquals("https://app.example.test/orders/ORD-001", marker.get("startUrl"));
      assertEquals(Sha256.a(transcriptBytes), ((Map<?, ?>) marker.get("transcript"))
         .get("sha256"));
      assertEquals(Sha256.a(metaBytes), ((Map<?, ?>) marker.get("meta")).get("sha256"));

      RunStoreRecordingCatalog catalog = new RunStoreRecordingCatalog(workspace, "flow-1",
         "WEB-001", digest, "https://app.example.test/orders/ORD-001",
         new CaseApprovalRequest.ExecutionPolicy("staging", List.of("app.example.test"),
            List.of("https"), List.of("cdp"), List.of("qa"), List.of(), List.of(), List.of(),
            "none", 0, 2));
      assertTrue(catalog.find("rec-x").isPresent());
      assertEquals("running",
         ((Map<?, ?>) parse(Files.readAllBytes(runDir.resolve("meta.json")))).get("status"));

      // The parent live run may settle after the recording stops; that legitimate status change
      // must not invalidate the already-stopped recording.
      Map<String, Object> settled = parse(Files.readAllBytes(runDir.resolve("meta.json")));
      settled.put("status", "completed");
      settled.put("finishedMs", 3L);
      Files.writeString(runDir.resolve("meta.json"),
         Json.of(settled).toStringPretty() + "\n", StandardCharsets.UTF_8);
      assertTrue(catalog.find("rec-x").isPresent());

      // A tampered transcript fails closed.
      Files.writeString(runDir.resolve("transcript.jsonl"), "{}\n", StandardCharsets.UTF_8);
      assertFalse(catalog.find("rec-x").isPresent());
   }

   @Test
   public void productionHarnessStartStopWritesTheBoundMetaAndMarkerWithoutFixtureMetadata()
      throws Exception {
      Path root = temp.newFolder("production-recording").toPath();
      Workspace workspace = Workspace.create(root, "flow-1");
      Harness harness = new Harness(workspace.root());
      String runId = harness.startLive();
      Map<String, Object> binding = new LinkedHashMap<>();
      binding.put("flowId", "flow-1");
      binding.put("caseId", "WEB-001");
      binding.put("approvedCaseDigest", "a".repeat(64));
      binding.put("target", "https://app.example.test/orders/ORD-001");
      binding.put("provider", "cdp");
      Map<String, Object> started = harness.startRecord("order detail recording", binding);
      assertFalse(String.valueOf(started), started.containsKey("error"));
      assertEquals(runId, started.get("runId"));

      // The recording engine (not the fixture) writes the captured transcript.
      Files.writeString(harness.runDir(runId).resolve("transcript.jsonl"), String.join("\n",
         "{\"type\":\"human_action\",\"action\":\"nav\",\"url\":\"https://app.example.test/orders/ORD-001\",\"locator\":\"\"}",
         "{\"type\":\"human_action\",\"action\":\"click\",\"locator\":\"#order-status\",\"url\":\"https://app.example.test/orders/ORD-001\"}",
         ""), StandardCharsets.UTF_8);

      Map<String, Object> meta = parse(Files.readAllBytes(
         harness.runDir(runId).resolve("meta.json")));
      assertEquals("flow-1", meta.get("flowId"));
      assertEquals("WEB-001", meta.get("caseId"));
      assertEquals("a".repeat(64), meta.get("approvedCaseDigest"));
      assertEquals("https://app.example.test/orders/ORD-001", meta.get("target"));
      assertEquals("cdp", meta.get("provider"));

      // The real recording stop path writes the trusted marker.
      Recording.writeCatalogMarker(harness.runDir(runId), runId, null);
      Map<String, Object> marker = parse(Files.readAllBytes(
         harness.runDir(runId).resolve("recording-catalog.json")));
      assertEquals("stopped", marker.get("recordingStatus"));
      assertTrue(((Map<?, ?>) marker.get("meta")).get("bindingSha256") instanceof String);
      harness.stopRecord();

      RunStoreRecordingCatalog catalog = catalog(workspace, "a".repeat(64));
      assertTrue("the production start/stop metadata must bind", catalog.find(runId).isPresent());
   }

   @Test
   public void partialTestFlowRecordingBindingFailsClosed() throws Exception {
      Path root = temp.newFolder("partial-binding").toPath();
      Workspace workspace = Workspace.create(root, "flow-1");
      Harness harness = new Harness(workspace.root());
      harness.startLive();

      Map<String, Object> started = harness.startRecord("bad", Map.of("flowId", "flow-1"));

      assertTrue("a partial binding must not start", started.containsKey("error"));
   }

   @Test
   public void tamperedNonBindingAndBindingMetaFieldsFailClosed() throws Exception {
      Path root = temp.newFolder("tamper-projection").toPath();
      Workspace workspace = Workspace.create(root, "flow-1");
      Path runDir = workspace.root().resolve("runs/rec-tamper");
      Files.createDirectories(runDir);
      Files.writeString(runDir.resolve("transcript.jsonl"), String.join("\n",
         "{\"type\":\"human_action\",\"action\":\"nav\",\"url\":\"https://app.example.test/orders/ORD-001\",\"locator\":\"\"}",
         "{\"type\":\"human_action\",\"action\":\"click\",\"locator\":\"#order-status\",\"url\":\"https://app.example.test/orders/ORD-001\"}",
         ""), StandardCharsets.UTF_8);
      Map<String, Object> meta = new LinkedHashMap<>();
      meta.put("schema", "karate-test-flow-web-recording/v1");
      meta.put("runId", "rec-tamper");
      meta.put("flowId", "flow-1");
      meta.put("caseId", "WEB-001");
      meta.put("approvedCaseDigest", "a".repeat(64));
      meta.put("kind", "record");
      meta.put("mode", "live");
      meta.put("status", "running");
      meta.put("startedMs", 1L);
      meta.put("provider", "cdp");
      meta.put("target", "https://app.example.test/orders/ORD-001");
      meta.put("startUrl", "https://app.example.test/orders/ORD-001");
      meta.put("replayableActions", 2);
      writeMeta(runDir, meta);
      Recording.writeCatalogMarker(runDir, "rec-tamper", null);
      RunStoreRecordingCatalog catalog = catalog(workspace, "a".repeat(64));
      assertTrue(catalog.find("rec-tamper").isPresent());

      // A non-binding field (startedMs) is still covered by the marker's meta binding digest.
      Map<String, Object> nonBinding = parse(Files.readAllBytes(runDir.resolve("meta.json")));
      nonBinding.put("startedMs", 99L);
      writeMeta(runDir, nonBinding);
      assertFalse(catalog.find("rec-tamper").isPresent());

      // Restore the bound bytes and tamper a load-bearing field instead.
      writeMeta(runDir, meta);
      Map<String, Object> binding = parse(Files.readAllBytes(runDir.resolve("meta.json")));
      binding.put("caseId", "OTHER-CASE");
      writeMeta(runDir, binding);
      assertFalse(catalog.find("rec-tamper").isPresent());
   }

   private static RunStoreRecordingCatalog catalog(Workspace workspace, String digest) {
      return new RunStoreRecordingCatalog(workspace, "flow-1", "WEB-001", digest,
         "https://app.example.test/orders/ORD-001",
         new CaseApprovalRequest.ExecutionPolicy("staging", List.of("app.example.test"),
            List.of("https"), List.of("cdp"), List.of("qa"), List.of(), List.of(), List.of(),
            "none", 0, 2));
   }

   private static void writeMeta(Path runDir, Map<String, Object> meta) throws Exception {
      Files.writeString(runDir.resolve("meta.json"),
         Json.of(meta).toStringPretty() + "\n", StandardCharsets.UTF_8);
   }

   private static Map<String, Object> parse(byte[] bytes) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      Map<String, Object> map = new LinkedHashMap<>();
      ((Map<?, ?>) parsed).forEach((key, value) -> map.put(String.valueOf(key), value));
      return map;
   }
}
