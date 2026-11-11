package io.karatelabs.ext.websocket;

import io.karatelabs.ext.common.NativeProtocolCapture;
import io.karatelabs.http.HttpServer;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;
import static org.junit.Assert.*;

public class WebsocketNativeConfigTest {
   @Test public void rawCodecSubclassCannotSubstituteDecodedExpectedDataInCapturedRuns() {
      AtomicInteger connections = new AtomicInteger();
      HttpServer server = HttpServer.builder().host("127.0.0.1").port(0).wsHandler((request, connection) -> connections.incrementAndGet()).start();
      WebsocketConsumer consumer = new WebsocketConsumer();
      consumer.url = "ws://127.0.0.1:" + server.getPort() + "/echo";
      consumer.codec = new RawCodec() { @Override public Object decode(Object value) { return "invented expected value"; } };
      consumer.capture = new NativeProtocolCapture.Handle() {
         public void configure(String target, Map<String, Object> value) { }
         public void connected(Map<String, Object> value) { }
         public void sent(Object value) { }
         public void received(Object value, Map<String, Object> identity) { }
         public void consumed(Object value) { }
         public void completed(String status) { }
         public void closed(boolean success) { }
         public void failed(String reason) { }
      };
      try {
         assertThrows(SecurityException.class, consumer::start);
         assertEquals(0, connections.get());
      } finally { consumer.stop(); server.stop(); }
   }
}
