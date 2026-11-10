package io.karatelabs.ext.testflow.core;

import io.karatelabs.common.Json;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable snapshot of the durable flow state. {@code data} is a plain map/list tree so later
 * plans can add versioned sidecars without changing persistence.
 */
public record TestFlowSnapshot(
   String flowId,
   String schema,
   TestFlowMode mode,
   TestFlowState state,
   long version,
   Map<String, Object> data
) {

   public static final String SCHEMA = "karate-test-flow/v1";

   public TestFlowSnapshot {
      Objects.requireNonNull(flowId, "flowId");
      Objects.requireNonNull(schema, "schema");
      Objects.requireNonNull(mode, "mode");
      Objects.requireNonNull(state, "state");
      if (flowId.isBlank()) {
         throw new IllegalArgumentException("flowId must not be blank");
      }
      if (!SCHEMA.equals(schema)) {
         throw new IllegalArgumentException("unsupported test-flow schema: " + schema);
      }
      if (version < 1) {
         throw new IllegalArgumentException("flow version must be >= 1");
      }
      data = immutableCopy(data);
   }

   public static TestFlowSnapshot initial(String flowId, TestFlowMode mode) {
      return new TestFlowSnapshot(flowId, SCHEMA, mode, TestFlowState.NEW, 1, Map.of());
   }

   public TestFlowSnapshot withState(TestFlowState newState) {
      return new TestFlowSnapshot(flowId, schema, mode, newState, version, data);
   }

   public TestFlowSnapshot withVersion(long newVersion) {
      return new TestFlowSnapshot(flowId, schema, mode, state, newVersion, data);
   }

   public TestFlowSnapshot withData(Map<String, Object> newData) {
      return new TestFlowSnapshot(flowId, schema, mode, state, version, newData);
   }

   /**
    * Ordered projection used for persistence. Keeping the field order stable makes stored
    * state readable while digests continue to use {@code CanonicalJson} where required.
    */
   public Map<String, Object> toMap() {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("flowId", flowId);
      map.put("schema", schema);
      map.put("mode", mode.wireName());
      map.put("state", state.name());
      map.put("version", version);
      map.put("data", data);
      return map;
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> immutableCopy(Map<String, Object> source) {
      if (source == null) {
         return Map.of();
      }
      Object copy = Json.copy(source, true, false);
      return Collections.unmodifiableMap((Map<String, Object>) copy);
   }
}
