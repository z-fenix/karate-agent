package io.karatelabs.ext.testflow.stage;

/**
 * Restricted, harness-backed stage execution boundary.
 *
 * <p>Implementations receive only an explicit {@link StageContext}; they must not expose
 * approval, resume, review, shell, network or state-transition commands to the model and must
 * validate completion from on-disk artifacts rather than model prose.</p>
 */
public interface TestFlowStageExecutor {

   StageResult execute(StageContext context);
}
