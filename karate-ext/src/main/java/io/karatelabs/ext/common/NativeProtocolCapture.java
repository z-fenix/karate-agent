package io.karatelabs.ext.common;

import io.karatelabs.core.ScenarioRuntime;
import io.karatelabs.core.Suite;
import java.util.IdentityHashMap;
import java.util.Map;

/** Java-only native consumer hook. Attribution follows the actual Suite and retained session handle,
 * never an asynchronous callback's thread. No hook is registered in the script namespace. */
public final class NativeProtocolCapture {
   private NativeProtocolCapture() { }
   private static final Map<Suite, Sink> SINKS = new IdentityHashMap<>();
   public interface Sink { Handle open(ScenarioRuntime runtime, String protocol); }
   public interface Handle {
      void configure(String target, Map<String, Object> effective);
      void connected(Map<String, Object> transport);
      void sent(Object value);
      void received(Object value, Map<String, Object> identity);
      void consumed(Object value);
      void completed(String status);
      void closed(boolean success);
      void failed(String reason);
   }
   public static synchronized void register(Suite suite, Sink sink) {
      if (SINKS.putIfAbsent(suite, sink) != null) throw new IllegalStateException("duplicate native capture suite");
   }
   public static synchronized void unregister(Suite suite, Sink sink) { SINKS.remove(suite, sink); }
   public static synchronized Handle open(ScenarioRuntime runtime, String protocol) {
      if (runtime == null || runtime.getFeatureRuntime() == null) return null;
      Sink sink = SINKS.get(runtime.getFeatureRuntime().getSuite());
      return sink == null ? null : sink.open(runtime, protocol);
   }
}
