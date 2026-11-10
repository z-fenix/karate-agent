package io.karatelabs.ext.testflow.stage;

import io.karatelabs.ext.testflow.core.ArtifactRef;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * Result of one restricted stage run.
 *
 * <p>{@link #success()} is true only when the harness ended successfully <em>and</em> Java
 * validated the required on-disk outputs and image-evidence dispositions. The model's own claim
 * is a candidate, never completion.</p>
 */
public record StageResult(
   String flowId,
   String stageRunId,
   Status status,
   Object value,
   String statement,
   String error,
   List<ArtifactRef> outputs,
   Path transcriptPath,
   Path outputDir,
   List<String> requiredEvidenceIds,
   List<EvidenceGap> gaps
) {

   public enum Status {
      COMPLETED,
      FAILED,
      BLOCKED,
      TERMINATED
   }

   /**
    * An explicit, reasoned evidence gap. Gaps are surfaced for the caller (clarification/R) and
    * are not treated as inspected.
    */
   public record EvidenceGap(String evidenceId, String state, String reason) {
   }

   public StageResult {
      Objects.requireNonNull(flowId, "flowId");
      Objects.requireNonNull(stageRunId, "stageRunId");
      Objects.requireNonNull(status, "status");
      outputs = List.copyOf(outputs == null ? List.of() : outputs);
      requiredEvidenceIds = List.copyOf(
         requiredEvidenceIds == null ? List.of() : requiredEvidenceIds);
      gaps = List.copyOf(gaps == null ? List.of() : gaps);
   }

   public boolean success() {
      return status == Status.COMPLETED;
   }
}
