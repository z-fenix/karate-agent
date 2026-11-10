package io.karatelabs.ext.testflow.repair;

/**
 * Raised when the durable, total repair/retry budget for one script is exhausted.
 *
 * <p>The budget is shared across authoring and formal repair, source-digest changes and service
 * instances/process restarts. Exhaustion is a hard stop, never a fresh budget.</p>
 */
public final class RepairBudgetExceededException extends RuntimeException {

   private final String scriptId;
   private final int limit;
   private final int used;

   public RepairBudgetExceededException(String scriptId, int limit, int used) {
      super("repair budget exhausted for " + scriptId + ": " + used + " of " + limit
         + " attempts already used");
      this.scriptId = scriptId;
      this.limit = limit;
      this.used = used;
   }

   public String scriptId() {
      return scriptId;
   }

   public int limit() {
      return limit;
   }

   public int used() {
      return used;
   }
}
