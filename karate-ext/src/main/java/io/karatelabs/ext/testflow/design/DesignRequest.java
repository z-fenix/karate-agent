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
 * {@link ApprovalRecord} that must still be current, the digest-bound {@link DesignEvidence} the
 * design must cover, and the restricted stage executor. A supplied {@link StageContext.Policy} is a
 * trusted base configuration; the designer forces the stage name, output and task input so it
 * cannot be redirected to raw source documents.</p>
 */
public record DesignRequest(
   Workspace workspace,
   ApprovalRecord approval,
   DesignEvidence evidence,
   TestFlowStageExecutor stageExecutor,
   StageContext.Policy stagePolicy,
   String stageRunId
) {

   public DesignRequest {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(approval, "approval");
      Objects.requireNonNull(evidence, "evidence");
      Objects.requireNonNull(stageExecutor, "stageExecutor");
      if (stageRunId != null && !stageRunId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
         throw new IllegalArgumentException("invalid stageRunId: " + stageRunId);
      }
   }
}
