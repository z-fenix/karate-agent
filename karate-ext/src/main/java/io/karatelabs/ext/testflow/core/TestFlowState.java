package io.karatelabs.ext.testflow.core;

/**
 * The lifecycle states of a TestFlow, exactly as enumerated by the design (§7).
 */
public enum TestFlowState {

   NEW,
   ANALYZING_AUX,
   INTAKING,
   CLARIFYING,
   AWAITING_REQUIREMENTS_APPROVAL,
   DESIGNING,
   REGRESSION_SCOPING,
   AUDITING,
   AWAITING_CASE_REVIEW,
   CASE_REVISING,
   AWAITING_CASE_APPROVAL,
   AUTHORING,
   VALIDATING_AUTHORING,
   STATIC_VERIFYING,
   PROMPT_TESTING,
   EXECUTING,
   DIAGNOSING,
   REPAIRING,
   REPORTING,
   COMPLETED,
   BLOCKED,
   FAILED;

   public boolean isTerminal() {
      return this == COMPLETED || this == FAILED;
   }

   public static TestFlowState fromWire(String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException("test flow state is required");
      }
      try {
         return valueOf(value);
      } catch (IllegalArgumentException e) {
         throw new IllegalArgumentException("unknown test flow state: " + value, e);
      }
   }
}
