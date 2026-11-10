package io.karatelabs.ext.testflow.execution;

/**
 * Thrown when a formal product-red confirmation key can no longer be reserved.
 *
 * <p>A key is closed after any settled terminal formal confirmation run (green or red), and is
 * also considered unavailable while another reservation for the same exact key is in flight. Only
 * the same token's genuinely unsettled infrastructure interruption releases a reservation. The
 * exception is intentionally a hard failure so a caller cannot retry the same eligibility
 * combination hoping for an incidental green.</p>
 */
public final class ConfirmationConsumedException extends RuntimeException {

   private final FormalEligibilityKey key;

   public ConfirmationConsumedException(String message, FormalEligibilityKey key) {
      super(message);
      this.key = key;
   }

   public ConfirmationConsumedException(String message) {
      this(message, null);
   }

   /** The exact four-component key that could not be reserved, when available. */
   public FormalEligibilityKey key() {
      return key;
   }
}
