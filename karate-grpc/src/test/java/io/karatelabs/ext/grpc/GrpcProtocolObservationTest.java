package io.karatelabs.ext.grpc;

import com.google.protobuf.DynamicMessage;
import io.grpc.*;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.protobuf.ProtoUtils;
import io.grpc.stub.ServerCalls;
import io.grpc.stub.StreamObserver;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.automation.*;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.execution.*;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Optional-module real provider path; ApprovalService fixtures come from reactor test output only. */
public class GrpcProtocolObservationTest {
   @Rule public TemporaryFolder temporary = new TemporaryFolder();
   @Test public void unarySavedSourceThroughTechnicalAndFormal() throws Exception { exercise("unary"); }
   @Test public void finiteServerStreamingSavedSourceThroughTechnicalAndFormal() throws Exception { exercise("server-streaming"); }
   @Test public void finiteClientStreamingSavedSourceThroughTechnicalAndFormal() throws Exception { exercise("client-streaming"); }
   @Test public void finiteBidiSavedSourceThroughTechnicalAndFormal() throws Exception { exercise("bidi"); }

   private void exercise(String kind) throws Exception {
      boolean clientStream = kind.equals("client-streaming") || kind.equals("bidi");
      boolean serverStream = kind.equals("server-streaming") || kind.equals("bidi");
      String proto = "syntax = \"proto3\"; package local; service Hello { rpc Greet (" + (clientStream ? "stream " : "")
         + "Request) returns (" + (serverStream ? "stream " : "") + "Reply); } message Request { string name = 1; } message Reply { string message = 1; }";
      Path root = temporary.newFolder().toPath(); Path descriptorFile = temporary.newFile().toPath(); Files.writeString(descriptorFile, proto);
      var catalog = new ProtoCatalog(descriptorFile.toString(), null);
      var request = catalog.requestType("Hello", "Greet"); var reply = catalog.responseType("Hello", "Greet");
      var descriptor = MethodDescriptor.<DynamicMessage, DynamicMessage>newBuilder()
         .setType(clientStream ? (serverStream ? MethodDescriptor.MethodType.BIDI_STREAMING : MethodDescriptor.MethodType.CLIENT_STREAMING)
            : (serverStream ? MethodDescriptor.MethodType.SERVER_STREAMING : MethodDescriptor.MethodType.UNARY))
         .setFullMethodName("local.Hello/Greet").setRequestMarshaller(ProtoUtils.marshaller(DynamicMessage.getDefaultInstance(request)))
         .setResponseMarshaller(ProtoUtils.marshaller(DynamicMessage.getDefaultInstance(reply))).build();
      DynamicMessage response = DynamicMessage.newBuilder(reply).setField(reply.findFieldByName("message"), "hello").build();
      ServerCallHandler<DynamicMessage, DynamicMessage> handler;
      if (!clientStream) {
         if (serverStream) handler = ServerCalls.asyncServerStreamingCall((input, output) -> { output.onNext(response); output.onCompleted(); });
         else handler = ServerCalls.asyncUnaryCall((input, output) -> { output.onNext(response); output.onCompleted(); });
      } else {
         java.util.function.Function<StreamObserver<DynamicMessage>, StreamObserver<DynamicMessage>> observer = output -> new StreamObserver<>() {
            public void onNext(DynamicMessage input) { if (serverStream) output.onNext(response); }
            public void onError(Throwable t) { output.onError(t); }
            public void onCompleted() { if (!serverStream) output.onNext(response); output.onCompleted(); }
         };
         handler = serverStream ? ServerCalls.asyncBidiStreamingCall(observer::apply) : ServerCalls.asyncClientStreamingCall(observer::apply);
      }
      Server server = NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1", 0))
         .addService(ServerServiceDefinition.builder("local.Hello").addMethod(descriptor, handler).build()).build().start();
      try {
         // Public fixture APIs write real R, audit/export, and T using production services.
         Class<?> fixtures = Class.forName("io.karatelabs.ext.testflow.automation.api.ApiFixtures");
         CanonicalCase base = (CanonicalCase) fixtures.getMethod("approvedCase").invoke(null);
         var metadata = new LinkedHashMap<String, Object>(base.metadata());
         metadata.put("protocol", "grpc"); metadata.put("target", "grpc://127.0.0.1:" + server.getPort());
         metadata.put("requirementCriteria", List.of("REQ-001/criterion-1"));
         Object expected = serverStream ? (clientStream ? List.of(Map.of("message", "hello"), Map.of("message", "hello")) : List.of(Map.of("message", "hello"))) : Map.of("message", "hello");
         var messages = clientStream ? List.of(Map.of("name", "Ada"), Map.of("name", "Bob")) : List.of(Map.of("name", "Ada"));
         var plan = Map.of("proto", "assets/hello.proto", "service", "Hello", "method", "Greet", "rpcKind", kind, "messages", messages, "expected", expected);
         metadata.put("evidencePlan", List.of("protocol:" + io.karatelabs.common.Json.of(plan)));
         CanonicalCase testCase = new CanonicalCase(base.caseId(), base.module(), base.title(), base.preconditions(), base.steps(), base.expectedResult(),
            base.priority(), base.executionResult(), base.caseSet(), base.gap(), metadata);
         var policy = new CaseApprovalRequest.ExecutionPolicy("local", List.of("127.0.0.1"), List.of("grpc"), List.of(), List.of(), List.of(), List.of(), List.of(), "none", 0, 0);
         Consumer<Workspace> indexed = workspace -> {
            try {
               Class<?> assets = Class.forName("io.karatelabs.ext.testflow.automation.AssetFixtures");
               var index = assets.getDeclaredMethod("index", Workspace.class, Map.class); index.setAccessible(true);
               index.invoke(null, workspace, Map.of("assets/hello.proto", proto));
            } catch (ReflectiveOperationException e) { throw new AssertionError(e); }
         };
         Object fixture = fixtures.getMethod("installAuthoringWorkspace", Path.class, CanonicalCase.class, CaseApprovalRequest.ExecutionPolicy.class, Consumer.class)
            .invoke(null, root, testCase, policy, indexed);
         Workspace workspace = (Workspace) fixture.getClass().getMethod("workspace").invoke(fixture);
         Files.writeString(root.resolve("karate-boot.js"), "boot.ext('grpc');\n");
         var service = new TestFlowService(root); service.authorConditional(workspace.flowId());
         var verified = service.verifyConditional(workspace.flowId()).results().get(0);
         String proof = Files.readString(root.resolve("runs/" + verified.record().runId() + "/testflow-native-protocol.json"));
         assertTrue(verified.validation().issues() + " " + proof, verified.validation().formalEligible());
         var document = (Map<?, ?>) io.karatelabs.common.Json.parseStrict(proof);
         var facts = (Map<?, ?>) document.get("facts");
         assertEquals(clientStream ? 2 : 1, facts.get("requestFrames") instanceof List<?> frames ? frames.size() : 0);
         assertEquals(kind.equals("bidi") ? 2 : 1, facts.get("messageIdentities") instanceof List<?> identities ? identities.size() : 0);
         assertEquals("verified-green", verified.validation().status()); assertTrue(verified.evidence().cleanReset());
         assertEquals("grpc", verified.evidence().target().provider());
         var batch = FormalExecutionService.at(root).execute(ExecutionRequest.builder().workspace(workspace).manifests(List.of(verified.manifest())).build());
         assertEquals(batch.issues().toString(), 1, batch.executed()); assertTrue(batch.runs().get(0).observed());
         assertNotEquals(verified.record().runId(), batch.runs().get(0).record().runId());
      } finally { server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS); }
   }
}
