package io.karatelabs.ext.testflow.design;

/**
 * Raised when grouping or merge input contains the same case ID twice.
 *
 * <p>Case IDs are globally unique across formal and candidate sets and across primary,
 * automation and explicit suite views. A supplement can add cases but can never replace a base
 * case by reusing its ID.</p>
 */
public class DuplicateCaseException extends RuntimeException {

   public DuplicateCaseException(String message) {
      super(message);
   }
}
