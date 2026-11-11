package io.karatelabs.ext.kafka;

import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.execution.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Real installed Kafka boot and approved final source. Deliberately no broker, no fake success. */
public class KafkaProtocolPolicyTest {
   @Rule public TemporaryFolder temporary = new TemporaryFolder();
   @Test public void missingEffectiveBootstrapStopsBeforeSutTrigger() throws Exception { reject("boot.ext('kafka');"); }
   @Test public void wrongEffectiveBootstrapStopsBeforeSutTrigger() throws Exception { reject("var kafka = boot.ext('kafka'); kafka.bootstrap = '127.0.0.1:10';"); }
   @Test public void strongerTransportWithoutNativeTlsProofStopsBeforeSutTrigger() throws Exception {
      reject("var kafka = boot.ext('kafka'); kafka.bootstrap = '127.0.0.1:9'; kafka.props = { 'security.protocol': 'SSL' };");
   }
   private void reject(String boot) throws Exception {
      AtomicInteger triggers = new AtomicInteger();
      var server = com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/trigger", exchange -> { triggers.incrementAndGet(); exchange.sendResponseHeaders(204, -1); exchange.close(); });
      server.start();
      try {
         Path root = temporary.newFolder().toPath();
         Class<?> fixtures = Class.forName("io.karatelabs.ext.testflow.automation.api.ApiFixtures");
         CanonicalCase base = (CanonicalCase) fixtures.getMethod("approvedCase").invoke(null);
         Map<String, Object> metadata = new LinkedHashMap<>(base.metadata());
         metadata.put("protocol", "kafka"); metadata.put("target", "kafka://127.0.0.1:9");
         metadata.put("requirementCriteria", List.of("REQ-001/criterion-1"));
         var plan = Map.of("asyncapi", "assets/orders.yaml", "topic", "orders", "expected", Map.of("state", "created"),
            "sutTrigger", Map.of("url", "http://127.0.0.1:" + server.getAddress().getPort() + "/trigger", "method", "GET"),
            "correlation", Map.of("triggerHeader", "X-Request-Id", "recordHeader", "request-id", "value", "approved-unique-id"));
         metadata.put("evidencePlan", List.of("protocol:" + io.karatelabs.common.Json.of(plan)));
         CanonicalCase testCase = new CanonicalCase(base.caseId(), base.module(), base.title(), base.preconditions(), base.steps(), base.expectedResult(),
            base.priority(), base.executionResult(), base.caseSet(), base.gap(), metadata);
         var policy = new CaseApprovalRequest.ExecutionPolicy("local", List.of("127.0.0.1"), List.of("kafka", "http"), List.of(), List.of(), List.of(), List.of(), List.of(), "none", 0, 0);
         Consumer<Workspace> indexed = workspace -> {
            try {
               var assets = Class.forName("io.karatelabs.ext.testflow.automation.AssetFixtures");
               var index = assets.getDeclaredMethod("index", Workspace.class, Map.class); index.setAccessible(true);
               index.invoke(null, workspace, Map.of("assets/orders.yaml", "asyncapi: '2.6.0'\ninfo: {title: orders, version: '1'}\nchannels: {orders: {subscribe: {}}}\n"));
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
         };
         Object fixture = fixtures.getMethod("installAuthoringWorkspace", Path.class, CanonicalCase.class, CaseApprovalRequest.ExecutionPolicy.class, Consumer.class)
            .invoke(null, root, testCase, policy, indexed);
         Workspace workspace = (Workspace) fixture.getClass().getMethod("workspace").invoke(fixture);
         Files.writeString(root.resolve("karate-boot.js"), boot + "\n");
         var service = new TestFlowService(root); service.authorConditional(workspace.flowId());
         var run = service.verifyConditional(workspace.flowId()).results().get(0);
         assertEquals("failed", run.record().terminalStatus()); assertFalse(run.validation().formalEligible());
         assertFalse(run.evidence().realRun()); assertTrue(run.evidence().assertions().isEmpty()); assertEquals(0, triggers.get());
         var formal = FormalExecutionService.at(root).execute(ExecutionRequest.builder().workspace(workspace).manifests(List.of(run.manifest())).build());
         assertEquals(0, formal.executed()); assertEquals(0, triggers.get());
      } finally { server.stop(0); }
   }
}
