package io.karatelabs.ext.testflow.analysis.prompt;

/** The persisted Prompt report or Markdown changed after the reviewer saw it. */
public final class PromptReviewStaleException extends RuntimeException {

   public PromptReviewStaleException(String message) {
      super(message);
   }

   public PromptReviewStaleException(String message, Throwable cause) {
      super(message, cause);
   }
}
