package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;

/**
 * Identity of one formal product-red confirmation eligibility.
 *
 * <p>The tuple is exactly {@code (caseId, approvedCaseDigest, sourceDigest, assertionIdsDigest)}.
 * The assertion digest is a deterministic digest over the distinct approved assertion ids in
 * canonical (sorted) order, so reordering the same list does not create a new confirmation key. A
 * repaired source or a changed approved case creates a different key; that must never reset the
 * shared repair/retry budget.</p>
 */
public record FormalEligibilityKey(
   String caseId,
   String approvedCaseDigest,
   String sourceDigest,
   String assertionIdsDigest
) {

   private static final String DIGEST = "[0-9a-f]{64}";

   public FormalEligibilityKey {
      caseId = required("caseId", caseId);
      approvedCaseDigest = digest("approvedCaseDigest", approvedCaseDigest);
      sourceDigest = digest("sourceDigest", sourceDigest);
      assertionIdsDigest = digest("assertionIdsDigest", assertionIdsDigest);
   }

   public static FormalEligibilityKey of(AutomationManifest manifest) {
      Objects.requireNonNull(manifest, "manifest");
      if (manifest.sourceDigest().isBlank()) {
         throw new IllegalArgumentException(
            "a formal eligibility key requires an implemented final source digest");
      }
      return new FormalEligibilityKey(manifest.caseId(), manifest.approvedCaseDigest(),
         manifest.sourceDigest(), assertionIdsDigest(manifest.assertionIds()));
   }

   /** Deterministic digest of the distinct approved assertion ids in sorted canonical order. */
   public static String assertionIdsDigest(List<String> assertionIds) {
      Objects.requireNonNull(assertionIds, "assertionIds");
      TreeSet<String> sorted = new TreeSet<>();
      for (String assertionId : assertionIds) {
         if (assertionId == null || assertionId.isBlank()) {
            throw new IllegalArgumentException("assertionIds must not contain blank ids");
         }
         sorted.add(assertionId);
      }
      StringBuilder canonical = new StringBuilder("[");
      boolean first = true;
      for (String assertionId : sorted) {
         if (!first) {
            canonical.append(',');
         }
         first = false;
         canonical.append('"').append(Json.escape(assertionId)).append('"');
      }
      canonical.append(']');
      return Sha256.a(canonical.toString().getBytes(StandardCharsets.UTF_8));
   }

   /** Stable list form for diagnostics; the record's equals/hashCode is the key identity. */
   public List<String> components() {
      List<String> values = new ArrayList<>();
      values.add(caseId);
      values.add(approvedCaseDigest);
      values.add(sourceDigest);
      values.add(assertionIdsDigest);
      return List.copyOf(values);
   }

   private static String required(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
      return value;
   }

   private static String digest(String name, String value) {
      if (value == null || !value.matches(DIGEST)) {
         throw new IllegalArgumentException(name + " must be 64 lowercase hexadecimal characters");
      }
      return value;
   }
}
