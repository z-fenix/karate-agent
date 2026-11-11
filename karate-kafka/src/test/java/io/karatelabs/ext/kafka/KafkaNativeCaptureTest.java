package io.karatelabs.ext.kafka;

import io.karatelabs.ext.common.NativeProtocolCapture;
import java.lang.reflect.InvocationTargetException;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

/** Configuration rejection before native client creation; no broker is contacted by these tests. */
public class KafkaNativeCaptureTest {
   private static final NativeProtocolCapture.Handle HANDLE = new NativeProtocolCapture.Handle() {
      public void configure(String target, Map<String, Object> value) { }
      public void connected(Map<String, Object> value) { }
      public void sent(Object value) { }
      public void received(Object value, Map<String, Object> identity) { }
      public void consumed(Object value) { }
      public void completed(String status) { }
      public void closed(boolean success) { }
      public void failed(String reason) { }
   };
   private void reject(Map<String, Object> config) throws Exception {
      java.lang.reflect.Constructor<KarateKafkaConsumer> constructor;
      try { constructor = KarateKafkaConsumer.class.getDeclaredConstructor(Map.class, Map.class, NativeProtocolCapture.Handle.class); }
      catch (ReflectiveOperationException e) { throw new AssertionError("native Kafka must authorize config before constructing a client", e); }
      constructor.setAccessible(true);
      var thrown = assertThrows(InvocationTargetException.class, () -> constructor.newInstance(config, Map.of(), HANDLE));
      assertTrue(String.valueOf(thrown.getCause()), thrown.getCause() instanceof SecurityException);
   }
   @Test public void missingBootstrapCannotFallBackToAnUnapprovedLocalBroker() throws Exception { reject(Map.of()); }
   @Test public void secureTransportWithoutNegotiatedPeerProofIsNotAdvertisedAsSupported() throws Exception {
      reject(Map.of("bootstrap.servers", "127.0.0.1:9", "security.protocol", "SSL"));
   }
   @Test public void customDeserializerOrInterceptorCannotRunDuringCapturedConstruction() throws Exception {
      reject(Map.of("bootstrap.servers", "127.0.0.1:9", "interceptor.classes", "untrusted.Plugin"));
   }
}
