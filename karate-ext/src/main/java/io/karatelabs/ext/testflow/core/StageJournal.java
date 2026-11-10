package io.karatelabs.ext.testflow.core;

import io.karatelabs.common.Json;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Durable stage journal. Every mutating stage begins by writing its input manifest; completion
 * replaces it atomically. After a crash, {@link #recover()} marks any still-running manifest as
 * interrupted and is idempotent on later calls.
 */
public final class StageJournal {

   private static final Pattern STAGE = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{0,127}");
   private static final Pattern MANIFEST_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,255}");
   private static final String JOURNAL_DIR = "journal";

   private final FlowStore store;

   public StageJournal(FlowStore store) {
      this.store = Objects.requireNonNull(store, "store");
   }

   public Path directory() {
      return store.workspace().resolve(JOURNAL_DIR);
   }

   public StageManifest begin(String stage, Map<String, Object> inputs) {
      Objects.requireNonNull(inputs, "inputs");
      if (stage == null || !STAGE.matcher(stage).matches()) {
         throw new IllegalArgumentException("invalid stage name: " + stage);
      }
      return locked(() -> {
         for (StageManifest existing : loadAll()) {
            if (existing.isRunning()) {
               throw new IllegalStateException(
                  "another stage is already running: " + existing.id() + " (" + existing.stage() + ")");
            }
         }
         String id = stage.toLowerCase(Locale.ROOT) + "-" + UUID.randomUUID();
         StageManifest manifest = new StageManifest(
            id,
            stage,
            StageManifest.RUNNING,
            inputs,
            Map.of(),
            Instant.now().toString(),
            null,
            null
         );
         persist(manifest);
         return manifest;
      });
   }

   public StageManifest complete(String id) {
      return complete(id, Map.of());
   }

   public StageManifest complete(String id, Map<String, Object> outputs) {
      Objects.requireNonNull(outputs, "outputs");
      requireValidId(id);
      return locked(() -> {
         StageManifest existing = load(id);
         if (StageManifest.COMPLETED.equals(existing.status())) {
            return existing;
         }
         if (StageManifest.INTERRUPTED.equals(existing.status())) {
            throw new IllegalStateException("cannot complete an interrupted stage: " + id);
         }
         StageManifest completed = new StageManifest(
            existing.id(),
            existing.stage(),
            StageManifest.COMPLETED,
            existing.inputs(),
            outputs,
            existing.startedAt(),
            Instant.now().toString(),
            null
         );
         persist(completed);
         return completed;
      });
   }

   public StageManifest interrupt(String id) {
      requireValidId(id);
      return locked(() -> {
         StageManifest existing = load(id);
         if (StageManifest.INTERRUPTED.equals(existing.status())) {
            return existing;
         }
         if (StageManifest.COMPLETED.equals(existing.status())) {
            throw new IllegalStateException("cannot interrupt a completed stage: " + id);
         }
         StageManifest interrupted = existing.withStatus(
            StageManifest.INTERRUPTED,
            Instant.now().toString(),
            "stage interrupted before completion"
         );
         persist(interrupted);
         return interrupted;
      });
   }

   /**
    * Marks every running manifest as interrupted. The operation is idempotent: repeated calls
    * leave already-settled manifests untouched and return an empty list.
    */
   public List<StageManifest> recover() {
      return locked(() -> {
         List<StageManifest> interrupted = new ArrayList<>();
         for (StageManifest manifest : loadAll()) {
            if (manifest.isRunning()) {
               StageManifest settled = manifest.withStatus(
                  StageManifest.INTERRUPTED,
                  Instant.now().toString(),
                  "stage interrupted by recovery"
               );
               persist(settled);
               interrupted.add(settled);
            }
         }
         return List.copyOf(interrupted);
      });
   }

   public StageManifest load(String id) {
      requireValidId(id);
      Path path = manifestPath(id);
      if (!Files.isRegularFile(path)) {
         throw new IllegalStateException("stage manifest does not exist: " + id);
      }
      String json;
      try {
         json = Files.readString(path, StandardCharsets.UTF_8);
      } catch (IOException e) {
         throw new UncheckedIOException("failed to read stage manifest: " + path, e);
      }
      Object parsed = Json.parseStrict(json);
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException("stage manifest is not a JSON object: " + path);
      }
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, value) -> values.put(String.valueOf(key), value));
      return StageManifest.fromMap(values);
   }

   private void persist(StageManifest manifest) {
      String json = Json.of(manifest.toMap()).toStringPretty() + "\n";
      store.workspace().replaceAtomic(JOURNAL_DIR + "/" + manifest.id() + ".json",
         json.getBytes(StandardCharsets.UTF_8));
   }

   private List<StageManifest> loadAll() {
      Path directory = directory();
      if (!Files.isDirectory(directory)) {
         return List.of();
      }
      List<String> ids;
      try (Stream<Path> stream = Files.list(directory)) {
         ids = stream
            .filter(Files::isRegularFile)
            .map(path -> path.getFileName().toString())
            .filter(name -> name.endsWith(".json"))
            .map(name -> name.substring(0, name.length() - ".json".length()))
            .sorted()
            .toList();
      } catch (IOException e) {
         throw new UncheckedIOException("failed to list stage journal: " + directory, e);
      }
      List<StageManifest> manifests = new ArrayList<>(ids.size());
      for (String id : ids) {
         manifests.add(load(id));
      }
      return manifests;
   }

   private Path manifestPath(String id) {
      return store.workspace().resolve(JOURNAL_DIR + "/" + id + ".json");
   }

   private static void requireValidId(String id) {
      if (id == null || !MANIFEST_ID.matcher(id).matches()) {
         throw new IllegalArgumentException("invalid stage manifest id: " + id);
      }
   }

   private <T> T locked(ThrowingSupplier<T> action) {
      try {
         return store.withLock(action::get);
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("stage journal operation failed", e);
      }
   }

   @FunctionalInterface
   private interface ThrowingSupplier<T> {
      T get() throws Exception;
   }
}
