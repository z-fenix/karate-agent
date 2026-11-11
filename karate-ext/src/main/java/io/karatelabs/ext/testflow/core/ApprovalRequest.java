package io.karatelabs.ext.testflow.core;

import java.util.List;

/**
 * One explicit external approval request.
 *
 * <p>The request is a control-surface value: it never comes from a stage binding, document or
 * model. {@code actor} and {@code origin} identify the independent external action;
 * {@code expectedDigest} pins the exact definition the approver saw, and the accepted risk and
 * exclusion ids record what the approver explicitly accepted. Comments are audit metadata, never
 * definition content.</p>
 */
public record ApprovalRequest(
   String actor,
   String origin,
   String expectedDigest,
   List<String> acceptedRiskIds,
   List<String> acceptedExclusionIds,
   String comments,
   PromptRequirementScope promptScope
) {

   /** Backward-compatible R request without an optional Prompt scope. */
   public ApprovalRequest(String actor, String origin, String expectedDigest,
                          List<String> acceptedRiskIds, List<String> acceptedExclusionIds,
                          String comments) {
      this(actor, origin, expectedDigest, acceptedRiskIds, acceptedExclusionIds, comments, null);
   }

   public ApprovalRequest {
      acceptedRiskIds = copyIds(acceptedRiskIds, "acceptedRiskIds");
      acceptedExclusionIds = copyIds(acceptedExclusionIds, "acceptedExclusionIds");
      comments = comments == null ? "" : comments;
   }

   public ApprovalRequest withExpectedDigest(String digest) {
      return new ApprovalRequest(actor, origin, digest, acceptedRiskIds, acceptedExclusionIds,
         comments, promptScope);
   }

   public ApprovalRequest withAcceptances(List<String> riskIds, List<String> exclusionIds) {
      return new ApprovalRequest(actor, origin, expectedDigest, riskIds, exclusionIds, comments,
         promptScope);
   }

   public ApprovalRequest withPromptScope(PromptRequirementScope scope) {
      return new ApprovalRequest(actor, origin, expectedDigest, acceptedRiskIds,
         acceptedExclusionIds, comments, scope);
   }

   private static List<String> copyIds(List<String> ids, String name) {
      List<String> copy = List.copyOf(ids == null ? List.of() : ids);
      for (String id : copy) {
         if (id == null || id.isBlank()) {
            throw new IllegalArgumentException(name + " must not contain blank ids");
         }
      }
      return copy;
   }
}
