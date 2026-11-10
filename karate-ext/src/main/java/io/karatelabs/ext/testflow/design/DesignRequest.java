package io.karatelabs.ext.testflow.design;

import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.stage.StageContext;
import io.karatelabs.ext.testflow.stage.TestFlowStageExecutor;
import java.util.Objects;

/**
 * One explicit Design request.
 *
 * <p>The request is a control-plane value, never stage/model input. It carries the exact
 * {@link ApprovalRecord} that must still be current and the restricted stage executor. Structured
 * design evidence is not accepted here: {@link TestCaseDesigner} derives it only from the verified
 * approval snapshot, so a caller cannot inject or omit approved modules, minima or thresholds.</p>
 */
public record DesignRequest(
   Workspace workspace,
   ApprovalRecord approval,
   TestFlowStageExecutor stageExecutor,
   StageContext.Policy stagePolicy,
   String stageRunId
) {

   public DesignRequest {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(approval, "approval");
      Objects.requireNonNull(stageExecutor, "stageExecutor");
      if (stageRunId != null && !stageRunId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
         throw new IllegalArgumentException("invalid stageRunId: " + stageRunId);
      }
   }
}
