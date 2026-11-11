package io.karatelabs.ext.testflow.analysis;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * One evidence reference in the common analysis envelope.
 *
 * <p>{@code origin} is one of {@code formal_run}, {@code user_supplied}, {@code derived} or
 * {@code library}. Caller-supplied text must never upgrade itself to {@code formal_run}; only the
 * trusted formal-failure binding can create such a reference. A derived reference must carry
 * {@code parentEvidenceRefs} and never inherits a stronger origin from its parents.</p>
 */
public record EvidenceRef(
   String ref,
   String origin,
   String sha256,
   String runId,
   String analysisId,
   List<String> parentEvidenceRefs
) {

   public static final String ORIGIN_FORMAL_RUN = "formal_run";
   public static final String ORIGIN_USER_SUPPLIED = "user_supplied";
   public static final String ORIGIN_DERIVED = "derived";
   public static final String ORIGIN_LIBRARY = "library";

   public static final List<String> ORIGINS = List.of(
      ORIGIN_FORMAL_RUN, ORIGIN_USER_SUPPLIED, ORIGIN_DERIVED, ORIGIN_LIBRARY);

   private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

   public EvidenceRef {
      Objects.requireNonNull(ref, "ref");
      if (ref.isBlank()) {
         throw new IllegalArgumentException("evidence ref must not be blank");
      }
      Objects.requireNonNull(origin, "origin");
      if (origin.isBlank()) {
         throw new IllegalArgumentException("evidence origin must not be blank");
      }
      if (sha256 != null && !sha256.isBlank() && !DIGEST.matcher(sha256).matches()) {
         throw new IllegalArgumentException(
            "evidence sha256 must be 64 lowercase hexadecimal characters");
      }
      parentEvidenceRefs = parentEvidenceRefs == null
         ? List.of() : List.copyOf(parentEvidenceRefs);
   }

   public static EvidenceRef formalRun(String ref, String sha256, String runId) {
      return new EvidenceRef(ref, ORIGIN_FORMAL_RUN, sha256, runId, null, List.of());
   }

   public static EvidenceRef userSupplied(String ref, String sha256) {
      return new EvidenceRef(ref, ORIGIN_USER_SUPPLIED, sha256, null, null, List.of());
   }

   public static EvidenceRef derived(String ref, String sha256, List<String> parents) {
      return new EvidenceRef(ref, ORIGIN_DERIVED, sha256, null, null, parents);
   }

   public Map<String, Object> toMap() {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("ref", ref);
      map.put("origin", origin);
      if (sha256 != null) {
         map.put("sha256", sha256);
      }
      if (runId != null) {
         map.put("runId", runId);
      }
      if (analysisId != null) {
         map.put("analysisId", analysisId);
      }
      if (!parentEvidenceRefs.isEmpty()) {
         map.put("parentEvidenceRefs", parentEvidenceRefs);
      }
      return map;
   }

   public static EvidenceRef fromMap(Map<String, Object> map) {
      return new EvidenceRef(string(map.get("ref")), string(map.get("origin")),
         string(map.get("sha256")), string(map.get("runId")), string(map.get("analysisId")),
         strings(map.get("parentEvidenceRefs")));
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static List<String> strings(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<String> values = new ArrayList<>();
      for (Object element : list) {
         if (element instanceof String text) {
            values.add(text);
         }
      }
      return values;
   }
}
