package io.karatelabs.ext.testflow.analysis.prompt;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class PromptGoalGateTest {

   private final PromptGoalGate gate = new PromptGoalGate();

   @Test
   public void allSixRequiredGoalItemsAreEvaluatedAndAnswered() {
      List<ValidationIssue> issues = gate.validate(PromptFixtures.completeGoals());

      assertEquals(List.of(), issues);
      assertFalse(gate.blocks(PromptFixtures.completeGoals()));
      assertTrue(gate.complete(PromptFixtures.completeGoals()));
      List<Map<String, Object>> rows = PromptFixtures.completeGoals().toRows();
      assertEquals(6, rows.size());
      List<String> goals = new ArrayList<>();
      for (Map<String, Object> row : rows) {
         goals.add(String.valueOf(row.get("goal")));
         assertEquals(Boolean.TRUE, row.get("answered"));
      }
      assertEquals(PromptGoalAssessment.REQUIRED_GOALS, goals);
   }

   @Test
   public void twoUnansweredGoalItemsBlockAndNameEachUnansweredItem() {
      PromptTestRequest request = PromptFixtures.twoUnknownGoals();
      PromptGoalAssessment goals = request.goals();
      List<ValidationIssue> issues = gate.validate(goals);

      assertTrue(gate.blocks(goals));
      assertFalse(gate.complete(goals));
      assertEquals(2, goals.unansweredCount());
      assertTrue(codes(issues).contains(PromptGoalGate.CODE_BLOCKED));
      assertTrue(codes(issues).contains(
         "prompt.goal.unanswered:" + PromptGoalAssessment.GOAL_USAGE_CONTEXT));
      assertTrue(codes(issues).contains(
         "prompt.goal.unanswered:" + PromptGoalAssessment.GOAL_UNACCEPTABLE_BEHAVIOR));
   }

   @Test
   public void oneUnansweredGoalIsIncompleteButNotBlocking() {
      PromptTestRequest request = PromptFixtures.withOneUnknownGoal();
      List<ValidationIssue> issues = gate.validate(request.goals());

      assertFalse(gate.blocks(request.goals()));
      assertFalse(gate.complete(request.goals()));
      assertTrue(codes(issues).contains(PromptGoalGate.CODE_INCOMPLETE));
      assertFalse(codes(issues).contains(PromptGoalGate.CODE_BLOCKED));
   }

   @Test
   public void blankUnknownAndUnclearAnswersCountAsUnanswered() {
      Map<String, String> answers = new LinkedHashMap<>(PromptFixtures.completeGoals().answers());
      answers.put(PromptGoalAssessment.GOAL_PROMPT_PURPOSE, "  ");
      answers.put(PromptGoalAssessment.GOAL_INPUT_OUTPUT_CONTRACT, "unknown");
      answers.put(PromptGoalAssessment.GOAL_SUCCESS_CRITERIA, "不确定");
      PromptGoalAssessment goals = new PromptGoalAssessment(answers);

      assertEquals(3, goals.unansweredCount());
      assertTrue(gate.blocks(goals));
   }

   @Test
   public void anAbsentAssessmentTreatsAllSixGoalsAsUnansweredAndBlocks() {
      List<ValidationIssue> issues = gate.validate(null);

      assertTrue(gate.blocks(null));
      assertTrue(codes(issues).contains(PromptGoalGate.CODE_BLOCKED));
   }

   private static List<String> codes(List<ValidationIssue> issues) {
      List<String> codes = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         codes.add(issue.code());
      }
      return codes;
   }
}
