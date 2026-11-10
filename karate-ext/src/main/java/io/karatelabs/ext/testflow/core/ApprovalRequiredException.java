package io.karatelabs.ext.testflow.core;

/**
 * Signals that an external approval is required (or that the supplied approval no longer matches
 * the current definition) before the requested operation may proceed.
 *
 * <p>This is a checked exception on purpose: external control operations such as resume must
 * handle the gate explicitly instead of treating a missing or stale approval as a generic runtime
 * failure. Document, model and stage text has no path to throwing or bypassing it.</p>
 */
public class ApprovalRequiredException extends Exception {

   private static final long serialVersionUID = 1L;

   public ApprovalRequiredException(String message) {
      super(message);
   }

   public ApprovalRequiredException(String message, Throwable cause) {
      super(message, cause);
   }
}
