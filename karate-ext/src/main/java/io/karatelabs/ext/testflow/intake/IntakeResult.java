package io.karatelabs.ext.testflow.intake;

import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Outcome of one intake attempt.
 *
 * <p>{@code READY} means the manifests were written. {@code INPUT_REQUIRED} means a document must
 * be selected or made readable; {@code candidateDocuments} lists project Markdown files but no
 * sample is chosen. {@code BLOCKED} means a security or size ceiling stopped the stage before any
 * artifact was written.</p>
 */
public record IntakeResult(
   Status status,
   SourceManifest sourceManifest,
   EvidenceManifest evidenceManifest,
   List<EvidenceReference> unresolvedEvidenceGaps,
   List<String> candidateDocuments,
   List<ValidationIssue> issues,
   List<ArtifactRef> artifacts
) {

   public enum Status {
      READY,
      INPUT_REQUIRED,
      BLOCKED
   }

   public IntakeResult {
      Objects.requireNonNull(status, "status");
      unresolvedEvidenceGaps = List.copyOf(unresolvedEvidenceGaps == null ? List.of() : unresolvedEvidenceGaps);
      candidateDocuments = List.copyOf(candidateDocuments == null ? List.of() : candidateDocuments);
      issues = List.copyOf(issues == null ? List.of() : issues);
      artifacts = List.copyOf(artifacts == null ? List.of() : artifacts);
      if (status == Status.READY && (sourceManifest == null || evidenceManifest == null)) {
         throw new IllegalArgumentException("a READY intake requires source and evidence manifests");
      }
   }

   public Set<String> evidenceGapKinds() {
      Set<String> kinds = new LinkedHashSet<>();
      for (EvidenceReference gap : unresolvedEvidenceGaps) {
         kinds.add(gap.state().wire());
      }
      return kinds;
   }

   public Set<String> inspectedEvidenceIds() {
      return evidenceManifest == null ? Set.of() : evidenceManifest.inspectedEvidenceIds();
   }

   static IntakeResult ready(SourceManifest sourceManifest, EvidenceManifest evidenceManifest,
                             List<ArtifactRef> artifacts) {
      return new IntakeResult(Status.READY, sourceManifest, evidenceManifest,
         evidenceManifest.gaps(), List.of(), List.of(), artifacts);
   }

   static IntakeResult inputRequired(List<String> candidateDocuments, List<ValidationIssue> issues) {
      return new IntakeResult(Status.INPUT_REQUIRED, null, null, List.of(),
         candidateDocuments, issues, List.of());
   }

   static IntakeResult blocked(List<ValidationIssue> issues) {
      return new IntakeResult(Status.BLOCKED, null, null, List.of(), List.of(), issues, List.of());
   }
}
