package io.karatelabs.ext.testflow;

import io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider;
import io.karatelabs.ext.testflow.stage.TestFlowStageExecutor;
import java.nio.file.Path;

/** Test composition only; uses the existing trusted Java session constructor, never flow authority. */
public final class ResumeSessionFixture {
   private ResumeSessionFixture() { }
   public static TestFlowService service(Path root, TestFlowStageExecutor stages, WebDriverSessionProvider sessions) {
      return new TestFlowService(root, stages, sessions);
   }
}
