package io.karatelabs.ext.testflow.core;

import java.util.Objects;

/**
 * A deterministic validation finding. {@code path} is workspace-relative and may be null
 * for issues that concern the whole flow or a non-file input.
 */
public record ValidationIssue(String code, String path, String message) {

   public ValidationIssue {
      Objects.requireNonNull(code, "code");
      Objects.requireNonNull(message, "message");
      if (code.isBlank()) {
         throw new IllegalArgumentException("validation issue code must not be blank");
      }
      if (message.isBlank()) {
         throw new IllegalArgumentException("validation issue message must not be blank");
      }
   }

   public static ValidationIssue of(String code, String message) {
      return new ValidationIssue(code, null, message);
   }

   public static ValidationIssue at(String code, String path, String message) {
      return new ValidationIssue(code, path, message);
   }
}
