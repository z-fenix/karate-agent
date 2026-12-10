package io.karatelabs.ext.testflow.e2e;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.execution.FormalRunBatch;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.Assert.*;

/** Read-only receipts plus controls over shipped JS/service APIs. No lifecycle replacement. */
public final class AcceptanceSupport {
   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   static FlowProbe approvedApi(String scenario, String... caseIds) throws Exception {
      FlowProbe flow = FlowProbe.open(scenario);
      try {
         flow.start(); flow.resolveAndConfirmP0(); flow.approveR();
         flow.designAndAudit(); flow.reviseAsReviewer(); flow.assertNoExecution();
         flow.approveT(List.of(caseIds));
         return flow;
      } catch (Throwable failure) { flow.close(); throw failure; }
   }
   /** A completed, loopback-only flow with a real Runner report and one expected product failure. */
   public static Workspace completedApiFlowForExport() throws Exception {
      try (var flow = approvedApi("distribution-export", "API-BOUNDARY", "API-RED")) {
         assertEquals(TestFlowState.COMPLETED, flow.resumeToCompletionWithoutFurtherHumanAction().state());
         return flow.workspace();
      }
   }
   static void advance(FlowProbe flow, TestFlowState target) throws Exception {
      for (int i = 0; i < 10 && flow.state() != target; i++) {
         assertFalse("stalled before " + target, flow.state().isTerminal());
         FlowProbe.ok(flow.call("resume", FlowProbe.FLOW_ID));
      }
      assertEquals(target, flow.state());
   }
   static AutomationManifest manifest(FlowProbe flow) throws Exception {
      var list = (List<?>) FlowProbe.read(flow.workspace().resolve("automation/manifest.json")).get("manifests");
      assertEquals(1, list.size());
      return MAPPER.convertValue(list.getFirst(), AutomationManifest.class);
   }
   static FormalRunBatch optionalBatch(FlowProbe flow) throws Exception {
      Object raw = new FlowStore(flow.workspace()).load().data().get(FormalRunBatch.HISTORY_DATA_KEY);
      if (!(raw instanceof List<?> list) || list.isEmpty()) return null;
      assertEquals("no hidden same-source replays", 1, list.size());
      var receipt = FormalRunBatch.BatchHistory.fromMap(FlowProbe.map(list.getFirst()));
      byte[] bytes = Files.readAllBytes(flow.workspace().resolve(receipt.batchPath()));
      assertEquals(receipt.batchSha256(), Sha256.a(bytes));
      assertEquals(receipt.batchSize(), bytes.length);
      return MAPPER.readValue(bytes, FormalRunBatch.class);
   }
   static FormalRunBatch batch(FlowProbe flow) throws Exception {
      var batch = optionalBatch(flow); assertNotNull("actual production-owned batch required", batch); return batch;
   }
   static Map<String, Object> inventory(Path root) throws Exception {
      Map<String, Object> receipts = new LinkedHashMap<>();
      if (!Files.isDirectory(root)) return receipts;
      try (var files = Files.walk(root)) {
         for (Path path : files.filter(Files::isRegularFile).sorted().toList()) {
            byte[] bytes = Files.readAllBytes(path);
            receipts.put(root.relativize(path).toString(), Map.of("sha256", Sha256.a(bytes), "size", bytes.length));
         }
      }
      return receipts;
   }
   static void summary(FlowProbe flow, String row, String classification, List<String> findings) throws Exception {
      Map<String, Object> summary = new LinkedHashMap<>();
      summary.put("schema", "task6b-acceptance-observation/v1");
      summary.put("row", row); summary.put("state", flow.state().name());
      summary.put("classificationOrGap", classification); summary.put("findings", findings);
      summary.put("authority", "actual TestFlow JS Engine/service; independent external R/T; no installed run records");
      summary.put("operations", flow.operations); summary.put("sutRequests", flow.sut.requests());
      summary.put("model", Map.of("kind", "recorded local LlmClient candidate outputs only", "quality", "NOT_MEASURED", "receipts", flow.model.receipts()));
      summary.put("artifactReceipts", inventory(flow.project));
      summary.put("approvalReceipts", inventory(flow.workspace().resolve("approvals")));
      var data = new FlowStore(flow.workspace()).load().data();
      summary.put("formalBatchHistory", data.getOrDefault(FormalRunBatch.HISTORY_DATA_KEY, List.of()));
      summary.put("blockers", data.getOrDefault("blockers", List.of()));
      summary.put("postApprovalFailure", data.getOrDefault("postApprovalFailure", ""));
      Map<String, Object> savedResults = new LinkedHashMap<>();
      for (String directory : List.of("automation/validation", "failures", "reports")) {
         Path root = flow.workspace().resolve(directory);
         if (!Files.isDirectory(root)) continue;
         try (var files = Files.walk(root)) {
            for (Path path : files.filter(Files::isRegularFile).sorted().toList()) {
               String name = path.getFileName().toString();
               if (name.equals("technical-validation.json") || name.equals("static-checklist.json")
                  || directory.equals("failures") && name.endsWith(".json") || name.equals("test-report.json")) {
                  savedResults.put(flow.workspace().root().relativize(path).toString(), FlowProbe.read(path));
               }
            }
         }
      }
      summary.put("savedProductionResults", savedResults);
      summary.put("notRun", List.of("external provider", "database", "tracker", "native mobile", "Task5 live skill evaluation"));
      Files.writeString(flow.retained.resolve("acceptance-summary.json"), Json.of(summary).toStringPretty());
   }
}
