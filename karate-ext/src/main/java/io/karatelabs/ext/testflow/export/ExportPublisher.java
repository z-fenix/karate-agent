package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.*;
import java.util.*;

/** Private staging plus rollback of only owned paths; no success pointer is written by this class. */
public final class ExportPublisher {
   private ExportPublisher() { }

   public static List<ArtifactRef> publish(Path root, Map<String, byte[]> planned,
      List<ExportManifest.SourceSnapshot> sources, List<ArtifactRef> links, Path evidenceRoot,
      Path linkBase, List<String> required, ArtifactLimits limits) {
      return publish(root, planned, sources, links, evidenceRoot, linkBase, required, limits, () -> { });
   }

   /** Runs the owning service's atomic success-pointer commit inside the rollback boundary.
    * The action must be its last potentially failing operation and must be atomic itself. */
   public static List<ArtifactRef> publish(Path root, Map<String, byte[]> planned,
      List<ExportManifest.SourceSnapshot> sources, List<ArtifactRef> links, Path evidenceRoot,
      Path linkBase, List<String> required, ArtifactLimits limits, Runnable commitOwner) {
      Objects.requireNonNull(commitOwner, "commitOwner");
      Path base = root.toAbsolutePath().normalize();
      if (planned.isEmpty() || planned.size() > limits.maxFiles()) throw new IllegalArgumentException("export file count limit");
      long total = 0;
      for (var entry : planned.entrySet()) {
         Path target = ArtifactIO.confined(base, Path.of(entry.getKey()));
         if (!base.relativize(target).toString().replace('\\','/').equals(entry.getKey()))
            throw new IllegalArgumentException("export path must be normalized and relative");
         for (var source : sources) if (source.root().resolve(source.artifact().path()).normalize().equals(target))
            throw new IllegalArgumentException("export cannot overwrite an input snapshot");
         total += entry.getValue().length;
         if (total > limits.maxStageOutputBytes()) throw new IllegalArgumentException("export set byte limit");
      }
      Path stage = null;
      Map<String, byte[]> backups = new LinkedHashMap<>();
      List<String> touched = new ArrayList<>();
      List<ArtifactRef> refs = new ArrayList<>();
      try {
         Files.createDirectories(base);
         stage = Files.createTempDirectory(base, ".export-");
         for (var entry : planned.entrySet()) {
            Path file = stage.resolve(entry.getKey());
            Files.createDirectories(file.getParent()); Files.write(file, entry.getValue());
            refs.add(new ArtifactRef(entry.getKey(), Sha256.a(entry.getValue()), entry.getValue().length));
         }
         ExportManifest staged = new ExportManifest(stage, evidenceRoot, linkBase, sources, refs, links, required, limits);
         ExportIntegrityValidator.requireValid(staged);
         // Inspect and bound all regular backups before touching any final path. Nonregular targets
         // are left in place: their publication fails and earlier owned writes are rolled back.
         long backupBytes = 0;
         for (String name : planned.keySet()) {
            Path target = ArtifactIO.confined(base, Path.of(name));
            if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
               byte[] bytes = ArtifactIO.read(base, target, limits.maxStageOutputBytes());
               backupBytes += bytes.length;
               if (backupBytes > limits.maxStageOutputBytes()) throw new IllegalArgumentException("export backup byte limit");
               backups.put(name, bytes);
            }
         }
         for (String name : planned.keySet()) {
            Path target = ArtifactIO.confined(base, Path.of(name));
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS) && !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS))
               throw new IllegalArgumentException("export target is not a regular file");
            Files.createDirectories(target.getParent());
            touched.add(name);
            io.karatelabs.ext.common.AtomicFileWriter.a(target, planned.get(name));
         }
         ExportIntegrityValidator.requireValid(new ExportManifest(base, evidenceRoot, linkBase, sources, refs, links, required, limits));
         List<ArtifactRef> result = List.copyOf(refs);
         commitOwner.run();
         return result;
      } catch (IOException | RuntimeException | Error failure) {
         for (String name : touched.reversed()) {
            try {
               Path target = ArtifactIO.confined(base, Path.of(name));
               if (backups.containsKey(name)) io.karatelabs.ext.common.AtomicFileWriter.a(target, backups.get(name));
               else Files.deleteIfExists(target);
            } catch (IOException | RuntimeException rollback) { failure.addSuppressed(rollback); }
         }
         if (failure instanceof IOException io) throw new UncheckedIOException("export publication failed", io);
         if (failure instanceof Error error) throw error;
         throw (RuntimeException) failure;
      } finally { cleanup(stage); }
   }
   private static void cleanup(Path stage) {
      if (stage == null) return;
      try (var paths = Files.walk(stage)) {
         for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
      } catch (IOException ignored) { /* Private staging only; never a published success. */ }
   }
   public static ExportManifest.SourceSnapshot snapshot(Path root, String relative, ArtifactLimits limits) {
      byte[] bytes = ArtifactIO.read(root, Path.of(relative), limits.maxStageOutputBytes());
      return new ExportManifest.SourceSnapshot(root, new ArtifactRef(relative, Sha256.a(bytes), bytes.length));
   }
}
