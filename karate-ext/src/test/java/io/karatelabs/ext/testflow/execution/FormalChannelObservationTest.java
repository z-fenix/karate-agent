package io.karatelabs.ext.testflow.execution;

import com.sun.net.httpserver.HttpServer;
import io.karatelabs.common.Json;
import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.automation.api.ApiTechnicalReviewGate;
import io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider;
import io.karatelabs.ext.testflow.automation.web.WebFixtures;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Production-reachable channel-owned observation and pre-execution policy enforcement.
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
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests);
      server.start();
      try {
         String target = target(server);
         Path project = temporary.newFolder("rest-project").toPath();
         RestSetup setup = installRest(project, target, loopbackPolicy());

         FormalRunBatch batch = execute(project, setup.workspace(), setup.manifest());

         assertEquals(1, requests.get());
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

         assertEquals(target, run.record().target());
         assertEquals("staging", run.record().environment());
         assertEquals("rest", run.record().provider());
         assertLinkEvidenceExists(setup.workspace(), run.evidenceRef());

         CaseExecutionResult joined = new ExecutionResultJoiner().join(new CaseExecutionHistory(
            setup.testCase().caseId(), List.of(run.evidence()), List.of(), false, false,
            List.of("USR-001-main"), RunFixtures.REST_ASSERTIONS, Map.of(),
            setup.manifest().sourceDigest(), setup.manifest().approvedCaseDigest(), 1,
            RunFixtures.REST_ASSERTIONS.size(), 1));
         assertEquals(CaseExecutionResult.PASS, joined.executionResult());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void restOutsideApprovedHostPolicyReceivesZeroRequests() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests);
      server.start();
      try {
         Path project = temporary.newFolder("rest-host-policy").toPath();
         RestSetup setup = installRest(project, target(server), policy("approved.example.test",
            "http", List.of(), List.of()));

         FormalRunBatch batch = execute(project, setup.workspace(), setup.manifest());

         assertEquals(0, requests.get());
         assertEquals(0, batch.executed());
         assertTrue(batch.blocked() >= 1);
         assertTrue(batch.issues().stream()
            .anyMatch(issue -> issue.contains("policy.host.unauthorized")));
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void restOutsideApprovedProtocolPolicyReceivesZeroRequests() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests);
      server.start();
      try {
         Path project = temporary.newFolder("rest-protocol-policy").toPath();
         RestSetup setup = installRest(project, target(server),
            policy("127.0.0.1", "https", List.of(), List.of()));

         FormalRunBatch batch = execute(project, setup.workspace(), setup.manifest());

         assertEquals(0, requests.get());
         assertEquals(0, batch.executed());
         assertTrue(batch.issues().stream()
            .anyMatch(issue -> issue.contains("policy.protocol.unauthorized")));
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void unenforcedAccountRolePolicyBlocksBeforeAnyRequest() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests);
      server.start();
      try {
         Path project = temporary.newFolder("rest-account-policy").toPath();
         RestSetup setup = installRest(project, target(server),
            policy("127.0.0.1", "http", List.of("qa"), List.of()));

         FormalRunBatch batch = execute(project, setup.workspace(), setup.manifest());

         assertEquals(0, requests.get());
         assertEquals(0, batch.executed());
         assertTrue(batch.issues().stream()
            .anyMatch(issue -> issue.contains("policy.unenforced:accountRoles")));
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void unresolvedRestTargetBlocksBeforeAnyRequest() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests);
      server.start();
      try {
         Path project = temporary.newFolder("rest-unresolved-target").toPath();
         RestSetup setup = installRest(project, target(server), loopbackPolicy());
         String source = "Feature: unresolved\n"
            + "  @scenario=USR-001-main @assertion=USR-001-A1\n"
            + "  @req=REQ-001/criterion-1\n"
            + "  Scenario: unresolved\n"
            + "    * url baseUrl\n"
            + "    * method get\n";
         AutomationManifest manifest = installSource(setup.workspace(), setup.testCase(), source);

         SecurityException block = policyBlock(project, setup, manifest, loopbackPolicy());

         assertTrue(block.getMessage().contains("policy.target.unresolved"));
         assertEquals(0, requests.get());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void destructiveWriteWithoutAuthorizationBlocksBeforeAnyRequest() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests);
      server.start();
      try {
         Path project = temporary.newFolder("rest-write-policy").toPath();
         RestSetup setup = installRest(project, target(server), loopbackPolicy());
         String source = writeSource(target(server), "post");
         AutomationManifest manifest = installSource(setup.workspace(), setup.testCase(), source);

         SecurityException block = policyBlock(project, setup, manifest, loopbackPolicy());

         assertTrue(block.getMessage().contains("policy.write.unauthorized"));
         assertEquals(0, requests.get());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void deleteWithoutCleanupAuthorizationBlocksBeforeAnyRequest() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests);
      server.start();
      try {
         Path project = temporary.newFolder("rest-cleanup-policy").toPath();
         RestSetup setup = installRest(project, target(server), loopbackPolicy());
         String source = writeSource(target(server), "delete");
         AutomationManifest manifest = installSource(setup.workspace(), setup.testCase(), source);
         CaseApprovalRequest.ExecutionPolicy policy = new CaseApprovalRequest.ExecutionPolicy(
            "staging", List.of("127.0.0.1"), List.of("http"), List.of(), List.of(), List.of(),
            List.of(setup.testCase().caseId()), List.of(), "none", 0, 2);

         SecurityException block = policyBlock(project, setup, manifest, policy);

         assertTrue(block.getMessage().contains("policy.cleanup.unauthorized"));
         assertEquals(0, requests.get());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void webWriteAuthorizationPolicyBlocksBeforeOpeningADriver() throws Exception {
      Path project = temporary.newFolder("web-write-policy").toPath();
      CaseApprovalRequest.ExecutionPolicy policy = webPolicy(List.of("TC-FORMAL-001"),
         List.of());
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(project,
         List.of(WebFixtures.approvedCase()), policy);
      AutomationManifest manifest = webManifest(fixture.workspace());
      AtomicInteger opens = new AtomicInteger();

      FormalRunBatch batch = FormalExecutionService.at(project, countingProvider(opens))
         .execute(ExecutionRequest.builder().workspace(fixture.workspace())
            .manifests(List.of(manifest)).configVersion("cfg-1").build());

      assertEquals(0, opens.get());
      assertEquals(0, batch.executed());
      assertTrue(batch.issues().stream()
         .anyMatch(issue -> issue.contains("policy.write.unauthorized")));
   }

   @Test
   public void webCleanupAuthorizationPolicyBlocksBeforeOpeningADriver() throws Exception {
      Path project = temporary.newFolder("web-cleanup-policy").toPath();
      CaseApprovalRequest.ExecutionPolicy policy = webPolicy(List.of("WEB-001"),
         List.of("TC-FORMAL-001"));
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(project,
         List.of(WebFixtures.approvedCase()), policy);
      AutomationManifest manifest = webManifest(fixture.workspace());
      AtomicInteger opens = new AtomicInteger();

      FormalRunBatch batch = FormalExecutionService.at(project, countingProvider(opens))
         .execute(ExecutionRequest.builder().workspace(fixture.workspace())
            .manifests(List.of(manifest)).configVersion("cfg-1").build());

      assertEquals(0, opens.get());
      assertEquals(0, batch.executed());
      assertTrue(batch.issues().stream()
         .anyMatch(issue -> issue.contains("policy.cleanup.unauthorized")));
   }

   @Test
   public void flowDataTamperCannotOverrideDigestVerifiedSelectionAndPolicy() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests);
      server.start();
      try {
         String target = target(server);
         Path project = temporary.newFolder("rest-flow-tamper").toPath();
         RestSetup setup = installRest(project, target, loopbackPolicy());
         tamperFlowApprovalCopy(setup.workspace());

         FormalRunBatch batch = execute(project, setup.workspace(), setup.manifest());

         assertEquals(1, requests.get());
         assertEquals(1, batch.executed());
         assertEquals(setup.testCase().caseId(), batch.runs().get(0).caseId());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void webFormalExecutionObservesChannelReplayAndJoinsPass() throws Exception {
      Path project = temporary.newFolder("web-project").toPath();
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(project,
         List.of(WebFixtures.approvedCase()), webFormalPolicy());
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
         List.of(WebFixtures.ASSERTION_1, WebFixtures.ASSERTION_2), Map.of(),
         manifest.sourceDigest(), manifest.approvedCaseDigest(), 1, 2, 1));
      assertEquals(CaseExecutionResult.PASS, joined.executionResult());
   }

   @Test
   public void restObservationWithoutRecordedHttpExchangeStaysUnsupported() throws Exception {
      Path project = temporary.newFolder("no-exchange").toPath();
      String digest = "a".repeat(64);
      writeEvents(project, featureExit(digest));

      RunObservation observation = adapter(project, digest).observe(request(digest), "run-1",
         digest);

      assertEquals(false, observation.observed());
   }

   @Test
   public void restObservationWithMultipleExchangesStaysUnsupported() throws Exception {
      Path project = temporary.newFolder("multi-exchange").toPath();
      String digest = "a".repeat(64);
      writeEvents(project, featureExit(digest,
         exchange("https://first.example.test/users", "GET", 200),
         exchange("https://second.example.test/users", "GET", 200)));

      RunObservation observation = adapter(project, digest).observe(request(digest), "run-1",
         digest);

      assertEquals(false, observation.observed());
   }

   @Test
   public void restObservationWithMismatchedSourceHashStaysUnsupported() throws Exception {
      Path project = temporary.newFolder("source-mismatch").toPath();
      String digest = "a".repeat(64);
      writeEvents(project, featureExit("b".repeat(64),
         exchange("https://example.test/users", "GET", 200)));

      RunObservation observation = adapter(project, digest).observe(request(digest), "run-1",
         digest);

      assertEquals(false, observation.observed());
   }

   // ---- setup helpers ----

   private static FormalRunBatch execute(Path project, Workspace workspace,
                                         AutomationManifest manifest) {
      return FormalExecutionService.at(project).execute(ExecutionRequest.builder()
         .workspace(workspace).manifests(List.of(manifest)).configVersion("cfg-1").build());
   }

   private static HttpServer server(AtomicInteger requests) throws Exception {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/api/users/USR-001", exchange -> {
         requests.incrementAndGet();
         byte[] body = "{\"code\":0,\"id\":\"USR-001\",\"name\":\"alice\"}"
            .getBytes(StandardCharsets.UTF_8);
         exchange.getResponseHeaders().add("Content-Type", "application/json");
         exchange.sendResponseHeaders(200, body.length);
         exchange.getResponseBody().write(body);
         exchange.close();
      });
      return server;
   }

   private static String target(HttpServer server) {
      return "http://127.0.0.1:" + server.getAddress().getPort() + "/api/users/USR-001";
   }

   private static CaseApprovalRequest.ExecutionPolicy loopbackPolicy() {
      return policy("127.0.0.1", "http", List.of(), List.of());
   }

   private static CaseApprovalRequest.ExecutionPolicy policy(String host, String protocol,
                                                             List<String> accountRoles,
                                                             List<String> secretRefs) {
      return new CaseApprovalRequest.ExecutionPolicy("staging", List.of(host),
         List.of(protocol), List.of(), accountRoles, secretRefs, List.of(), List.of(), "none",
         0, 2);
   }

   private static CaseApprovalRequest.ExecutionPolicy webFormalPolicy() {
      return webPolicy(List.of(), List.of());
   }

   private static CaseApprovalRequest.ExecutionPolicy webPolicy(List<String> writeIds,
                                                                List<String> cleanupIds) {
      return new CaseApprovalRequest.ExecutionPolicy("staging", List.of("app.example.test"),
         List.of("https"), List.of("cdp"), List.of(), List.of(), writeIds, cleanupIds, "none",
         0, 2);
   }

   private static AutomationManifest webManifest(Workspace workspace) {
      AutomationManifest manifest = RunFixtures.webJsManifest();
      RunFixtures.installWebCheck(workspace, manifest);
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(),
         WebFixtures.executedGreenRun());
      return manifest;
   }

   private static WebDriverSessionProvider countingProvider(AtomicInteger opens) {
      return new WebDriverSessionProvider() {
         @Override
         public io.karatelabs.ext.testflow.automation.web.WebDriverSession open(Path projectRoot) {
            opens.incrementAndGet();
            return WebFixtures.validSession();
         }

         @Override
         public io.karatelabs.ext.testflow.automation.web.WebDriverSession open(Path projectRoot,
                                                                                String batchId) {
            opens.incrementAndGet();
            return WebFixtures.validSession();
         }
      };
   }

   private static AutomationManifest installSource(Workspace workspace, CanonicalCase testCase,
                                                    String source) {
      String scriptRef = "automation/features/USR-001.feature";
      workspace.replaceAtomic(scriptRef, source.getBytes(StandardCharsets.UTF_8));
      return RunFixtures.manifestForSource(testCase, scriptRef, source,
         List.of("USR-001-main"), testCase.metadataStrings("requirementCriteria"),
         RunFixtures.REST_ASSERTIONS, "automation/evidence/USR-001-authoring-evidence.json");
   }

   private static String writeSource(String target, String method) {
      return "Feature: write\n"
         + "  @scenario=USR-001-main @assertion=USR-001-A1\n"
         + "  @req=REQ-001/criterion-1\n"
         + "  Scenario: write\n"
         + "    * url '" + target + "'\n"
         + "    * method " + method + "\n";
   }

   private static SecurityException policyBlock(Path project, RestSetup setup,
                                                AutomationManifest manifest,
                                                CaseApprovalRequest.ExecutionPolicy policy) {
      try {
         new ProductionFormalRunner(project, WebFixtures.formalProvider()).run(
            setup.workspace(), setup.testCase(), manifest, policy, "cfg-1", Map.of());
      } catch (SecurityException e) {
         return e;
      }
      throw new AssertionError("expected a fail-closed policy block");
   }

   private RestSetup installRest(Path project, String target,
                                 CaseApprovalRequest.ExecutionPolicy policy) {
      CanonicalCase testCase = restCaseFor(target);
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
      new ApiTechnicalReviewGate().review(testCase, FeatureSource.of(source)).persist(workspace);
      return new RestSetup(workspace, manifest, testCase);
   }

   private static void tamperFlowApprovalCopy(Workspace workspace) {
      new FlowStore(workspace).update(snapshot -> {
         Map<String, Object> data = new LinkedHashMap<>(snapshot.data());
         Map<String, Object> approval = new LinkedHashMap<>();
         Object raw = data.get("casesApproval");
         if (raw instanceof Map<?, ?> map) {
            map.forEach((key, value) -> approval.put(String.valueOf(key), value));
         }
         approval.put("selectedCaseIds", List.of("TC-FORMAL-001"));
         Map<String, Object> policy = new LinkedHashMap<>();
         policy.put("targetEnvironment", "staging");
         policy.put("allowedHosts", List.of("wrong.example.test"));
         policy.put("protocols", List.of("https"));
         policy.put("browsers", List.of());
         policy.put("accountRoles", List.of());
         policy.put("secretReferences", List.of());
         policy.put("allowedWriteCaseIds", List.of());
         policy.put("allowedCleanupCaseIds", List.of());
         policy.put("mockPolicy", "none");
         policy.put("maxRetries", 0);
         policy.put("maxRepairs", 0);
         approval.put("executionPolicy", policy);
         data.put("casesApproval", approval);
         return snapshot.withData(data);
      });
   }

   private static void assertLinkEvidenceExists(Workspace workspace, String linkRef)
      throws Exception {
      assertTrue(Files.isRegularFile(workspace.resolve(linkRef)));
      Map<String, Object> link = object(Files.readString(workspace.resolve(linkRef),
         StandardCharsets.UTF_8));
      String evidenceRef = String.valueOf(link.get("evidenceRef"));
      assertTrue("resolved evidence cannot be missing: " + evidenceRef,
         Files.isRegularFile(workspace.resolve(evidenceRef)));
   }

   private static RunnerFormalObservationAdapter adapter(Path project, String digest) {
      return new RunnerFormalObservationAdapter(project, digest, "b".repeat(64), "staging",
         "rest", List.of(), List.of(), "");
   }

   private static SuiteRequest request(String digest) {
      return SuiteRequest.builder().paths("check.feature").origin(SuiteRequest.ORIGIN_FORMAL)
         .mode(SuiteRequest.MODE_FORMAL).sourceDigest(digest).build();
   }

   private static void writeEvents(Path project, String events) throws Exception {
      Path run = project.resolve("runs").resolve("run-1").resolve("karate-json");
      Files.createDirectories(run);
      Files.writeString(run.resolve("karate-events.jsonl"), events, StandardCharsets.UTF_8);
   }

   private static String featureExit(String digest, String... exchanges) {
      List<Object> steps = new ArrayList<>();
      for (String exchange : exchanges) {
         steps.add(Map.of("embeds", List.of(Map.of("name", "http-exchange",
            "parts", List.of(Map.of("data", exchange))))));
      }
      Map<String, Object> scenario = new LinkedHashMap<>();
      scenario.put("skipped", false);
      scenario.put("stepResults", steps);
      Map<String, Object> data = new LinkedHashMap<>();
      data.put("sourceHash", digest);
      data.put("scenarioResults", List.of(scenario));
      Map<String, Object> event = new LinkedHashMap<>();
      event.put("type", "FEATURE_EXIT");
      event.put("data", data);
      return Json.of(event).toString() + "\n";
   }

   private static String exchange(String url, String method, int status) {
      Map<String, Object> request = new LinkedHashMap<>();
      request.put("url", url);
      request.put("method", method);
      Map<String, Object> response = new LinkedHashMap<>();
      response.put("status", status);
      Map<String, Object> exchange = new LinkedHashMap<>();
      exchange.put("request", request);
      exchange.put("response", response);
      return Base64.getEncoder().encodeToString(
         Json.of(exchange).toString().getBytes(StandardCharsets.UTF_8));
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> object(String json) {
      Object parsed = Json.parseStrict(json);
      assertTrue(parsed instanceof Map);
      return (Map<String, Object>) parsed;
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
      Map<String, Object> metadata = new LinkedHashMap<>(changed.metadata());
      metadata.put("requirementCriteria", List.of(ApiFixtures.CRITERION_1));
      metadata.put("assertionPlan", plan);
      return new CanonicalCase(changed.caseId(), changed.module(), changed.title(),
         changed.preconditions(), changed.steps(), changed.expectedResult(), changed.priority(),
         changed.executionResult(), changed.caseSet(), changed.gap(), metadata);
   }

   private record RestSetup(Workspace workspace, AutomationManifest manifest,
                            CanonicalCase testCase) {
   }
}
