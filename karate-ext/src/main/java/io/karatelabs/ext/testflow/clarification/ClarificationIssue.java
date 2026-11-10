package io.karatelabs.ext.testflow.clarification;

import java.util.Objects;

/**
 * One deterministic clarification-contract finding. {@code path} is a JSON-pointer-like location
 * such as {@code $.questions[0].resolution}; it is never a filesystem path.
 */
public record ClarificationIssue(String code, String path, String message) {

   public ClarificationIssue {
      Objects.requireNonNull(code, "code");
      Objects.requireNonNull(message, "message");
      if (code.isBlank()) {
         throw new IllegalArgumentException("clarification issue code must not be blank");
      }
      if (message.isBlank()) {
         throw new IllegalArgumentException("clarification issue message must not be blank");
      }
   }

   public static ClarificationIssue of(String code, String message) {
      return new ClarificationIssue(code, "$", message);
   }

   public static ClarificationIssue at(String code, String path, String message) {
      return new ClarificationIssue(code, path, message);
   }
}
