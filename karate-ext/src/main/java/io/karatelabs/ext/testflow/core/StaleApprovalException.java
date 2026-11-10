package io.karatelabs.ext.testflow.core;

/**
 * Signals that an approval or proposal digest no longer matches the exact definition the external
 * human reviewed. The stale gate must be re-reviewed and re-approved; it is never auto-refreshed.
 */
public class StaleApprovalException extends ApprovalRequiredException {

   private static final long serialVersionUID = 1L;

   public StaleApprovalException(String message) {
      super(message);
   }

   public StaleApprovalException(String message, Throwable cause) {
      super(message, cause);
   }
}
