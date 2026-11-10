package io.karatelabs.ext.testflow.core;

import io.karatelabs.common.Json;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.UnaryOperator;

/**
 * Durable storage for a single flow. All mutations are serialized through an in-process lock plus
 * an exclusive workspace file lock so two threads or two CLI processes cannot modify the same flow
 * concurrently. Reads see only complete atomic replacements.
 */
public final class FlowStore {

   public static final String FLOW_FILE = "flow.json";
   public static final String LOCK_FILE = "flow.lock";

   private static final ConcurrentMap<Path, ReentrantLock> IN_PROCESS_LOCKS = new ConcurrentHashMap<>();
   private static final long OVERLAPPING_LOCK_RETRY_MILLIS = 10L;

   private final Workspace workspace;
   private final StageJournal journal;

   public FlowStore(Workspace workspace) {
      this.workspace = Objects.requireNonNull(workspace, "workspace");
      this.journal = new StageJournal(this);
   }

   public Workspace workspace() {
      return workspace;
   }

   public StageJournal journal() {
      return journal;
   }

   /**
    * Creates the initial flow state at version 1. Refuses to overwrite existing state.
    */
   public TestFlowSnapshot create(TestFlowMode mode) {
      Objects.requireNonNull(mode, "mode");
      return locked(() -> {
         Path flowFile = workspace.resolve(FLOW_FILE);
         if (Files.exists(flowFile)) {
            throw new IllegalStateException("flow state already exists: " + flowFile);
         }
         TestFlowSnapshot snapshot = TestFlowSnapshot.initial(workspace.flowId(), mode);
         persist(snapshot);
         return snapshot;
      });
   }

   public TestFlowSnapshot load() {
      Path flowFile = workspace.resolve(FLOW_FILE);
      if (!Files.isRegularFile(flowFile)) {
         throw new IllegalStateException("flow state does not exist: " + flowFile);
      }
      String json;
      try {
         json = Files.readString(flowFile, StandardCharsets.UTF_8);
      } catch (IOException e) {
         throw new UncheckedIOException("failed to read flow state: " + flowFile, e);
      }
      try {
         return parse(json);
      } catch (IllegalStateException e) {
         throw e;
      } catch (RuntimeException e) {
         throw new IllegalStateException("corrupt flow state: " + flowFile, e);
      }
   }

   /**
    * Loads, applies the operator and persists a snapshot whose version is exactly one greater than
    * the persisted version. The operator may not advance the version itself or return a snapshot
    * derived from an older version.
    */
   public TestFlowSnapshot update(UnaryOperator<TestFlowSnapshot> operator) {
      Objects.requireNonNull(operator, "operator");
      return locked(() -> {
         TestFlowSnapshot current = load();
         return persistNext(current, operator.apply(current));
      });
   }

   /**
    * Optimistic variant used by callers that already hold an expected version.
    */
   public TestFlowSnapshot update(long expectedVersion, UnaryOperator<TestFlowSnapshot> operator) {
      Objects.requireNonNull(operator, "operator");
      return locked(() -> {
         TestFlowSnapshot current = load();
         if (current.version() != expectedVersion) {
            throw new IllegalStateException("stale flow version: expected " + expectedVersion
               + " but persisted version is " + current.version());
         }
         return persistNext(current, operator.apply(current));
      });
   }

   /**
    * Interrupts any running stage journal entries and returns the unchanged settled flow state.
    * Recovery is idempotent and never advances the flow version.
    */
   public TestFlowSnapshot recover() {
      return locked(() -> {
         journal.recover();
         return load();
      });
   }

   /**
    * Runs an action while holding the in-process and exclusive workspace file locks. Nested calls
    * on the same thread are re-entrant and do not re-acquire the file lock.
    */
   public <T> T withLock(Callable<T> action) throws Exception {
      Objects.requireNonNull(action, "action");
      ReentrantLock lock = lockFor(workspace.root());
      if (lock.isHeldByCurrentThread()) {
         return action.call();
      }
      lock.lock();
      try (FileChannel channel = FileChannel.open(workspace.resolve(LOCK_FILE),
         StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
         FileLock fileLock = acquireFileLock(channel);
         try {
            return action.call();
         } finally {
            fileLock.release();
         }
      } finally {
         lock.unlock();
      }
   }

   private TestFlowSnapshot persistNext(TestFlowSnapshot current, TestFlowSnapshot candidate) {
      if (candidate == null) {
         throw new IllegalStateException("flow update operator returned null");
      }
      if (!current.flowId().equals(candidate.flowId())
         || !current.schema().equals(candidate.schema())
         || current.mode() != candidate.mode()) {
         throw new IllegalStateException("flow update must not change identity fields");
      }
      if (candidate.version() < current.version()) {
         throw new IllegalStateException("stale test-flow snapshot: version " + candidate.version()
            + " is older than persisted version " + current.version());
      }
      if (candidate.version() > current.version()) {
         throw new IllegalStateException("flow update operator must not advance the version");
      }
      TestFlowSnapshot next = candidate.withVersion(current.version() + 1);
      persist(next);
      return next;
   }

   private void persist(TestFlowSnapshot snapshot) {
      String json = Json.of(snapshot.toMap()).toStringPretty() + "\n";
      workspace.replaceAtomic(FLOW_FILE, json.getBytes(StandardCharsets.UTF_8));
   }

   private TestFlowSnapshot parse(String json) {
      Object parsed = Json.parseStrict(json);
      if (!(parsed instanceof Map<?, ?> raw)) {
         throw new IllegalStateException("flow state is not a JSON object");
      }
      Map<String, Object> values = new LinkedHashMap<>();
      raw.forEach((key, value) -> values.put(String.valueOf(key), value));

      String flowId = requiredString(values, "flowId");
      if (!workspace.flowId().equals(flowId)) {
         throw new IllegalStateException("flow state belongs to '" + flowId
            + "', not '" + workspace.flowId() + "'");
      }
      String schema = requiredString(values, "schema");
      if (!TestFlowSnapshot.SCHEMA.equals(schema)) {
         throw new IllegalStateException("unsupported flow schema: " + schema);
      }
      TestFlowMode mode = TestFlowMode.fromWire(requiredString(values, "mode"));
      TestFlowState state = TestFlowState.fromWire(requiredString(values, "state"));
      long version = requiredLong(values, "version");
      Object data = values.getOrDefault("data", Map.of());
      if (!(data instanceof Map<?, ?> dataMap)) {
         throw new IllegalStateException("flow state 'data' must be a JSON object");
      }
      Map<String, Object> dataValues = new LinkedHashMap<>();
      dataMap.forEach((key, value) -> dataValues.put(String.valueOf(key), value));
      return new TestFlowSnapshot(flowId, schema, mode, state, version, dataValues);
   }

   private static String requiredString(Map<String, Object> values, String key) {
      Object value = values.get(key);
      if (!(value instanceof String text) || text.isBlank()) {
         throw new IllegalStateException("flow state is missing required field: " + key);
      }
      return text;
   }

   private static long requiredLong(Map<String, Object> values, String key) {
      Object value = values.get(key);
      if (!(value instanceof Number number)) {
         throw new IllegalStateException("flow state is missing required numeric field: " + key);
      }
      return number.longValue();
   }

   private static FileLock acquireFileLock(FileChannel channel) throws IOException {
      while (true) {
         try {
            return channel.lock();
         } catch (OverlappingFileLockException e) {
            // Another channel in this JVM holds the file lock outside this store's in-process
            // lock. Behave like a separate process and wait for it to be released.
            try {
               Thread.sleep(OVERLAPPING_LOCK_RETRY_MILLIS);
            } catch (InterruptedException interrupted) {
               Thread.currentThread().interrupt();
               throw new IOException("interrupted while waiting for the flow file lock", interrupted);
            }
         }
      }
   }

   private static ReentrantLock lockFor(Path root) {
      Path key = root.toAbsolutePath().normalize();
      return IN_PROCESS_LOCKS.computeIfAbsent(key, ignored -> new ReentrantLock());
   }

   private <T> T locked(ThrowingSupplier<T> action) {
      try {
         return withLock(action::get);
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("flow store operation failed", e);
      }
   }

   @FunctionalInterface
   private interface ThrowingSupplier<T> {
      T get() throws Exception;
   }
}
