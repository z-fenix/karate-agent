package io.karatelabs.ext.testflow.analysis.prompt;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The six required Prompt-test goal items and the caller's answers.
 *
 * <p>Every goal must be explicitly assessed before a controlled run. Missing, blank, "unknown"
 * and "待确认" answers count as unanswered. Two or more unanswered goals stop the workflow before
 * any fresh-context run; a single unanswered goal keeps the test incomplete but never complete
 * PASS.</p>
 */
public record PromptGoalAssessment(Map<String, String> answers) {

   public static final String GOAL_PROMPT_PURPOSE = "prompt_purpose";
   public static final String GOAL_INPUT_OUTPUT_CONTRACT = "input_output_contract";
   public static final String GOAL_SUCCESS_CRITERIA = "success_criteria";
   public static final String GOAL_FAILURE_BOUNDARY = "failure_boundary";
   public static final String GOAL_USAGE_CONTEXT = "usage_context";
   public static final String GOAL_UNACCEPTABLE_BEHAVIOR = "unacceptable_behavior";

   public static final List<String> REQUIRED_GOALS = List.of(
      GOAL_PROMPT_PURPOSE, GOAL_INPUT_OUTPUT_CONTRACT, GOAL_SUCCESS_CRITERIA,
      GOAL_FAILURE_BOUNDARY, GOAL_USAGE_CONTEXT, GOAL_UNACCEPTABLE_BEHAVIOR);

   public static final Map<String, String> GOAL_LABELS = Map.of(
      GOAL_PROMPT_PURPOSE, "被测 prompt/Skill 的目标",
      GOAL_INPUT_OUTPUT_CONTRACT, "输入/输出格式与约束",
      GOAL_SUCCESS_CRITERIA, "成功标准",
      GOAL_FAILURE_BOUNDARY, "失败与边界预期",
      GOAL_USAGE_CONTEXT, "目标用户与使用场景",
      GOAL_UNACCEPTABLE_BEHAVIOR, "不可接受行为与风险（幻觉/越权）");

   private static final Set<String> UNANSWERED_VALUES = Set.of(
      "unknown", "unclear", "tbd", "todo", "n/a", "na", "待确认", "未知", "不确定", "未回答");

   public PromptGoalAssessment {
      Map<String, String> copy = new LinkedHashMap<>();
      if (answers != null) {
         answers.forEach((key, value) -> {
            if (key != null) {
               copy.put(key, value == null ? "" : value);
            }
         });
      }
      answers = Collections.unmodifiableMap(copy);
   }

   public static PromptGoalAssessment empty() {
      return new PromptGoalAssessment(Map.of());
   }

   /** Accepts either a JSON object keyed by goal id or an array of {goal, answer} objects. */
   public static PromptGoalAssessment fromInputs(Object raw) {
      Map<String, String> answers = new LinkedHashMap<>();
      if (raw instanceof Map<?, ?> map) {
         map.forEach((key, value) -> answers.put(String.valueOf(key),
            value == null ? "" : String.valueOf(value)));
      } else if (raw instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof Map<?, ?> row) {
               Object goal = row.get("goal");
               Object answer = row.get("answer");
               if (goal != null) {
                  answers.put(String.valueOf(goal), answer == null ? "" : String.valueOf(answer));
               }
            }
         }
      }
      return new PromptGoalAssessment(answers);
   }

   public String answer(String goal) {
      return answers.get(goal);
   }

   public boolean answered(String goal) {
      String value = answers.get(goal);
      if (value == null || value.isBlank()) {
         return false;
      }
      return !UNANSWERED_VALUES.contains(value.trim().toLowerCase(java.util.Locale.ROOT));
   }

   public List<String> unansweredGoals() {
      List<String> unanswered = new ArrayList<>();
      for (String goal : REQUIRED_GOALS) {
         if (!answered(goal)) {
            unanswered.add(goal);
         }
      }
      return List.copyOf(unanswered);
   }

   public int unansweredCount() {
      return unansweredGoals().size();
   }

   /** One stable row per required goal, in the fixed specification order. */
   public List<Map<String, Object>> toRows() {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (String goal : REQUIRED_GOALS) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("goal", goal);
         row.put("label", GOAL_LABELS.get(goal));
         row.put("answer", answers.getOrDefault(goal, ""));
         row.put("answered", answered(goal));
         rows.add(row);
      }
      return rows;
   }

   /** Normalized answer map used for exact R-approval comparison. */
   public Map<String, String> normalizedAnswers() {
      Map<String, String> normalized = new LinkedHashMap<>();
      Set<String> seen = new LinkedHashSet<>();
      for (String goal : REQUIRED_GOALS) {
         if (seen.add(goal)) {
            normalized.put(goal, answers.getOrDefault(goal, ""));
         }
      }
      return normalized;
   }
}
