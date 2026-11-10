package io.karatelabs.ext.testflow.repair;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * One durable total repair/retry ledger for a script.
 *
 * <p>The key is the script, never the phase or source digest: authoring and formal repair,
 * repaired source digests, callers, service instances and process restarts all draw from the same
 * ceiling. {@code of(2)} is the value/test API; production budgets are restored from persisted
 * attempts with {@link #withUsed(int, Map)}.</p>
 */
public final class RepairBudget {

   public static final int DEFAULT_MAX_REPAIRS = 2;

   private final int max;
   private final Map<String, Integer> used;
   private final Set<String> consumedAttempts;

   private RepairBudget(int max, Map<String, Integer> used, Set<String> consumedAttempts) {
      if (max < 0) {
         throw new IllegalArgumentException("maxRepairs must not be negative");
      }
      this.max = max;
      this.used = new LinkedHashMap<>();
      Objects.requireNonNull(used, "used").forEach((scriptId, count) -> {
         if (scriptId == null || scriptId.isBlank()) {
            throw new IllegalArgumentException("scriptId must not be blank");
         }
         if (count == null || count < 0) {
            throw new IllegalArgumentException("used counts must not be negative");
         }
         this.used.put(scriptId, count);
      });
      this.consumedAttempts = new LinkedHashSet<>(
         Objects.requireNonNull(consumedAttempts, "consumedAttempts"));
   }

   public static RepairBudget of(int maxRepairs) {
      return new RepairBudget(maxRepairs, Map.of(), Set.of());
   }

   /**
    * Restores a budget for process restart or new service-instance continuity. The restored counts
    * must come from persisted attempt records; callers never reset them per phase or digest.
    */
   public static RepairBudget withUsed(int maxRepairs, Map<String, Integer> used) {
      return new RepairBudget(maxRepairs, used, Set.of());
   }

   /**
    * Consumes one attempt idempotently. Replaying the same attempt id after a restart does not
    * spend the budget twice; a new attempt over the ceiling raises
    * {@link RepairBudgetExceededException} without mutating the ledger.
    */
   public synchronized int consume(String scriptId, String attemptId) {
      if (scriptId == null || scriptId.isBlank()) {
         throw new IllegalArgumentException("scriptId must not be blank");
      }
      if (attemptId == null || attemptId.isBlank()) {
         throw new IllegalArgumentException("attemptId must not be blank");
      }
      String key = scriptId + "\u0000" + attemptId;
      int current = used.getOrDefault(scriptId, 0);
      if (consumedAttempts.contains(key)) {
         return current;
      }
      if (current >= max) {
         throw new RepairBudgetExceededException(scriptId, max, current);
      }
      used.put(scriptId, current + 1);
      consumedAttempts.add(key);
      return current + 1;
   }

   public synchronized int used(String scriptId) {
      return used.getOrDefault(scriptId, 0);
   }

   public synchronized int remaining(String scriptId) {
      return Math.max(0, max - used(scriptId));
   }

   public int max() {
      return max;
   }

   public synchronized Map<String, Integer> snapshot() {
      return Map.copyOf(used);
   }
}
