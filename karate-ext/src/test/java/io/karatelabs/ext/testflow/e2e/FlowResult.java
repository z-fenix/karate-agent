package io.karatelabs.ext.testflow.e2e;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.execution.RunRecord;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.ext.testflow.execution.FormalRunBatch;
import tools.jackson.databind.json.JsonMapper;
import io.karatelabs.common.Json;
import java.util.Map;
import io.karatelabs.ext.testflow.report.ExecutionReportService;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

/** Read-only assertions over production exports; never creates evidence or advances a stage. */
record FlowResult(TestFlowState state, Workspace workspace, List<String> sutRequests) {
   void assertActualApiWebAcceptance() throws Exception {
      assertTrue(sutRequests.toString(), sutRequests.contains("GET /api/sum?a=2&b=3"));
      assertTrue(sutRequests.toString(), sutRequests.contains("GET /showcase"));
      var reports = new ExecutionReportService();
      var report = reports.build(reports.load(workspace, null));
      assertEquals(List.of(), report.integrityIssues());
      assertEquals("FAIL", report.testVerdict());
      var exported = FlowProbe.read(workspace.resolve("reports/test-report.json"));
      var sections = (Map<?, ?>) exported.get("sections");
      var distribution = (Map<?, ?>) sections.get("3-distribution");
      assertEquals(Map.of("verified", 3, "implemented", 1), distribution.get("automationDistribution"));
      for (var value : (List<?>) exported.get("cases")) {
         var row = (Map<?, ?>) value;
         assertEquals(row.get("caseId").equals("API-RED") ? "implemented" : "verified", row.get("automationStatus"));
      }
      assertEquals(4, report.uniqueApprovedCaseCount());
      assertEquals(4, report.executedUniqueCaseCount());
      assertEquals(3, report.passedCount());
      assertEquals(1, report.failedCount());
      assertEquals(0, report.mockModelOracleOnlyCount());
      assertEquals(Set.copyOf(ExecutionPolicy.SELECTED), report.cases().stream()
         .map(value -> value.caseId()).collect(Collectors.toSet()));
      for (var testCase : report.cases()) {
         assertEquals("formal", testCase.runType());
         assertFalse(testCase.runId().isBlank());
         assertEquals(Sha256.a(Files.readAllBytes(workspace.resolve(testCase.scriptRef()))), testCase.sourceDigest());
         assertFalse(testCase.assertionIds().isEmpty());
      }
      assertEquals(1, report.bugs().size());
      assertEquals("API-RED", report.bugs().get(0).toMap().get("caseId"));
      assertEquals("product-defect-candidate", report.bugs().get(0).toMap().get("classification"));
      for (String path : List.of("reports/test-report.json", "reports/test-report.md",
         "reports/test-report.html", "reports/test-report.xlsx", "reports/coverage/coverage.json",
         "reports/traceability/traceability.json")) {
         assertTrue(path, Files.size(workspace.resolve(path)) > 0);
      }
      assertTrue("exported native-report directory must be present (provenance is separately revalidated by the report loader)",
         Files.isDirectory(workspace.resolve("reports/karate/native")));
      assertExactOriginalReceipts();
   }

   private void assertExactOriginalReceipts() throws Exception {
      var mapper = JsonMapper.builder().build();
      var store = new FlowStore(workspace).load();
      var history = (List<?>) store.data().get(FormalRunBatch.HISTORY_DATA_KEY);
      assertEquals("one independent formal batch, not retry-until-green", 1, history.size());
      var owned = FormalRunBatch.BatchHistory.fromMap(FlowProbe.map(history.getFirst()));
      verify(new ArtifactRef(owned.batchPath(), owned.batchSha256(), owned.batchSize()));
      var batch = FlowProbe.read(workspace.resolve(owned.batchPath()));
      assertEquals(4, batch.get("approvedCases")); assertEquals(4, batch.get("executed"));
      assertEquals(4, batch.get("scenarioCount")); assertEquals(10, batch.get("stepCount"));
      assertEquals(0, batch.get("blocked")); assertEquals(0, batch.get("unimplemented"));
      var document = FlowProbe.read(workspace.resolve("automation/manifest.json"));
      var manifests = ((List<?>) document.get("manifests")).stream().map(value -> mapper.convertValue(value, AutomationManifest.class)).toList();
      assertEquals(4, manifests.size());
      Set<String> formalIds = new java.util.HashSet<>();
      Set<String> authoringIds = new java.util.HashSet<>();
      for (Object item : (List<?>) batch.get("runs")) {
         var run = FlowProbe.map(item);
         var record = mapper.convertValue(run.get("record"), RunRecord.class);
         var evidence = mapper.convertValue(run.get("evidence"), RunEvidence.class);
         String caseId = String.valueOf(run.get("caseId"));
         var manifest = manifests.stream().filter(value -> value.caseId().equals(caseId)).findFirst().orElseThrow();
         assertTrue(formalIds.add(record.runId()));
         assertEquals("formal", record.origin()); assertEquals("formal", evidence.origin());
         assertTrue(evidence.realRun()); assertTrue(evidence.cleanReset());
         assertFalse(evidence.dryRun()); assertFalse(evidence.simulated()); assertFalse(evidence.modelInvoked());
         assertEquals(record.runId(), evidence.runId());
         assertEquals(manifest.sourceDigest(), Sha256.a(Files.readAllBytes(workspace.resolve(manifest.scriptRef()))));
         assertEquals(manifest.sourceDigest(), evidence.sourceDigest());
         assertEquals(manifest.approvedCaseDigest(), evidence.approvedCaseDigest());
         assertTrue(evidence.target().navigationReached());
         assertEquals(evidence.target().url(), evidence.target().reachedUrl());
         assertEquals(Set.copyOf(manifest.scenarioStableIds()), evidence.selectedScenarioStableIds());
         assertEquals(Set.copyOf(manifest.scenarioStableIds()), evidence.executedScenarioStableIds());
         assertEquals(Set.copyOf(manifest.assertionIds()), evidence.executedAssertionIds());
         verify(mapper.convertValue(run.get("linkReceipt"), ArtifactRef.class));
         for (var artifact : record.artifacts()) verify(artifact);
         for (var artifact : evidence.artifacts()) verify(artifact);
         assertEquals(evidence, mapper.readValue(Files.readAllBytes(workspace.resolve("runs/" + record.runId() + "/testflow-run-evidence.json")), RunEvidence.class));
         assertFalse(manifest.authoringRunIds().isEmpty());
         var authoring = mapper.readValue(Files.readAllBytes(workspace.resolve(manifest.evidenceRef())), RunEvidence.class);
         assertEquals("authoring", authoring.origin()); assertTrue(authoring.realRun());
         assertEquals(manifest.sourceDigest(), authoring.sourceDigest());
         assertEquals(manifest.approvedCaseDigest(), authoring.approvedCaseDigest());
         assertTrue(manifest.authoringRunIds().contains(authoring.runId()));
         authoringIds.addAll(manifest.authoringRunIds());
         if (caseId.startsWith("API-")) {
            var nativeReport = record.artifacts().stream().filter(value -> value.path().endsWith("/karate-summary.html")).findFirst().orElseThrow();
            assertArrayEquals(Files.readAllBytes(workspace.projectRoot().resolve(nativeReport.path())), Files.readAllBytes(workspace.resolve(nativeReport.path())));
            assertTrue(record.artifacts().stream().anyMatch(value -> value.path().endsWith("karate-json/karate-events.jsonl")));
         } else {
            assertEquals("cdp", evidence.target().provider());
            assertEquals("Local Showcase", evidence.target().reachedTitle());
            assertTrue(Files.readString(workspace.resolve("runs/" + record.runId() + "/dom.html")).contains("Total: 5"));
            var screenshot = evidence.artifacts().stream().filter(value -> value.path().endsWith(".png")).findFirst().orElseThrow();
            verify(screenshot);
            var image = javax.imageio.ImageIO.read(workspace.resolve(screenshot.path()).toFile());
            assertNotNull(image); assertTrue(image.getWidth() > 0 && image.getHeight() > 0);
            assertFalse("Web Check replay is not a native REST Runner report", record.artifacts().stream().anyMatch(value -> value.path().endsWith("karate-summary.html")));
         }
         if (caseId.equals("API-RED")) {
            assertEquals("validated-product-red", manifest.technicalValidation());
            assertEquals("implemented", manifest.automationStatus());
            assertEquals("consumed", run.get("confirmationState"));
            var failure = evidence.assertions().stream().filter(value -> value.status().equals("failed")).findFirst().orElseThrow();
            assertEquals("5", failure.expected()); assertEquals("4", failure.actual());
            assertEquals("match response.total == 5", failure.failedStep());
            var diagnosis = FlowProbe.read(workspace.resolve("failures/" + record.runId() + ".json"));
            assertEquals("product-defect-candidate", diagnosis.get("classification"));
            assertEquals(failure.assertionId(), diagnosis.get("failedAssertionId"));
            assertEquals("5", diagnosis.get("expected")); assertEquals("4", diagnosis.get("actual"));
         }
      }
      assertEquals(4, formalIds.size()); assertEquals(4, authoringIds.size());
      assertTrue("authoring proof cannot masquerade as independent formal evidence", java.util.Collections.disjoint(authoringIds, formalIds));
      assertEquals(2, java.util.Collections.frequency(sutRequests, "GET /api/sum?a=2&b=3"));
      assertEquals(2, java.util.Collections.frequency(sutRequests, "GET /api/sum?a=0&b=0"));
      assertEquals(2, java.util.Collections.frequency(sutRequests, "GET /api/sum"));
      assertTrue(Files.isRegularFile(workspace.resolve("bugs/bugs.json")));
      try (var files = Files.list(workspace.resolve("bugs"))) {
         assertEquals(1, files.filter(path -> path.getFileName().toString().matches("BUG-.*\\.md")).count());
      }
      String rtm = Files.readString(workspace.resolve("reports/traceability/traceability.json"));
      for (String id : ExecutionPolicy.SELECTED) assertTrue(id, rtm.contains(id));
      try (var xlsx = new java.util.zip.ZipFile(workspace.resolve("reports/test-report.xlsx").toFile())) {
         assertNotNull(xlsx.getEntry("[Content_Types].xml")); assertNotNull(xlsx.getEntry("xl/workbook.xml"));
      }
      try (var files = Files.list(workspace.projectRoot().resolve("runs"))) {
         assertFalse("all and only owned browser profile scratch must be removed", files.anyMatch(path -> path.getFileName().toString().startsWith("web-authoring-browser-")));
      }
   }

   private void verify(ArtifactRef artifact) throws Exception {
      byte[] bytes = Files.readAllBytes(workspace.resolve(artifact.path()));
      assertEquals(artifact.path(), artifact.size(), bytes.length);
      assertEquals(artifact.path(), artifact.sha256(), Sha256.a(bytes));
   }
}
