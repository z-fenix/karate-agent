package io.karatelabs.ext.testflow.execution;

import com.sun.net.httpserver.HttpServer;
import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.automation.api.ApiTechnicalReviewGate;
import io.karatelabs.ext.testflow.automation.web.WebFixtures;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Production-reachable channel-owned observation for formal execution.
 *
 * <p>These tests construct {@link FormalExecutionService} through its production factory. REST
 * observation is read from the real local Karate runner's recorded HTTP exchange; Web observation
 * is read from the production Web channel replay through a controlled local driver session. No
 * test supplies a {@link RunObservation.Adapter}, request observation metadata or fabricated
 * target/provider proof.</p>
 */
public class FormalChannelObservationTest {

   @Rule
   public TemporaryFolder temporary = new TemporaryFolder();

   @Test
   public void restFormalExecutionObservesRealHttpExchangeAndJoinsPass() throws Exception {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/api/users/USR-001", exchange -> {
         byte[] body = "{\"code\":0,\"id\":\"USR-001\",\"name\":\"alice\"}"
            .getBytes(StandardCharsets.UTF_8);
         exchange.getResponseHeaders().add("Content-Type", "application/json");
         exchange.sendResponseHeaders(200, body.length);
         exchange.getResponseBody().write(body);
         exchange.close();
      });
      server.start();
      try {
         int port = server.getAddress().getPort();
         String target = "http://127.0.0.1:" + port + "/api/users/USR-001";
         Path project = temporary.newFolder("rest-project").toPath();
         CanonicalCase testCase = restCaseFor(target);
         CaseApprovalRequest.ExecutionPolicy policy = new CaseApprovalRequest.ExecutionPolicy(
            "staging", List.of("127.0.0.1"), List.of("http"), List.of(), List.of("qa"),
            List.of(), List.of(), List.of(), "none", 0, 2);
         ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(project, testCase,
            policy);
         Workspace workspace = fixture.workspace();

         String scriptRef = "automation/features/USR-001.feature";
         String evidenceRef = "automation/evidence/USR-001-authoring-evidence.json";
         String source = ApiFixtures.approvedFeature().text()
            .replace("@req=REQ-001/criterion-1 @req=REQ-001/criterion-2",
               "@req=REQ-001/criterion-1")
            .replace("    * method get\n    * url '/api/users/USR-001'\n",
               "    * url '" + target + "'\n    * method get\n");
         AutomationManifest manifest = RunFixtures.manifestForSource(testCase, scriptRef, source,
            List.of("USR-001-main"), testCase.metadataStrings("requirementCriteria"),
            RunFixtures.REST_ASSERTIONS, evidenceRef);
         workspace.replaceAtomic(scriptRef, source.getBytes(StandardCharsets.UTF_8));
         RunFixtures.writeEvidence(workspace, evidenceRef, RunFixtures.greenFor(manifest));
         new ApiTechnicalReviewGate().review(testCase, FeatureSource.of(source))
            .persist(workspace);

         FormalRunBatch batch = FormalExecutionService.at(project).execute(
            ExecutionRequest.builder().workspace(workspace).manifests(List.of(manifest))
               .configVersion("cfg-1").build());

         assertEquals(1, batch.executed());
         assertEquals(1, batch.runs().size());
         FormalRunBatch.FormalRun run = batch.runs().get(0);
         assertTrue(run.observed());
         assertEquals(RunEvidence.ORIGIN_FORMAL, run.evidence().origin());
         assertEquals("rest", run.evidence().target().provider());
         assertTrue(run.evidence().target().navigationReached());
         assertEquals(target, run.evidence().target().reachedUrl());
         assertEquals(target, run.evidence().target().url());
         assertTrue(run.evidence().cleanReset());

         CaseExecutionResult joined = new ExecutionResultJoiner().join(new CaseExecutionHistory(
            testCase.caseId(), List.of(run.evidence()), List.of(), false, false,
            List.of("USR-001-main"), RunFixtures.REST_ASSERTIONS, Map.of(), 1,
            RunFixtures.REST_ASSERTIONS.size(), 1));
         assertEquals(CaseExecutionResult.PASS, joined.executionResult());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void webFormalExecutionObservesChannelReplayAndJoinsPass() throws Exception {
      Path project = temporary.newFolder("web-project").toPath();
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(project);
      Workspace workspace = fixture.workspace();
      AutomationManifest manifest = RunFixtures.webJsManifest();
      RunFixtures.installWebCheck(workspace, manifest);
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(),
         WebFixtures.executedGreenRun());

      FormalRunBatch batch = FormalExecutionService.at(project, WebFixtures.formalProvider())
         .execute(ExecutionRequest.builder().workspace(workspace)
            .manifests(List.of(manifest)).configVersion("cfg-1").build());

      assertEquals(1, batch.executed());
      assertEquals(1, batch.runs().size());
      FormalRunBatch.FormalRun run = batch.runs().get(0);
      assertTrue(run.observed());
      assertEquals(RunEvidence.ORIGIN_FORMAL, run.evidence().origin());
      assertEquals("cdp", run.evidence().target().provider());
      assertTrue(run.evidence().target().navigationReached());
      assertEquals(WebFixtures.PAGE_URL, run.evidence().target().reachedUrl());
      assertTrue(run.evidence().cleanReset());

      CaseExecutionResult joined = new ExecutionResultJoiner().join(new CaseExecutionHistory(
         WebFixtures.CASE_ID, List.of(run.evidence()), List.of(), false, false,
         List.of(WebFixtures.SCENARIO_ID),
         List.of(WebFixtures.ASSERTION_1, WebFixtures.ASSERTION_2), Map.of(), 1, 2, 1));
      assertEquals(CaseExecutionResult.PASS, joined.executionResult());
   }

   @Test
   public void restObservationWithoutRecordedHttpExchangeStaysUnsupported() throws Exception {
      Path project = temporary.newFolder("no-exchange").toPath();
      String digest = "a".repeat(64);
      Path run = project.resolve("runs").resolve("run-1").resolve("karate-json");
      java.nio.file.Files.createDirectories(run);
      String events = "{\"type\":\"FEATURE_EXIT\",\"data\":{\"sourceHash\":\"" + digest
         + "\",\"scenarioResults\":[{\"skipped\":false,\"stepResults\":[{\"result\":"
         + "{\"status\":\"passed\"}}]}]}}\n";
      java.nio.file.Files.writeString(run.resolve("karate-events.jsonl"), events,
         StandardCharsets.UTF_8);
      RunnerFormalObservationAdapter adapter = new RunnerFormalObservationAdapter(project,
         digest, "b".repeat(64), "staging", "rest", List.of("127.0.0.1"), List.of("http"));

      RunObservation observation = adapter.observe(SuiteRequest.builder()
         .paths("check.feature").origin(SuiteRequest.ORIGIN_FORMAL)
         .mode(SuiteRequest.MODE_FORMAL).sourceDigest(digest).build(), "run-1", digest);

      assertEquals(false, observation.observed());
   }

   private static CanonicalCase restCaseFor(String target) {
      CanonicalCase base = ApiFixtures.approvedCase();
      String approvedRequest = "GET " + target;
      List<String> plan = new ArrayList<>();
      for (String item : base.metadataStrings("assertionPlan")) {
         if (ApiFixtures.CRITERION_2.equals(item)) {
            continue;
         }
         plan.add("GET /api/users/USR-001".equals(item) ? approvedRequest : item);
      }
      CanonicalCase changed = ApiFixtures.withTexts(base, base.expectedResult(),
         base.steps().replace("GET /api/users/USR-001", approvedRequest), plan);
      Map<String, Object> metadata = new java.util.LinkedHashMap<>(changed.metadata());
      metadata.put("requirementCriteria", List.of(ApiFixtures.CRITERION_1));
      metadata.put("assertionPlan", plan);
      return new CanonicalCase(changed.caseId(), changed.module(), changed.title(),
         changed.preconditions(), changed.steps(), changed.expectedResult(), changed.priority(),
         changed.executionResult(), changed.caseSet(), changed.gap(), metadata);
   }
}
