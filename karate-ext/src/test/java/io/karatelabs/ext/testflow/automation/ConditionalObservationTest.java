package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.execution.*;
import io.karatelabs.http.HttpServer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Actual native boot, transport, saved source and production ApprovalService R/T. */
public class ConditionalObservationTest {
   @Rule public TemporaryFolder temporary = new TemporaryFolder();
   private record Setup(Path root, Workspace workspace, CanonicalCase testCase, TestFlowService service) {
      ProtocolExecutionBridge.Verification verify() { return service.verifyConditional(workspace.flowId()).results().get(0); }
      FormalRunBatch execute(AutomationManifest manifest) {
         return FormalExecutionService.at(root).execute(ExecutionRequest.builder().workspace(workspace)
            .manifests(List.of(manifest)).configVersion("native-test").build());
      }
   }
   private Setup install(String target, String expected) throws Exception { return install(target, expected, "hello"); }
   private Setup install(String target, String expected, String frame) throws Exception {
      Path root = temporary.newFolder().toPath();
      var plan = Map.<String, Object>of("frame", frame, "expectedFrame", expected, "lifecycle", "start-send-pop-stop");
      var base = ProtocolFixtures.testCase("websocket", plan);
      var metadata = new LinkedHashMap<String, Object>(base.metadata()); metadata.put("target", target);
      CanonicalCase testCase = new CanonicalCase(base.caseId(), base.module(), base.title(), base.preconditions(),
         base.steps(), base.expectedResult(), base.priority(), base.executionResult(), base.caseSet(), base.gap(), metadata);
      var policy = new CaseApprovalRequest.ExecutionPolicy("local", List.of("127.0.0.1"), List.of("websocket"),
         List.of(), List.of(), List.of(), List.of(), List.of(), "none", 0, 0);
      var fixture = ApiFixtures.installAuthoringWorkspace(root, testCase, policy);
      Files.writeString(root.resolve("karate-boot.js"), "boot.ext('websocket');\n");
      var service = new TestFlowService(root); service.authorConditional(fixture.workspace().flowId());
      return new Setup(root, fixture.workspace(), testCase, service);
   }
   private static HttpServer echo(AtomicInteger frames) {
      return HttpServer.builder().host("127.0.0.1").port(0).wsHandler((request, connection) ->
         connection.onMessage(frame -> { frames.incrementAndGet(); connection.send(frame); })).start();
   }
   private static String target(HttpServer server) { return "ws://127.0.0.1:" + server.getPort() + "/echo"; }

   @Test public void finalApprovedWebsocketSourceProducesConsumedNativeAssertionEvidenceAndIndependentFormal() throws Exception {
      AtomicInteger frames = new AtomicInteger(); HttpServer server = echo(frames);
      try {
         Setup setup = install(target(server), "hello"); var result = setup.verify(); var evidence = result.evidence();
         assertEquals(1, frames.get()); assertTrue(result.validation().issues().toString(), result.validation().formalEligible());
         assertEquals(target(server), evidence.target().reachedUrl()); assertTrue(evidence.cleanReset());
         assertEquals("\"hello\"", evidence.assertions().get(0).actual()); assertEquals("\"hello\"", evidence.assertions().get(0).expected());
         assertTrue(result.record().artifacts().stream().anyMatch(a -> a.path().endsWith("karate-summary.html")));
         assertTrue(result.record().artifacts().stream().anyMatch(a -> a.path().endsWith("testflow-native-protocol.json")));
         assertTrue(Files.isRegularFile(setup.workspace.resolve("automation/validation/USR-001-technical-validation.json")));
         var batch = setup.execute(result.manifest());
         assertEquals(batch.issues().toString(), 1, batch.executed()); assertEquals(2, frames.get());
         assertTrue(batch.runs().get(0).observed()); assertEquals("formal", batch.runs().get(0).evidence().origin());
         assertNotEquals(evidence.runId(), batch.runs().get(0).record().runId());
      } finally { server.stop(); }
   }

   @Test public void approvedMismatchIsProductRedAndConsumesOneIndependentFormalConfirmation() throws Exception {
      AtomicInteger frames = new AtomicInteger(); HttpServer server = echo(frames);
      try {
         Setup setup = install(target(server), "different"); var result = setup.verify();
         assertEquals("validated-product-red", result.validation().status()); assertTrue(result.validation().formalEligible());
         assertEquals("\"hello\"", result.evidence().assertions().get(0).actual());
         assertEquals("\"different\"", result.evidence().assertions().get(0).expected());
         assertFalse(result.evidence().assertions().get(0).failedStep().isBlank());
         var first = setup.execute(result.manifest());
         assertEquals(first.issues().toString(), 1, first.executed()); assertTrue(first.runs().get(0).observed());
         assertEquals("failed", first.runs().get(0).evidence().terminalStatus());
         assertEquals(0, setup.execute(result.manifest()).executed()); assertEquals(2, frames.get());
      } finally { server.stop(); }
   }

   @Test public void alteredNativeFrameProofCannotReuseTheGatewayReceipt() throws Exception {
      HttpServer server = echo(new AtomicInteger());
      try {
         Setup setup = install(target(server), "hello"); var result = setup.verify();
         Path proof = setup.root.resolve("runs/" + result.record().runId() + "/testflow-native-protocol.json");
         Files.writeString(proof, Files.readString(proof).replace("hello", "forged"));
         var validation = new TechnicalValidationService().validateSaved(setup.workspace, setup.testCase, result.manifest(), result.evidence());
         assertFalse(validation.formalEligible()); assertTrue(validation.issues().contains("protocol.native-proof-untrusted"));
         assertEquals(0, setup.execute(result.manifest()).executed());
      } finally { server.stop(); }
   }

   @Test public void forgedReceiptAndCrossRunDtoCannotAuthorizeAnObservation() throws Exception {
      HttpServer server = echo(new AtomicInteger());
      try {
         Setup setup = install(target(server), "hello"); var first = setup.verify(); var second = setup.verify();
         Path receipt = setup.workspace.resolve("automation/protocol-receipts/" + second.record().runId() + ".json");
         Files.writeString(receipt, Files.readString(receipt).replace(second.record().runId(), first.record().runId()));
         assertFalse(new TechnicalValidationService().validateSaved(setup.workspace, setup.testCase, second.manifest(), second.evidence()).formalEligible());
         var foreign = first.evidence();
         var claims = new RunEvidence(foreign.schema(), second.record().runId(), foreign.origin(), foreign.mode(), foreign.terminalStatus(),
            foreign.settled(), foreign.dryRun(), foreign.modelInvoked(), foreign.cleanReset(), foreign.simulated(), foreign.sourceDigest(),
            foreign.approvedCaseDigest(), foreign.target(), foreign.selectedUnits(), foreign.executedUnits(), foreign.assertions(), foreign.artifacts(), foreign.attributes());
         assertFalse(new TechnicalValidationService().validateSaved(setup.workspace, setup.testCase, second.manifest(), claims).formalEligible());
      } finally { server.stop(); }
   }

   @Test public void changedFinalScenarioOrEndpointIsBlockedBeforeAnotherNativeConnection() throws Exception {
      AtomicInteger frames = new AtomicInteger(); HttpServer server = echo(frames);
      try {
         Setup setup = install(target(server), "hello"); var result = setup.verify();
         Path source = setup.workspace.resolve(result.manifest().scriptRef());
         Files.writeString(source, Files.readString(source).replace("USR-001-protocol", "other-scenario"));
         assertThrows(SecurityException.class, setup::verify); assertEquals(1, frames.get());
         assertEquals(0, setup.execute(result.manifest()).executed());
      } finally { server.stop(); }
   }

   @Test public void emptyNativeTextFrameRemainsAnObservedTypedJsonValueNotMissingEvidence() throws Exception {
      HttpServer server = echo(new AtomicInteger());
      try {
         Setup setup = install(target(server), "", ""); var run = setup.verify();
         assertTrue(run.validation().issues().toString(), run.validation().formalEligible());
         assertEquals("\"\"", run.evidence().assertions().get(0).actual());
         assertEquals("\"\"", run.evidence().assertions().get(0).expected());
      } finally { server.stop(); }
   }

   @Test public void concurrentNativeSuitesCannotBorrowEachOthersCallbackAttribution() throws Exception {
      var both = new java.util.concurrent.CountDownLatch(2);
      java.util.function.Supplier<HttpServer> server = () -> HttpServer.builder().host("127.0.0.1").port(0)
         .wsHandler((request, connection) -> connection.onMessage(frame -> {
            both.countDown();
            try { if (both.await(5, java.util.concurrent.TimeUnit.SECONDS)) connection.send(frame); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
         })).start();
      HttpServer firstServer = server.get(), secondServer = server.get();
      var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
      try {
         Setup first = install(target(firstServer), "hello"), second = install(target(secondServer), "hello");
         var a = pool.submit(first::verify); var b = pool.submit(second::verify);
         var firstRun = a.get(15, java.util.concurrent.TimeUnit.SECONDS); var secondRun = b.get(15, java.util.concurrent.TimeUnit.SECONDS);
         assertTrue(firstRun.validation().issues().toString(), firstRun.validation().formalEligible());
         assertTrue(secondRun.validation().issues().toString(), secondRun.validation().formalEligible());
         assertEquals(target(firstServer), firstRun.evidence().target().reachedUrl());
         assertEquals(target(secondServer), secondRun.evidence().target().reachedUrl());
         assertNotEquals(firstRun.record().runId(), secondRun.record().runId());
      } finally { pool.shutdownNow(); firstServer.stop(); secondServer.stop(); }
   }

   @Test public void unapprovedBootHeadersAreRejectedBeforeTheNativeHandshake() throws Exception {
      AtomicInteger frames = new AtomicInteger(); HttpServer server = echo(frames);
      try {
         Setup setup = install(target(server), "hello");
         Files.writeString(setup.root.resolve("karate-boot.js"), "var ws = boot.ext('websocket'); ws.headers = { 'X-Unapproved': 'value' };\n");
         var run = setup.verify();
         assertFalse(run.validation().formalEligible()); assertEquals(0, frames.get());
         assertFalse(run.evidence().realRun());
      } finally { server.stop(); }
   }

   @Test public void missingFrameTimesOutAndClosesWithoutManufacturingAnAssertion() throws Exception {
      HttpServer server = HttpServer.builder().host("127.0.0.1").port(0).wsHandler((request, connection) -> { }).start();
      try {
         Setup setup = install(target(server), "hello"); var run = setup.verify();
         assertFalse(run.validation().formalEligible()); assertTrue(run.evidence().assertions().isEmpty());
         var proof = (Map<?, ?>) io.karatelabs.common.Json.parseStrict(Files.readString(setup.root.resolve("runs/" + run.record().runId() + "/testflow-native-protocol.json")));
         assertEquals(true, ((Map<?, ?>) proof.get("facts")).get("closed"));
         assertFalse(run.evidence().realRun());
      } finally { server.stop(); }
   }

   @Test public void recognizedRawSecretsInNativeResponsesAreNotPersistedAsNewProtocolEvidence() throws Exception {
      String secret = "AIzaSyD-1234567890abcdef";
      HttpServer server = HttpServer.builder().host("127.0.0.1").port(0).wsHandler((request, connection) -> connection.onMessage(frame -> connection.send(secret))).start();
      try {
         Setup setup = install(target(server), "hello"); var run = setup.verify();
         assertFalse(run.validation().formalEligible());
         for (String file : List.of("testflow-native-protocol.json", "testflow-run-evidence.json"))
            assertFalse(file, Files.readString(setup.root.resolve("runs/" + run.record().runId() + "/" + file)).contains(secret));
      } finally { server.stop(); }
   }

   @Test public void strictWssIsExplicitlyBlockedBeforeNativeNetworkInsteadOfPlaintextFallback() throws Exception {
      Setup setup = install("wss://127.0.0.1:9/echo", "hello");
      var error = assertThrows(SecurityException.class, setup::verify);
      assertTrue(error.getMessage().contains("strict-wss-native-tls-proof-unsupported"));
   }
}
