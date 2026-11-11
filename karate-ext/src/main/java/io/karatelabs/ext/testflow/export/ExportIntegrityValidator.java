package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.*;
import java.nio.file.Path;
import java.util.*;

/** Shared deterministic source, artifact, required-attachment and evidence-byte validation. */
public final class ExportIntegrityValidator {
   public List<ValidationIssue> validate(ExportManifest manifest) {
      List<ValidationIssue> issues = new ArrayList<>();
      ArtifactLimits limits = manifest.limits();
      if (manifest.artifacts().size() > limits.maxFiles() || manifest.sources().size() > limits.maxFiles()
         || manifest.evidenceLinks().size() > limits.maxAttachments()
         || manifest.requiredAttachments().size() > limits.maxAttachments()
         || manifest.archiveAttachments().size() > limits.maxAttachments())
         return List.of(ValidationIssue.of("export.count.limit", "export exceeds configured file or attachment count"));
      long total = 0;
      for (ArtifactRef artifact : manifest.artifacts()) {
         if (artifact.size() > limits.maxStageOutputBytes() - total)
            return List.of(ValidationIssue.of("export.bytes.limit", "export set exceeds stage byte limit"));
         total += artifact.size();
      }
      Set<String> names = new HashSet<>();
      Map<String,Path> validatedPaths = new HashMap<>();
      for (ArtifactRef artifact : manifest.artifacts()) {
         if (!names.add(artifact.path())) issues.add(ValidationIssue.of("export.duplicate", "export contains a duplicate path"));
         Path path = verify(manifest.artifactRoot(), artifact, limits, "artifact", issues);
         if (path == null) continue;
         validatedPaths.put(artifact.path(),path);
         if (artifact.path().endsWith(".zip") || artifact.path().endsWith(".xmind") || artifact.path().endsWith(".xlsx")) {
            try {
               if (artifact.path().endsWith(".xlsx")) XlsxSupport.readValidated(path, limits);
               else new SecureArchiveReader().read(path, limits);
            } catch (RuntimeException e) { issues.add(ValidationIssue.of("export.archive.invalid", "export contains an invalid archive")); }
         }
      }
      for (var source : manifest.sources()) verify(source.root(), source.artifact(), limits, "source", issues);
      for (String required : manifest.requiredAttachments())
         if (!names.contains(required)) issues.add(ValidationIssue.of("export.attachment.missing", "required export attachment is absent"));
      Map<String,ArchiveContents> archives = new HashMap<>();
      for (var attachment : manifest.archiveAttachments()) {
         try {
            if (!validatedPaths.containsKey(attachment.archive())) throw new IllegalArgumentException();
            ArchiveContents archive = archives.computeIfAbsent(attachment.archive(), name -> new SecureArchiveReader()
               .read(validatedPaths.get(name), limits));
            byte[] bytes = archive.entry(attachment.entry());
            ArtifactRef expected = attachment.source().artifact();
            if (bytes == null || bytes.length != expected.size() || !Sha256.a(bytes).equals(expected.sha256()))
               throw new IllegalArgumentException();
            verify(attachment.source().root(), expected, limits, "source", issues);
         } catch (RuntimeException e) {
            issues.add(ValidationIssue.of("export.attachment.bytes", "required archive attachment is missing or changed"));
         }
      }
      EvidenceLinkValidator links = new EvidenceLinkValidator();
      for (ArtifactRef link : manifest.evidenceLinks()) issues.addAll(links.validate(link, manifest));
      return List.copyOf(issues);
   }
   private static Path verify(Path root, ArtifactRef ref, ArtifactLimits limits, String role, List<ValidationIssue> issues) {
      try {
         Path relative = Path.of(ref.path());
         if (relative.isAbsolute() || ref.path().isBlank() || ref.path().contains("\\") || ref.path().contains(":")) throw new IllegalArgumentException();
         if (!relative.normalize().toString().replace('\\', '/').equals(ref.path())) throw new IllegalArgumentException();
         Path path = ArtifactIO.confined(root,relative);
         byte[] bytes = ArtifactIO.read(root, path, limits.maxStageOutputBytes());
         if (bytes.length != ref.size() || !Sha256.a(bytes).equals(ref.sha256()))
            issues.add(ValidationIssue.of("export." + role + ".digest", role + " bytes differ from their snapshot"));
         return path;
      } catch (RuntimeException e) {
         issues.add(ValidationIssue.of("export." + role + ".path", role + " is missing, unconfined or unsafe"));
         return null;
      }
   }
   public static void requireValid(ExportManifest manifest) {
      List<ValidationIssue> issues = new ExportIntegrityValidator().validate(manifest);
      if (!issues.isEmpty()) throw new IllegalStateException("export integrity validation failed: " + issues.get(0).code());
   }
}
