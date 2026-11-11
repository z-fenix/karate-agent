package io.karatelabs.ext.grpc;

import com.google.protobuf.DynamicMessage;
import io.grpc.*;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.protobuf.ProtoUtils;
import io.grpc.stub.ServerCalls;
import io.grpc.stub.StreamObserver;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.util.Map;
import java.util.concurrent.*;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Real local RPC; no reflection service or test-installed channel factory. */
public class GrpcNativeCompletionTest {
   @Rule public TemporaryFolder temporary = new TemporaryFolder();
   private record Fixture(Server server, GrpcConsumer consumer) implements AutoCloseable {
      public void close() throws Exception { consumer.stop(); server.shutdownNow().awaitTermination(5, TimeUnit.SECONDS); }
   }
   private Fixture fixture(boolean error, CountDownLatch responseSent, CountDownLatch finish) throws Exception {
      return fixture(error, responseSent, finish, null);
   }
   private Fixture fixture(boolean error, CountDownLatch responseSent, CountDownLatch finish, java.util.concurrent.atomic.AtomicInteger calls) throws Exception {
      return fixture(error ? Status.INTERNAL : null, responseSent, finish, calls, true);
   }
   private Fixture fixture(Status failure, CountDownLatch responseSent, CountDownLatch finish, java.util.concurrent.atomic.AtomicInteger calls, boolean captured) throws Exception {
      var proto = temporary.newFile("hello" + System.nanoTime() + ".proto").toPath();
      Files.writeString(proto, "syntax = \"proto3\"; package local; service Hello { rpc Greet (Request) returns (" + (captured ? "" : "stream ") + "Reply); } message Request { string name = 1; } message Reply { string message = 1; }");
      var catalog = new ProtoCatalog(proto.toString(), null);
      var request = catalog.requestType("Hello", "Greet"); var reply = catalog.responseType("Hello", "Greet");
      var descriptor = MethodDescriptor.<DynamicMessage, DynamicMessage>newBuilder().setType(captured ? MethodDescriptor.MethodType.UNARY : MethodDescriptor.MethodType.SERVER_STREAMING)
         .setFullMethodName("local.Hello/Greet").setRequestMarshaller(ProtoUtils.marshaller(DynamicMessage.getDefaultInstance(request)))
         .setResponseMarshaller(ProtoUtils.marshaller(DynamicMessage.getDefaultInstance(reply))).build();
      ServerCalls.ServerStreamingMethod<DynamicMessage, DynamicMessage> handler = (input, output) -> {
         if (failure != Status.INVALID_ARGUMENT)
            output.onNext(DynamicMessage.newBuilder(reply).setField(reply.findFieldByName("message"), "hello").build());
         responseSent.countDown();
         try { if (!finish.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("test completion not released"); }
         catch (InterruptedException e) { Thread.currentThread().interrupt(); }
         if (failure != null) output.onError(failure.withDescription("expected-native-error").asRuntimeException());
         else if (calls != null && calls.incrementAndGet() == 2) output.onError(Status.INTERNAL.asRuntimeException());
         else output.onCompleted();
      };
      Server server = NettyServerBuilder.forAddress(new InetSocketAddress("127.0.0.1", 0))
         .addService(ServerServiceDefinition.builder("local.Hello").addMethod(descriptor,
            ServerCalls.asyncServerStreamingCall(handler)).build()).build().start();
      GrpcConsumer consumer = new GrpcConsumer(Map.of()); consumer.host = "127.0.0.1"; consumer.port = server.getPort();
      consumer.proto = proto.toString(); consumer.service = "Hello"; consumer.method = "Greet"; consumer.timeout = 2000L;
      if (captured) consumer.capture = new io.karatelabs.ext.common.NativeProtocolCapture.Handle() {
         public void configure(String target, Map<String, Object> effective) { }
         public void connected(Map<String, Object> transport) { }
         public void sent(Object value) { }
         public void received(Object value, Map<String, Object> identity) { }
         public void consumed(Object value) { }
         public void completed(String status) { }
         public void closed(boolean success) { }
         public void failed(String reason) { }
      };
      return new Fixture(server, consumer);
   }
   @Test public void ordinaryNegativeRpcCanDrainAndInspectInvalidArgument() throws Exception {
      try (var fixture = fixture(Status.INVALID_ARGUMENT, new CountDownLatch(1), new CountDownLatch(0), null, false)) {
         fixture.consumer.send(Map.of("name", "Ada"));
         assertTrue(fixture.consumer.collect().isEmpty());
         assertEquals("INVALID_ARGUMENT", fixture.consumer.jsGet("status"));
      }
   }
   @Test public void ordinaryCountBatchCanBeCollectedWhileStreamRemainsOpen() throws Exception {
      CountDownLatch sent = new CountDownLatch(1), finish = new CountDownLatch(1);
      ExecutorService pool = Executors.newSingleThreadExecutor();
      try (var fixture = fixture(null, sent, finish, null, false)) {
         fixture.consumer.send(Map.of("name", "Ada")); assertTrue(sent.await(5, TimeUnit.SECONDS));
         Future<Object> batch = pool.submit(fixture.consumer::collect);
         assertEquals(java.util.List.of(Map.of("message", "hello")), batch.get(1, TimeUnit.SECONDS));
         assertEquals("ordinary collection must not require stream closure", 1, finish.getCount());
      } finally { finish.countDown(); pool.shutdownNow(); }
   }
   @Test public void countSatisfiedDoesNotCompleteBeforeNativeRpcClosure() throws Exception {
      CountDownLatch sent = new CountDownLatch(1), finish = new CountDownLatch(1);
      ExecutorService pool = Executors.newSingleThreadExecutor();
      try (var fixture = fixture(false, sent, finish)) {
         fixture.consumer.send(Map.of("name", "Ada")); assertTrue(sent.await(5, TimeUnit.SECONDS));
         Future<Object> result = pool.submit(fixture.consumer::pop);
         try { assertThrows(TimeoutException.class, () -> result.get(150, TimeUnit.MILLISECONDS)); }
         finally { finish.countDown(); }
         assertEquals(Map.of("message", "hello"), result.get(5, TimeUnit.SECONDS));
         assertEquals("OK", fixture.consumer.lastStatus);
      } finally { finish.countDown(); pool.shutdownNow(); }
   }
   @Test public void secondRpcCannotReuseTheFirstCallsSuccessfulTerminalStatus() throws Exception {
      try (var fixture = fixture(false, new CountDownLatch(1), new CountDownLatch(0), new java.util.concurrent.atomic.AtomicInteger())) {
         fixture.consumer.send(Map.of("name", "Ada"));
         assertEquals(Map.of("message", "hello"), fixture.consumer.pop());
         fixture.consumer.send(Map.of("name", "Bob"));
         assertThrows(RuntimeException.class, fixture.consumer::pop);
      }
   }

   @Test public void responseThenErrorCannotBecomeAGreenFiniteObservation() throws Exception {
      CountDownLatch finish = new CountDownLatch(0);
      try (var fixture = fixture(true, new CountDownLatch(1), finish)) {
         fixture.consumer.send(Map.of("name", "Ada"));
         assertThrows(RuntimeException.class, fixture.consumer::pop);
         assertEquals("INTERNAL", fixture.consumer.lastStatus);
      }
   }
}
