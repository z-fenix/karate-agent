package io.karatelabs.ext.testflow.core;

import io.karatelabs.ext.common.Sha256;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class FlowStoreTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path root() {
      return temp.getRoot().toPath();
   }

   private FlowStore newStore() {
      Workspace workspace = Workspace.create(root(), FlowFixtures.FLOW_ID);
      FlowStore store = new FlowStore(workspace);
      store.create(TestFlowMode.REQUIREMENT_TO_AUTOMATION);
      return store;
   }

   @Test
   public void createUsesExactSchemaAndInitialVersion() {
      Workspace workspace = Workspace.create(root(), FlowFixtures.FLOW_ID);
      FlowStore store = new FlowStore(workspace);
      TestFlowSnapshot snapshot = store.create(TestFlowMode.REQUIREMENT_TO_AUTOMATION);

      assertEquals("karate-test-flow/v1", snapshot.schema());
      assertEquals(TestFlowSnapshot.SCHEMA, snapshot.schema());
      assertEquals(1L, snapshot.version());
      assertEquals(TestFlowState.NEW, snapshot.state());
      assertEquals(TestFlowMode.REQUIREMENT_TO_AUTOMATION, snapshot.mode());
      assertEquals(FlowFixtures.FLOW_ID, snapshot.flowId());
      assertEquals(Map.of(), snapshot.data());
      assertTrue(Files.isRegularFile(workspace.resolve("flow.json")));
   }

   @Test
   public void createRefusesToOverwriteExistingFlow() {
      FlowStore store = newStore();
      TestFlowSnapshot before = store.load();
      assertThrows(IllegalStateException.class,
         () -> store.create(TestFlowMode.ANALYSIS));
      assertEquals(before, store.load());
   }

   @Test
   public void loadFailsWhenFlowWasNeverCreated() {
      Workspace workspace = Workspace.create(root(), FlowFixtures.FLOW_ID);
      FlowStore store = new FlowStore(workspace);
      assertThrows(IllegalStateException.class, store::load);
   }

   @Test
   public void openFailsForUnknownWorkspace() {
      assertThrows(IllegalStateException.class, () -> Workspace.open(root(), "missing-flow"));
   }

   @Test
   public void persistedStateRoundTripsWithoutConversationHistory() {
      FlowStore store = newStore();
      TestFlowStateMachine machine = new TestFlowStateMachine();
      store.update(current -> machine.transition(current, TestFlowState.INTAKING));
      store.update(current -> current.withData(FlowFixtures.data(
         "sourceManifest", Map.of("digest", "abc", "files", List.of("source/prd.md")),
         "notes", List.of("first", "second")
      )));

      Workspace reopened = Workspace.open(root(), FlowFixtures.FLOW_ID);
      TestFlowSnapshot loaded = new FlowStore(reopened).load();
      assertEquals(TestFlowState.INTAKING, loaded.state());
      assertEquals(3L, loaded.version());
      assertEquals(FlowFixtures.FLOW_ID, loaded.flowId());
      assertEquals("abc", ((Map<?, ?>) loaded.data().get("sourceManifest")).get("digest"));
      assertEquals(List.of("first", "second"), loaded.data().get("notes"));
   }

   @Test
   public void updateIncrementsVersionMonotonically() {
      FlowStore store = newStore();
      TestFlowStateMachine machine = new TestFlowStateMachine();

      TestFlowSnapshot intaking = store.update(current -> machine.transition(current, TestFlowState.INTAKING));
      assertEquals(2L, intaking.version());
      assertEquals(TestFlowState.INTAKING, intaking.state());

      TestFlowSnapshot clarifying = store.update(current -> machine.transition(current, TestFlowState.CLARIFYING));
      assertEquals(3L, clarifying.version());
      assertEquals(TestFlowState.CLARIFYING, store.load().state());
   }

   @Test
   public void rejectsStaleSnapshotVersion() {
      FlowStore store = newStore();
      TestFlowSnapshot stale = store.load();
      store.update(current -> current.withState(TestFlowState.INTAKING));

      IllegalStateException error = assertThrows(IllegalStateException.class,
         () -> store.update(current -> stale.withState(TestFlowState.CLARIFYING)));
      assertTrue(error.getMessage().contains("stale"));
      assertEquals(TestFlowState.INTAKING, store.load().state());
   }

   @Test
   public void rejectsStaleExpectedVersion() {
      FlowStore store = newStore();
      store.update(current -> current.withState(TestFlowState.INTAKING));
      assertThrows(IllegalStateException.class,
         () -> store.update(1L, current -> current.withState(TestFlowState.CLARIFYING)));
      assertEquals(TestFlowState.INTAKING, store.load().state());
   }

   @Test
   public void serializesConcurrentUpdatesAcrossStores() throws Exception {
      FlowStore store = newStore();
      FlowStore other = new FlowStore(Workspace.open(root(), FlowFixtures.FLOW_ID));
      ExecutorService pool = Executors.newFixedThreadPool(2);
      CountDownLatch start = new CountDownLatch(1);
      List<Future<?>> futures = new ArrayList<>();
      for (int i = 0; i < 2; i++) {
         FlowStore target = i == 0 ? store : other;
         futures.add(pool.submit(() -> {
            start.await();
            for (int j = 0; j < 25; j++) {
               target.update(current -> {
                  Map<String, Object> data = new LinkedHashMap<>(current.data());
                  data.put("count", ((Number) data.getOrDefault("count", 0)).intValue() + 1);
                  return current.withData(data);
               });
            }
            return null;
         }));
      }
      start.countDown();
      for (Future<?> future : futures) {
         future.get(30, TimeUnit.SECONDS);
      }
      pool.shutdownNow();

      TestFlowSnapshot loaded = store.load();
      assertEquals(50, ((Number) loaded.data().get("count")).intValue());
      assertEquals(51L, loaded.version());
   }

   @Test
   public void blocksWhileAnotherProcessStyleChannelHoldsTheLock() throws Exception {
      FlowStore store = newStore();
      Path lockFile = store.workspace().resolve(FlowStore.LOCK_FILE);
      ExecutorService pool = Executors.newSingleThreadExecutor();
      try (FileChannel channel = FileChannel.open(lockFile,
         StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
         FileLock external = channel.lock();
         CountDownLatch entered = new CountDownLatch(1);
         Future<?> future = pool.submit(() -> {
            store.withLock(() -> {
               entered.countDown();
               return null;
            });
            return null;
         });
         assertFalse("store must wait for the workspace file lock",
            entered.await(300, TimeUnit.MILLISECONDS));
         external.release();
         assertTrue("store must proceed after the file lock is released",
            entered.await(5, TimeUnit.SECONDS));
         future.get(5, TimeUnit.SECONDS);
      } finally {
         pool.shutdownNow();
      }
   }

   @Test
   public void atomicStateReplacementNeverExposesPartialJson() throws Exception {
      FlowStore store = newStore();
      AtomicReference<Throwable> failure = new AtomicReference<>();
      Thread reader = new Thread(() -> {
         for (int i = 0; i < 500; i++) {
            try {
               store.load();
            } catch (Throwable t) {
               failure.compareAndSet(null, t);
               return;
            }
         }
      });
      reader.start();
      for (int i = 1; i <= 50; i++) {
         int value = i;
         store.update(current -> current.withData(Map.of("sequence", value)));
      }
      reader.join(10_000);
      assertFalse(reader.isAlive());
      assertNull(failure.get());
      assertEquals(50L, ((Number) store.load().data().get("sequence")).longValue());
      try (Stream<Path> files = Files.walk(store.workspace().root())) {
         assertFalse("atomic writes must not leave temp files", files.anyMatch(path -> {
            String name = path.getFileName().toString();
            return name.startsWith(".flow.json") && name.endsWith(".tmp");
         }));
      }
   }

   @Test
   public void pathTraversalAndSymlinkEscapeAreDenied() throws Exception {
      Workspace workspace = Workspace.create(root(), FlowFixtures.FLOW_ID);
      assertThrows(SecurityException.class, () -> workspace.resolve("../outside.txt"));
      assertThrows(SecurityException.class, () -> workspace.resolve("source/../../outside.txt"));

      Path outside = temp.newFolder("outside-root").toPath();
      Files.writeString(outside.resolve("secret.txt"), "secret");
      Files.createSymbolicLink(workspace.resolve("escape"), outside);
      assertThrows(SecurityException.class, () -> workspace.resolve("escape/secret.txt"));

      Path secondRoot = temp.newFolder("second-root").toPath();
      Files.createSymbolicLink(secondRoot.resolve("test-flows"), outside);
      assertThrows(SecurityException.class, () -> Workspace.create(secondRoot, FlowFixtures.FLOW_ID));
   }

   @Test
   public void writeNewNeverOverwritesAndDeduplicatesFileNames() {
      Workspace workspace = Workspace.create(root(), FlowFixtures.FLOW_ID);
      ArtifactRef first = workspace.writeNew("source/question.txt", "one".getBytes());
      ArtifactRef second = workspace.writeNew("source/question.txt", "two".getBytes());
      ArtifactRef third = workspace.writeNew("source/question.txt", "three".getBytes());

      assertEquals("source/question.txt", first.path());
      assertEquals("source/question-1.txt", second.path());
      assertEquals("source/question-2.txt", third.path());
      assertEquals("one", read(workspace, first));
      assertEquals("two", read(workspace, second));
      assertEquals("three", read(workspace, third));
      assertEquals(Sha256.a("one".getBytes()), first.sha256());
      assertEquals(3L, first.size());
      assertNotEquals(first.sha256(), second.sha256());
   }

   @Test
   public void replaceAtomicReplacesContentAndHashesIt() {
      Workspace workspace = Workspace.create(root(), FlowFixtures.FLOW_ID);
      ArtifactRef first = workspace.replaceAtomic("state/sidecar.json", "{\"v\":1}".getBytes());
      ArtifactRef second = workspace.replaceAtomic("state/sidecar.json", "{\"v\":2}".getBytes());

      assertEquals("state/sidecar.json", first.path());
      assertEquals("{\"v\":2}", read(workspace, second));
      assertEquals(Sha256.a("{\"v\":2}".getBytes()), second.sha256());
      assertEquals(7L, second.size());
   }

   @Test
   public void interruptedStageDoesNotAcceptPartialOutput() throws Exception {
      Workspace workspace = Workspace.create(temp.getRoot().toPath(), "flow-1");
      FlowStore store = new FlowStore(workspace);
      store.create(TestFlowMode.REQUIREMENT_TO_AUTOMATION);
      StageManifest manifest = store.journal().begin("INTAKING", Map.of("sourceDigest", "abc"));
      Files.writeString(workspace.resolve("source/clarification.tmp"), "{partial");
      store.journal().interrupt(manifest.id());
      assertEquals("interrupted", store.journal().load(manifest.id()).status());
      assertThrows(IllegalStateException.class, () -> store.journal().complete(manifest.id()));
   }

   @Test
   public void beginRejectsASecondRunningStage() {
      FlowStore store = newStore();
      StageManifest first = store.journal().begin("INTAKING", Map.of("sourceDigest", "abc"));
      assertThrows(IllegalStateException.class,
         () -> store.journal().begin("CLARIFYING", Map.of("requirementsDigest", "def")));
      store.journal().interrupt(first.id());
      StageManifest second = store.journal().begin("CLARIFYING", Map.of("requirementsDigest", "def"));
      assertEquals("running", second.status());
   }

   @Test
   public void recoveryInterruptsRunningStagesIdempotently() throws Exception {
      FlowStore store = newStore();
      StageManifest manifest = store.journal().begin("INTAKING", Map.of("sourceDigest", "abc"));
      TestFlowSnapshot before = store.load();

      TestFlowSnapshot settled = store.recover();
      assertEquals("interrupted", store.journal().load(manifest.id()).status());
      assertEquals(before.state(), settled.state());
      assertEquals(before.version(), settled.version());

      long filesAfterFirst = countFiles(store.workspace().root());
      TestFlowSnapshot settledAgain = store.recover();
      assertEquals(settled, settledAgain);
      assertEquals("interrupted", store.journal().load(manifest.id()).status());
      assertEquals(filesAfterFirst, countFiles(store.workspace().root()));
   }

   @Test
   public void artifactLimitsDefaultsAreExactAndCannotBeRaised() {
      ArtifactLimits limits = ArtifactLimits.defaults();
      assertEquals(1000, limits.maxFiles());
      assertEquals(10L * 1024 * 1024, limits.maxImageBytes());
      assertEquals(40_000_000L, limits.maxImagePixels());
      assertEquals(25L * 1024 * 1024, limits.maxWorkbookBytes());
      assertEquals(100, limits.maxArchiveExpansionRatio());
      assertEquals(50L * 1024 * 1024, limits.maxStageOutputBytes());
      assertEquals(200, limits.maxAttachments());

      assertThrows(IllegalArgumentException.class, () -> new ArtifactLimits(
         1001,
         limits.maxImageBytes(),
         limits.maxImagePixels(),
         limits.maxWorkbookBytes(),
         limits.maxArchiveExpansionRatio(),
         limits.maxStageOutputBytes(),
         limits.maxAttachments()
      ));
   }

   @Test
   public void artifactRefAndValidationIssueValidateTheirInputs() {
      assertThrows(IllegalArgumentException.class, () -> new ArtifactRef("", Sha256.a("x".getBytes()), 1));
      assertThrows(IllegalArgumentException.class, () -> new ArtifactRef("a.txt", "not-a-digest", 1));
      assertThrows(IllegalArgumentException.class, () -> new ArtifactRef("a.txt", Sha256.a("x".getBytes()), -1));

      ValidationIssue issue = ValidationIssue.at("missing-field", "design/x.json", "required field is absent");
      assertEquals("missing-field", issue.code());
      assertEquals("design/x.json", issue.path());
      assertEquals("required field is absent", issue.message());
      assertNull(ValidationIssue.of("bad", "broken").path());
   }

   private String read(Workspace workspace, ArtifactRef ref) {
      try {
         return Files.readString(workspace.resolve(ref.path()));
      } catch (IOException e) {
         throw new AssertionError(e);
      }
   }

   private long countFiles(Path directory) throws IOException {
      try (Stream<Path> stream = Files.walk(directory)) {
         return stream.filter(Files::isRegularFile).count();
      }
   }
}
