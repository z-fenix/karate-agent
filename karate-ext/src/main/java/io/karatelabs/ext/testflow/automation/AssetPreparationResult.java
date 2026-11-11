package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.core.ArtifactRef;
import java.util.List;

/** Preparation is never business approval, execution evidence, or real-provider conformance. */
public record AssetPreparationResult(List<DerivedRequirement> derivedRequirements,
                                     List<ArtifactRef> artifacts,
                                     List<AuthoringResult> authoringResults,
                                     List<String> evidenceQualifiers,
                                     List<ArtifactRef> pairedGovernanceEvidence,
                                     List<String> limitations) {
   public AssetPreparationResult {
      derivedRequirements = List.copyOf(derivedRequirements);
      artifacts = List.copyOf(artifacts);
      authoringResults = List.copyOf(authoringResults);
      evidenceQualifiers = List.copyOf(evidenceQualifiers);
      pairedGovernanceEvidence = List.copyOf(pairedGovernanceEvidence);
      limitations = List.copyOf(limitations);
   }
   public boolean businessApproved() { return false; }
   public String twinEvidenceQualifier() { return evidenceQualifiers.contains("modelOnly") ? "modelOnly" : ""; }
   public record DerivedRequirement(String description, String sourceRef, String sourceDigest) {
      public String status() { return "draft"; }
   }
}
