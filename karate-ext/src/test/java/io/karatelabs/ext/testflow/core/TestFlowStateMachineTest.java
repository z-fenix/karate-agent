package io.karatelabs.ext.testflow.core;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class TestFlowStateMachineTest {

   private final TestFlowStateMachine machine = new TestFlowStateMachine();

   @Test
   public void rejectsSkippingRequirementsGate() {
      TestFlowSnapshot flow = FlowFixtures.newMainFlow();
      assertThrows(IllegalTransitionException.class,
         () -> machine.transition(flow, TestFlowState.AUTHORING));
   }

   @Test
   public void enumeratesEveryStateFromTheDesign() {
      Set<String> expected = Set.of(
         "NEW",
         "ANALYZING_AUX",
         "INTAKING",
         "CLARIFYING",
         "AWAITING_REQUIREMENTS_APPROVAL",
         "DESIGNING",
         "REGRESSION_SCOPING",
         "AUDITING",
         "AWAITING_CASE_REVIEW",
         "CASE_REVISING",
         "AWAITING_CASE_APPROVAL",
         "AUTHORING",
         "VALIDATING_AUTHORING",
         "STATIC_VERIFYING",
         "PROMPT_TESTING",
         "EXECUTING",
         "DIAGNOSING",
         "REPAIRING",
         "REPORTING",
         "COMPLETED",
         "BLOCKED",
         "FAILED"
      );
      Set<String> actual = EnumSet.allOf(TestFlowState.class).stream()
         .map(Enum::name)
         .collect(Collectors.toSet());
      assertEquals(expected, actual);
   }

   @Test
   public void mainFlowHappyPathFollowsBothHumanGates() {
      TestFlowState[] path = {
         TestFlowState.INTAKING,
         TestFlowState.CLARIFYING,
         TestFlowState.AWAITING_REQUIREMENTS_APPROVAL,
         TestFlowState.DESIGNING,
         TestFlowState.AUDITING,
         TestFlowState.AWAITING_CASE_REVIEW,
         TestFlowState.AWAITING_CASE_APPROVAL,
         TestFlowState.AUTHORING,
         TestFlowState.VALIDATING_AUTHORING,
         TestFlowState.STATIC_VERIFYING,
         TestFlowState.EXECUTING,
         TestFlowState.REPORTING,
         TestFlowState.COMPLETED
      };
      TestFlowSnapshot flow = FlowFixtures.newMainFlow();
      for (TestFlowState state : path) {
         flow = machine.transition(flow, state);
         assertEquals(state, flow.state());
      }
   }

   @Test
   public void analysisOnlyFlowStaysInsideItsRestrictedGraph() {
      TestFlowSnapshot created = FlowFixtures.newAnalysisFlow();
      assertThrows(IllegalTransitionException.class,
         () -> machine.transition(created, TestFlowState.INTAKING));
      TestFlowSnapshot analyzing = machine.transition(created, TestFlowState.ANALYZING_AUX);
      assertThrows(IllegalTransitionException.class,
         () -> machine.transition(analyzing, TestFlowState.DESIGNING));
      assertThrows(IllegalTransitionException.class,
         () -> machine.transition(analyzing, TestFlowState.AUTHORING));
      TestFlowSnapshot reporting = machine.transition(analyzing, TestFlowState.REPORTING);
      assertThrows(IllegalTransitionException.class,
         () -> machine.transition(reporting, TestFlowState.EXECUTING));
      TestFlowSnapshot completed = machine.transition(reporting, TestFlowState.COMPLETED);
      assertEquals(TestFlowState.COMPLETED, completed.state());
   }

   @Test
   public void mainFlowCannotBecomeAnalysisOnly() {
      assertThrows(IllegalTransitionException.class,
         () -> machine.transition(FlowFixtures.newMainFlow(), TestFlowState.ANALYZING_AUX));
   }

   @Test
   public void requirementsGateCannotBeBypassed() {
      assertThrows(IllegalTransitionException.class,
         () -> machine.transition(FlowFixtures.mainAt(TestFlowState.CLARIFYING), TestFlowState.DESIGNING));
      assertThrows(IllegalTransitionException.class,
         () -> machine.transition(FlowFixtures.mainAt(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL),
            TestFlowState.AUTHORING));
   }

   @Test
   public void caseGateCannotBeBypassed() {
      assertThrows(IllegalTransitionException.class,
         () -> machine.transition(FlowFixtures.mainAt(TestFlowState.AUDITING), TestFlowState.AUTHORING));
      assertThrows(IllegalTransitionException.class,
         () -> machine.transition(FlowFixtures.mainAt(TestFlowState.AWAITING_CASE_APPROVAL),
            TestFlowState.EXECUTING));
   }

   @Test
   public void regressionScopeBranchRunsBeforeAudit() {
      TestFlowSnapshot flow = FlowFixtures.mainAt(TestFlowState.DESIGNING);
      flow = machine.transition(flow, TestFlowState.REGRESSION_SCOPING);
      flow = machine.transition(flow, TestFlowState.AUDITING);
      assertEquals(TestFlowState.AUDITING, flow.state());
   }

   @Test
   public void promptTestingBranchRunsAfterTAndAfterDiagnosis() {
      TestFlowSnapshot preIntegration = FlowFixtures.mainAt(TestFlowState.STATIC_VERIFYING);
      preIntegration = machine.transition(preIntegration, TestFlowState.PROMPT_TESTING);
      preIntegration = machine.transition(preIntegration, TestFlowState.EXECUTING);
      assertEquals(TestFlowState.EXECUTING, preIntegration.state());

      TestFlowSnapshot linkage = FlowFixtures.mainAt(TestFlowState.DIAGNOSING);
      linkage = machine.transition(linkage, TestFlowState.PROMPT_TESTING);
      linkage = machine.transition(linkage, TestFlowState.REPORTING);
      assertEquals(TestFlowState.REPORTING, linkage.state());
   }

   @Test
   public void caseRevisionLoopReturnsToAuditAndRespectsSingleRevisionPath() {
      TestFlowSnapshot flow = FlowFixtures.mainAt(TestFlowState.AUDITING);
      flow = machine.transition(flow, TestFlowState.CASE_REVISING);
      flow = machine.transition(flow, TestFlowState.AUDITING);
      flow = machine.transition(flow, TestFlowState.AWAITING_CASE_REVIEW);
      flow = machine.transition(flow, TestFlowState.CASE_REVISING);
      flow = machine.transition(flow, TestFlowState.AUDITING);
      assertEquals(TestFlowState.AUDITING, flow.state());
   }

   @Test
   public void tDefinitionInvalidationReturnsPostAuthoringStatesToAuditing() {
      for (TestFlowState state : List.of(
         TestFlowState.AWAITING_CASE_APPROVAL,
         TestFlowState.AUTHORING,
         TestFlowState.VALIDATING_AUTHORING,
         TestFlowState.STATIC_VERIFYING,
         TestFlowState.PROMPT_TESTING,
         TestFlowState.EXECUTING,
         TestFlowState.DIAGNOSING,
         TestFlowState.REPAIRING,
         TestFlowState.REPORTING)) {
         TestFlowSnapshot next = machine.transition(FlowFixtures.mainAt(state),
            TestFlowState.AUDITING);
         assertEquals("case definition change must return " + state + " to AUDITING",
            TestFlowState.AUDITING, next.state());
      }
   }

   @Test
   public void invalidationReturnsToTheCorrectGate() {
      // requirement or evidence change invalidates R and T
      assertEquals(TestFlowState.CLARIFYING,
         machine.transition(FlowFixtures.mainAt(TestFlowState.DESIGNING), TestFlowState.CLARIFYING).state());
      assertEquals(TestFlowState.CLARIFYING,
         machine.transition(FlowFixtures.mainAt(TestFlowState.AWAITING_CASE_APPROVAL),
            TestFlowState.CLARIFYING).state());
      // case definition or scope change only invalidates T
      assertEquals(TestFlowState.AUDITING,
         machine.transition(FlowFixtures.mainAt(TestFlowState.AWAITING_CASE_APPROVAL),
            TestFlowState.AUDITING).state());
   }

   @Test
   public void repairReturnsToExecutionOrTheCaseGate() {
      TestFlowSnapshot flow = FlowFixtures.mainAt(TestFlowState.DIAGNOSING);
      flow = machine.transition(flow, TestFlowState.REPAIRING);
      flow = machine.transition(flow, TestFlowState.EXECUTING);
      assertEquals(TestFlowState.EXECUTING, flow.state());

      flow = FlowFixtures.mainAt(TestFlowState.REPAIRING);
      flow = machine.transition(flow, TestFlowState.AWAITING_CASE_APPROVAL);
      assertEquals(TestFlowState.AWAITING_CASE_APPROVAL, flow.state());
   }

   @Test
   public void blockedStoresAndOnlyResumesItsOriginState() {
      TestFlowSnapshot blocked = machine.transition(FlowFixtures.mainAt(TestFlowState.DESIGNING),
         TestFlowState.BLOCKED);
      assertEquals(TestFlowState.BLOCKED, blocked.state());
      assertEquals("DESIGNING", blocked.data().get("resumeState"));

      assertThrows(IllegalTransitionException.class,
         () -> machine.transition(blocked, TestFlowState.AUTHORING));

      TestFlowSnapshot resumed = machine.transition(blocked, TestFlowState.DESIGNING);
      assertEquals(TestFlowState.DESIGNING, resumed.state());
      assertFalse(resumed.data().containsKey("resumeState"));
   }

   @Test
   public void analysisOnlyBlockedFlowResumesInsideAnalysisGraph() {
      TestFlowSnapshot blocked = machine.transition(FlowFixtures.analysisAt(TestFlowState.ANALYZING_AUX),
         TestFlowState.BLOCKED);
      assertEquals("ANALYZING_AUX", blocked.data().get("resumeState"));
      assertThrows(IllegalTransitionException.class,
         () -> machine.transition(blocked, TestFlowState.AUTHORING));
      assertEquals(TestFlowState.ANALYZING_AUX,
         machine.transition(blocked, TestFlowState.ANALYZING_AUX).state());
   }

   @Test
   public void mainFlowBlockedFromNewCanReturnToNew() {
      TestFlowSnapshot blocked = machine.transition(FlowFixtures.newMainFlow(), TestFlowState.BLOCKED);
      assertEquals(TestFlowState.BLOCKED, blocked.state());
      assertEquals("NEW", blocked.data().get("resumeState"));

      TestFlowSnapshot resumed = machine.transition(blocked, TestFlowState.NEW);
      assertEquals(TestFlowState.NEW, resumed.state());
      assertFalse(resumed.data().containsKey("resumeState"));
   }

   @Test
   public void analysisFlowBlockedFromNewCanReturnToNew() {
      TestFlowSnapshot blocked = machine.transition(FlowFixtures.newAnalysisFlow(), TestFlowState.BLOCKED);
      assertEquals(TestFlowState.BLOCKED, blocked.state());
      assertEquals("NEW", blocked.data().get("resumeState"));

      TestFlowSnapshot resumed = machine.transition(blocked, TestFlowState.NEW);
      assertEquals(TestFlowState.NEW, resumed.state());
      assertFalse(resumed.data().containsKey("resumeState"));
   }

   @Test
   public void postAuthoringStatesCanReturnToClarifyingWhenRequirementsChange() {
      for (TestFlowState state : List.of(
         TestFlowState.VALIDATING_AUTHORING,
         TestFlowState.STATIC_VERIFYING,
         TestFlowState.EXECUTING,
         TestFlowState.DIAGNOSING,
         TestFlowState.REPAIRING)) {
         TestFlowSnapshot next = machine.transition(FlowFixtures.mainAt(state), TestFlowState.CLARIFYING);
         assertEquals(TestFlowState.CLARIFYING, next.state());
      }
   }

   @Test
   public void terminalStatesAndNoOpTransitionsAreRejected() {
      for (TestFlowState terminal : List.of(TestFlowState.COMPLETED, TestFlowState.FAILED)) {
         TestFlowSnapshot flow = FlowFixtures.mainAt(terminal);
         assertThrows(IllegalTransitionException.class,
            () -> machine.transition(flow, TestFlowState.REPORTING));
      }
      assertThrows(IllegalTransitionException.class,
         () -> machine.transition(FlowFixtures.mainAt(TestFlowState.CLARIFYING), TestFlowState.CLARIFYING));
   }

   @Test
   public void everyWorkingStateCanSettleIntoBlockedOrFailed() {
      for (TestFlowState state : TestFlowState.values()) {
         if (state == TestFlowState.ANALYZING_AUX
            || state == TestFlowState.COMPLETED
            || state == TestFlowState.FAILED
            || state == TestFlowState.REPORTING) {
            continue;
         }
         TestFlowSnapshot flow = FlowFixtures.mainAt(state);
         if (state == TestFlowState.NEW || state == TestFlowState.BLOCKED) {
            continue;
         }
         assertEquals(TestFlowState.BLOCKED, machine.transition(flow, TestFlowState.BLOCKED).state());
         assertEquals(TestFlowState.FAILED, machine.transition(flow, TestFlowState.FAILED).state());
      }
      assertEquals(TestFlowState.COMPLETED,
         machine.transition(FlowFixtures.mainAt(TestFlowState.REPORTING), TestFlowState.COMPLETED).state());
      assertEquals(TestFlowState.BLOCKED,
         machine.transition(FlowFixtures.mainAt(TestFlowState.REPORTING), TestFlowState.BLOCKED).state());
   }

   @Test
   public void transitionPreservesVersionAndData() {
      TestFlowSnapshot flow = FlowFixtures.mainAt(TestFlowState.DESIGNING)
         .withVersion(7)
         .withData(FlowFixtures.data("requirementDigest", "abc"));
      TestFlowSnapshot next = machine.transition(flow, TestFlowState.AUDITING);
      assertEquals(7, next.version());
      assertEquals("abc", next.data().get("requirementDigest"));
   }

   @Test
   public void illegalTransitionCarriesFromAndTo() {
      IllegalTransitionException error = assertThrows(IllegalTransitionException.class,
         () -> machine.transition(FlowFixtures.mainAt(TestFlowState.CLARIFYING), TestFlowState.AUTHORING));
      assertEquals(TestFlowState.CLARIFYING, error.from());
      assertEquals(TestFlowState.AUTHORING, error.to());
      assertTrue(error.getMessage().contains("CLARIFYING"));
      assertTrue(error.getMessage().contains("AUTHORING"));
   }
}
