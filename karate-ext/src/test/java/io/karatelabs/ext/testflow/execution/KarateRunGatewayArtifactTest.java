package io.karatelabs.ext.testflow.execution;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.Assert.*;

/** Synthetic filesystem tests only: never invokes suite, transport, a server or a native binary. */
public class KarateRunGatewayArtifactTest {

   private static final String RUN_ID = "closure-run";
   private static final String PREFIX = "runs/" + RUN_ID + "/";
   private static final List<String> LEGACY = List.of("meta.json", "karate-json/karate-events.jsonl",
      "testflow-run-evidence.json", "testflow-native-protocol.json", "testflow-native-transport.json",
      "testflow-source.feature", "karate-summary.html", "karate-summary.json", "karate-results.json",
      "karate-timeline.html", "karate-logs.html");

   @Rule public TemporaryFolder temporary = new TemporaryFolder();
   private Path project;
   private Path run;
   private KarateRunGateway gateway;

   @Before
   public void setUp() throws Exception {
      project = temporary.newFolder("project").toPath();
      run = Files.createDirectories(project.resolve(PREFIX));
      gateway = new KarateRunGateway(project);
   }

   @Test
   public void closureIsCompleteSortedAndPreservesLegacyOrder() throws Exception {
      for (String name : LEGACY) write(name, name);
      // Deliberately create in reverse order, including multiple levels of resources.
      for (String name : List.of("res/z.js", "res/fonts/z.woff", "res/fonts/a.woff",
         "index.html", "feature-html/z.html", "feature-html/a.html")) write(name, name);
      write("feature-html/ignored.txt", "not a feature report");
      write("unrelated.html", "outside the native closure");
      write("karate-json/ignored.json", "outside the native closure");
      List<String> expected = new ArrayList<>(LEGACY);
      expected.addAll(List.of("feature-html/a.html", "feature-html/z.html", "index.html",
         "res/fonts/a.woff", "res/fonts/z.woff", "res/z.js"));
      List<ArtifactRef> first = inventory(RUN_ID);
      assertEquals(expected.stream().map(name -> PREFIX + name).toList(), paths(first));
      assertEquals(first, inventory(RUN_ID));
      assertEquals(first.size(), first.stream().map(ArtifactRef::path).distinct().count());
      for (ArtifactRef ref : first) {
         byte[] bytes = Files.readAllBytes(project.resolve(ref.path()));
         assertEquals(bytes.length, ref.size());
         assertEquals(Sha256.a(bytes), ref.sha256());
      }
   }

   @Test
   public void runnerRejectsUnavailableEvidenceFilesystemBeforeDispatch() throws Exception {
      Path isolated = temporary.newFolder("invalid-runs-root").toPath();
      Files.writeString(isolated.resolve("attachment.feature"), """
         Feature: Owned report fixture
         Scenario: A local test
         * match 1 == 1
         """);
      Files.writeString(isolated.resolve("runs"), "not a directory");
      var request = SuiteRequest.builder().paths("attachment.feature").origin("authoring").mode("authoring").build();
      var rejected = assertThrows(IllegalStateException.class, () -> new KarateRunGateway(isolated).suite(request));
      assertTrue(rejected.getMessage().contains("filesystem check failed before execution"));
      assertEquals("not a directory", Files.readString(isolated.resolve("runs")));
   }

   @Test
   public void missingNativeDirectoriesAreToleratedWithoutFabricatingReceipts() throws Exception {
      write("meta.json", "{}");
      write("index.html", "index only");
      assertEquals(List.of(PREFIX + "meta.json", PREFIX + "index.html"), paths(inventory(RUN_ID)));
   }

   @Test
   public void missingIndexAndResourcesAreToleratedWithFeatureReports() throws Exception {
      write("feature-html/one.html", "feature only");
      assertEquals(List.of(PREFIX + "feature-html/one.html"), paths(inventory(RUN_ID)));
   }

   @Test
   public void entirelyAbsentNativeClosureRemainsEmpty() throws Exception {
      assertTrue(inventory(RUN_ID).isEmpty());
   }

   @Test
   public void symbolicLinkToAnOwnedResourceIsRejected() throws Exception {
      write("res/owned.js", "owned");
      Files.createSymbolicLink(run.resolve("res/link.js"), Path.of("owned.js"));
      assertThrows(SecurityException.class, () -> inventory(RUN_ID));
   }

   @Test
   public void resourceLinkEscapingTheOwnedRunIsRejected() throws Exception {
      Path other = Files.createDirectories(project.resolve("runs/other"));
      Files.writeString(other.resolve("outside.js"), "other run");
      Files.createDirectories(run.resolve("res"));
      Files.createSymbolicLink(run.resolve("res/escape.js"), other.resolve("outside.js"));
      assertThrows(SecurityException.class, () -> inventory(RUN_ID));
   }

   @Test
   public void brokenIndexLinkIsRejectedRatherThanTreatedAsAbsent() throws Exception {
      Files.createSymbolicLink(run.resolve("index.html"), Path.of("missing.html"));
      assertThrows(SecurityException.class, () -> inventory(RUN_ID));
   }

   @Test
   public void featureDirectoryLinkIsRejectedEvenInsideOwnedRun() throws Exception {
      Files.createDirectory(run.resolve("actual-features"));
      Files.createSymbolicLink(run.resolve("feature-html"), Path.of("actual-features"));
      assertThrows(SecurityException.class, () -> inventory(RUN_ID));
   }

   @Test
   public void linkedRunDirectoryIsRejected() throws Exception {
      Path foreign = Files.createDirectory(project.resolve("foreign"));
      Files.writeString(foreign.resolve("index.html"), "foreign");
      Files.createSymbolicLink(project.resolve("runs/linked"), foreign);
      assertThrows(SecurityException.class, () -> inventory("linked"));
   }

   @Test
   public void linkedRunsAncestorIsRejected() throws Exception {
      Path actual = Files.createDirectory(project.resolve("actual-runs"));
      Files.createDirectories(actual.resolve("ancestor"));
      Files.writeString(actual.resolve("ancestor/index.html"), "linked ancestor");
      Files.delete(run);
      Files.delete(project.resolve("runs"));
      Files.createSymbolicLink(project.resolve("runs"), actual);
      assertThrows(SecurityException.class, () -> inventory("ancestor"));
   }

   @Test
   public void traversalRunIdCannotInventoryAnotherDirectory() throws Exception {
      Path foreign = Files.createDirectory(project.resolve("foreign"));
      Files.writeString(foreign.resolve("meta.json"), "{}");
      assertThrows(SecurityException.class, () -> inventory("../foreign"));
   }

   @Test
   public void directoryAtIndexFileIsRejected() throws Exception {
      Files.createDirectory(run.resolve("index.html"));
      assertThrows(IllegalStateException.class, () -> inventory(RUN_ID));
   }

   @Test
   public void regularFileAtResourceDirectoryIsRejected() throws Exception {
      write("res", "not a directory");
      assertThrows(IllegalStateException.class, () -> inventory(RUN_ID));
   }

   @Test
   public void directoryInSingleLevelFeatureClosureIsRejected() throws Exception {
      Files.createDirectories(run.resolve("feature-html/nested"));
      assertThrows(IllegalStateException.class, () -> inventory(RUN_ID));
   }

   @Test
   public void directoryAtResourceDepthBoundIsRejectedEvenWhenEmpty() throws Exception {
      Path directory = Files.createDirectory(run.resolve("res"));
      for (int i = 0; i < 12; i++) directory = Files.createDirectory(directory.resolve("d"));
      assertThrows(IllegalStateException.class, () -> inventory(RUN_ID));
   }

   @Test
   public void closureEntryCapThrowsInsteadOfReturningPartialInventory() throws Exception {
      for (int i = 0; i <= ArtifactLimits.DEFAULT_MAX_FILES; i++) write("res/file-" + i, "x");
      assertThrows(IllegalStateException.class, () -> inventory(RUN_ID));
   }

   @Test
   public void emptyDirectoriesAlsoCountTowardEnumerationCap() throws Exception {
      Files.createDirectory(run.resolve("res"));
      for (int i = 0; i < ArtifactLimits.DEFAULT_MAX_FILES; i++)
         Files.createDirectory(run.resolve("res/d-" + i));
      assertThrows(IllegalStateException.class, () -> inventory(RUN_ID));
   }

   @Test
   public void ignoredFeatureFilesAlsoCountTowardEnumerationCap() throws Exception {
      for (int i = 0; i <= ArtifactLimits.DEFAULT_MAX_FILES; i++) write("feature-html/file-" + i + ".txt", "x");
      assertThrows(IllegalStateException.class, () -> inventory(RUN_ID));
   }

   @Test
   public void oversizedNativeFileIsRejectedBeforeHashing() throws Exception {
      Path file = run.resolve("index.html");
      try (SeekableByteChannel channel = Files.newByteChannel(file,
         StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
         channel.position(ArtifactLimits.DEFAULT_MAX_STAGE_OUTPUT_BYTES);
         channel.write(ByteBuffer.wrap(new byte[]{0}));
      }
      assertThrows(IllegalStateException.class, () -> inventory(RUN_ID));
   }

   @Test
   public void totalInventoryCapIncludesLegacyReceipts() throws Exception {
      write("meta.json", "{}");
      write("karate-json/karate-events.jsonl", "{}");
      write("index.html", "index");
      for (int i = 0; i < ArtifactLimits.DEFAULT_MAX_FILES - 2; i++) write("feature-html/file-" + i + ".html", "x");
      assertThrows(IllegalStateException.class, () -> inventory(RUN_ID));
   }

   @Test
   public void exactEnumerationAndReceiptCapsAreAcceptedWithoutTruncation() throws Exception {
      write("meta.json", "{}");
      write("index.html", "index");
      for (int i = 0; i < ArtifactLimits.DEFAULT_MAX_FILES - 2; i++) write("res/file-" + i, "x");
      assertEquals(ArtifactLimits.DEFAULT_MAX_FILES, inventory(RUN_ID).size());
   }

   @Test
   public void ignoredFeatureSymlinkIsStillRejected() throws Exception {
      write("feature-html/actual.txt", "not html");
      Files.createSymbolicLink(run.resolve("feature-html/link.txt"), Path.of("actual.txt"));
      assertThrows(SecurityException.class, () -> inventory(RUN_ID));
   }

   @Test
   public void existingFixedFilesAlsoRejectSymbolicLinks() throws Exception {
      write("original.json", "{}");
      Files.createSymbolicLink(run.resolve("meta.json"), Path.of("original.json"));
      assertThrows(SecurityException.class, () -> inventory(RUN_ID));
   }

   @Test
   public void duplicateArtifactPathsAreRejectedRatherThanDeduplicated() throws Exception {
      write("meta.json", "{}");
      List<ArtifactRef> refs = new ArrayList<>(inventory(RUN_ID));
      assertThrows(IllegalStateException.class,
         () -> invoke(gateway, "addArtifact", new Class<?>[]{List.class, String.class}, refs, PREFIX + "meta.json"));
      assertEquals(1, refs.size());
   }

   @Test
   public void formalMirrorCarriesNestedFeatureAndResourceBytes() throws Exception {
      write("meta.json", "{\"status\":\"completed\"}");
      write("feature-html/example.html", "<html>synthetic feature</html>");
      write("res/css/report.css", "body { margin: 0; }");
      RunEvidence evidence = gateway.readEvidence(RUN_ID);
      write("testflow-run-evidence.json", JsonMapper.builder().build().writeValueAsString(evidence));
      RunRecord record = new RunRecord(RUN_ID, RunRecord.TYPE_SUITE, "formal", "formal",
         "", "rest", "local", "", "none", "", "", "", true, "passed", false,
         1, 0, 1, inventory(RUN_ID), Map.of());
      Workspace workspace = Workspace.create(project, "mirror-flow");
      ProductionFormalRunner.Completed completed = (ProductionFormalRunner.Completed) invoke(null,
         ProductionFormalRunner.class, "completeRest",
         new Class<?>[]{KarateRunGateway.class, Workspace.class, RunRecord.class}, gateway, workspace, record);
      assertEquals(List.of(), completed.issues());
      for (String name : List.of("feature-html/example.html", "res/css/report.css")) {
         assertTrue("formal mirror omitted " + name, Files.isRegularFile(workspace.resolve(PREFIX + name)));
         assertArrayEquals(Files.readAllBytes(run.resolve(name)), Files.readAllBytes(workspace.resolve(PREFIX + name)));
         ArtifactRef ref = record.artifacts().stream().filter(a -> a.path().equals(PREFIX + name)).findFirst().orElseThrow();
         assertEquals(ref.sha256(), Sha256.a(Files.readAllBytes(workspace.resolve(ref.path()))));
         assertTrue(completed.evidence().artifacts().contains(ref));
      }
   }

   @Test
   public void reportExportRecognizesTheSameNativeClosure() throws Exception {
      Class<?> reports = io.karatelabs.ext.testflow.report.ExecutionReportService.class;
      assertEquals(true, invoke(null, reports, "nativeArtifactPath", new Class<?>[]{String.class}, PREFIX + "karate-summary.html"));
      for (String name : List.of("index.html", "feature-html/example.html", "res/css/report.css")) {
         assertEquals(true, invoke(null, reports, "nativeArtifactPath", new Class<?>[]{String.class}, PREFIX + name));
         assertEquals(true, invoke(null, reports, "nativeNameInRunDirectory", new Class<?>[]{String.class, String.class},
            PREFIX + name, RUN_ID));
      }
      for (String name : List.of("feature-html/deep/example.html", "other/report.css", "res/../escape.html")) {
         assertEquals(false, invoke(null, reports, "nativeNameInRunDirectory", new Class<?>[]{String.class, String.class},
            PREFIX + name, RUN_ID));
      }
   }

   @Test
   public void transportProofAuditRetainsItsOneMebibyteReceiptLimit() throws Exception {
      ArtifactRef ref = largeResourceMirror();
      Workspace workspace = Workspace.open(project, "audit-flow");
      assertThrows(SecurityException.class, () -> invoke(null, NativeTransportProof.class, "receipt",
         new Class<?>[]{Workspace.class, ArtifactRef.class}, workspace, ref));
   }

   @Test
   public void formalHistoryAuditRetainsItsOneMebibyteReceiptLimit() throws Exception {
      ArtifactRef ref = largeResourceMirror();
      Workspace workspace = Workspace.open(project, "audit-flow");
      assertThrows(SecurityException.class, () -> invoke(null, FormalExecutionService.class, "verifyReceipt",
         new Class<?>[]{Workspace.class, ArtifactRef.class}, workspace, ref));
   }

   private ArtifactRef largeResourceMirror() throws Exception {
      byte[] bytes = new byte[1_048_577];
      Files.createDirectories(run.resolve("res"));
      Files.write(run.resolve("res/large.bin"), bytes);
      ArtifactRef ref = inventory(RUN_ID).stream().filter(a -> a.path().equals(PREFIX + "res/large.bin")).findFirst().orElseThrow();
      assertEquals(bytes.length, ref.size());
      Workspace.create(project, "audit-flow").replaceAtomic(ref.path(), bytes);
      return ref;
   }

   @Test
   public void ancestorSwapBetweenCheckAndOpenCannotInventoryOutsideBytes() throws Exception {
      write("res/css/report.css", "owned");
      Path outside = Files.createDirectory(project.resolve("outside"));
      Files.writeString(outside.resolve("report.css"), "OUTSIDE");
      withConcurrentSwap(() -> {
         Files.move(run.resolve("res/css"), run.resolve("res/css-owned"));
         Files.createSymbolicLink(run.resolve("res/css"), outside);
      }, "res/css/report.css");
   }

   @Test
   public void leafReplacementBetweenCheckAndOpenIsRejectedByIdentity() throws Exception {
      write("res/report.css", "owned");
      withConcurrentSwap(() -> {
         Files.move(run.resolve("res/report.css"), run.resolve("res/original.css"));
         Files.writeString(run.resolve("res/report.css"), "other");
      }, "res/report.css");
   }

   @Test
   public void providerWithoutSecureDirectoryHandlesFailsClosed() throws Exception {
      Path archive = project.resolve("provider.zip");
      try (var zip = FileSystems.newFileSystem(archive, Map.of("create", "true"))) {
         Path zipRoot = zip.getPath("/");
         Files.createDirectories(zipRoot.resolve(PREFIX));
         Files.writeString(zipRoot.resolve(PREFIX + "index.html"), "zip fixture");
         KarateRunGateway insecureProvider = new KarateRunGateway(zipRoot);
         assertThrows(SecurityException.class, () -> invoke(insecureProvider, "artifacts",
            new Class<?>[]{String.class}, RUN_ID));
      }
   }

   @Test(timeout = 15000)
   public void uninterruptibleArtifactOpenTimesOutWithoutPublishingReceipt() throws Exception {
      write("res/report.css", "owned");
      Semaphore permit = readerPermit();
      CountDownLatch entered = new CountDownLatch(1);
      CountDownLatch release = new CountDownLatch(1);
      gateway = gatewayWithOpenObserver(path -> {
         if (!path.endsWith("res/report.css")) return;
         entered.countDown();
         boolean released = false;
         while (!released) {
            try { release.await(); released = true; }
            catch (InterruptedException ignored) { /* model an uninterruptible FIFO open */ }
         }
      });
      var executor = Executors.newSingleThreadExecutor();
      try {
         var result = executor.submit(() -> {
            try { inventory(RUN_ID); return (Throwable) null; }
            catch (Throwable failure) { return failure; }
         });
         assertTrue("open boundary never reached", entered.await(3, TimeUnit.SECONDS));
         Throwable failure;
         try { failure = result.get(6, TimeUnit.SECONDS); }
         catch (TimeoutException e) { throw new AssertionError("artifact open remained blocked without a bounded failure", e); }
         assertTrue("expected bounded inventory failure, got " + failure, failure instanceof IllegalStateException);
         assertTrue(failure.getMessage(), failure.getMessage().contains("timed out"));
         assertEquals("a running uninterruptible reader released its permit on cancellation",
            readerLimit() - 1, permit.availablePermits());
      } finally {
         release.countDown();
         executor.shutdown();
         assertTrue("inventory caller did not finish", executor.awaitTermination(3, TimeUnit.SECONDS));
         assertEquals(readerLimit(), readerPermit().availablePermits());
      }
   }

   @Test(timeout = 15000)
   public void cancellationBeforeReaderStartsDoesNotLosePermit() throws Exception {
      write("res/report.css", "owned");
      Semaphore permit = readerPermit();
      CountDownLatch workerStarted = new CountDownLatch(1);
      CountDownLatch releaseWorker = new CountDownLatch(1);
      CountDownLatch queued = new CountDownLatch(1);
      ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
         new ArrayBlockingQueue<>(1)) {
         @Override public void execute(Runnable task) {
            super.execute(task);
            if (getQueue().contains(task)) queued.countDown();
         }
      };
      AtomicReference<Throwable> outcome = new AtomicReference<>();
      Thread caller = new Thread(() -> {
         try { readWithExecutor(executor); }
         catch (Throwable failure) { outcome.set(failure); }
      }, "cancel-before-reader-start");
      try {
         executor.execute(() -> { workerStarted.countDown(); awaitLatch(releaseWorker); });
         assertTrue(workerStarted.await(3, TimeUnit.SECONDS));
         caller.start();
         assertTrue("reader task never queued: " + outcome.get(), queued.await(3, TimeUnit.SECONDS));
         caller.interrupt();
         caller.join(3000);
         assertFalse("interrupted caller did not exit", caller.isAlive());
         assertTrue("caller did not fail closed: " + outcome.get(), outcome.get() instanceof IllegalStateException);
         assertEquals("not-started cancellation lost the static reader permit", readerLimit(), permit.availablePermits());
         assertTrue("cancelled reader still occupies the bounded queue", executor.getQueue().isEmpty());
         assertEquals(1, inventory(RUN_ID).size());
      } finally {
         caller.interrupt();
         caller.join(3000);
         releaseWorker.countDown();
         executor.shutdown();
         assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS));
         // RED fixture cleanup only: the old cancelled callable never starts, so its leaked
         // permit can be repaired here without hiding the assertion that exposed the defect.
         if (permit.availablePermits() == 0) permit.release();
      }
   }

   @Test(timeout = 15000)
   public void rejectedReaderSubmissionDoesNotLosePermit() throws Exception {
      write("res/report.css", "owned");
      Semaphore permit = readerPermit();
      CountDownLatch workerStarted = new CountDownLatch(1);
      CountDownLatch releaseWorker = new CountDownLatch(1);
      ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
         new ArrayBlockingQueue<>(1));
      try {
         executor.execute(() -> { workerStarted.countDown(); awaitLatch(releaseWorker); });
         assertTrue(workerStarted.await(3, TimeUnit.SECONDS));
         executor.execute(() -> { }); // fill the sole queue slot
         assertThrows(IllegalStateException.class, () -> readWithExecutor(executor));
         assertEquals("rejected submission lost the static reader permit", readerLimit(), permit.availablePermits());
         assertEquals(1, inventory(RUN_ID).size());
      } finally {
         releaseWorker.countDown();
         executor.shutdown();
         assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS));
         if (permit.availablePermits() == 0) permit.release();
      }
   }

   @Test(timeout = 15000)
   public void independentGatewaysReadConcurrentlyWithoutGlobalSerialization() throws Exception {
      write("res/report.css", "first gateway");
      Path secondProject = temporary.newFolder("second-project").toPath();
      Path secondRun = Files.createDirectories(secondProject.resolve(PREFIX + "res"));
      Files.writeString(secondRun.resolve("report.css"), "second gateway");
      CountDownLatch firstOpened = new CountDownLatch(1);
      CountDownLatch secondOpened = new CountDownLatch(1);
      CountDownLatch release = new CountDownLatch(1);
      KarateRunGateway first = new KarateRunGateway(project,
         (request, runId, digest) -> RunObservation.unsupported(), path -> {
            firstOpened.countDown();
            awaitLatch(release);
         });
      KarateRunGateway second = new KarateRunGateway(secondProject,
         (request, runId, digest) -> RunObservation.unsupported(), path -> {
            secondOpened.countDown();
            awaitLatch(release);
         });
      var callers = Executors.newFixedThreadPool(2);
      try {
         var a = callers.submit(() -> invoke(first, "artifacts", new Class<?>[]{String.class}, RUN_ID));
         assertTrue("first gateway never reached its real open boundary", firstOpened.await(3, TimeUnit.SECONDS));
         var b = callers.submit(() -> invoke(second, "artifacts", new Class<?>[]{String.class}, RUN_ID));
         assertTrue("a blocked read globally serialized an independent gateway", secondOpened.await(1, TimeUnit.SECONDS));
         assertFalse("first read must still be in flight when the second opens", a.isDone());
         assertFalse("second read must still be in flight before release", b.isDone());
         release.countDown();
         assertEquals(List.of(new ArtifactRef(PREFIX + "res/report.css",
            Sha256.a("first gateway".getBytes(java.nio.charset.StandardCharsets.UTF_8)), 13)), a.get(4, TimeUnit.SECONDS));
         assertEquals(List.of(new ArtifactRef(PREFIX + "res/report.css",
            Sha256.a("second gateway".getBytes(java.nio.charset.StandardCharsets.UTF_8)), 14)), b.get(4, TimeUnit.SECONDS));
      } finally {
         release.countDown();
         callers.shutdown();
         assertTrue("gateway callers did not finish", callers.awaitTermination(4, TimeUnit.SECONDS));
         readerPermit();
         assertNoPrivateBindings();
         try (var files = Files.list(secondRun.getParent())) {
            assertFalse("second gateway leaked a private binding", files.anyMatch(p -> p.getFileName().toString().startsWith(".testflow-artifact-")));
         }
      }
   }

   @Test(timeout = 15000)
   public void queuedReadGetsItsOwnExecutionDeadlineAfterAdmission() throws Exception {
      write("res/report.css", "owned");
      CountDownLatch workerStarted = new CountDownLatch(1);
      CountDownLatch releaseWorker = new CountDownLatch(1);
      CountDownLatch queued = new CountDownLatch(1);
      ThreadPoolExecutor executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
         new ArrayBlockingQueue<>(1)) {
         @Override public void execute(Runnable task) {
            super.execute(task);
            if (getQueue().contains(task)) queued.countDown();
         }
      };
      var caller = Executors.newSingleThreadExecutor();
      var timer = Executors.newSingleThreadScheduledExecutor();
      try {
         executor.execute(() -> { workerStarted.countDown(); awaitLatch(releaseWorker); });
         assertTrue(workerStarted.await(3, TimeUnit.SECONDS));
         var result = caller.submit(() -> readWithExecutor(executor));
         assertTrue("reader was never queued", queued.await(3, TimeUnit.SECONDS));
         // A real queued read spends longer than the running-I/O budget waiting for a worker.
         timer.schedule(releaseWorker::countDown, 2250, TimeUnit.MILLISECONDS);
         try {
            assertArrayEquals("owned".getBytes(java.nio.charset.StandardCharsets.UTF_8), result.get(6, TimeUnit.SECONDS));
         } catch (java.util.concurrent.ExecutionException failure) {
            throw new AssertionError("queue wait consumed the read execution deadline", failure.getCause());
         }
         assertEquals(readerLimit(), readerPermit().availablePermits());
         assertNoPrivateBindings();
      } finally {
         releaseWorker.countDown();
         timer.shutdownNow();
         caller.shutdown();
         executor.shutdown();
         assertTrue(caller.awaitTermination(3, TimeUnit.SECONDS));
         assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS));
      }
   }

   @Test(timeout = 15000)
   public void leafSwapAndRestoreAroundOpenCannotPublishOtherInodeBytes() throws Exception {
      write("res/report.css", "owned");
      Path leaf = run.resolve("res/report.css");
      Path saved = run.resolve("res/original.css");
      CountDownLatch checked = new CountDownLatch(1);
      CountDownLatch swapped = new CountDownLatch(1);
      CountDownLatch opened = new CountDownLatch(1);
      CountDownLatch restored = new CountDownLatch(1);
      AtomicReference<Throwable> writerFailure = new AtomicReference<>();
      gateway = gatewayWithOpenObservers(path -> {
         if (!path.equals(leaf)) return;
         checked.countDown();
         awaitLatch(swapped);
      }, path -> {
         if (!path.equals(leaf)) return;
         opened.countDown();
         awaitLatch(restored);
      });
      Thread writer = new Thread(() -> {
         try {
            awaitLatch(checked);
            Files.move(leaf, saved);
            Files.writeString(leaf, "other");
            swapped.countDown();
            awaitLatch(opened);
            Files.delete(leaf);
            Files.move(saved, leaf);
         } catch (Throwable failure) { writerFailure.set(failure); }
         finally { swapped.countDown(); restored.countDown(); }
      }, "artifact-ABA-writer");
      writer.start();
      try {
         List<ArtifactRef> refs = inventory(RUN_ID);
         ArtifactRef receipt = refs.stream().filter(ref -> ref.path().equals(PREFIX + "res/report.css")).findFirst().orElseThrow();
         assertEquals("ABA published bytes from the replacement inode", Sha256.a("owned".getBytes(java.nio.charset.StandardCharsets.UTF_8)), receipt.sha256());
      } catch (SecurityException expected) {
         // A swap before the atomic hard-link bind must be rejected, not inventoried.
      } finally {
         checked.countDown();
         opened.countDown();
         writer.join(4000);
         assertFalse("ABA writer did not finish", writer.isAlive());
         if (writerFailure.get() != null) throw new AssertionError("ABA swap failed", writerFailure.get());
         assertNoPrivateBindings();
      }
   }

   @Test
   public void privateHardLinkBindingIsOwnerOnlyAndCleanedOnSuccessAndFailure() throws Exception {
      write("res/report.css", "owned");
      for (boolean reject : new boolean[]{false, true}) {
         gateway = gatewayWithOpenObservers(path -> { }, path -> {
            if (!path.endsWith("res/report.css")) return;
            try {
               List<Path> directories;
               try (var entries = Files.list(run)) {
                  directories = entries.filter(p -> p.getFileName().toString().startsWith(".testflow-artifact-")).toList();
               }
               assertEquals("read has no private inode binding", 1, directories.size());
               Path directory = directories.get(0);
               assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(directory));
               List<Path> links;
               try (var entries = Files.list(directory)) { links = entries.toList(); }
               assertEquals(1, links.size());
               assertTrue(Files.isSameFile(path, links.get(0)));
               if (reject) throw new SecurityException("forced post-open failure");
            } catch (java.io.IOException e) { throw new AssertionError(e); }
         });
         if (reject) assertThrows(SecurityException.class, () -> inventory(RUN_ID));
         else assertEquals(1, inventory(RUN_ID).size());
         assertNoPrivateBindings();
      }
   }

   private void assertNoPrivateBindings() throws Exception {
      try (var entries = Files.list(run)) {
         assertEquals("private binding directory leaked", 0, entries.filter(p -> p.getFileName().toString().startsWith(".testflow-artifact-")).count());
      }
   }

   private byte[] readWithExecutor(ExecutorService executor) throws Exception {
      Path path = run.resolve("res/report.css");
      return (byte[]) invoke(gateway, "readOwnedArtifact",
         new Class<?>[]{Path.class, BasicFileAttributes.class, ExecutorService.class}, path,
         Files.readAttributes(path, BasicFileAttributes.class), executor);
   }

   private static int readerLimit() throws Exception {
      var field = KarateRunGateway.class.getDeclaredField("ARTIFACT_READS");
      field.setAccessible(true);
      return ((ThreadPoolExecutor) field.get(null)).getMaximumPoolSize();
   }

   private static Semaphore readerPermit() throws Exception {
      var field = KarateRunGateway.class.getDeclaredField("ARTIFACT_READER");
      field.setAccessible(true);
      Semaphore permit = (Semaphore) field.get(null);
      int readers = readerLimit();
      assertTrue("prior readers did not finish", permit.tryAcquire(readers, 3, TimeUnit.SECONDS));
      permit.release(readers);
      return permit;
   }

   private static void awaitLatch(CountDownLatch latch) {
      try {
         if (!latch.await(4, TimeUnit.SECONDS)) throw new AssertionError("interleaving latch timed out");
      } catch (InterruptedException e) {
         Thread.currentThread().interrupt();
         throw new AssertionError(e);
      }
   }

   private KarateRunGateway gatewayWithOpenObservers(Consumer<Path> before, Consumer<Path> after) throws Exception {
      var constructor = KarateRunGateway.class.getDeclaredConstructor(Path.class,
         RunObservation.Adapter.class, Consumer.class, Consumer.class);
      constructor.setAccessible(true);
      RunObservation.Adapter unsupported = (request, runId, sourceDigest) -> RunObservation.unsupported();
      return constructor.newInstance(project, unsupported, before, after);
   }

   private KarateRunGateway gatewayWithOpenObserver(Consumer<Path> observer) throws Exception {
      var constructor = KarateRunGateway.class.getDeclaredConstructor(Path.class,
         RunObservation.Adapter.class, Consumer.class);
      constructor.setAccessible(true);
      RunObservation.Adapter unsupported = (request, runId, sourceDigest) -> RunObservation.unsupported();
      return constructor.newInstance(project, unsupported, observer);
   }

   private void withConcurrentSwap(ThrowingAction swap, String leaf) throws Exception {
      CountDownLatch checked = new CountDownLatch(1);
      CountDownLatch swapped = new CountDownLatch(1);
      AtomicReference<Throwable> writerFailure = new AtomicReference<>();
      gateway = gatewayWithOpenObserver(path -> {
         if (!path.endsWith(leaf)) return;
         checked.countDown();
         try {
            if (!swapped.await(3, TimeUnit.SECONDS)) throw new AssertionError("writer did not swap");
         } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
         }
      });
      Thread writer = new Thread(() -> {
         try {
            if (!checked.await(3, TimeUnit.SECONDS)) throw new AssertionError("reader did not reach open boundary");
            swap.run();
         } catch (Throwable failure) { writerFailure.set(failure); }
         finally { swapped.countDown(); }
      }, "artifact-swap-test");
      writer.start();
      try {
         assertThrows(SecurityException.class, () -> inventory(RUN_ID));
      } finally {
         checked.countDown();
         writer.join(4000);
         assertFalse("writer did not finish", writer.isAlive());
         if (writerFailure.get() != null) throw new AssertionError("swap failed", writerFailure.get());
      }
   }

   @FunctionalInterface
   private interface ThrowingAction { void run() throws Exception; }

   private void write(String name, String content) throws Exception {
      Path file = run.resolve(name);
      Files.createDirectories(file.getParent());
      Files.writeString(file, content);
   }

   @SuppressWarnings("unchecked")
   private List<ArtifactRef> inventory(String runId) throws Exception {
      return (List<ArtifactRef>) invoke(gateway, "artifacts", new Class<?>[]{String.class}, runId);
   }

   private static List<String> paths(List<ArtifactRef> refs) {
      return refs.stream().map(ArtifactRef::path).toList();
   }

   private static Object invoke(Object receiver, String name, Class<?>[] types, Object... args) throws Exception {
      return invoke(receiver, KarateRunGateway.class, name, types, args);
   }

   private static Object invoke(Object receiver, Class<?> owner, String name, Class<?>[] types, Object... args) throws Exception {
      Method method = owner.getDeclaredMethod(name, types);
      method.setAccessible(true);
      try {
         return method.invoke(receiver, args);
      } catch (InvocationTargetException e) {
         if (e.getCause() instanceof Exception exception) throw exception;
         if (e.getCause() instanceof Error error) throw error;
         throw e;
      }
   }
}
