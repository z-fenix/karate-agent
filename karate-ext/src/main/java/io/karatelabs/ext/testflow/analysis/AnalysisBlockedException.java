package io.karatelabs.ext.testflow.analysis;

import java.util.List;

/**
 * A stable blocked outcome of an auxiliary analysis.
 *
 * <p>The exact created or explicit flow id and the inspectable blocker codes/messages are carried
 * so external adapters can return {@code ANALYSIS_BLOCKED} without losing the flow id. It extends
 * {@link IllegalArgumentException} so the request remains a client-side contract failure.</p>
 */
public final class AnalysisBlockedException extends IllegalArgumentException {

   private final String flowId;
   private final List<String> blockers;

   public AnalysisBlockedException(String flowId, List<String> blockers, String message) {
      super(message);
      this.flowId = flowId;
      this.blockers = blockers == null ? List.of() : List.copyOf(blockers);
   }

   public AnalysisBlockedException(String flowId, List<String> blockers, String message,
                                   Throwable cause) {
      super(message, cause);
      this.flowId = flowId;
      this.blockers = blockers == null ? List.of() : List.copyOf(blockers);
   }

   public String flowId() {
      return flowId;
   }

   public List<String> blockers() {
      return blockers;
   }
}
