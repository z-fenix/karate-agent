package io.karatelabs.ext.testflow.intake;

import io.karatelabs.ext.testflow.core.ArtifactLimits;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/**
 * Explicit intake inputs. Documents must be selected deliberately: an empty document list means
 * the stage waits for a choice and never picks a sample.
 */
public record IntakeRequest(
   List<Path> documents,
   List<Path> auxiliaryInputs,
   ArtifactLimits limits
) {

   public IntakeRequest {
      documents = copyPaths(documents, "documents");
      auxiliaryInputs = copyPaths(auxiliaryInputs, "auxiliaryInputs");
      limits = limits == null ? ArtifactLimits.defaults() : limits;
   }

   public static IntakeRequest withoutDocuments() {
      return new IntakeRequest(List.of(), List.of(), ArtifactLimits.defaults());
   }

   public static IntakeRequest documents(Path... documents) {
      Objects.requireNonNull(documents, "documents");
      return new IntakeRequest(List.of(documents), List.of(), ArtifactLimits.defaults());
   }

   public static IntakeRequest of(List<Path> documents, List<Path> auxiliaryInputs) {
      return new IntakeRequest(documents, auxiliaryInputs, ArtifactLimits.defaults());
   }

   public static IntakeRequest of(List<Path> documents, List<Path> auxiliaryInputs, ArtifactLimits limits) {
      return new IntakeRequest(documents, auxiliaryInputs, limits);
   }

   public IntakeRequest withAuxiliaryInputs(List<Path> auxiliaryInputs) {
      return new IntakeRequest(documents, auxiliaryInputs, limits);
   }

   public IntakeRequest withLimits(ArtifactLimits limits) {
      return new IntakeRequest(documents, auxiliaryInputs, limits);
   }

   private static List<Path> copyPaths(List<Path> paths, String name) {
      List<Path> copy = List.copyOf(paths == null ? List.of() : paths);
      for (Path path : copy) {
         Objects.requireNonNull(path, name + " must not contain null paths");
      }
      return copy;
   }
}
