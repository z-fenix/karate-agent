package io.karatelabs.ext.testflow.clarification;

import java.util.Objects;
import java.util.Set;

/**
 * One explicit clarification resolution. These are control-surface requests: they carry the raw
 * product answer, the confirmation basis and the external actor. Document or model text has no
 * path into this type, so it cannot confirm a question on its own.
 */
public record ResolutionRequest(
   Action action,
   String questionId,
   String productAnswer,
   String basis,
   String actor,
   String category,
   String question,
   String impactScope,
   String priority
) {

   public enum Action {
      ANSWER,
      CONFIRM,
      FOLLOW_UP
   }

   private static final Set<String> PRIORITIES = Set.of("P0", "P1", "P2");

   public ResolutionRequest {
      Objects.requireNonNull(action, "action");
      requireNonBlank("actor", actor);
      if (action == Action.FOLLOW_UP) {
         requireNonBlank("category", category);
         requireNonBlank("question", question);
         requireNonBlank("impactScope", impactScope);
         if (priority == null || !PRIORITIES.contains(priority)) {
            throw new IllegalArgumentException("follow-up priority must be one of " + PRIORITIES);
         }
      } else {
         requireNonBlank("questionId", questionId);
      }
      if (action == Action.ANSWER) {
         requireNonBlank("productAnswer", productAnswer);
      }
      if (action == Action.CONFIRM) {
         Objects.requireNonNull(productAnswer, "productAnswer");
         requireNonBlank("basis", basis);
      }
   }

   public static ResolutionRequest answer(String questionId, String productAnswer, String actor) {
      return new ResolutionRequest(Action.ANSWER, questionId, productAnswer, null, actor,
         null, null, null, null);
   }

   /**
    * Confirms a question. An empty {@code productAnswer} means "keep the already recorded raw
    * answer"; a non-empty answer must match it when one already exists.
    */
   public static ResolutionRequest confirm(String questionId, String productAnswer, String basis,
                                            String actor) {
      return new ResolutionRequest(Action.CONFIRM, questionId, productAnswer, basis, actor,
         null, null, null, null);
   }

   public static ResolutionRequest followUp(String category, String question, String impactScope,
                                             String priority, String actor) {
      return new ResolutionRequest(Action.FOLLOW_UP, null, null, null, actor,
         category, question, impactScope, priority);
   }

   private static void requireNonBlank(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
   }
}
