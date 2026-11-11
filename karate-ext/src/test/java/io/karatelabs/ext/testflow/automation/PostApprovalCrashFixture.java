package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.stage.TestFlowStageExecutor;

/** Test composition at the existing after-durable-work/before-journal-completion crash boundary. */
public final class PostApprovalCrashFixture {
   private PostApprovalCrashFixture() { }
   public static final class SettledCrash extends Error { }

   public static void resumeAndCrashAfterFormal(Workspace workspace, TestFlowStageExecutor stages,
                                                WebDriverSessionProvider sessions) throws Exception {
      new PostApprovalCoordinator(workspace, stages, java.util.function.UnaryOperator.identity(),
         (phase, ignored) -> {
            if (phase != TestFlowState.EXECUTING) throw new AssertionError("crash fixture requires EXECUTING");
            throw new SettledCrash();
         }, sessions).resume();
   }
}
