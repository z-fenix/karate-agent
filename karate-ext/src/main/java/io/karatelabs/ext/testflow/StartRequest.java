package io.karatelabs.ext.testflow;

import io.karatelabs.ext.testflow.stage.StageContext;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * Explicit start input for a main test flow.
 *
 * <p>Documents and auxiliary inputs must be supplied deliberately; an empty document list makes
 * the service list candidate Markdown files and wait instead of choosing a sample. The stage
 * policy is trusted Java configuration for the controlled clarification stage, never document or
 * model text.</p>
 */
public record StartRequest(
   String flowId,
   List<Path> documents,
   List<Path> auxiliaryInputs,
   StageContext.Policy stagePolicy
) {

   public StartRequest {
      documents = copyPaths(documents, "documents");
      auxiliaryInputs = copyPaths(auxiliaryInputs, "auxiliaryInputs");
   }

   public StartRequest(List<Path> documents, List<Path> auxiliaryInputs,
                       StageContext.Policy stagePolicy) {
      this(null, documents, auxiliaryInputs, stagePolicy);
   }

   public static StartRequest of(String flowId, Path... documents) {
      Objects.requireNonNull(documents, "documents");
      return new StartRequest(flowId, List.of(documents), List.of(), null);
   }

   public static StartRequest of(List<Path> documents, List<Path> auxiliaryInputs) {
      return new StartRequest(null, documents, auxiliaryInputs, null);
   }

   public static StartRequest withoutDocuments(String flowId) {
      return new StartRequest(flowId, List.of(), List.of(), null);
   }

   public StartRequest withFlowId(String flowId) {
      return new StartRequest(flowId, documents, auxiliaryInputs, stagePolicy);
   }

   public StartRequest withStagePolicy(StageContext.Policy policy) {
      return new StartRequest(flowId, documents, auxiliaryInputs, policy);
   }

   private static List<Path> copyPaths(List<Path> paths, String name) {
      List<Path> copy = List.copyOf(paths == null ? List.of() : paths);
      for (Path path : copy) {
         Objects.requireNonNull(path, name + " must not contain null paths");
      }
      return copy;
   }
}
