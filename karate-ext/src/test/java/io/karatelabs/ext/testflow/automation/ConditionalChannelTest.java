package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.ext.testflow.execution.TechnicalValidationService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import org.junit.Before;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ConditionalChannelTest {
   @Rule public TemporaryFolder temporary = new TemporaryFolder();
   Path root;
   @Before public void setup() { root = temporary.getRoot().toPath(); }

   static <T> T assertDoesNotThrow(java.util.concurrent.Callable<T> action) {
      try { return action.call(); }
      catch (Exception e) { throw new AssertionError("conditional production branch unavailable", e); }
   }

   // Reflection deliberately keeps BASE compilable: missing branches must be behavioral RED,
   // not a compiler error. All authoring tests use production-written real R/T approvals.
   static AutomationChannel channel(String protocol) {
      String type = switch (protocol) {
         case "grpc" -> "grpc.GrpcAutomationChannel";
         case "kafka" -> "kafka.KafkaAutomationChannel";
         default -> "websocket.WebSocketAutomationChannel";
      };
      return assertDoesNotThrow(() -> (AutomationChannel) Class.forName(
         "io.karatelabs.ext.testflow.automation." + type).getConstructor().newInstance());
   }

   @Test public void verificationWithOnlyBlockedAssignmentsStillRequiresCurrentAuthoringState() throws Exception {
      var context = ProtocolFixtures.approved(root, "grpc", Map.of("rpcKind", "unary"), ChannelContext.empty());
      var service = new TestFlowService(root); service.authorConditional(context.workspace().flowId());
      byte[] before = Files.readAllBytes(context.workspace().resolve("automation/manifest.json"));
      new io.karatelabs.ext.testflow.core.FlowStore(context.workspace()).update(flow -> flow.withState(io.karatelabs.ext.testflow.core.TestFlowState.COMPLETED));
      assertThrows(SecurityException.class, () -> service.verifyConditional(context.workspace().flowId()));
      assertArrayEquals(before, Files.readAllBytes(context.workspace().resolve("automation/manifest.json")));
   }

   @Test public void kafkaDeleteTriggerRequiresTheSeparateApprovedCleanupAllowance() {
      var testCase = ProtocolFixtures.testCase("kafka", Map.of("asyncapi", "assets/orders.yaml", "topic", "orders",
         "sutTrigger", Map.of("url", "http://localhost:9000/trigger", "method", "DELETE"), "expected", Map.of("state", "deleted"),
         "correlation", Map.of("triggerHeader", "X-Request-Id", "recordHeader", "request-id", "value", "approved-unique-id")));
      var policy = new io.karatelabs.ext.testflow.core.CaseApprovalRequest.ExecutionPolicy("local", List.of("localhost"),
         List.of("kafka", "http"), List.of(), List.of(), List.of(), List.of("USR-001"), List.of(), "none", 0, 0);
      var fixture = ApiFixtures.installAuthoringWorkspace(root, testCase, policy, workspace -> assertDoesNotThrow(() -> {
         AssetFixtures.index(workspace, Map.of("assets/orders.yaml", "asyncapi: '2.6.0'\nchannels: {orders: {subscribe: {}}}\n")); return null;
      }));
      assertThrows(SecurityException.class, () -> ProtocolSource.authorize(fixture.workspace(), testCase, policy));
   }

   @Test public void kafkaTimingWithoutExplicitApprovedEventCorrelationIsBlocked() {
      var testCase = ProtocolFixtures.testCase("kafka", Map.of("asyncapi", "assets/orders.yaml", "topic", "orders",
         "sutTrigger", Map.of("url", "http://localhost:9000/trigger", "method", "GET"), "expected", Map.of("state", "created")));
      assertThrows(SecurityException.class, () -> ProtocolSource.render(testCase));
   }

   @Test public void kafkaRendersApprovedCorrelationInTheActualSutRequest() {
      var testCase = ProtocolFixtures.testCase("kafka", Map.of("asyncapi", "assets/orders.yaml", "topic", "orders",
         "sutTrigger", Map.of("url", "http://localhost:9000/trigger", "method", "GET"), "expected", Map.of("state", "created"),
         "correlation", Map.of("triggerHeader", "X-Request-Id", "recordHeader", "request-id", "value", "approved-unique-id")));
      String source = ProtocolSource.render(testCase);
      assertTrue(source.contains("header X-Request-Id = \"approved-unique-id\""));
   }

   @Test
   public void grpcWithoutProtoCannotClaimPersistentDeclaredCoverage() {
      var caps = channel("grpc").capabilities(ProtocolFixtures.reflectionOnlyWithoutProto());
      assertEquals(false, call(caps, "persistentDeclaredCoverage"));
      assertEquals("proto-required", ((Map<?, ?>) call(caps, "limitations")).get("declaredCoverage"));
      assertEquals("no-built-in-grpc-mock", ((Map<?, ?>) call(caps, "limitations")).get("mock"));
   }

   @Test
   public void hintsCannotInstallMissingGrpcOrKafkaExtensions() {
      for (String protocol : List.of("grpc", "kafka")) {
         var caps = channel(protocol).capabilities(ChannelContext.of(Map.of("proto", "a.proto", "asyncapi", "a.yaml"),
            Map.of("target", protocol + "://localhost:9000", "broker", "localhost:9000"), Set.of(protocol), List.of()));
         assertFalse(caps.extensionAvailable());
         assertFalse(caps.readyForExecution());
         assertTrue(((Map<?, ?>) call(caps, "limitations")).containsKey("extension"));
      }
   }

   @Test
   public void kafkaExpectedEventMustBeTriggeredThroughSut() {
      var context = ProtocolFixtures.approved(root, "kafka", Map.of("topic", "orders", "produceExpectedEvent", true), ChannelContext.empty());
      var thrown = assertThrows(SecurityException.class, () -> channel("kafka").author(context));
      assertTrue(thrown.getMessage().contains("sut-trigger-required"));
      assertFalse(Files.exists(context.workspace().resolve("automation/protocols/USR-001.feature")));
   }

   @Test
   public void missingWebsocketEvidenceCannotBeSuppliedByUntrustedHints() {
      var hints = ChannelContext.of(ProtocolFixtures.webEvidence(), Map.of("target", "ws://localhost:9000/echo"), Set.of("websocket"), List.of());
      var context = ProtocolFixtures.approved(root, "websocket", Map.of(), hints);
      var result = channel("websocket").author(context);
      assertEquals("not_implemented", result.manifest().automationStatus());
      assertTrue(result.manifest().limitations().stream().anyMatch(x -> x.contains("frame-lifecycle-required")));
   }

   @Test
   public void websocketAuthorsExactApprovedDslWithoutRunningItOrClaimingBusinessPass() throws Exception {
      var context = ProtocolFixtures.approved(root, "websocket", ProtocolFixtures.webEvidence(), ChannelContext.empty());
      var result = channel("websocket").author(context);
      assertEquals("implemented", result.manifest().automationStatus());
      assertEquals("not-validated", result.manifest().technicalValidation());
      String saved = Files.readString(context.workspace().resolve(result.manifest().scriptRef()));
      assertTrue(saved.contains("karate.channel('websocket')"));
      assertTrue(saved.contains("session.send(\"hello\")"));
      assertTrue(saved.contains("def observed = session.pop()"));
      assertTrue(saved.contains("match observed == \"hello\""));
      assertTrue(saved.contains("session.stop()"));
      assertTrue(result.manifest().limitations().contains("observed-coverage-weaker-than-kafka"));
      assertTrue(new TechnicalValidationService().validateSaved(context.workspace(), context.testCase(),
         result.manifest(), RunEvidence.empty()).issues().contains("evidence.empty"));
      assertTrue(new ApprovalService(root).isCurrentCases(context.approval()));
      assertFalse(Files.exists(context.workspace().resolve("execution/formal")));
   }

   @Test
   public void changedApprovalAndForgedPolicyAreRejectedBeforeSourceWrite() {
      var context = ProtocolFixtures.approved(root, "websocket", ProtocolFixtures.webEvidence(), ChannelContext.empty());
      var other = ApiFixtures.defaultPolicy();
      var forged = new AuthoringContext(context.workspace(), context.approval(), context.selectedCaseIds(), other,
         context.testCase(), context.approvedCaseDigest(), context.channelContext());
      assertThrows(SecurityException.class, () -> channel("websocket").author(forged));
      ApiFixtures.writeCanonicalCases(context.workspace(), ApiFixtures.approvedCase());
      assertThrows(SecurityException.class, () -> channel("websocket").author(context));
      assertFalse(Files.exists(context.workspace().resolve("automation/protocols/USR-001.feature")));
   }

   @Test
   public void productionServiceRoutesApprovedProtocolWithoutRestFallback() {
      var context = ProtocolFixtures.approved(root, "grpc", Map.of("rpcKind", "unary"), ChannelContext.empty());
      Object summary = assertDoesNotThrow(() -> TestFlowService.class.getMethod("authorConditional", String.class)
         .invoke(new TestFlowService(root), context.workspace().flowId()));
      @SuppressWarnings("unchecked") List<AuthoringResult> results = (List<AuthoringResult>) call(summary, "results");
      var result = results.stream().filter(x -> x.manifest().caseId().equals("USR-001")).findFirst().orElseThrow();
      assertEquals("not_implemented", result.manifest().automationStatus());
      assertTrue(result.manifest().limitations().stream().anyMatch(x -> x.contains("extension-unavailable")));
      assertFalse(Files.exists(context.workspace().resolve("automation/features/USR-001.feature")));
      assertTrue(Files.isRegularFile(context.workspace().resolve("automation/manifest.json")));
   }

   @Test public void wildcardOrExecutableProtocolValuesCannotBecomeApprovedLiteralAssertions() {
      var context = ProtocolFixtures.approved(root, "websocket", Map.of("frame", "hello", "expectedFrame", "#ignore",
         "lifecycle", "start-send-pop-stop"), ChannelContext.empty());
      assertThrows(SecurityException.class, () -> channel("websocket").author(context));
      assertFalse(Files.exists(context.workspace().resolve("automation/protocols/USR-001.feature")));
   }

   @Test public void wrongTargetAndTamperedFinalSourceCannotPassConditionalGates() throws Exception {
      var context = ProtocolFixtures.approved(root, "websocket", ProtocolFixtures.webEvidence(), ChannelContext.empty());
      var result = channel("websocket").author(context);
      Files.writeString(context.workspace().resolve(result.manifest().scriptRef()), "Feature: injected\n");
      var validation = new TechnicalValidationService().validateSaved(context.workspace(), context.testCase(), result.manifest(), RunEvidence.empty());
      assertFalse(validation.formalEligible());
      assertTrue(validation.issues().contains("source.digest"));
   }

   @Test public void grpcUnaryAndStreamingUseExistingDurableChannelDsl() {
      for (String kind : List.of("unary", "server-streaming", "client-streaming", "bidi")) {
         Map<String, Object> plan = new java.util.LinkedHashMap<>(Map.of("proto", "assets/hello.txt", "service", "Hello", "method", "Greet",
            "rpcKind", kind, "messages", List.of(Map.of("name", "Ada")), "expected", Map.of("message", "hi")));
         if (kind.equals("server-streaming") || kind.equals("bidi")) plan.put("expected", List.of(Map.of("message", "hi")));
         String source = ProtocolSource.render(ProtocolFixtures.testCase("grpc", plan));
         assertTrue(source.contains("karate.channel('grpc')"));
         assertTrue(source.contains("session.method = \"Greet\""));
         assertEquals(kind.equals("client-streaming") || kind.equals("bidi"), source.contains("session.stream = true"));
         assertTrue(source.contains("match observed =="));
         assertFalse(source.contains("mock"));
      }
   }

   @Test public void protoImportsCannotOpenUnindexedFilesDuringLaterExecution() throws Exception {
      var testCase = ProtocolFixtures.testCase("grpc", Map.of("proto", "assets/hello.proto", "rpcKind", "unary"));
      var policy = new io.karatelabs.ext.testflow.core.CaseApprovalRequest.ExecutionPolicy("local", List.of("localhost"),
         List.of("grpc"), List.of(), List.of(), List.of(), List.of(), List.of(), "none", 0, 0);
      var fixture = ApiFixtures.installAuthoringWorkspace(root, testCase, policy, workspace -> {
         assertDoesNotThrow(() -> { AssetFixtures.index(workspace, Map.of("assets/hello.proto",
            "syntax = \"proto3\"; import \"../../outside.proto\";")); return null; });
      });
      assertThrows(SecurityException.class, () -> ProtocolSource.authorize(fixture.workspace(), testCase, policy));
   }

   @Test public void installedWebsocketExposesNativeExecutionCapabilityNotProviderOrApprovalFacts() {
      var caps = channel("websocket").capabilities(ChannelContext.empty());
      assertTrue(caps.execution());
      assertTrue(caps.evidence());
      assertTrue(caps.limitations().get("authority").contains("hints-not-authorization"));
   }

   @Test public void unsupportedProtocolEvidenceClaimsCannotAcquireFormalEligibility() {
      var context = ProtocolFixtures.approved(root, "websocket", ProtocolFixtures.webEvidence(), ChannelContext.empty());
      var manifest = channel("websocket").author(context).manifest();
      // Deliberately untrusted DTO claims, never persisted as a Runner report or real evidence.
      var unit = new RunEvidence.Unit("USR-001", "USR-001-protocol", true, true, manifest.assertionIds(), "passed");
      var assertions = manifest.assertionIds().stream().map(id -> new RunEvidence.AssertionOutcome(id, "USR-001",
         "USR-001-protocol", "assertion", "passed", true, "hello", "hello", "", "")).toList();
      var claims = new RunEvidence(RunEvidence.SCHEMA, "untrusted-claims", "authoring", "authoring", "passed", true,
         false, false, true, false, manifest.sourceDigest(), manifest.approvedCaseDigest(),
         new RunEvidence.TargetEvidence("local", "ws://localhost:9000/echo", "websocket", true, "ws://localhost:9000/echo", ""),
         List.of(unit), List.of(unit), assertions, List.of(), Map.of());
      var validation = new TechnicalValidationService().validateSaved(context.workspace(), context.testCase(), manifest, claims);
      assertFalse(validation.formalEligible());
      assertTrue(validation.issues().contains("protocol.native-proof-untrusted"));
      assertNull(validation.businessExecutionResult());
   }

   @Test public void singleObservationCannotClaimSeveralIndependentCriteria() {
      var base = ProtocolFixtures.testCase("websocket", ProtocolFixtures.webEvidence());
      var metadata = new java.util.LinkedHashMap<>(base.metadata());
      metadata.put("requirementCriteria", List.of("REQ-001/criterion-1", "REQ-001/criterion-2"));
      var severalCriteria = new io.karatelabs.ext.testflow.design.CanonicalCase(base.caseId(), base.module(), base.title(),
         base.preconditions(), base.steps(), base.expectedResult(), base.priority(), base.executionResult(), base.caseSet(), base.gap(), metadata);
      assertThrows(IllegalArgumentException.class, () -> ProtocolSource.render(severalCriteria));
   }

   @Test public void blockedConditionalAssignmentsCannotRewriteManifestOutsideAuthoring() {
      var base = ProtocolFixtures.testCase("grpc", Map.of());
      var metadata = new java.util.LinkedHashMap<>(base.metadata());
      metadata.put("surface", "native-mobile");
      var unsupported = new io.karatelabs.ext.testflow.design.CanonicalCase(base.caseId(), base.module(), base.title(),
         base.preconditions(), base.steps(), base.expectedResult(), base.priority(), base.executionResult(), base.caseSet(), base.gap(), metadata);
      var policy = new io.karatelabs.ext.testflow.core.CaseApprovalRequest.ExecutionPolicy("local", List.of("localhost"),
         List.of("grpc"), List.of(), List.of(), List.of(), List.of(), List.of(), "none", 0, 0);
      var fixture = ApiFixtures.installAuthoringWorkspace(root, unsupported, policy);
      new io.karatelabs.ext.testflow.core.FlowStore(fixture.workspace()).update(flow -> new io.karatelabs.ext.testflow.core.TestFlowStateMachine()
         .transition(flow, io.karatelabs.ext.testflow.core.TestFlowState.VALIDATING_AUTHORING));
      assertThrows(SecurityException.class, () -> new ConditionalAuthoringService(root).author(fixture.workspace().flowId()));
      assertFalse(Files.exists(fixture.workspace().resolve("automation/manifest.json")));
   }

   static Object call(Object target, String method) {
      return assertDoesNotThrow(() -> target.getClass().getMethod(method).invoke(target));
   }
}
