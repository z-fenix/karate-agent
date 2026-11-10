package io.karatelabs.ext.testflow.clarification;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Raw product answers read from a filled clarification workbook.
 *
 * <p>A batch is data only. It carries no confirmation basis or external actor, and every answer is
 * always {@code answered}; a P0 can never be closed by importing the workbook. The importer must
 * reject unknown, duplicate or non-continuous question IDs before this type is created.</p>
 */
public record ResolutionBatch(List<Answer> answers) {

   private static final Pattern QUESTION_ID = Pattern.compile("^Q\\d{3}$");

   public ResolutionBatch {
      answers = List.copyOf(answers);
      Set<String> ids = new LinkedHashSet<>();
      for (Answer answer : answers) {
         if (!ids.add(answer.questionId())) {
            throw new IllegalArgumentException(
               "duplicate question id in resolution batch: " + answer.questionId());
         }
      }
   }

   public boolean isEmpty() {
      return answers.isEmpty();
   }

   /** The imported answer for a question ID, or {@code null} when the workbook omitted it. */
   public Answer resolution(String questionId) {
      for (Answer answer : answers) {
         if (answer.questionId().equals(questionId)) {
            return answer;
         }
      }
      return null;
   }

   /**
    * One row of raw product input. The status is deliberately fixed to {@code answered}; there is
    * no constructor path to {@code confirmed} because the workbook has no basis/actor authority.
    */
   public record Answer(String questionId, String productAnswer, String note) {

      public Answer {
         Objects.requireNonNull(questionId, "questionId");
         Objects.requireNonNull(productAnswer, "productAnswer");
         if (!QUESTION_ID.matcher(questionId).matches()) {
            throw new IllegalArgumentException(
               "question id must match Q\\d{3}: " + questionId);
         }
         note = note == null ? "" : note;
      }

      public String status() {
         return "answered";
      }
   }
}
