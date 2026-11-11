package io.karatelabs.ext.testflow.execution;

import com.sun.net.httpserver.HttpServer;
import io.karatelabs.common.Json;
import io.karatelabs.core.*;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.*;
import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Actual native HTTP policy only, not Kafka transport, observation, or broker proof. */
public class ProtocolTriggerPolicyTest {
   @Rule public TemporaryFolder temporary = new TemporaryFolder();
   private record Trigger(Workspace workspace, CanonicalCase testCase, AutomationManifest manifest, String steps) { }

   private Trigger trigger(String url, String method) throws Exception {
      Path root = temporary.newFolder().toPath();
      var base = ApiFixtures.approvedCase();
      Map<String, Object> request = new LinkedHashMap<>(Map.of("url", url, "method", method));
      if (!method.equals("GET")) request.put("body", Map.of("operation", "create"));
      var plan = Map.of("asyncapi", "assets/events.json", "topic", "orders", "sutTrigger", request,
         "correlation", Map.of("triggerHeader", "X-Flow", "recordHeader", "flow-id", "value", "flow-http-123"), "expected", Map.of("created", true));
      var metadata = new LinkedHashMap<>(base.metadata());
      metadata.put("protocol", "kafka"); metadata.put("target", "kafka://127.0.0.1:9092");
      metadata.put("requirementCriteria", List.of("REQ-001/criterion-1"));
      metadata.put("evidencePlan", List.of("protocol:" + Json.of(plan)));
      var testCase = new CanonicalCase(base.caseId(), base.module(), base.title(), base.preconditions(), base.steps(), base.expectedResult(),
         base.priority(), base.executionResult(), base.caseSet(), base.gap(), metadata);
      var policy = new CaseApprovalRequest.ExecutionPolicy("local", List.of("127.0.0.1"), List.of("kafka", "http"),
         List.of(), List.of(), List.of(), List.of(base.caseId()), List.of(), "none", 0, 0);
      var fixture = ApiFixtures.installAuthoringWorkspace(root, testCase, policy, workspace -> {
         try {
            var index = Class.forName("io.karatelabs.ext.testflow.automation.AssetFixtures").getDeclaredMethod("index", Workspace.class, Map.class);
            index.setAccessible(true); index.invoke(null, workspace, Map.of("assets/events.json", "{\"asyncapi\":\"3.0.0\"}"));
         } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
      });
      ProtocolSource.authorize(fixture.workspace(), testCase, policy);
      String generated = ProtocolSource.render(testCase);
      var manifest = new AutomationManifest(testCase.caseId(), AutomationManifest.caseDigest(testCase), "automation/protocols/USR-001.feature",
         List.of(ProtocolSource.scenarioId(testCase)), testCase.metadataStrings("requirementCriteria"), ProtocolSource.assertionIds(testCase),
         Sha256.a(generated.getBytes(java.nio.charset.StandardCharsets.UTF_8)), AutomationManifest.IMPLEMENTED, AutomationManifest.NOT_VALIDATED,
         "", List.of(), List.of(), AutomationManifest.RunProjection.empty());
      // Execute only the deterministic HTTP trigger excerpt; no Kafka consumer/factory is substituted.
      String steps = String.join("\n", generated.lines().filter(line -> line.strip().matches("\\* (configure |url |header |request |method ).*")).toList());
      return new Trigger(fixture.workspace(), testCase, manifest, steps);
   }

   private ProtocolRunCapture run(Trigger trigger, UnaryOperator<String> effective, String sessionState) throws Exception {
      var capture = new ProtocolRunCapture(trigger.workspace(), trigger.testCase(), trigger.manifest(), "authoring", "local");
      Path source = trigger.workspace().projectRoot().resolve("http-policy.feature");
      Files.writeString(source, "Feature: native trigger policy\n @scenario=USR-001-protocol\n Scenario: HTTP policy only\n" + effective.apply(trigger.steps()) + "\n");
      try (capture) {
         var result = Runner.path(source.toString()).workingDir(trigger.workspace().projectRoot())
            .outputDir(trigger.workspace().projectRoot().resolve("http-policy-reports")).outputHtmlReport(false)
            .listener(event -> {
               if (event instanceof ScenarioRunEvent e && e.getType() == RunEventType.SCENARIO_ENTER && !sessionState.equals("missing")) {
                  var handle = capture.open(e.source(), "kafka");
                  // Seed only the gate's readiness precondition. No record/assertion/receipt is emitted;
                  // every test below asserts this HTTP-only fixture cannot produce valid Kafka proof.
                  if (sessionState.equals("ready")) handle.connected(Map.of("http-policy-test-precondition", true));
               }
               return capture.onEvent(event);
            }).parallel(1);
         assertEquals("HTTP fixture must actually execute its method step", 1, result.getScenarioCount());
         assertEquals(0, result.getScenarioFailedCount());
         assertFalse("HTTP gate tests are not broker-backed Kafka proof", capture.valid());
      }
      return capture;
   }

   @Test public void generatedTriggerDoesNotFollowReadOrWriteRedirectOutsideApprovedEndpoint() throws Exception {
      for (String method : List.of("GET", "POST")) {
         var approved = new AtomicInteger(); var forbidden = new AtomicInteger();
         HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
         server.createContext("/outside-approval", exchange -> { forbidden.incrementAndGet(); exchange.sendResponseHeaders(200, -1); exchange.close(); });
         server.createContext("/approved", exchange -> {
            approved.incrementAndGet(); exchange.getRequestBody().readAllBytes();
            exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + server.getAddress().getPort() + "/outside-approval");
            exchange.sendResponseHeaders(method.equals("GET") ? 302 : 307, -1); exchange.close();
         });
         server.start();
         try {
            var trigger = trigger("http://127.0.0.1:" + server.getAddress().getPort() + "/approved", method);
            var capture = run(trigger, UnaryOperator.identity(), "ready");
            assertEquals(method + " approved trigger must be reached once", 1, approved.get());
            assertEquals(method + " redirect must not contact an unapproved endpoint", 0, forbidden.get());
            assertEquals(Boolean.FALSE, ((Map<?, ?>) capture.proof("http-only").get("facts")).get("triggerCompleted"));
         } finally { server.stop(0); }
      }
   }

   @Test public void effectiveUrlMethodCorrelationSessionAndRedirectMismatchesAreVetoedBeforeTraffic() throws Exception {
      var requests = new AtomicInteger();
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/", exchange -> { requests.incrementAndGet(); exchange.sendResponseHeaders(200, -1); exchange.close(); });
      server.start();
      try {
         for (String mismatch : List.of("url", "method", "correlation", "missing", "disconnected", "redirects")) {
            var trigger = trigger("http://127.0.0.1:" + server.getAddress().getPort() + "/approved", "GET");
            run(trigger, steps -> {
               String effective = "    * configure followRedirects = false\n" + steps;
               return switch (mismatch) {
                  case "url" -> effective.replace("/approved", "/forbidden");
                  case "method" -> effective.replace("method get", "method post");
                  case "correlation" -> effective.replace("flow-http-123", "foreign-flow-123");
                  case "redirects" -> effective.replace("configure followRedirects = false", "configure followRedirects = true");
                  default -> effective;
               };
            }, mismatch.equals("missing") || mismatch.equals("disconnected") ? mismatch : "ready");
            assertEquals(mismatch + " mismatch must send zero requests", 0, requests.get());
         }
      } finally { server.stop(0); }
   }

   @Test public void unsuccessfulHttpExitIsExplicitlyInvalidAndNotACompletedTrigger() throws Exception {
      var requests = new AtomicInteger();
      HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/approved", exchange -> { requests.incrementAndGet(); exchange.sendResponseHeaders(503, -1); exchange.close(); });
      server.start();
      try {
         var trigger = trigger("http://127.0.0.1:" + server.getAddress().getPort() + "/approved", "GET");
         var capture = run(trigger, steps -> "    * configure followRedirects = false\n" + steps, "ready");
         assertEquals(1, requests.get());
         var proof = capture.proof("http-only");
         assertEquals(Boolean.TRUE, proof.get("invalidEvent"));
         assertEquals(Boolean.FALSE, ((Map<?, ?>) proof.get("facts")).get("triggerCompleted"));
      } finally { server.stop(0); }
   }
}
