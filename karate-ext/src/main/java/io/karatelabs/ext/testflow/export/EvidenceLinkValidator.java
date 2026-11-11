package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.*;
import java.nio.file.Path;
import java.util.*;

/** Verifies actual bytes behind a report-relative evidence link, not a caller's safe=true flag. */
public final class EvidenceLinkValidator {
   public List<ValidationIssue> validate(ArtifactRef reference, ExportManifest manifest) {
      try {
         String value = reference.path();
         if (value.isBlank() || value.contains("\\") || value.contains("%") || value.contains(":")
            || value.chars().anyMatch(Character::isISOControl) || Path.of(value).isAbsolute())
            throw new IllegalArgumentException("evidence link must be local and relative");
         Path target = manifest.linkBase().resolve(value).normalize();
         byte[] bytes = ArtifactIO.read(manifest.evidenceRoot(), target, manifest.limits().maxStageOutputBytes());
         if (bytes.length != reference.size() || !Sha256.a(bytes).equals(reference.sha256()))
            return List.of(ValidationIssue.of("export.evidence.digest", "evidence bytes differ from their receipt"));
         return List.of();
      } catch (RuntimeException e) {
         return List.of(ValidationIssue.of("export.evidence.path", "evidence link is missing, unconfined or unsafe"));
      }
   }
}
