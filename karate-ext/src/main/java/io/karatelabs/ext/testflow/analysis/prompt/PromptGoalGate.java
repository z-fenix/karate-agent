package io.karatelabs.ext.testflow.analysis.prompt;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.util.ArrayList;
import java.util.List;

/**
 * Deterministic gate over the six required Prompt-test goal items.
 *
 * <p>It never calls a model and never starts a run. Two or more unanswered goals are blocking;
 * one unanswered goal is an incompleteness that prevents a complete PASS but does not by itself
 * require stopping.</p>
 */
public final class PromptGoalGate {

   public static final String CODE_BLOCKED = "prompt.goals.blocked";
   public static final String CODE_INCOMPLETE = "prompt.goals.incomplete";

   public List<ValidationIssue> validate(PromptGoalAssessment assessment) {
      List<ValidationIssue> issues = new ArrayList<>();
      if (assessment == null) {
         issues.add(ValidationIssue.of(CODE_BLOCKED,
            "no Prompt goal assessment was supplied; all six goal items are unanswered"));
         return List.copyOf(issues);
      }
      for (String goal : PromptGoalAssessment.REQUIRED_GOALS) {
         if (!assessment.answered(goal)) {
            issues.add(ValidationIssue.of("prompt.goal.unanswered:" + goal,
               "Prompt goal item is unanswered: " + PromptGoalAssessment.GOAL_LABELS.get(goal)));
         }
      }
      if (assessment.unansweredCount() >= 2) {
         issues.add(ValidationIssue.of(CODE_BLOCKED,
            "two or more of the six Prompt goal items are unanswered: "
               + assessment.unansweredGoals()));
      } else if (assessment.unansweredCount() == 1) {
         issues.add(ValidationIssue.of(CODE_INCOMPLETE,
            "one Prompt goal item is unanswered; a complete PASS is impossible: "
               + assessment.unansweredGoals()));
      }
      return List.copyOf(issues);
   }

   public boolean blocks(PromptGoalAssessment assessment) {
      return assessment == null || assessment.unansweredCount() >= 2;
   }

   public boolean complete(PromptGoalAssessment assessment) {
      return assessment != null && assessment.unansweredCount() == 0;
   }
}
