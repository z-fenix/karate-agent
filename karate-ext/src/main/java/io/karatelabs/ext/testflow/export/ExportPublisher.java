package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Private staging plus rollback of only owned paths; no success pointer is written by this class. */
public final class ExportPublisher {
   private static final String DIRECTORY_RECEIPT = ".testflow-native-publication";
   private static final String DIRECTORY_FORMAT = "testflow-native-publication-v1 ";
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
      return publish(root, planned, sources, links, evidenceRoot, linkBase, required, limits, commitOwner, null);
   }

   /** Publishes a complete service-owned directory, retiring files absent from the new set. */
   public static List<ArtifactRef> publishReplacingDirectory(Path root, Map<String, byte[]> planned,
      List<ExportManifest.SourceSnapshot> sources, List<ArtifactRef> links, Path evidenceRoot,
      Path linkBase, List<String> required, ArtifactLimits limits, String directory) {
      return publish(root, planned, sources, links, evidenceRoot, linkBase, required, limits, () -> { },
         Objects.requireNonNull(directory, "directory"));
   }

   private static List<ArtifactRef> publish(Path root, Map<String, byte[]> planned,
      List<ExportManifest.SourceSnapshot> sources, List<ArtifactRef> links, Path evidenceRoot,
      Path linkBase, List<String> required, ArtifactLimits limits, Runnable commitOwner, String directory) {
      Objects.requireNonNull(commitOwner, "commitOwner");
      Path base = root.toAbsolutePath().normalize();
      Path replaced = directory == null ? null : ArtifactIO.confined(base, Path.of(directory));
      if (replaced != null) {
         if (base.equals(replaced) || !base.relativize(replaced).toString().replace('\\', '/').equals(directory))
            throw new IllegalArgumentException("owned directory must be normalized and relative");
         for (var source : sources) {
            if (source.root().resolve(source.artifact().path()).toAbsolutePath().normalize().startsWith(replaced))
               throw new IllegalArgumentException("export cannot replace a directory containing an input snapshot");
         }
         planned = withDirectoryReceipt(planned, directory);
      }
      if (planned.isEmpty() || planned.size() > limits.maxFiles()) throw new IllegalArgumentException("export file count limit");
      long total = 0;
      for (var entry : planned.entrySet()) {
         Path target = ArtifactIO.confined(base, Path.of(entry.getKey()));
         if (!base.relativize(target).toString().replace('\\','/').equals(entry.getKey()))
            throw new IllegalArgumentException("export path must be normalized and relative");
         if (target.equals(replaced)) throw new IllegalArgumentException("owned directory is not an export file");
         for (var source : sources) if (source.root().resolve(source.artifact().path()).normalize().equals(target))
            throw new IllegalArgumentException("export cannot overwrite an input snapshot");
         total += entry.getValue().length;
         if (total > limits.maxStageOutputBytes()) throw new IllegalArgumentException("export set byte limit");
      }
      Path stage = null;
      DirectoryReplacement replacement = null;
      boolean keepStage = false;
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
            if (replaced != null && target.startsWith(replaced)) continue;
            if (Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS)) {
               byte[] bytes = ArtifactIO.read(base, target, limits.maxStageOutputBytes() - backupBytes);
               backupBytes += bytes.length;
               if (backupBytes > limits.maxStageOutputBytes()) throw new IllegalArgumentException("export backup byte limit");
               backups.put(name, bytes);
            }
         }
         if (replaced != null) {
            replacement = new DirectoryReplacement(replaced, stage.resolve(directory),
               Files.createTempDirectory(stage, ".retired-directory-").resolve("previous"), directory);
            replacement.install();
         }
         for (String name : planned.keySet()) {
            Path target = ArtifactIO.confined(base, Path.of(name));
            if (replaced != null && target.startsWith(replaced)) continue;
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
         if (replacement != null) {
            try { replacement.rollback(); }
            catch (IOException | RuntimeException rollback) {
               keepStage = true;
               failure.addSuppressed(rollback);
            }
         }
         if (failure instanceof IOException io) throw new UncheckedIOException("export publication failed", io);
         if (failure instanceof Error error) throw error;
         throw (RuntimeException) failure;
      } finally { if (!keepStage) cleanup(stage); }
   }

   private static Map<String, byte[]> withDirectoryReceipt(Map<String, byte[]> planned, String directory) {
      String prefix = directory + "/";
      String marker = prefix + DIRECTORY_RECEIPT;
      if (planned.containsKey(marker)) throw new IllegalArgumentException("reserved native publication receipt");
      StringBuilder receipt = new StringBuilder(DIRECTORY_FORMAT).append(directory).append('\n');
      boolean hasFiles = false;
      for (var entry : planned.entrySet()) {
         if (entry.getKey().startsWith(prefix)) {
            String relative = entry.getKey().substring(prefix.length());
            if (!relative.matches("[a-zA-Z0-9._/-]+"))
               throw new IllegalArgumentException("invalid native publication filename");
            receipt.append(Sha256.a(entry.getValue())).append(' ').append(relative).append('\n');
            hasFiles = true;
         }
      }
      if (!hasFiles) return planned;
      var withReceipt = new LinkedHashMap<>(planned);
      withReceipt.put(marker, receipt.toString().getBytes(StandardCharsets.UTF_8));
      return withReceipt;
   }

   private static void requireOwnedDirectory(Path directory, String relative, ArtifactLimits limits) throws IOException {
      Path marker = directory.resolve(DIRECTORY_RECEIPT);
      if (!Files.isRegularFile(marker, LinkOption.NOFOLLOW_LINKS))
         throw new IllegalArgumentException("existing native export directory has no ownership receipt");
      byte[] receipt = ArtifactIO.readChecked(directory, marker, limits.maxStageOutputBytes());
      List<String> lines = new String(receipt, StandardCharsets.UTF_8).lines().toList();
      if (lines.size() < 2 || lines.size() > limits.maxFiles() || !lines.getFirst().equals(DIRECTORY_FORMAT + relative))
         throw new IllegalArgumentException("invalid native publication receipt");
      Map<Path, String> expected = new LinkedHashMap<>();
      Set<Path> directories = new HashSet<>(Set.of(directory));
      for (String line : lines.subList(1, lines.size())) {
         if (!line.matches("[0-9a-f]{64} [a-zA-Z0-9._/-]+"))
            throw new IllegalArgumentException("invalid native publication receipt entry");
         String name = line.substring(65);
         Path path = ArtifactIO.confined(directory, Path.of(name));
         if (path.equals(marker) || !directory.relativize(path).toString().replace('\\', '/').equals(name)
            || expected.putIfAbsent(path, line.substring(0, 64)) != null) {
            throw new IllegalArgumentException("duplicate or invalid native publication receipt entry");
         }
         for (Path parent = path.getParent(); !parent.equals(directory); parent = parent.getParent())
            directories.add(parent);
      }
      long remaining = limits.maxStageOutputBytes() - receipt.length;
      try (var paths = Files.walk(directory)) {
         var iterator = paths.iterator();
         while (iterator.hasNext()) {
            Path path = iterator.next();
            if (path.equals(marker)) continue;
            if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) && directories.remove(path)) continue;
            String digest = expected.remove(path);
            if (digest == null || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS))
               throw new IllegalArgumentException("native export directory contains an unowned path");
            byte[] bytes = ArtifactIO.readChecked(directory, path, remaining);
            if (!Sha256.a(bytes).equals(digest)) throw new IllegalArgumentException("owned native export bytes changed");
            remaining -= bytes.length;
         }
      }
      if (!expected.isEmpty() || !directories.isEmpty())
         throw new IllegalArgumentException("owned native export path is missing");
   }

   private static final class DirectoryReplacement {
      private final Path target;
      private final Path staged;
      private final Path backup;
      private final String relative;
      private boolean retired;
      private boolean published;

      private DirectoryReplacement(Path target, Path staged, Path backup, String relative) {
         this.target = target;
         this.staged = staged;
         this.backup = backup;
         this.relative = relative;
      }

      private void install() throws IOException {
         if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS))
               throw new IllegalArgumentException("owned export directory is not a directory");
            requireOwnedDirectory(target, relative, ArtifactLimits.defaults());
            Files.move(target, backup, StandardCopyOption.ATOMIC_MOVE);
            retired = true;
         }
         if (Files.exists(staged, LinkOption.NOFOLLOW_LINKS)) {
            Files.createDirectories(target.getParent());
            Files.move(staged, target, StandardCopyOption.ATOMIC_MOVE);
            published = true;
         }
      }

      private void rollback() throws IOException {
         if (published) Files.move(target, staged, StandardCopyOption.ATOMIC_MOVE);
         if (retired) Files.move(backup, target, StandardCopyOption.ATOMIC_MOVE);
      }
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
