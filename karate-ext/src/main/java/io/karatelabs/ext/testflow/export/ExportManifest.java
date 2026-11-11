package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;

/** Explicit ownership roots: sources may be project inputs or immutable workspace receipts. */
public record ExportManifest(Path artifactRoot, Path evidenceRoot, Path linkBase,
   List<SourceSnapshot> sources, List<ArtifactRef> artifacts, List<ArtifactRef> evidenceLinks,
   List<String> requiredAttachments, ArtifactLimits limits, List<ArchiveAttachment> archiveAttachments) {
   public ExportManifest(Path artifactRoot, Path evidenceRoot, Path linkBase,
      List<SourceSnapshot> sources, List<ArtifactRef> artifacts, List<ArtifactRef> evidenceLinks,
      List<String> requiredAttachments, ArtifactLimits limits) {
      this(artifactRoot, evidenceRoot, linkBase, sources, artifacts, evidenceLinks,
         requiredAttachments, limits, List.of());
   }
   public ExportManifest {
      artifactRoot = Objects.requireNonNull(artifactRoot).toAbsolutePath().normalize();
      evidenceRoot = Objects.requireNonNull(evidenceRoot).toAbsolutePath().normalize();
      linkBase = Objects.requireNonNull(linkBase).toAbsolutePath().normalize();
      sources = List.copyOf(sources); artifacts = List.copyOf(artifacts);
      evidenceLinks = List.copyOf(evidenceLinks); requiredAttachments = List.copyOf(requiredAttachments);
      archiveAttachments = List.copyOf(archiveAttachments);
      Objects.requireNonNull(limits);
   }
   public record ArchiveAttachment(String archive, String entry, SourceSnapshot source) { }
   public record SourceSnapshot(Path root, ArtifactRef artifact) {
      public SourceSnapshot { root = root.toAbsolutePath().normalize(); Objects.requireNonNull(artifact); }
   }
}
