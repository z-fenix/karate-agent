package io.karatelabs.ext.testflow.analysis.prompt;

/**
 * A controlled Prompt-test execution contract failure.
 *
 * <p>{@link Kind#UNSUPPORTED} is a legitimate {@code NOT_RUN} signal. Every other kind is a
 * rejection: copied run/context identities, unapproved provider/model/run count/budget or an
 * incomplete raw record can never be evaluated as a stable result.</p>
 */
public final class FreshContextException extends RuntimeException {

   public enum Kind {
      COPIED_CONTEXT,
      DUPLICATE_RUN,
      UNAPPROVED_CONFIG,
      INVALID_RECORD,
      BUDGET_EXCEEDED,
      UNSUPPORTED
   }

   private final Kind kind;
   private final boolean notRun;

   public FreshContextException(Kind kind, String message) {
      super(message);
      this.kind = kind;
      this.notRun = kind == Kind.UNSUPPORTED;
   }

   public FreshContextException(Kind kind, String message, Throwable cause) {
      super(message, cause);
      this.kind = kind;
      this.notRun = kind == Kind.UNSUPPORTED;
   }

   public Kind kind() {
      return kind;
   }

   public boolean notRun() {
      return notRun;
   }

   public static FreshContextException unsupported(String message) {
      return new FreshContextException(Kind.UNSUPPORTED, message);
   }

   public static FreshContextException copiedContext(String message) {
      return new FreshContextException(Kind.COPIED_CONTEXT, message);
   }

   public static FreshContextException unapproved(String message) {
      return new FreshContextException(Kind.UNAPPROVED_CONFIG, message);
   }

   public static FreshContextException invalidRecord(String message) {
      return new FreshContextException(Kind.INVALID_RECORD, message);
   }

   public static FreshContextException budget(String message) {
      return new FreshContextException(Kind.BUDGET_EXCEEDED, message);
   }
}
