package io.karatelabs.ext.testflow.automation.api;

import java.util.ArrayList;
import java.util.List;

/**
 * A REST candidate source asserts an observable business expectation that is not in the approved
 * canonical case.
 *
 * <p>Imported Postman/curl/HAR observations, OpenAPI examples and scaffold text are evidence only.
 * They can never expand the approved expectation set, so authoring fails closed instead of saving
 * the candidate.</p>
 */
public final class UnapprovedExpectationException extends RuntimeException {

   private static final long serialVersionUID = 1L;

   private final List<String> unapproved;

   public UnapprovedExpectationException(String message) {
      this(message, List.of());
   }

   public UnapprovedExpectationException(String message, List<String> unapproved) {
      super(message);
      this.unapproved = List.copyOf(new ArrayList<>(unapproved));
   }

   /** Deterministic descriptions of the observations that were not approved. */
   public List<String> unapproved() {
      return unapproved;
   }
}
