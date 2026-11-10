package io.karatelabs.ext.testflow.intake;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * One image evidence reference discovered in a Markdown document.
 *
 * <p>The reference keeps the observed citation (document, line, section, raw target) next to the
 * deterministic state of the referenced bytes. Remote targets are recorded only; they are never
 * fetched. Readable PNG/JPEG evidence stays {@link State#PENDING_INSPECTION} until Task 3 delivers
 * the actual bytes through the visual/model artifact channel; intake never claims visual
 * inspection. A gap state always carries an explicit {@code reason} so a gap cannot disappear
 * silently.</p>
 */
public record EvidenceReference(
   String evidenceId,
   State state,
   String sourceDocument,
   int line,
   String section,
   String altText,
   String reference,
   String resolvedPath,
   boolean remote,
   String mediaType,
   String sha256,
   Long size,
   Integer width,
   Integer height,
   String reason
) {

   public enum State {
      /**
       * Readable PNG/JPEG evidence whose bytes were structurally validated but not yet delivered
       * to the visual/model artifact channel. Task 3 owns the transition to {@link #INSPECTED}.
       */
      PENDING_INSPECTION("pending_inspection", false),
      INSPECTED("inspected", false),
      REMOTE("remote", true),
      MISSING("missing", true),
      UNSUPPORTED("unsupported", true),
      UNREADABLE("unreadable", true),
      OVERSIZED("oversized", true);

      private final String wire;
      private final boolean gap;

      State(String wire, boolean gap) {
         this.wire = wire;
         this.gap = gap;
      }

      public String wire() {
         return wire;
      }

      public boolean isGap() {
         return gap;
      }
   }

   public EvidenceReference {
      requireNonBlank("evidenceId", evidenceId);
      Objects.requireNonNull(state, "state");
      requireNonBlank("sourceDocument", sourceDocument);
      if (line < 1) {
         throw new IllegalArgumentException("evidence line must be positive");
      }
      requireNonBlank("reference", reference);
      if (state.isGap() && (reason == null || reason.isBlank())) {
         throw new IllegalArgumentException("a " + state.wire() + " evidence gap requires a reason");
      }
      if (sha256 != null && !sha256.matches("[0-9a-f]{64}")) {
         throw new IllegalArgumentException("evidence sha256 must be 64 lowercase hexadecimal characters");
      }
      if (size != null && size < 0) {
         throw new IllegalArgumentException("evidence size must not be negative");
      }
      if (width != null && width <= 0) {
         throw new IllegalArgumentException("evidence width must be positive");
      }
      if (height != null && height <= 0) {
         throw new IllegalArgumentException("evidence height must be positive");
      }
   }

   public Map<String, Object> toMap() {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("evidenceId", evidenceId);
      map.put("state", state.wire());
      map.put("sourceDocument", sourceDocument);
      map.put("line", line);
      map.put("section", section);
      map.put("altText", altText);
      map.put("reference", reference);
      map.put("resolvedPath", resolvedPath);
      map.put("remote", remote);
      map.put("mediaType", mediaType);
      map.put("sha256", sha256);
      map.put("size", size);
      map.put("width", width);
      map.put("height", height);
      map.put("reason", reason);
      return map;
   }

   private static void requireNonBlank(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
   }
}
