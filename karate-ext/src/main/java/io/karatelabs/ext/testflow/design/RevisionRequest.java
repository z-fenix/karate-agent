package io.karatelabs.ext.testflow.design;

import io.karatelabs.ext.testflow.core.Workspace;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * One explicit, externally authorized case revision.
 *
 * <p>Revision is a human control action: it carries an external actor/origin, pins the reviewed
 * canonical definition digest and records old-to-new case mappings with reasons. Replacement
 * cases must retain their source links. Stage/model text cannot construct this value.</p>
 */
public record RevisionRequest(
   Workspace workspace,
   String actor,
   String origin,
   String expectedDigest,
   List<CaseRevision> revisions,
   String reason,
   String comments
) {

   public RevisionRequest {
      revisions = List.copyOf(Objects.requireNonNull(revisions, "revisions"));
      reason = reason == null ? "" : reason;
      comments = comments == null ? "" : comments;
   }

   public RevisionRequest withActorOrigin(String newActor, String newOrigin) {
      return new RevisionRequest(workspace, newActor, newOrigin, expectedDigest, revisions, reason,
         comments);
   }

   public RevisionRequest withExpectedDigest(String newDigest) {
      return new RevisionRequest(workspace, actor, origin, newDigest, revisions, reason, comments);
   }

   /** Copy used by the control-surface tests to prove an internal caller is rejected. */
   public static RevisionRequest withoutHumanActor(RevisionRequest request) {
      Objects.requireNonNull(request, "request");
      return new RevisionRequest(request.workspace(), null, null, request.expectedDigest(),
         request.revisions(), request.reason(), request.comments());
   }

   public record CaseRevision(String oldCaseId, String newCaseId, CanonicalCase replacement,
                              String changeReason) {

      public CaseRevision {
         if (oldCaseId == null || oldCaseId.isBlank()) {
            throw new IllegalArgumentException("oldCaseId must not be blank");
         }
         if (newCaseId == null || newCaseId.isBlank()) {
            throw new IllegalArgumentException("newCaseId must not be blank");
         }
         Objects.requireNonNull(replacement, "replacement");
         changeReason = changeReason == null ? "" : changeReason;
      }
   }
}
