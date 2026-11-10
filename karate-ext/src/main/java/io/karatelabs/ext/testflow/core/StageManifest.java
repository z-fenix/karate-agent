package io.karatelabs.ext.testflow.core;

import io.karatelabs.common.Json;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Durable record of one stage run (the input/output manifest required by the recovery design).
 * A partial stage is visible as {@code running} until an external process or recovery marks it
 * {@code interrupted}.
 */
public record StageManifest(
   String id,
   String stage,
   String status,
   Map<String, Object> inputs,
   Map<String, Object> outputs,
   String startedAt,
   String endedAt,
   String error
) {

   public static final String RUNNING = "running";
   public static final String COMPLETED = "completed";
   public static final String INTERRUPTED = "interrupted";

   public StageManifest {
      Objects.requireNonNull(id, "id");
      Objects.requireNonNull(stage, "stage");
      Objects.requireNonNull(status, "status");
      Objects.requireNonNull(startedAt, "startedAt");
      if (id.isBlank()) {
         throw new IllegalArgumentException("stage manifest id must not be blank");
      }
      if (stage.isBlank()) {
         throw new IllegalArgumentException("stage name must not be blank");
      }
      if (!RUNNING.equals(status) && !COMPLETED.equals(status) && !INTERRUPTED.equals(status)) {
         throw new IllegalArgumentException("unknown stage manifest status: " + status);
      }
      inputs = immutableCopy(inputs);
      outputs = immutableCopy(outputs);
   }

   public boolean isRunning() {
      return RUNNING.equals(status);
   }

   public StageManifest withStatus(String newStatus, String newEndedAt, String newError) {
      return new StageManifest(id, stage, newStatus, inputs, outputs, startedAt, newEndedAt, newError);
   }

   public Map<String, Object> toMap() {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("id", id);
      map.put("stage", stage);
      map.put("status", status);
      map.put("inputs", inputs);
      map.put("outputs", outputs);
      map.put("startedAt", startedAt);
      map.put("endedAt", endedAt);
      map.put("error", error);
      return map;
   }

   @SuppressWarnings("unchecked")
   static StageManifest fromMap(Map<String, Object> map) {
      Object inputs = map.get("inputs");
      Object outputs = map.get("outputs");
      return new StageManifest(
         string(map, "id"),
         string(map, "stage"),
         string(map, "status"),
         inputs instanceof Map<?, ?> inputMap ? (Map<String, Object>) inputMap : Map.of(),
         outputs instanceof Map<?, ?> outputMap ? (Map<String, Object>) outputMap : Map.of(),
         string(map, "startedAt"),
         nullableString(map, "endedAt"),
         nullableString(map, "error")
      );
   }

   private static String string(Map<String, Object> map, String key) {
      Object value = map.get(key);
      if (!(value instanceof String text) || text.isBlank()) {
         throw new IllegalStateException("stage manifest is missing required field: " + key);
      }
      return text;
   }

   private static String nullableString(Map<String, Object> map, String key) {
      Object value = map.get(key);
      return value == null ? null : String.valueOf(value);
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
