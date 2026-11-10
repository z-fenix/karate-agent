package io.karatelabs.ext.testflow.core;

/**
 * Raised when a state transition would skip a gate, leave the analysis-only graph,
 * or otherwise violate the explicit transition table.
 */
public class IllegalTransitionException extends IllegalStateException {

   private final TestFlowState from;
   private final TestFlowState to;

   public IllegalTransitionException(TestFlowState from, TestFlowState to, String reason) {
      super("illegal test-flow transition: " + from + " -> " + to
         + (reason == null || reason.isBlank() ? "" : " (" + reason + ")"));
      this.from = from;
      this.to = to;
   }

   public IllegalTransitionException(String message) {
      super(message);
      this.from = null;
      this.to = null;
   }

   public TestFlowState from() {
      return from;
   }

   public TestFlowState to() {
      return to;
   }
}
