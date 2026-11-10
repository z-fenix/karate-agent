package io.karatelabs.ext.testflow.intake;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Durable record of evidence IDs whose real image bytes were attached to a tool result or a
 * provider request.
 *
 * <p>Only {@link #recordDelivered} writes a record, and callers invoke it after the artifact has
 * been attached. A ledger that merely claims {@code "state":"inspected"}, or a delivery record
 * without the complete channel/digest/run/iteration proof, is ignored. This is what prevents a
 * document or model from faking visual inspection by writing a state field.</p>
 */
public final class ImageInspectionLedger {

   public static final String SCHEMA = "karate-test-flow-image-inspection/v1";
   public static final String LEDGER_PATH = "source/image-inspection-ledger.json";
   public static final String CHANNEL = "image-artifact";

   private final Workspace workspace;

   public ImageInspectionLedger(Workspace workspace) {
      this.workspace = Objects.requireNonNull(workspace, "workspace");
   }

   /**
    * Records that the artifact was delivered to the image channel. The caller must have already
    * attached the real bytes; this method is never reachable from the JavaScript/document surface.
    */
   public synchronized void recordDelivered(String evidenceId, String sha256, String mediaType,
                                             long size, String runId, int iteration) {
      requireNonBlank("evidenceId", evidenceId);
      requireDigest(sha256);
      requireMediaType(mediaType);
      if (size <= 0) {
         throw new IllegalArgumentException("delivered image size must be positive");
      }
      requireNonBlank("runId", runId);
      if (iteration <= 0) {
         throw new IllegalArgumentException("delivered image iteration must be positive");
      }
      List<Delivered> deliveries = new ArrayList<>(loadDeliveries());
      Delivered candidate = new Delivered(evidenceId, sha256, mediaType, size, runId, iteration);
      if (deliveries.contains(candidate)) {
         return;
      }
      deliveries.add(candidate);
      persist(deliveries);
   }

   public synchronized boolean hasDeliveredArtifact(String evidenceId) {
      if (evidenceId == null || evidenceId.isBlank()) {
         return false;
      }
      for (Delivered delivery : loadDeliveries()) {
         if (delivery.evidenceId().equals(evidenceId)) {
            return true;
         }
      }
      return false;
   }

   public synchronized boolean inspected(String evidenceId, String sha256) {
      if (evidenceId == null || evidenceId.isBlank() || sha256 == null) {
         return false;
      }
      for (Delivered delivery : loadDeliveries()) {
         if (delivery.evidenceId().equals(evidenceId) && delivery.sha256().equals(sha256)) {
            return true;
         }
      }
      return false;
   }

   /**
    * Strict per-run proof: the evidence digest must have been recorded for exactly this stage
    * run and delivery iteration.
    */
   public synchronized boolean inspectedInRun(String evidenceId, String sha256, String runId,
                                              int iteration) {
      if (evidenceId == null || evidenceId.isBlank()
         || sha256 == null
         || runId == null || runId.isBlank()
         || iteration <= 0) {
         return false;
      }
      for (Delivered delivery : loadDeliveries()) {
         if (delivery.evidenceId().equals(evidenceId)
            && delivery.sha256().equals(sha256)
            && delivery.runId().equals(runId)
            && delivery.iteration() == iteration) {
            return true;
         }
      }
      return false;
   }

   public synchronized Set<String> deliveredEvidenceIds() {
      Set<String> ids = new LinkedHashSet<>();
      for (Delivered delivery : loadDeliveries()) {
         ids.add(delivery.evidenceId());
      }
      return Set.copyOf(ids);
   }

   private List<Delivered> loadDeliveries() {
      Path path = workspace.resolve(LEDGER_PATH);
      if (!Files.isRegularFile(path)) {
         return List.of();
      }
      String json;
      try {
         json = Files.readString(path, StandardCharsets.UTF_8);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read image inspection ledger: " + path, e);
      }
      Object parsed = Json.parseStrict(json);
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException("image inspection ledger is not a JSON object: " + path);
      }
      if (!SCHEMA.equals(string(map.get("schema")))) {
         throw new IllegalStateException("unsupported image inspection ledger schema: "
            + map.get("schema"));
      }
      if (!workspace.flowId().equals(string(map.get("flowId")))) {
         throw new IllegalStateException("image inspection ledger belongs to flow '"
            + map.get("flowId") + "', not '" + workspace.flowId() + "'");
      }
      Object raw = map.get("deliveries");
      if (raw == null) {
         return List.of();
      }
      if (!(raw instanceof List<?> entries)) {
         throw new IllegalStateException("image inspection ledger 'deliveries' must be an array");
      }
      List<Delivered> deliveries = new ArrayList<>();
      for (Object entry : entries) {
         Delivered delivery = parseDelivery(entry);
         if (delivery != null) {
            deliveries.add(delivery);
         }
      }
      return deliveries;
   }

   private static Delivered parseDelivery(Object entry) {
      if (!(entry instanceof Map<?, ?> map)) {
         return null;
      }
      if (!CHANNEL.equals(string(map.get("channel")))) {
         return null;
      }
      String evidenceId = string(map.get("evidenceId"));
      String sha256 = string(map.get("sha256"));
      String mediaType = string(map.get("mediaType"));
      Object sizeValue = map.get("size");
      Object iterationValue = map.get("iteration");
      String runId = string(map.get("runId"));
      if (evidenceId == null || evidenceId.isBlank()
         || sha256 == null || !sha256.matches("[0-9a-f]{64}")
         || mediaType == null || !isSupportedMediaType(mediaType)
         || !(sizeValue instanceof Number size) || size.longValue() <= 0
         || !(iterationValue instanceof Number iteration) || iteration.intValue() <= 0
         || runId == null || runId.isBlank()) {
         return null;
      }
      return new Delivered(evidenceId, sha256, mediaType, size.longValue(), runId,
         iteration.intValue());
   }

   private void persist(List<Delivered> deliveries) {
      List<Map<String, Object>> values = new ArrayList<>(deliveries.size());
      for (Delivered delivery : deliveries) {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("evidenceId", delivery.evidenceId());
         value.put("channel", CHANNEL);
         value.put("sha256", delivery.sha256());
         value.put("mediaType", delivery.mediaType());
         value.put("size", delivery.size());
         value.put("runId", delivery.runId());
         value.put("iteration", delivery.iteration());
         values.add(value);
      }
      Map<String, Object> ledger = new LinkedHashMap<>();
      ledger.put("schema", SCHEMA);
      ledger.put("flowId", workspace.flowId());
      ledger.put("deliveries", values);
      String json = Json.of(ledger).toStringPretty() + "\n";
      workspace.replaceAtomic(LEDGER_PATH, json.getBytes(StandardCharsets.UTF_8));
   }

   private static boolean isSupportedMediaType(String mediaType) {
      return "image/png".equals(mediaType) || "image/jpeg".equals(mediaType);
   }

   private static void requireMediaType(String mediaType) {
      if (!isSupportedMediaType(mediaType)) {
         throw new IllegalArgumentException("delivered image media type must be image/png or image/jpeg");
      }
   }

   private static void requireDigest(String sha256) {
      if (sha256 == null || !sha256.matches("[0-9a-f]{64}")) {
         throw new IllegalArgumentException("delivered image sha256 must be 64 lowercase hexadecimal characters");
      }
   }

   private static void requireNonBlank(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
   }

   private static String string(Object value) {
      return value == null ? null : String.valueOf(value);
   }

   private record Delivered(String evidenceId, String sha256, String mediaType, long size,
                            String runId, int iteration) {
   }
}
