package io.karatelabs.ext.testflow.core;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Explicit transition table for the TestFlow lifecycle.
 *
 * <p>Gates are modelled as distinct states so skipping requirements confirmation or case
 * approval is impossible. Analysis-only flows use a separate, much smaller graph. Regression
 * scoping and Prompt testing are explicit conditional branches. A {@code BLOCKED} flow can only
 * resume into the state recorded in its data ({@code resumeState}).</p>
 */
public final class TestFlowStateMachine {

   private static final Map<TestFlowState, Set<TestFlowState>> MAIN = mainTransitions();
   private static final Map<TestFlowState, Set<TestFlowState>> ANALYSIS = analysisTransitions();
   private static final Set<TestFlowState> ANALYSIS_RESUME_TARGETS =
      Set.of(TestFlowState.NEW, TestFlowState.ANALYZING_AUX, TestFlowState.REPORTING);

   public TestFlowSnapshot transition(TestFlowSnapshot flow, TestFlowState target) {
      Objects.requireNonNull(flow, "flow");
      Objects.requireNonNull(target, "target");
      TestFlowState from = flow.state();
      if (from == target) {
         throw new IllegalTransitionException(from, target, "state is unchanged");
      }
      if (!isAllowed(flow, from, target)) {
         throw new IllegalTransitionException(from, target,
            flow.mode() == TestFlowMode.ANALYSIS
               ? "analysis-only flows cannot enter requirements, case or execution states"
               : "transition is not in the explicit transition table");
      }
      Map<String, Object> data = flow.data();
      if (target == TestFlowState.BLOCKED) {
         Map<String, Object> blocked = new LinkedHashMap<>(data);
         blocked.put("resumeState", from.name());
         data = blocked;
      } else if (from == TestFlowState.BLOCKED) {
         Map<String, Object> resumed = new LinkedHashMap<>(data);
         resumed.remove("resumeState");
         data = resumed;
      }
      return flow.withState(target).withData(data);
   }

   private static boolean isAllowed(TestFlowSnapshot flow, TestFlowState from, TestFlowState target) {
      if (from == TestFlowState.BLOCKED) {
         Object resume = flow.data().get("resumeState");
         if (!(resume instanceof String resumeState) || !target.name().equals(resumeState)) {
            return false;
         }
         if (target.isTerminal() || target == TestFlowState.BLOCKED) {
            return false;
         }
         if (flow.mode() == TestFlowMode.ANALYSIS) {
            return ANALYSIS_RESUME_TARGETS.contains(target);
         }
         return target != TestFlowState.ANALYZING_AUX;
      }
      Map<TestFlowState, Set<TestFlowState>> table =
         flow.mode() == TestFlowMode.ANALYSIS ? ANALYSIS : MAIN;
      return table.getOrDefault(from, Set.of()).contains(target);
   }

   private static Map<TestFlowState, Set<TestFlowState>> mainTransitions() {
      Map<TestFlowState, Set<TestFlowState>> map = new EnumMap<>(TestFlowState.class);
      map.put(TestFlowState.NEW,
         Set.of(TestFlowState.INTAKING, TestFlowState.BLOCKED, TestFlowState.FAILED));
      map.put(TestFlowState.INTAKING,
         Set.of(TestFlowState.CLARIFYING, TestFlowState.BLOCKED, TestFlowState.FAILED));
      map.put(TestFlowState.CLARIFYING,
         Set.of(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL, TestFlowState.BLOCKED, TestFlowState.FAILED));
      map.put(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL,
         Set.of(TestFlowState.DESIGNING, TestFlowState.CLARIFYING, TestFlowState.BLOCKED, TestFlowState.FAILED));
      map.put(TestFlowState.DESIGNING,
         Set.of(TestFlowState.REGRESSION_SCOPING, TestFlowState.AUDITING, TestFlowState.CLARIFYING,
            TestFlowState.BLOCKED, TestFlowState.FAILED));
      map.put(TestFlowState.REGRESSION_SCOPING,
         Set.of(TestFlowState.AUDITING, TestFlowState.CLARIFYING, TestFlowState.BLOCKED, TestFlowState.FAILED));
      map.put(TestFlowState.AUDITING,
         Set.of(TestFlowState.AWAITING_CASE_REVIEW, TestFlowState.CASE_REVISING, TestFlowState.CLARIFYING,
            TestFlowState.BLOCKED, TestFlowState.FAILED));
      map.put(TestFlowState.AWAITING_CASE_REVIEW,
         Set.of(TestFlowState.CASE_REVISING, TestFlowState.AWAITING_CASE_APPROVAL, TestFlowState.CLARIFYING,
            TestFlowState.BLOCKED, TestFlowState.FAILED));
      map.put(TestFlowState.CASE_REVISING,
         Set.of(TestFlowState.AUDITING, TestFlowState.CLARIFYING, TestFlowState.BLOCKED, TestFlowState.FAILED));
      map.put(TestFlowState.AWAITING_CASE_APPROVAL,
         Set.of(TestFlowState.AUTHORING, TestFlowState.AUDITING, TestFlowState.CLARIFYING,
            TestFlowState.BLOCKED, TestFlowState.FAILED));
      map.put(TestFlowState.AUTHORING,
         Set.of(TestFlowState.VALIDATING_AUTHORING, TestFlowState.AWAITING_CASE_APPROVAL,
            TestFlowState.AUDITING, TestFlowState.CLARIFYING, TestFlowState.BLOCKED,
            TestFlowState.FAILED));
      map.put(TestFlowState.VALIDATING_AUTHORING,
         Set.of(TestFlowState.STATIC_VERIFYING, TestFlowState.REPAIRING, TestFlowState.AUDITING,
            TestFlowState.CLARIFYING, TestFlowState.BLOCKED, TestFlowState.FAILED));
      map.put(TestFlowState.STATIC_VERIFYING,
         Set.of(TestFlowState.EXECUTING, TestFlowState.PROMPT_TESTING, TestFlowState.REPAIRING,
            TestFlowState.AUDITING, TestFlowState.CLARIFYING, TestFlowState.BLOCKED,
            TestFlowState.FAILED));
      map.put(TestFlowState.PROMPT_TESTING,
         Set.of(TestFlowState.STATIC_VERIFYING, TestFlowState.EXECUTING, TestFlowState.REPORTING,
            TestFlowState.AUDITING, TestFlowState.CLARIFYING, TestFlowState.BLOCKED,
            TestFlowState.FAILED));
      map.put(TestFlowState.EXECUTING,
         Set.of(TestFlowState.DIAGNOSING, TestFlowState.REPORTING, TestFlowState.AUDITING,
            TestFlowState.CLARIFYING, TestFlowState.BLOCKED, TestFlowState.FAILED));
      map.put(TestFlowState.DIAGNOSING,
         Set.of(TestFlowState.REPAIRING, TestFlowState.PROMPT_TESTING, TestFlowState.REPORTING,
            TestFlowState.AUDITING, TestFlowState.CLARIFYING, TestFlowState.BLOCKED,
            TestFlowState.FAILED));
      map.put(TestFlowState.REPAIRING,
         Set.of(TestFlowState.EXECUTING, TestFlowState.AWAITING_CASE_APPROVAL,
            TestFlowState.AUDITING, TestFlowState.CLARIFYING, TestFlowState.BLOCKED,
            TestFlowState.FAILED));
      map.put(TestFlowState.REPORTING,
         Set.of(TestFlowState.COMPLETED, TestFlowState.AUDITING, TestFlowState.CLARIFYING,
            TestFlowState.BLOCKED, TestFlowState.FAILED));
      map.put(TestFlowState.COMPLETED, Set.of());
      map.put(TestFlowState.FAILED, Set.of());
      map.put(TestFlowState.BLOCKED, Set.of());
      map.put(TestFlowState.ANALYZING_AUX, Set.of());
      return Collections.unmodifiableMap(map);
   }

   private static Map<TestFlowState, Set<TestFlowState>> analysisTransitions() {
      Map<TestFlowState, Set<TestFlowState>> map = new EnumMap<>(TestFlowState.class);
      map.put(TestFlowState.NEW,
         Set.of(TestFlowState.ANALYZING_AUX, TestFlowState.BLOCKED, TestFlowState.FAILED));
      map.put(TestFlowState.ANALYZING_AUX,
         Set.of(TestFlowState.REPORTING, TestFlowState.BLOCKED, TestFlowState.FAILED));
      map.put(TestFlowState.REPORTING,
         Set.of(TestFlowState.COMPLETED, TestFlowState.BLOCKED, TestFlowState.FAILED));
      map.put(TestFlowState.COMPLETED, Set.of());
      map.put(TestFlowState.FAILED, Set.of());
      map.put(TestFlowState.BLOCKED, Set.of());
      return Collections.unmodifiableMap(map);
   }
}
