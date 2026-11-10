package io.karatelabs.ext.testflow.execution;

/**
 * Execution boundary for TestFlow suites.
 *
 * <p>The gateway wraps the existing Karate runner and the persisted run store. A constructible
 * {@link SuiteRequest} or a routing decision is never execution authorization by itself: callers
 * must revalidate the current manifest/source/evidence and approval policy before invoking this
 * boundary, and the exact settled run evidence is what downstream validation consumes.</p>
 */
public interface RunGateway {

   /** Runs the requested suite and returns the raw settled run record. */
   RunRecord suite(SuiteRequest request);

   /**
    * Reads the persisted evidence of one run. A missing or unreadable run must fail closed rather
    * than fabricate an empty/green result.
    */
   RunEvidence readEvidence(String runId);
}
