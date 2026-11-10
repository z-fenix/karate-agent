package io.karatelabs.ext.testflow.core;

import java.util.Objects;

/**
 * Immutable result of one external approval. {@code digest} is the canonical definition digest the
 * approver saw; {@code snapshot} is the write-once artifact containing the full approved
 * definition and the accepted risk/exclusion ids. {@code approvedAt} records when the external
 * action happened and is deliberately not part of the definition digest.
 */
public record ApprovalRecord(
   String approvalId,
   String kind,
   String actor,
   String origin,
   String approvedAt,
   String digest,
   ArtifactRef snapshot
) {

   public static final String KIND_REQUIREMENTS = "requirements";
   public static final String KIND_CASES = "cases";

   public ApprovalRecord {
      requireNonBlank("approvalId", approvalId);
      requireNonBlank("kind", kind);
      requireNonBlank("actor", actor);
      requireNonBlank("origin", origin);
      requireNonBlank("approvedAt", approvedAt);
      if (digest == null || !digest.matches("[0-9a-f]{64}")) {
         throw new IllegalArgumentException(
            "approval digest must be 64 lowercase hexadecimal characters");
      }
      Objects.requireNonNull(snapshot, "snapshot");
   }

   private static void requireNonBlank(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
   }
}
