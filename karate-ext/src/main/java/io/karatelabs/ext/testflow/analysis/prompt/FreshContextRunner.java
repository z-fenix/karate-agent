package io.karatelabs.ext.testflow.analysis.prompt;

/**
 * Controlled fresh-context execution seam.
 *
 * <p>Production uses {@link HarnessFreshContextRunner}; deterministic tests use scripted or
 * recording doubles. A runner must create a genuinely new harness/context for every invocation and
 * must never reuse conversation history. Unsupported independent execution is signalled with a
 * {@link FreshContextException#unsupported(String)} rather than fabricated records.</p>
 */
public interface FreshContextRunner {

   PromptRunRecord run(FreshContextRequest request);

   /** Whether genuinely independent fresh-context execution is supported in this environment. */
   default boolean available() {
      return true;
   }
}
