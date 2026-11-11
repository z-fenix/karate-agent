package io.karatelabs.ext.testflow.e2e;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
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
   }
}
