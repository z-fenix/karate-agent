package io.karatelabs.ext.testflow.analysis.log;

/**
 * A stable typed-input failure for the log workflow.
 *
 * <p>The common analysis service turns this into the established {@code BLOCKED} contract with a
 * redacted blocker code instead of letting a raw usage exception escape before the analysis flow
 * exists.</p>
 */
public final class LogInputException extends IllegalArgumentException {

   private final String code;

   public LogInputException(String code, String message) {
      super(message);
      this.code = code;
   }

   public String code() {
      return code;
   }
}
