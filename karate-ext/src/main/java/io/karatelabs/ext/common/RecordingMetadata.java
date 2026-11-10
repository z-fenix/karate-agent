package io.karatelabs.ext.common;

import io.karatelabs.common.Json;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Stable projection of the recording run metadata that the recording-stop marker binds.
 *
 * <p>The marker and the catalog share this projection so a marker digest covers the run's
 * identity and capture fields even when those fields are not themselves flow/case binding fields
 * (schema, mode, started time, name, target, provider, replayable-action count). Only fields that a
 * live run may legitimately rewrite after the recording stops ({@code status}, {@code finishedMs},
 * {@code settledMs}, and later evidence stamps such as {@code task}/{@code check}) are excluded.
 * Any other change to the persisted meta projection invalidates the marker.</p>
 */
public final class RecordingMetadata {

   /** Marker/catalog key holding the SHA-256 of {@link #bindingSha256(Map)}. */
   public static final String BINDING_SHA256 = "bindingSha256";

   /** Immutable-at-stop metadata fields covered by the marker projection. */
   public static final List<String> BINDING_FIELDS = List.of(
      "schema", "runId", "flowId", "caseId", "approvedCaseDigest", "kind", "mode",
      "startedMs", "name", "provider", "target", "startUrl", "replayableActions");

   private RecordingMetadata() {
   }

   /**
    * Hex SHA-256 of the deterministic canonical JSON projection of the supplied run metadata.
    * Absent fields are omitted so both the marker writer and the reader compute the same value.
    */
   public static String bindingSha256(Map<String, Object> meta) {
      Objects.requireNonNull(meta, "meta");
      Map<String, Object> projection = new LinkedHashMap<>();
      for (String field : BINDING_FIELDS) {
         if (meta.containsKey(field) && meta.get(field) != null) {
            projection.put(field, meta.get(field));
         }
      }
      return Sha256.a(Json.stringifyStrict(projection).getBytes(StandardCharsets.UTF_8));
   }
}
