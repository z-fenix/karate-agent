package io.karatelabs.ext.testflow.analysis.prompt;

/**
 * One approved fresh-context execution request handed to a {@link FreshContextRunner}.
 *
 * <p>The runner must construct a genuinely new harness/context with no reused conversation
 * history. The run id is unique per execution; the sample/input/prompt version/provider/model/
 * budget are the exact T-approved values.</p>
 */
public record FreshContextRequest(
   String flowId,
   String sampleId,
   String runId,
   int attempt,
   String prompt,
   String promptVersion,
   String input,
   String provider,
   String model,
   long budget,
   int independentRuns
) {
}
