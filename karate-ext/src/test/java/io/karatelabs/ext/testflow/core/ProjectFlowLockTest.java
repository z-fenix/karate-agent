package io.karatelabs.ext.testflow.core;

import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

/** Tests the admission boundary, not lock implementation details. */
public class ProjectFlowLockTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();

   @Test public void separateStoresAndCanonicalProjectAliasesCannotEnterDifferentFlowsTogether() throws Exception {
      Path project = temp.newFolder().toPath();
      Path alias = temp.getRoot().toPath().resolve("project-alias");
      Files.createSymbolicLink(alias, project);
      FlowStore first = store(project, "first");
      FlowStore second = store(alias, "second");
      CountDownLatch release = new CountDownLatch(1);
      CountDownLatch held = new CountDownLatch(1);
      AtomicBoolean entered = new AtomicBoolean();
      FutureTask<Void> owner = new FutureTask<>(() -> first.withLock(() -> {
         held.countDown(); await(release); return null;
      }));
      Thread ownerThread = start(owner);
      FutureTask<Void> contender = new FutureTask<>(() -> second.withLock(() -> {
         entered.set(true); await(release); return null;
      }));
      Thread contenderThread = null;
      try {
         await(held);
         contenderThread = start(contender);
         awaitBlocked(contenderThread);
         assertFalse("same-project flow admitted before its predecessor released", entered.get());
      } finally {
         release.countDown();
         owner.get(5, TimeUnit.SECONDS); contender.get(5, TimeUnit.SECONDS);
         ownerThread.join(1000); if (contenderThread != null) contenderThread.join(1000);
      }
      assertTrue(entered.get());
   }

   @Test public void nestedStoresAreReentrantAndExceptionsReleaseBothLevels() throws Exception {
      Path project = temp.newFolder().toPath();
      FlowStore first = store(project, "first");
      FlowStore second = store(project, "second");
      assertEquals("nested", first.withLock(() -> second.withLock(() ->
         new FlowStore(first.workspace()).withLock(() -> "nested"))));
      assertThrows(IllegalArgumentException.class, () -> first.withLock(() ->
         second.withLock(() -> { throw new IllegalArgumentException("failure"); })));
      FutureTask<String> next = new FutureTask<>(() -> second.withLock(() -> "released"));
      start(next);
      assertEquals("released", next.get(5, TimeUnit.SECONDS));
   }

   @Test public void independentProjectsDoNotShareAdmission() throws Exception {
      FlowStore first = store(temp.newFolder().toPath(), "same-id");
      FlowStore other = store(temp.newFolder().toPath(), "same-id");
      first.withLock(() -> {
         FutureTask<String> next = new FutureTask<>(() -> other.withLock(() -> "independent"));
         start(next);
         assertEquals("independent", next.get(5, TimeUnit.SECONDS));
         return null;
      });
   }

   @Test public void interruptedAdmissionNeverExecutesAndDoesNotLeakLocks() throws Exception {
      Path project = temp.newFolder().toPath();
      FlowStore first = store(project, "first");
      FlowStore second = store(project, "second");
      AtomicBoolean executed = new AtomicBoolean();
      first.withLock(() -> {
         FutureTask<Boolean> wait = new FutureTask<>(() -> {
            try {
               second.withLock(() -> { executed.set(true); return null; });
               return false;
            } catch (InterruptedException expected) { return true; }
         });
         Thread thread = start(wait);
         awaitBlocked(thread);
         thread.interrupt();
         assertTrue("waiting admission must be cancellable", wait.get(2, TimeUnit.SECONDS));
         return null;
      });
      assertFalse(executed.get());
      assertEquals("released", second.withLock(() -> "released"));
   }

   @Test public void interruptedPerFlowFileWaitReleasesProjectAdmission() throws Exception {
      Path project = temp.newFolder().toPath();
      FlowStore flow = store(project, "first");
      try (FileChannel channel = FileChannel.open(flow.workspace().resolve(FlowStore.LOCK_FILE),
         StandardOpenOption.CREATE, StandardOpenOption.WRITE); var held = channel.lock()) {
         FutureTask<Boolean> task = new FutureTask<>(() -> {
            try { flow.withLock(() -> { fail("interrupted action ran"); return null; }); }
            catch (java.io.IOException | InterruptedException expected) { return true; }
            return false;
         });
         Thread waiter = start(task);
         awaitBlocked(waiter);
         waiter.interrupt();
         assertTrue(task.get(3, TimeUnit.SECONDS));
      }
      FutureTask<String> next = new FutureTask<>(() -> store(project, "second").withLock(() -> "released"));
      start(next);
      assertEquals("released", next.get(5, TimeUnit.SECONDS));
   }

   @Test public void projectLockSymlinkCannotAliasAnotherProject() throws Exception {
      Path project = temp.newFolder().toPath();
      Path outside = temp.newFolder().toPath().resolve("foreign-lock");
      Files.writeString(outside, "unchanged");
      // Stable coordination file is project-owned, never a symlink supplied by project content.
      Files.createSymbolicLink(project.resolve(".test-flow.lock"), outside);
      FlowStore flow = store(project, "first");
      assertThrows(SecurityException.class, () -> flow.withLock(() -> "unsafe"));
      assertEquals("unchanged", Files.readString(outside));
   }

   @Test public void separateJvmsCannotAdmitAnotherFlowAndCrashLeavesNoStaleLock() throws Exception {
      Path project = temp.newFolder().toPath();
      store(project, "first"); store(project, "second");
      Path held = project.resolve("held");
      Process owner = process(project, "first", held, "hold");
      Process contender = null;
      try {
         awaitFile(held);
         Path entered = project.resolve("entered");
         contender = process(project, "second", entered, "return");
         assertFalse("second JVM entered a same-project flow while first owns admission",
            contender.waitFor(750, TimeUnit.MILLISECONDS));
         assertFalse(Files.exists(entered));
         stop(owner); // OS releases the file lock, despite the coordination file remaining.
         assertTrue(contender.waitFor(5, TimeUnit.SECONDS));
         assertEquals(Files.readString(project.resolve("second.log")), 0, contender.exitValue());
         assertTrue(Files.exists(entered));
      } finally { stop(owner); if (contender != null) stop(contender); }
   }

   @Test public void separateJvmsInIndependentProjectsRemainIndependent() throws Exception {
      Path first = temp.newFolder().toPath(), other = temp.newFolder().toPath();
      store(first, "first"); store(other, "second");
      Process owner = process(first, "first", first.resolve("held"), "hold");
      Process independent = null;
      try {
         awaitFile(first.resolve("held"));
         independent = process(other, "second", other.resolve("entered"), "return");
         assertTrue("another project was serialized behind the held project", independent.waitFor(5, TimeUnit.SECONDS));
         assertEquals(Files.readString(other.resolve("second.log")), 0, independent.exitValue());
         assertTrue(owner.isAlive());
      } finally { stop(owner); if (independent != null) stop(independent); }
   }

   private static FlowStore store(Path root, String id) {
      return new FlowStore(Workspace.create(root, id));
   }
   private static Thread start(FutureTask<?> task) {
      Thread thread = new Thread(task); thread.setDaemon(true); thread.start(); return thread;
   }
   public static void await(CountDownLatch latch) throws InterruptedException {
      assertTrue("rendezvous deadline", latch.await(5, TimeUnit.SECONDS));
   }
   public static void awaitBlocked(Thread thread) {
      long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (System.nanoTime() < until) {
         Thread.State state = thread.getState();
         if (state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING) return;
         if (!thread.isAlive()) fail("worker ended before rendezvous");
         LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2));
      }
      fail("worker did not reach blocking rendezvous");
   }
   public static void awaitFile(Path path) {
      long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
      while (!Files.exists(path) && System.nanoTime() < until)
         LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(5));
      assertTrue("missing subprocess rendezvous " + path, Files.exists(path));
   }
   public static void stop(Process process) throws InterruptedException {
      if (process.isAlive()) process.destroyForcibly();
      assertTrue("subprocess survived cleanup", process.waitFor(5, TimeUnit.SECONDS));
   }
   private static Process process(Path root, String flow, Path signal, String mode) throws Exception {
      return new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
         "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
         Worker.class.getName(), root.toString(), flow, signal.toString(), mode)
         .redirectErrorStream(true).redirectOutput(root.resolve(flow + ".log").toFile()).start();
   }
   public static class Worker {
      public static void main(String[] args) throws Exception {
         new FlowStore(Workspace.open(Path.of(args[0]), args[1])).withLock(() -> {
            Files.writeString(Path.of(args[2]), "entered");
            if ("hold".equals(args[3])) new CountDownLatch(1).await();
            return null;
         });
      }
   }
}
