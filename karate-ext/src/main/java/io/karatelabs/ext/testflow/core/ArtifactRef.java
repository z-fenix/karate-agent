package io.karatelabs.ext.testflow.core;

import java.util.Objects;

/**
 * Reference to a written workspace artifact. The digest is always the SHA-256 of the
 * canonical content bytes, never a timestamp or file name.
 */
public record ArtifactRef(String path, String sha256, long size) {

   public ArtifactRef {
      Objects.requireNonNull(path, "path");
      Objects.requireNonNull(sha256, "sha256");
      if (path.isBlank()) {
         throw new IllegalArgumentException("artifact path must not be blank");
      }
      if (!sha256.matches("[0-9a-f]{64}")) {
         throw new IllegalArgumentException("artifact sha256 must be 64 lowercase hexadecimal characters");
      }
      if (size < 0) {
         throw new IllegalArgumentException("artifact size must not be negative");
      }
   }
}
