package io.karatelabs.ext.testflow.analysis.bug;

/**
 * A stable, redacted blocker for malformed Bug-analysis input. The common analysis service maps
 * this to the established {@code AnalysisBlockedException}/BLOCKED contract before any report is
 * written.
 */
public final class BugInputException extends IllegalArgumentException {

   private final String code;

   public BugInputException(String code, String message) {
      super(message);
      this.code = code;
   }

   public String code() {
      return code;
   }
}
