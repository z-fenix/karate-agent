package io.karatelabs.ext.testflow.automation;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.intake.SourceManifest;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Explicit indexed project input, never an executable instruction or a provider fact. */
public record IndexedAsset(String path, String sha256, byte[] bytes) {
   public IndexedAsset { bytes = bytes.clone(); }
   @Override public byte[] bytes() { return bytes.clone(); }
   public String text() { return new String(bytes, StandardCharsets.UTF_8); }

   public static IndexedAsset read(Workspace workspace, String relative) {
      try {
         Path path = Path.of(relative);
         if (path.isAbsolute() || relative.contains("\\") || path.normalize().startsWith("..")
            || !path.normalize().toString().equals(relative)) throw new SecurityException("asset path is not confined");
         Path current = workspace.projectRoot();
         for (Path part : path) {
            current = current.resolve(part);
            if (Files.isSymbolicLink(current)) throw new SecurityException("symlink asset path is not permitted");
         }
         if (!Files.isRegularFile(current, LinkOption.NOFOLLOW_LINKS)) throw new SecurityException("asset is not a regular indexed input");
         Map<String, Object> manifest = ApprovedAuthoring.map(Json.parseStrict(new String(
            ApprovedAuthoring.read(workspace, "source/source-manifest.json"), StandardCharsets.UTF_8)));
         if (!SourceManifest.SCHEMA.equals(manifest.get("schema")) || !workspace.flowId().equals(manifest.get("flowId")))
            throw new SecurityException("source manifest identity is invalid");
         List<Map<String, Object>> matches = new ArrayList<>();
         for (String key : List.of("documents", "auxiliaryInputs")) {
            if (!(manifest.get(key) instanceof List<?> list)) throw new SecurityException("source manifest inventory missing");
            for (Object item : list) {
               Map<String, Object> entry = ApprovedAuthoring.map(item);
               if (relative.equals(entry.get("path"))) matches.add(entry);
            }
         }
         if (matches.size() != 1) throw new SecurityException("asset must be explicitly indexed exactly once");
         byte[] bytes;
         try (var stream = Files.newInputStream(current)) {
            bytes = stream.readNBytes(1_048_577);
         }
         if (bytes.length > 1_048_576) throw new SecurityException("asset exceeds byte limit");
         Map<String, Object> expected = matches.get(0);
         String digest = Sha256.a(bytes);
         if (!digest.equals(expected.get("sha256")) || !(expected.get("size") instanceof Number size)
            || bytes.length != size.longValue()) throw new SecurityException("indexed asset digest/size changed");
         String text = new String(bytes, StandardCharsets.UTF_8);
         if (ChannelContext.containsRawSecret(text)) throw new SecurityException("raw secret in asset; use a secret reference");
         return new IndexedAsset(relative, digest, bytes);
      } catch (IOException | IllegalArgumentException e) {
         throw new SecurityException("asset cannot be read within the project boundary", e);
      }
   }
}
