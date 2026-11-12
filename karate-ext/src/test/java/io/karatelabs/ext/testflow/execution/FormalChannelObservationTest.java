package io.karatelabs.ext.testflow.execution;

import com.sun.net.httpserver.HttpServer;
import io.karatelabs.common.Json;
import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.automation.api.ApiTechnicalReviewGate;
import io.karatelabs.ext.testflow.automation.api.ApiAssertionMapper;
import io.karatelabs.ext.testflow.automation.web.WebDriverSession;
import io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider;
import io.karatelabs.ext.testflow.automation.web.WebFixtures;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Production-reachable channel-owned observation, policy enforcement and terminal-settlement
 * ordering.
 *
 * <p>These tests construct {@link FormalExecutionService} through its production factory or the
 * production runner directly. REST observation is read from the real local Karate runner's
 * recorded HTTP exchange; Web observation is read from the production Web channel replay through a
 * controlled local driver session. No test supplies a {@link RunObservation.Adapter}, request
 * observation metadata or fabricated target/provider proof.</p>
 */
public class FormalChannelObservationTest {

   private static final String FAILING_BODY = "{\"code\":1,\"id\":\"USR-001\",\"name\":\"alice\"}";

   @Rule
   public TemporaryFolder temporary = new TemporaryFolder();

   @Test
   public void restFormalExecutionObservesRealHttpExchangeAndJoinsPass() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests, greenBody());
      server.start();
      try {
         String target = target(server);
         Path project = temporary.newFolder("rest-project").toPath();
         RestSetup setup = installRest(project, target, loopbackPolicy(), false);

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
   public void restAuthoringRedirectCannotContactHostOutsideT() throws Exception {
      redirectCannotEscapeApproval(false);
   }

   @Test
   public void savedRestFormalRedirectCannotContactHostOutsideT() throws Exception {
      redirectCannotEscapeApproval(true);
   }

   private void redirectCannotEscapeApproval(boolean formal) throws Exception {
      AtomicInteger approvedRequests = new AtomicInteger();
      AtomicInteger outsideRequests = new AtomicInteger();
      HttpServer outside = server(outsideRequests, greenBody());
      HttpServer approved = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      approved.createContext("/api/users/USR-001", exchange -> {
         approvedRequests.incrementAndGet();
         exchange.getResponseHeaders().add("Location", "http://localhost:"
            + outside.getAddress().getPort() + "/api/users/USR-001");
         exchange.sendResponseHeaders(302, -1);
         exchange.close();
      });
      outside.start();
      approved.start();
      Path project = retainedProject(formal ? "redirect-formal" : "redirect-authoring");
      try {
         RestSetup setup = installRest(project, target(approved), loopbackPolicy(), false);
         // Previously saved ordinary source, with no redirect safeguard in the template.
         RunEvidence evidence;
         if (formal) {
            FormalRunBatch batch = execute(project, setup.workspace(), setup.manifest());
            assertEquals(1, batch.executed());
            evidence = batch.runs().getFirst().evidence();
         } else {
            evidence = RepairExecutionBridge.authoringValidation(setup.workspace(),
               setup.testCase(), setup.manifest(), loopbackPolicy(), "cfg-1", Map.of());
         }
         Files.writeString(project.resolve("redirect-proof.json"), Json.stringifyStrict(Map.of(
            "formal", formal, "approvedRequests", approvedRequests.get(),
            "outsideRequests", outsideRequests.get(), "runId", evidence.runId(),
            "terminalStatus", evidence.terminalStatus(), "sourceDigest", setup.manifest().sourceDigest())));
         assertEquals(1, approvedRequests.get());
         assertEquals("no redirected request may leave immutable T host scope", 0, outsideRequests.get());
         assertEquals("an actual 302 must not become the approved 200/PASS",
            RunEvidence.STATUS_FAILED, evidence.terminalStatus());
         assertTrue(evidence.assertions().stream().anyMatch(assertion ->
            "200".equals(assertion.expected()) && "302".equals(assertion.actual())));
      } finally {
         approved.stop(0);
         outside.stop(0);
         Files.writeString(project.resolve("listeners-stopped"), "both owned listeners stopped\n");
      }
   }

   private static Path retainedProject(String name) throws IOException {
      Path project = Path.of("target/test-flow-final-review-round1", name,
         "run-" + java.util.UUID.randomUUID()).toAbsolutePath();
      Files.createDirectories(project);
      System.out.println("ROUND1_OWNED_PROJECT=" + project);
      return project;
   }

   @Test
   public void restOutsideApprovedHostPolicyReceivesZeroRequests() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests, greenBody());
      server.start();
      try {
         Path project = temporary.newFolder("rest-host-policy").toPath();
         RestSetup setup = installRest(project, target(server),
            policy("approved.example.test", "http", List.of("qa"), List.of()), false);

         FormalRunBatch batch = execute(project, setup.workspace(), setup.manifest());

         assertEquals(0, requests.get());
         assertEquals(0, batch.executed());
         assertTrue(batch.issues().stream()
            .anyMatch(issue -> issue.contains("policy.host.unauthorized")));
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void restOutsideApprovedProtocolPolicyReceivesZeroRequests() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests, greenBody());
      server.start();
      try {
         Path project = temporary.newFolder("rest-protocol-policy").toPath();
         RestSetup setup = installRest(project, target(server),
            policy("127.0.0.1", "https", List.of(), List.of()), false);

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
   public void unresolvedRestTargetBlocksBeforeAnyRequest() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests, greenBody());
      server.start();
      try {
         Path project = temporary.newFolder("rest-unresolved-target").toPath();
         RestSetup setup = installRest(project, target(server), loopbackPolicy(), false);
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
      HttpServer server = server(requests, greenBody());
      server.start();
      try {
         Path project = temporary.newFolder("rest-write-policy").toPath();
         RestSetup setup = installRest(project, target(server), loopbackPolicy(), false);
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
      HttpServer server = server(requests, greenBody());
      server.start();
      try {
         Path project = temporary.newFolder("rest-cleanup-policy").toPath();
         RestSetup setup = installRest(project, target(server), loopbackPolicy(), false);
         String source = writeSource(target(server), "delete");
         AutomationManifest manifest = installSource(setup.workspace(), setup.testCase(), source);

         SecurityException block = policyBlock(project, setup, manifest, loopbackPolicy());

         assertTrue(block.getMessage().contains("policy.cleanup.unauthorized"));
         assertEquals(0, requests.get());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void cleanupOnlyDeleteRunsWithoutWriteAuthorization() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests, greenBody());
      server.start();
      try {
         Path project = temporary.newFolder("rest-cleanup-only").toPath();
         RestSetup setup = installRest(project, target(server), loopbackPolicy(), false);
         String source = writeSource(target(server), "delete");
         AutomationManifest manifest = installSource(setup.workspace(), setup.testCase(), source);
         CaseApprovalRequest.ExecutionPolicy policy = explicitPolicy(List.of(),
            List.of(setup.testCase().caseId()));

         ProductionFormalRunner.Pending pending = new ProductionFormalRunner(project,
            WebFixtures.formalProvider()).start(setup.workspace(), setup.testCase(), manifest,
            policy, "cfg-1", Map.of());
         pending.complete();

         assertEquals(1, requests.get());
         assertEquals(RunEvidence.STATUS_PASSED, pending.record().terminalStatus());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void destructiveDeleteRequiresWriteAuthorization() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests, greenBody());
      server.start();
      try {
         Path project = temporary.newFolder("rest-destructive-delete").toPath();
         RestSetup setup = installRest(project, target(server), loopbackPolicy(), false);
         CanonicalCase destructive = destructive(setup.testCase());
         String source = writeSource(target(server), "delete");
         AutomationManifest manifest = installSource(setup.workspace(), destructive, source);
         CaseApprovalRequest.ExecutionPolicy policy = explicitPolicy(List.of(),
            List.of(destructive.caseId()));

         SecurityException block = policyBlock(project, destructive, setup.workspace(),
            manifest, policy);

         assertTrue(block.getMessage().contains("policy.write.unauthorized"));
         assertEquals(0, requests.get());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void rawSecretInSourceBlocksBeforeAnyRequest() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests, greenBody());
      server.start();
      try {
         Path project = temporary.newFolder("rest-raw-secret").toPath();
         RestSetup setup = installRest(project, target(server), loopbackPolicy(), false);
         String source = "# sk-proj-1234567890abcdef\n" + writeSource(target(server), "get");
         AutomationManifest manifest = installSource(setup.workspace(), setup.testCase(), source);

         SecurityException block = policyBlock(project, setup, manifest, loopbackPolicy());

         assertTrue(block.getMessage().contains("policy.secret.raw"));
         assertEquals(0, requests.get());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void unauthorizedSecretReferenceBlocksBeforeAnyRequest() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests, greenBody());
      server.start();
      try {
         Path project = temporary.newFolder("rest-secret-reference").toPath();
         CaseApprovalRequest.ExecutionPolicy noSecrets = policy("127.0.0.1", "http",
            List.of("qa"), List.of());
         RestSetup setup = installRest(project, target(server), noSecrets, false);
         String source = "# secret://qa/user\n" + writeSource(target(server), "get");
         AutomationManifest manifest = installSource(setup.workspace(), setup.testCase(), source);

         SecurityException block = policyBlock(project, setup, manifest, noSecrets);

         assertTrue(block.getMessage().contains("policy.secret.unauthorized"));
         assertEquals(0, requests.get());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void allowedSecretReferenceDoesNotBlock() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests, greenBody());
      server.start();
      try {
         Path project = temporary.newFolder("rest-allowed-secret").toPath();
         RestSetup setup = installRest(project, target(server), loopbackPolicy(), false);
         String source = "# secret://qa/user\n" + writeSource(target(server), "get");
         AutomationManifest manifest = installSource(setup.workspace(), setup.testCase(), source);

         ProductionFormalRunner.Pending pending = new ProductionFormalRunner(project,
            WebFixtures.formalProvider()).start(setup.workspace(), setup.testCase(), manifest,
            loopbackPolicy(), "cfg-1", Map.of());
         pending.complete();

         assertEquals(1, requests.get());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void restTrailingCommentsUseTheSharedRestrictedSourceGrammar() {
      String source = "Feature: comments\n"
         + "  @scenario=USR-001-main @assertion=USR-001-A1\n"
         + "  @req=REQ-001/criterion-1\n"
         + "  Scenario: comments\n"
         + "    * url 'http://127.0.0.1:9/api/users/USR-001#frag' # approved target\n"
         + "    * method get # read-only\n";

      ProductionFormalRunner.ParsedRequests parsed = ProductionFormalRunner.parseRequests(
         source.getBytes(StandardCharsets.UTF_8));

      assertFalse(parsed.unresolved());
      assertEquals(1, parsed.requests().size());
      assertEquals("http://127.0.0.1:9/api/users/USR-001#frag",
         parsed.requests().get(0).url());
      assertEquals("GET", parsed.requests().get(0).method());
   }

   @Test
   public void trailingCommentGrammarKeepsUrlFragmentsAndQuotedHashes() {
      assertEquals("url 'http://127.0.0.1:9/api/users/USR-001#frag'",
         ApiAssertionMapper.stripTrailingComment(
            "url 'http://127.0.0.1:9/api/users/USR-001#frag' # approved target"));
      assertEquals("url \"http://127.0.0.1:9/a # b\"",
         ApiAssertionMapper.stripTrailingComment("url \"http://127.0.0.1:9/a # b\" # comment"));
      assertEquals("url http://127.0.0.1:9/path#frag",
         ApiAssertionMapper.stripTrailingComment("url http://127.0.0.1:9/path#frag"));
      assertEquals("", ApiAssertionMapper.stripTrailingComment("# whole-line comment"));
   }

   @Test
   public void commentedOutsideApprovedHostStillBlocksWithZeroRequests() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests, greenBody());
      server.start();
      try {
         Path project = temporary.newFolder("rest-commented-host").toPath();
         RestSetup setup = installRest(project, target(server), loopbackPolicy(), false);
         AutomationManifest manifest = installSource(setup.workspace(), setup.testCase(),
            commentedWriteSource(target(server), "get"));

         SecurityException block = policyBlock(project, setup.testCase(), setup.workspace(),
            manifest, policy("approved.example.test", "http", List.of("qa"), List.of()));

         assertTrue(block.getMessage().contains("policy.host.unauthorized"));
         assertEquals(0, requests.get());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void commentedMultipleRequestsStillBlockBeforeAnyRequest() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests, greenBody());
      server.start();
      try {
         Path project = temporary.newFolder("rest-commented-multiple").toPath();
         RestSetup setup = installRest(project, target(server), loopbackPolicy(), false);
         String source = "Feature: multiple\n"
            + "  @scenario=USR-001-main @assertion=USR-001-A1\n"
            + "  @req=REQ-001/criterion-1\n"
            + "  Scenario: multiple\n"
            + "    * url '" + target(server) + "' # first target\n"
            + "    * method get # first request\n"
            + "    * url '" + target(server) + "' # second target\n"
            + "    * method get # second request\n";
         AutomationManifest manifest = installSource(setup.workspace(), setup.testCase(), source);

         SecurityException block = policyBlock(project, setup.testCase(), setup.workspace(),
            manifest, loopbackPolicy());

         assertTrue(block.getMessage().contains("observation.multiple-exchanges"));
         assertEquals(0, requests.get());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void restDescriptionTextIsNotRequestStructure() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests, greenBody());
      server.start();
      try {
         Path project = temporary.newFolder("rest-description").toPath();
         RestSetup setup = installRest(project, target(server), loopbackPolicy(), false);
         String source = "Feature: description\n"
            + "  @scenario=USR-001-main @assertion=USR-001-A1\n"
            + "  @req=REQ-001/criterion-1\n"
            + "  Scenario: description\n"
            + "    method post\n"
            + "    * url '" + target(server) + "'\n"
            + "    * method get\n";
         AutomationManifest manifest = installSource(setup.workspace(), setup.testCase(), source);

         ProductionFormalRunner.Pending pending = new ProductionFormalRunner(project,
            WebFixtures.formalProvider()).start(setup.workspace(), setup.testCase(), manifest,
            loopbackPolicy(), "cfg-1", Map.of());
         pending.complete();

         assertEquals(1, requests.get());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void flowDataTamperCannotOverrideDigestVerifiedSelectionAndPolicy() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests, greenBody());
      server.start();
      try {
         String target = target(server);
         Path project = temporary.newFolder("rest-flow-tamper").toPath();
         RestSetup setup = installRest(project, target, loopbackPolicy(), false);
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
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(project);
      Workspace workspace = fixture.workspace();
      AutomationManifest manifest = webManifest(workspace);
      AtomicInteger opens = new AtomicInteger();

      FormalRunBatch batch = FormalExecutionService.at(project, countingProvider(opens))
         .execute(ExecutionRequest.builder().workspace(workspace).manifests(List.of(manifest))
            .configVersion("cfg-1").build());

      assertEquals(1, opens.get());
      assertEquals(1, batch.executed());
      FormalRunBatch.FormalRun run = batch.runs().get(0);
      assertTrue(run.observed());
      assertEquals("cdp", run.evidence().target().provider());
      assertEquals(WebFixtures.PAGE_URL, run.evidence().target().reachedUrl());

      CaseExecutionResult joined = new ExecutionResultJoiner().join(new CaseExecutionHistory(
         WebFixtures.CASE_ID, List.of(run.evidence()), List.of(), false, false,
         List.of(WebFixtures.SCENARIO_ID),
         List.of(WebFixtures.ASSERTION_1, WebFixtures.ASSERTION_2), Map.of(),
         manifest.sourceDigest(), manifest.approvedCaseDigest(), 1, 2, 1));
      assertEquals(CaseExecutionResult.PASS, joined.executionResult());
   }

   @Test
   public void webFormalRunExportsCompleteReportWithAuthenticatedConfiguration() throws Exception {
      WebReportFacts facts = installWebFormalReport();
      assertEquals(1, facts.batch().executed());
      Map<String, Object> meta = readJson(facts.workspace()
         .resolve("runs/" + facts.runId() + "/meta.json"));
      assertEquals(facts.runId(), meta.get("runId"));
      @SuppressWarnings("unchecked")
      Map<String, Object> configuration = (Map<String, Object>) meta.get("configuration");
      assertEquals("chrome", configuration.get("browser"));
      assertEquals("120.0.0.0", configuration.get("browserVersion"));
      assertEquals("https", configuration.get("protocol"));
      assertEquals("cfg-web", configuration.get("configVersion"));
      assertEquals("staging", configuration.get("environment"));
      assertEquals(WebFixtures.PAGE_URL, configuration.get("target"));
      assertTrue(String.valueOf(configuration.get("capabilities")).contains("cdp")
         || configuration.get("capabilities") instanceof Map);

      io.karatelabs.ext.testflow.TestFlowService.ExportResult result =
         new io.karatelabs.ext.testflow.TestFlowService(facts.project())
            .export(WebFixtures.FLOW_ID, "reports");
      tools.jackson.databind.JsonNode report = new tools.jackson.databind.json.JsonMapper()
         .readTree(facts.workspace().resolve("reports/test-report.json"));
      assertEquals(result.integrityIssues().toString(), "PASS", result.testVerdict());
      assertEquals("absent optional manifest status proof cannot claim verified implementation",
         "not_implemented", report.get("cases").get(0).get("automationStatus").asText());
      assertTrue(report.get("cases").get(0).get("disclosures").toString()
         .contains("report.gap.automation-status-proof"));
      String issues = result.integrityIssues().toString();
      assertFalse(issues, issues.contains("native.karate.artifact.missing"));
      assertFalse(issues, issues.contains("integrity.run-config"));
      assertFalse(issues, issues.contains("integrity.run-meta"));
      tools.jackson.databind.JsonNode environment =
         report.get("sections").get("8-environment");
      assertEquals("chrome", environment.get("browser").asText());
      assertEquals("https", environment.get("protocol").asText());
      assertEquals("cfg-web", environment.get("configVersion").asText());
      String junit = Files.readString(facts.workspace().resolve("reports/karate/junit.xml"));
      assertTrue(junit, junit.contains("tests=\"1\""));
      assertTrue(junit.contains(WebFixtures.CASE_ID));
   }

   @Test
   public void webFormalRunWithoutItsMetaIsIncompleteNotKarateNativeMissing() throws Exception {
      WebReportFacts facts = installWebFormalReport();
      Files.delete(facts.workspace().resolve("runs/" + facts.runId() + "/meta.json"));
      io.karatelabs.ext.testflow.TestFlowService.ExportResult result =
         new io.karatelabs.ext.testflow.TestFlowService(facts.project())
            .export(WebFixtures.FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      String issues = result.integrityIssues().toString();
      assertTrue(issues, issues.contains("integrity.run-meta.missing:" + facts.runId()));
      assertFalse(issues, issues.contains("native.karate.artifact.missing"));
   }

   @Test
   public void tamperedWebMetaCannotAlterReportConfiguration() throws Exception {
      WebReportFacts facts = installWebFormalReport();
      Path meta = facts.workspace().resolve("runs/" + facts.runId() + "/meta.json");
      Map<String, Object> document = readJson(meta);
      @SuppressWarnings("unchecked")
      Map<String, Object> configuration = (Map<String, Object>) document.get("configuration");
      configuration.put("browser", "evil-browser");
      facts.workspace().replaceAtomic("runs/" + facts.runId() + "/meta.json",
         (Json.of(document).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8));
      io.karatelabs.ext.testflow.TestFlowService.ExportResult result =
         new io.karatelabs.ext.testflow.TestFlowService(facts.project())
            .export(WebFixtures.FLOW_ID, "reports");
      assertEquals("INCOMPLETE", result.testVerdict());
      assertTrue(result.integrityIssues().toString()
         .contains("integrity.run-meta.digest:" + facts.runId()));
      String report = Files.readString(facts.workspace().resolve("reports/test-report.json"));
      assertFalse(report.contains("evil-browser"));
   }

   private WebReportFacts installWebFormalReport() throws Exception {
      Path project = temporary.newFolder("web-report-" + java.util.UUID.randomUUID()).toPath();
      WebFixtures.Fixture fixture = WebFixtures.installWebOnlyAuthoringWorkspace(project);
      Workspace workspace = fixture.workspace();
      AutomationManifest manifest = RunFixtures.webJsManifest();
      RunFixtures.installWebCheck(workspace, manifest);
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(), WebFixtures.executedGreenRun());
      FormalRunBatch batch = FormalExecutionService.at(project, WebFixtures.formalProvider())
         .execute(ExecutionRequest.builder().workspace(workspace)
            .manifests(List.of(manifest)).configVersion("cfg-web").build());
      String runId = batch.runs().isEmpty() ? "" : batch.runs().get(0).record().runId();
      return new WebReportFacts(project, workspace, batch, runId);
   }

   private record WebReportFacts(Path project, Workspace workspace, FormalRunBatch batch,
                                 String runId) {
   }

   private static Map<String, Object> readJson(Path path) throws Exception {
      Object parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
      Map<String, Object> values = new LinkedHashMap<>();
      ((Map<?, ?>) parsed).forEach((key, value) -> values.put(String.valueOf(key), value));
      return values;
   }

   @Test
   public void webReadOnlyCaseRunsDespiteUnrelatedWriteAndCleanupAuthorizations() throws Exception {
      Path project = temporary.newFolder("web-readonly-policy").toPath();
      CaseApprovalRequest.ExecutionPolicy policy = webPolicy(List.of("cdp"),
         List.of("TC-FORMAL-001"), List.of("TC-FORMAL-001"));
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(project,
         List.of(WebFixtures.approvedCase()), policy);
      AutomationManifest manifest = webManifest(fixture.workspace());
      AtomicInteger opens = new AtomicInteger();

      FormalRunBatch batch = FormalExecutionService.at(project, countingProvider(opens))
         .execute(ExecutionRequest.builder().workspace(fixture.workspace())
            .manifests(List.of(manifest)).configVersion("cfg-1").build());

      assertEquals(1, opens.get());
      assertEquals(1, batch.executed());
   }

   @Test
   public void chromeAliasAuthorizesCdpProviderWithoutOpenThenReject() throws Exception {
      Path project = temporary.newFolder("web-chrome-alias").toPath();
      CaseApprovalRequest.ExecutionPolicy policy = webPolicy(List.of("chrome"),
         List.of(), List.of());
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(project,
         List.of(WebFixtures.approvedCase()), policy);
      AutomationManifest manifest = webManifest(fixture.workspace());
      AtomicInteger opens = new AtomicInteger();

      FormalRunBatch batch = FormalExecutionService.at(project, countingProvider(opens))
         .execute(ExecutionRequest.builder().workspace(fixture.workspace())
            .manifests(List.of(manifest)).configVersion("cfg-1").build());

      assertEquals(1, opens.get());
      assertEquals(1, batch.executed());
      assertTrue(batch.runs().get(0).observed());
   }

   @Test
   public void mobileBrowserPolicyOpensZeroDrivers() throws Exception {
      Path project = temporary.newFolder("web-mobile-policy").toPath();
      CaseApprovalRequest.ExecutionPolicy policy = webPolicy(List.of("appium"),
         List.of(), List.of());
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
         .anyMatch(issue -> issue.contains("policy.browser.mobile")));
   }

   @Test
   public void destructiveWebCaseRequiresWriteAuthorizationDirect() throws Exception {
      Path project = temporary.newFolder("web-destructive").toPath();
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(project);
      Workspace workspace = fixture.workspace();
      CanonicalCase destructive = destructive(WebFixtures.approvedCase());
      String scriptRef = "automation/checks/WEB-001.js";
      workspace.replaceAtomic(scriptRef,
         WebFixtures.directCheckSource().getBytes(StandardCharsets.UTF_8));
      AutomationManifest manifest = RunFixtures.manifestForSource(destructive, scriptRef,
         WebFixtures.directCheckSource(), List.of(WebFixtures.SCENARIO_ID),
         destructive.metadataStrings("requirementCriteria"),
         List.of(WebFixtures.ASSERTION_1, WebFixtures.ASSERTION_2), WebFixtures.EVIDENCE_REF);
      AtomicInteger opens = new AtomicInteger();

      try {
         new ProductionFormalRunner(project, countingProvider(opens)).start(workspace,
            destructive, manifest, webPolicy(List.of("cdp"), List.of(), List.of()), "cfg-1",
            Map.of());
         throw new AssertionError("expected write authorization to fail");
      } catch (SecurityException expected) {
         assertTrue(expected.getMessage().contains("policy.write.unauthorized"));
      }
      assertEquals(0, opens.get());
   }

   @Test
   public void nativeTerminalRecordSurvivesPostSuiteObservationException() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests, greenBody());
      server.start();
      Path project = retainedProject("native-observation-fault");
      try {
         Path source = project.resolve("saved.feature");
         Files.writeString(source, "Feature: native terminal observation failure\n"
            + "Scenario: real REST\n* url '" + target(server) + "'\n* method get\n* status 200\n");
         KarateRunGateway gateway = new KarateRunGateway(project, (request, runId, digest) -> {
            // Only observation fails, after the actual Runner returns; no totals are supplied.
            throw new IllegalStateException("owned post-suite observation fault");
         });
         RunRecord record = gateway.suite(SuiteRequest.builder().paths(source.toString())
            .origin(SuiteRequest.ORIGIN_FORMAL).mode(SuiteRequest.MODE_FORMAL).formal(true)
            .sourceDigest(io.karatelabs.ext.common.Sha256.a(Files.readAllBytes(source))).build());
         assertEquals(1, requests.get());
         assertTrue(record.settled());
         assertEquals(RunEvidence.STATUS_PASSED, record.terminalStatus());
         assertEquals(1, record.passed());
         assertTrue(record.attributes().toString(), record.attributes().values().stream()
            .anyMatch(value -> String.valueOf(value).contains("owned post-suite observation fault")));
         assertTrue(record.artifacts().isEmpty());
         Files.writeString(project.resolve("settled-record.json"),
            tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(record));
      } finally {
         server.stop(0);
         Files.writeString(project.resolve("listeners-stopped"), "owned observation-fault listener stopped\n");
      }
   }

   @Test
   public void terminalNativeRestGreenConsumesRedKeyDespiteNativeSidecarFailure() throws Exception {
      terminalNativeRestPersistenceFailure(true);
   }

   @Test
   public void terminalNativeRestRedConsumesRedKeyDespiteNativeSidecarFailure() throws Exception {
      terminalNativeRestPersistenceFailure(false);
   }

   private void terminalNativeRestPersistenceFailure(boolean formalGreen) throws Exception {
      Path project = retainedProject(formalGreen ? "native-persistence-green" : "native-persistence-red");
      AtomicInteger requests = new AtomicInteger();
      var obstruction = new java.util.concurrent.atomic.AtomicReference<Path>();
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/api/users/USR-001", exchange -> {
         int count = requests.incrementAndGet();
         if (count == 2) {
            // The native run directory already exists. The SUT fixture obstructs only its new
            // TestFlow sidecar; the native Runner itself still writes real terminal reports.
            try (var paths = Files.list(project.resolve("runs"))) {
               var active = paths.filter(path -> Files.isRegularFile(path.resolve("meta.json")))
                  .filter(path -> "running".equals(readJsonUnchecked(path.resolve("meta.json")).get("status")))
                  .toList();
               if (active.size() != 1) throw new IOException("expected one owned active native run: " + active);
               Path conflict = active.getFirst().resolve("testflow-run-evidence.json");
               Files.createDirectory(conflict);
               obstruction.set(conflict);
            }
         }
         byte[] body = (count == 1 || !formalGreen ? FAILING_BODY : greenBody())
            .getBytes(StandardCharsets.UTF_8);
         exchange.getResponseHeaders().add("Content-Type", "application/json");
         exchange.sendResponseHeaders(200, body.length);
         exchange.getResponseBody().write(body);
         exchange.close();
      });
      server.start();
      try {
         CanonicalCase testCase = restCaseFor(target(server));
         ApiFixtures.Fixture fixture = ApiFixtures.installAuthoringWorkspace(project, testCase, loopbackPolicy());
         Workspace workspace = fixture.workspace();
         String source = ApiFixtures.approvedFeature().text()
            .replace("@req=REQ-001/criterion-1 @req=REQ-001/criterion-2", "@req=REQ-001/criterion-1")
            .replace("    * method get\n    * url '/api/users/USR-001'\n",
               "    * url '" + target(server) + "'\n    * method get\n");
         AutomationManifest manifest = installSource(workspace, testCase, source);
         new ApiTechnicalReviewGate().review(testCase, FeatureSource.of(source)).persist(workspace);
         RunEvidence authoring = RepairExecutionBridge.authoringValidation(workspace, testCase,
            manifest, loopbackPolicy(), "cfg-1", Map.of());
         assertEquals(1, requests.get());
         assertEquals(RunEvidence.STATUS_FAILED, authoring.terminalStatus());
         TechnicalValidation validation = new TechnicalValidationService()
            .validateSaved(workspace, testCase, manifest, authoring);
         assertEquals(validation.issues().toString(), AutomationManifest.VALIDATED_PRODUCT_RED, validation.status());
         RunFixtures.writeEvidence(workspace, manifest.evidenceRef(), authoring);
         manifest = new AutomationManifest(manifest.caseId(), manifest.approvedCaseDigest(), manifest.scriptRef(),
            manifest.scenarioStableIds(), manifest.requirementCriteria(), manifest.assertionIds(), manifest.sourceDigest(),
            manifest.automationStatus(), validation.status(), manifest.evidenceRef(), List.of(authoring.runId()),
            manifest.limitations(), manifest.runProjection());
         ExecutionRequest request = ExecutionRequest.builder().workspace(workspace)
            .manifests(List.of(manifest)).configVersion("cfg-1").build();
         FormalExecutionService execution = FormalExecutionService.at(project);
         org.junit.Assert.assertThrows(SecurityException.class,
            () -> execution.executeOnce(request, "native-sidecar-fault"));
         // Strict executeOnce recovery refuses missing native proof, including on its first
         // reconciliation. Inspect only the actual persisted batch, not reconstructed evidence.
         var operation = (Map<?, ?>) ((Map<?, ?>) new FlowStore(workspace).load().data()
            .get("formalOperations")).get("native-sidecar-fault");
         Map<String, Object> first = readJson(workspace.resolve("execution/formal/batches/"
            + operation.get("batchId") + ".json"));
         assertEquals(2, requests.get());
         assertTrue("the real filesystem fault must have been installed", obstruction.get() != null);
         Path nativeRun = obstruction.get().getParent();
         var summary = readJson(nativeRun.resolve("meta.json"));
         assertEquals(1, ((Number) summary.get("total")).intValue());
         assertEquals(formalGreen ? 0 : 1, ((Number) summary.get("failed")).intValue());
         Files.writeString(project.resolve("native-terminal-proof.json"), Json.stringifyStrict(Map.of(
            "nativeRunId", nativeRun.getFileName().toString(), "requests", requests.get(),
            "authoringRunId", authoring.runId(), "nativeSummary", summary,
            "sourceDigest", manifest.sourceDigest(), "firstBatch", first)));
         assertTrue("native terminal totals must consume the exact key before sidecar persistence",
            new ConfirmationLedger(workspace).consumed(FormalEligibilityKey.of(manifest)));
         var runs = (List<?>) first.get("runs");
         assertEquals(1, runs.size());
         var run = (Map<?, ?>) runs.getFirst();
         assertEquals(nativeRun.getFileName().toString(), run.get("runId"));
         assertEquals(formalGreen ? RunEvidence.STATUS_PASSED : RunEvidence.STATUS_FAILED, run.get("terminalStatus"));
         assertEquals(1, ((Map<?, ?>) run.get("record")).get("total"));
         assertEquals("consumed", run.get("confirmationState"));
         assertEquals(true, first.get("incomplete"));
         assertEquals(false, run.get("observed"));
         assertTrue(first.toString(), String.valueOf(first.get("issues")).contains("evidence.persistence"));
         // Remove only the owned empty obstruction, not the missing sidecar: no proof is invented.
         Files.delete(obstruction.get());
         byte[] ledger = Files.readAllBytes(workspace.resolve(ConfirmationLedger.LEDGER));
         org.junit.Assert.assertThrows(SecurityException.class,
            () -> execution.executeOnce(request, "native-sidecar-fault"));
         FormalRunBatch later = execution.executeOnce(request, "different-formal-operation");
         assertTrue(later.incomplete());
         assertTrue(later.issues().toString(), later.issues().stream().anyMatch(issue -> issue.contains("confirmation.consumed")));
         assertEquals("same-ID recovery and a different formal operation must not replay", 2, requests.get());
         org.junit.Assert.assertArrayEquals(ledger, Files.readAllBytes(workspace.resolve(ConfirmationLedger.LEDGER)));
         Files.writeString(project.resolve("no-replay-proof.json"), Json.stringifyStrict(Map.of(
            "requests", requests.get(), "sameOperation", "SecurityException: missing original native receipt; replay refused", "differentOperation", batchProof(later))));
      } finally {
         server.stop(0);
         Files.writeString(project.resolve("listeners-stopped"), "owned native REST listener stopped\n");
      }
   }

   private static Object batchProof(FormalRunBatch batch) {
      return Json.parseStrict(tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(batch));
   }

   private static Map<String, Object> readJsonUnchecked(Path path) {
      try { return readJson(path); }
      catch (Exception e) { throw new IllegalStateException(e); }
   }

   @Test
   public void settledProductRedIsConsumedWhenWorkspaceMirrorFails() throws Exception {
      AtomicInteger requests = new AtomicInteger();
      HttpServer server = server(requests, FAILING_BODY);
      server.start();
      try {
         Path project = temporary.newFolder("rest-mirror-failure").toPath();
         RestSetup setup = installRest(project, target(server), loopbackPolicy(), true);
         breakWorkspaceRuns(setup.workspace());

         FormalRunBatch first = execute(project, setup.workspace(), setup.manifest());

         assertEquals(1, requests.get());
         assertEquals(1, first.executed());
         assertEquals(1, first.runs().size());
         assertEquals("consumed", first.runs().get(0).confirmationState());
         assertEquals(RunEvidence.STATUS_FAILED, first.runs().get(0).terminalStatus());
         assertTrue(first.issues().stream()
            .anyMatch(issue -> issue.contains("evidence.mirror")));

         FormalRunBatch second = execute(project, setup.workspace(), setup.manifest());

         assertEquals(1, requests.get());
         assertEquals(0, second.executed());
         assertTrue(second.issues().stream()
            .anyMatch(issue -> issue.contains("confirmation.consumed")));
      } finally {
         server.stop(0);
      }
   }

   /**
    * The replay already settled the run before the saved check disappears. The exact key must stay
    * consumed, the terminal record and the replay-carried check artifact must survive, the missing
    * saved evidence must be disclosed, and restoring the bytes must not permit a second run.
    */
   @Test
   public void settledWebProductRedIsConsumedWhenSavedCheckDisappearsDuringReplay() throws Exception {
      Path project = temporary.newFolder("web-check-disappears").toPath();
      WebFixtures.Fixture fixture = WebFixtures.installAuthoringWorkspace(project);
      Workspace workspace = fixture.workspace();
      AutomationManifest manifest = webProductRedManifest(workspace);
      AtomicInteger opens = new AtomicInteger();
      AtomicInteger navigations = new AtomicInteger();
      WebDriverSessionProvider provider = new WebDriverSessionProvider() {
         @Override
         public WebDriverSession open(Path projectRoot) {
            return open(projectRoot, "single");
         }

         @Override
         public WebDriverSession open(Path projectRoot, String batchId) {
            opens.incrementAndGet();
            return WebFixtures.productRedDeletingCheck(workspace, manifest.scriptRef(),
               navigations);
         }
      };

      FormalRunBatch first = FormalExecutionService.at(project, provider).execute(
         ExecutionRequest.builder().workspace(workspace).manifests(List.of(manifest))
            .configVersion("cfg-1").build());

      assertEquals(1, opens.get());
      assertTrue("the replay navigation must have run", navigations.get() >= 1);
      assertEquals(1, first.executed());
      assertEquals(1, first.runs().size());
      FormalRunBatch.FormalRun run = first.runs().get(0);
      assertEquals(RunEvidence.STATUS_FAILED, run.terminalStatus());
      assertTrue(run.settled());
      assertEquals(RunEvidence.ORIGIN_FORMAL, run.evidence().origin());
      assertTrue(run.evidence().target().navigationReached());
      assertEquals(WebFixtures.PAGE_URL, run.evidence().target().reachedUrl());
      assertEquals("consumed", run.confirmationState());
      assertTrue("missing saved check evidence must be disclosed: " + first.issues(),
         first.issues().stream()
            .anyMatch(issue -> issue.contains("evidence.check.missing")));
      assertTrue("the replay-carried check artifact must be recorded",
         run.record().artifacts().stream().anyMatch(artifact ->
            artifact.path().equals(manifest.scriptRef())
               && artifact.sha256().equals(manifest.sourceDigest())));
      assertFalse(Files.exists(workspace.resolve(manifest.scriptRef())));

      // Restore the exact reviewed bytes: only the consumed confirmation key can block a rerun.
      workspace.replaceAtomic(manifest.scriptRef(),
         WebFixtures.directCheckSource().getBytes(StandardCharsets.UTF_8));
      FormalRunBatch second = FormalExecutionService.at(project, provider).execute(
         ExecutionRequest.builder().workspace(workspace).manifests(List.of(manifest))
            .configVersion("cfg-1").build());

      assertEquals("the consumed key must prevent any second driver run", 1, opens.get());
      assertEquals(0, second.executed());
      assertTrue(second.issues().stream()
         .anyMatch(issue -> issue.contains("confirmation.consumed")));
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

   private static HttpServer server(AtomicInteger requests, String body) throws Exception {
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/api/users/USR-001", exchange -> {
         requests.incrementAndGet();
         byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
         exchange.getResponseHeaders().add("Content-Type", "application/json");
         exchange.sendResponseHeaders(200, bytes.length);
         exchange.getResponseBody().write(bytes);
         exchange.close();
      });
      return server;
   }

   private static String greenBody() {
      return "{\"code\":0,\"id\":\"USR-001\",\"name\":\"alice\"}";
   }

   private static String target(HttpServer server) {
      return "http://127.0.0.1:" + server.getAddress().getPort() + "/api/users/USR-001";
   }

   private static CaseApprovalRequest.ExecutionPolicy loopbackPolicy() {
      return policy("127.0.0.1", "http", List.of("qa"), List.of("secret://qa/user"));
   }

   private static CaseApprovalRequest.ExecutionPolicy policy(String host, String protocol,
                                                             List<String> accountRoles,
                                                             List<String> secretRefs) {
      return new CaseApprovalRequest.ExecutionPolicy("staging", List.of(host),
         List.of(protocol), List.of(), accountRoles, secretRefs, List.of(), List.of(), "none",
         0, 2);
   }

   private static CaseApprovalRequest.ExecutionPolicy explicitPolicy(List<String> writeIds,
                                                                     List<String> cleanupIds) {
      return new CaseApprovalRequest.ExecutionPolicy("staging", List.of("127.0.0.1"),
         List.of("http"), List.of(), List.of(), List.of(), writeIds, cleanupIds, "none", 0, 2);
   }

   private static CaseApprovalRequest.ExecutionPolicy webPolicy(List<String> browsers,
                                                                List<String> writeIds,
                                                                List<String> cleanupIds) {
      return new CaseApprovalRequest.ExecutionPolicy("staging", List.of("app.example.test"),
         List.of("https"), browsers, List.of(), List.of(), writeIds, cleanupIds, "none", 0, 2);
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

   private static String commentedWriteSource(String target, String method) {
      return "Feature: write\n"
         + "  @scenario=USR-001-main @assertion=USR-001-A1\n"
         + "  @req=REQ-001/criterion-1\n"
         + "  Scenario: write\n"
         + "    * url '" + target + "' # approved target\n"
         + "    * method " + method + " # read-only request\n";
   }

   private static SecurityException policyBlock(Path project, RestSetup setup,
                                                AutomationManifest manifest,
                                                CaseApprovalRequest.ExecutionPolicy policy) {
      return policyBlock(project, setup.testCase(), setup.workspace(), manifest, policy);
   }

   private static SecurityException policyBlock(Path project, CanonicalCase testCase,
                                                Workspace workspace,
                                                AutomationManifest manifest,
                                                CaseApprovalRequest.ExecutionPolicy policy) {
      try {
         new ProductionFormalRunner(project, WebFixtures.formalProvider()).start(workspace,
            testCase, manifest, policy, "cfg-1", Map.of());
      } catch (SecurityException e) {
         return e;
      }
      throw new AssertionError("expected a fail-closed policy block");
   }

   private RestSetup installRest(Path project, String target,
                                 CaseApprovalRequest.ExecutionPolicy policy,
                                 boolean productRed) {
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
      RunFixtures.writeEvidence(workspace, evidenceRef,
         productRed ? RunFixtures.productRedFor(manifest) : RunFixtures.greenFor(manifest));
      new ApiTechnicalReviewGate().review(testCase, FeatureSource.of(source)).persist(workspace);
      return new RestSetup(workspace, manifest, testCase);
   }

   private static AutomationManifest webManifest(Workspace workspace) {
      AutomationManifest manifest = RunFixtures.webJsManifest();
      RunFixtures.installWebCheck(workspace, manifest);
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(),
         WebFixtures.executedGreenRun());
      return manifest;
   }

   private static AutomationManifest webProductRedManifest(Workspace workspace) {
      AutomationManifest manifest = RunFixtures.webJsManifest();
      RunFixtures.installWebCheck(workspace, manifest);
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(),
         WebFixtures.productRedRun());
      return manifest;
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

   private static void breakWorkspaceRuns(Workspace workspace) {
      Path runs = workspace.resolve("runs");
      if (Files.isDirectory(runs)) {
         try (Stream<Path> walk = Files.walk(runs)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
               try {
                  Files.deleteIfExists(path);
               } catch (IOException e) {
                  throw new UncheckedIOException(e);
               }
            });
         } catch (IOException e) {
            throw new UncheckedIOException(e);
         }
      }
      try {
         Files.writeString(runs, "not a directory", StandardCharsets.UTF_8);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static CanonicalCase destructive(CanonicalCase base) {
      Map<String, Object> metadata = new LinkedHashMap<>(base.metadata());
      metadata.put("destructive", true);
      return new CanonicalCase(base.caseId(), base.module(), base.title(), base.preconditions(),
         base.steps(), base.expectedResult(), base.priority(), base.executionResult(),
         base.caseSet(), base.gap(), metadata);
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
