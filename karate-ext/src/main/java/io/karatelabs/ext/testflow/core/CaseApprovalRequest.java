package io.karatelabs.ext.testflow.core;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * One explicit external case-and-execution (T) approval request.
 *
 * <p>This is a control-surface value. It pins the exact T definition the human reviewed
 * ({@code expectedDigest}), the actual candidate cases and their non-empty gaps the human
 * accepted, every non-blocking audit finding disposition, the exact formal case IDs to execute
 * and the immutable execution policy. Candidate, unclassified, blocked and non-automated cases
 * are never selected implicitly. Document, stage or model text cannot construct this value.</p>
 */
public record CaseApprovalRequest(
   String actor,
   String origin,
   String expectedDigest,
   List<String> acceptedAuditFindingIds,
   List<String> acceptedCandidateCaseIds,
   List<String> selectedCaseIds,
   ExecutionPolicy executionPolicy,
   String comments,
   PromptTestScope promptScope
) {

   /** Backward-compatible T request without an optional Prompt-test scope. */
   public CaseApprovalRequest(String actor, String origin, String expectedDigest,
                              List<String> acceptedAuditFindingIds,
                              List<String> acceptedCandidateCaseIds,
                              List<String> selectedCaseIds, ExecutionPolicy executionPolicy,
                              String comments) {
      this(actor, origin, expectedDigest, acceptedAuditFindingIds, acceptedCandidateCaseIds,
         selectedCaseIds, executionPolicy, comments, null);
   }

   public CaseApprovalRequest {
      acceptedAuditFindingIds = copyIds(acceptedAuditFindingIds, "acceptedAuditFindingIds");
      acceptedCandidateCaseIds = copyIds(acceptedCandidateCaseIds, "acceptedCandidateCaseIds");
      selectedCaseIds = copyIds(selectedCaseIds, "selectedCaseIds");
      Objects.requireNonNull(executionPolicy, "executionPolicy");
      comments = comments == null ? "" : comments;
   }

   public CaseApprovalRequest withAcceptedAuditFindingIds(List<String> ids) {
      return new CaseApprovalRequest(actor, origin, expectedDigest, ids, acceptedCandidateCaseIds,
         selectedCaseIds, executionPolicy, comments, promptScope);
   }

   public CaseApprovalRequest withAcceptedCandidateCaseIds(List<String> ids) {
      return new CaseApprovalRequest(actor, origin, expectedDigest, acceptedAuditFindingIds, ids,
         selectedCaseIds, executionPolicy, comments, promptScope);
   }

   public CaseApprovalRequest withSelectedCaseIds(List<String> ids) {
      return new CaseApprovalRequest(actor, origin, expectedDigest, acceptedAuditFindingIds,
         acceptedCandidateCaseIds, ids, executionPolicy, comments, promptScope);
   }

   public CaseApprovalRequest withPromptScope(PromptTestScope scope) {
      return new CaseApprovalRequest(actor, origin, expectedDigest, acceptedAuditFindingIds,
         acceptedCandidateCaseIds, selectedCaseIds, executionPolicy, comments, scope);
   }

   /**
    * Immutable execution authorization: environment, host/protocol/browser scope, account and
    * secret references, write/cleanup allowances, mock policy and retry/repair ceilings.
    */
   public record ExecutionPolicy(
      String targetEnvironment,
      List<String> allowedHosts,
      List<String> protocols,
      List<String> browsers,
      List<String> accountRoles,
      List<String> secretReferences,
      List<String> allowedWriteCaseIds,
      List<String> allowedCleanupCaseIds,
      String mockPolicy,
      int maxRetries,
      int maxRepairs
   ) {

      public ExecutionPolicy {
         targetEnvironment = targetEnvironment == null ? "" : targetEnvironment;
         allowedHosts = copyIds(allowedHosts, "allowedHosts");
         protocols = copyIds(protocols, "protocols");
         browsers = copyIds(browsers, "browsers");
         accountRoles = copyIds(accountRoles, "accountRoles");
         secretReferences = copySecretReferences(secretReferences);
         allowedWriteCaseIds = copyIds(allowedWriteCaseIds, "allowedWriteCaseIds");
         allowedCleanupCaseIds = copyIds(allowedCleanupCaseIds, "allowedCleanupCaseIds");
         mockPolicy = mockPolicy == null ? "" : mockPolicy;
         if (maxRetries < 0 || maxRepairs < 0) {
            throw new IllegalArgumentException("maxRetries and maxRepairs must not be negative");
         }
      }

      public ExecutionPolicy withMaxRetries(int retries) {
         return new ExecutionPolicy(targetEnvironment, allowedHosts, protocols, browsers,
            accountRoles, secretReferences, allowedWriteCaseIds, allowedCleanupCaseIds, mockPolicy,
            retries, maxRepairs);
      }

      public ExecutionPolicy withMaxRepairs(int repairs) {
         return new ExecutionPolicy(targetEnvironment, allowedHosts, protocols, browsers,
            accountRoles, secretReferences, allowedWriteCaseIds, allowedCleanupCaseIds, mockPolicy,
            maxRetries, repairs);
      }
   }

   private static List<String> copyIds(List<String> ids, String name) {
      List<String> copy = new ArrayList<>(ids == null ? List.of() : ids);
      for (String id : copy) {
         if (id == null || id.isBlank()) {
            throw new IllegalArgumentException(name + " must not contain blank ids");
         }
      }
      return List.copyOf(copy);
   }

   private static List<String> copySecretReferences(List<String> references) {
      List<String> copy = copyIds(references, "secretReferences");
      for (String reference : copy) {
         if (!reference.matches("[A-Za-z0-9][A-Za-z0-9._:/@-]{0,255}")) {
            throw new IllegalArgumentException(
               "secretReferences must be references, not secret values: " + reference);
         }
      }
      return copy;
   }
}
