package io.karatelabs.ext.testflow.automation.web;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.*;

public class OwnedBrowserSafetyTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();

   @Test public void productionProviderRefusesAmbientAttachBeforeCreatingAnyDriverOrProfile() throws Exception {
      Path root = temp.newFolder().toPath();
      var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(),
         "-cp", System.getProperty("java.class.path"), OwnedBrowserSafetyTest.class.getName(), root.toString());
      // A deliberately unreachable loopback endpoint, never a user's browser/session.
      process.environment().put("KARATE_CDP_URL", "http://127.0.0.1:1/do-not-print-attach-value");
      Path output = root.resolve("child.log");
      var child = process.redirectErrorStream(true).redirectOutput(output.toFile()).start();
      try {
         assertTrue("guard child must terminate", child.waitFor(15, TimeUnit.SECONDS));
         String text = Files.readString(output);
         assertEquals(text, 0, child.exitValue());
         assertFalse(text, text.contains("do-not-print-attach-value"));
         assertFalse("rejection must happen before scratch/profile creation", Files.exists(root.resolve("runs")));
      } finally {
         if (child.isAlive()) child.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
      }
   }

   @Test public void providerRefusesExistingScratchAndNeverDeletesItOnUnownedClose() throws Exception {
      var root = temp.newFolder().toPath();
      var directory = WebDriverSessionProvider.scratchDirectory(root, "existing");
      Files.createDirectories(directory);
      var marker = directory.resolve("not-owned.txt");
      Files.writeString(marker, "retain");
      var provider = WebDriverSessionProvider.robot();
      assertThrows(SecurityException.class, () -> provider.open(root, "existing"));
      provider.close(root, "existing", null);
      assertEquals("retain", Files.readString(marker));
   }

   @Test public void symlinkedRunsCannotOpenOrDeleteOutsideWorkspace() throws Exception {
      var root = temp.newFolder().toPath();
      var outside = temp.newFolder().toPath();
      Files.createSymbolicLink(root.resolve("runs"), outside);
      var scratch = WebDriverSessionProvider.scratchDirectory(root, "linked");
      Files.createDirectories(scratch);
      Files.writeString(scratch.resolve("retain"), "foreign");
      var provider = WebDriverSessionProvider.robot();
      assertThrows(SecurityException.class, () -> provider.open(root, "linked"));
      provider.close(root, "linked", null);
      assertTrue(Files.exists(scratch.resolve("retain")));
   }

   @Test public void internalSymlinkedRunsIsRefusedBeforeCreatingOwnedScratch() throws Exception {
      var root = temp.newFolder().toPath();
      var internal = Files.createDirectory(root.resolve("retained"));
      Files.writeString(internal.resolve("unrelated.txt"), "retain");
      Files.createSymbolicLink(root.resolve("runs"), internal);
      var provider = WebDriverSessionProvider.robot();
      WebDriverSession[] opened = {null};
      try {
         assertThrows(SecurityException.class, () -> opened[0] = provider.open(root, "internal-link"));
      } finally {
         if (opened[0] != null) provider.close(root, "internal-link", opened[0]);
      }
      assertEquals("retain", Files.readString(internal.resolve("unrelated.txt")));
      assertFalse(Files.exists(internal.resolve("web-authoring-browser-internal-link")));
      assertEquals(0, io.karatelabs.ext.robot.RobotFactory.getActiveCount());
   }

   @Test public void ownedProcessCanEscalateAfterGracefulCloseAndWaitForActualExit() throws Exception {
      var process = io.karatelabs.process.ProcessHandle.start(io.karatelabs.process.ProcessBuilder.create().args(java.util.List.of(
         Path.of(System.getProperty("java.home"), "bin/java").toString(), "-cp", System.getProperty("java.class.path"),
         OwnedBrowserSafetyTest.class.getName(), temp.newFolder().getAbsolutePath(), "slow-exit")).logToContext(false).build());
      var owned = java.lang.ProcessHandle.of(process.getPid()).orElseThrow();
      try {
         process.waitForOutput(line -> line.equals("ready"), 5000);
         process.close();
         process.close(true);
         long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
         while (process.isAlive() && System.nanoTime() < deadline) Thread.sleep(20);
         assertFalse("force must escalate the same owned process after gentle close", process.isAlive());
         process.waitSync(1000);
      } finally {
         if (owned.isAlive()) owned.destroyForcibly();
      }
   }

   @Test public void retainedProfileRequiresExactOwnerConfirmationOnEveryCloseRetry() throws Exception {
      Path root = temp.newFolder().toPath();
      var confirmations = new java.util.concurrent.atomic.AtomicInteger();
      var callbacks = new java.util.concurrent.atomic.AtomicInteger();
      var closes = new java.util.concurrent.atomic.AtomicInteger();
      var stopped = new java.util.concurrent.atomic.AtomicBoolean();
      var exited = new java.util.concurrent.atomic.AtomicBoolean();
      Runnable exactOwnerSettlement = () -> {
         confirmations.incrementAndGet();
         if (!exited.get()) throw new IllegalStateException("exact launch owner exit unconfirmed");
      };
      // Reproduce Bot.stop/fireOnDestroy's one-shot callback: stopped is set before the callback,
      // and every subsequent close succeeds as a no-op even if that callback failed.
      var session = (WebDriverSession) java.lang.reflect.Proxy.newProxyInstance(
         getClass().getClassLoader(), new Class<?>[]{WebDriverSession.class}, (proxy, method, args) -> {
            if (!method.getName().equals("close")) throw new AssertionError("unexpected session operation");
            closes.incrementAndGet();
            if (!stopped.getAndSet(true)) { callbacks.incrementAndGet(); exactOwnerSettlement.run(); }
            return null;
         });
      var provider = new OwnedRobotSessionProvider(directory ->
         new OwnedRobotSessionProvider.Launch(session, exactOwnerSettlement));
      assertSame(session, provider.open(root, "retry-owner"));
      Path directory = WebDriverSessionProvider.scratchDirectory(root, "retry-owner");
      Files.writeString(directory.resolve("profile-writer"), "retain until exact owner exits");
      Path unrelated = root.resolve("runs/unrelated.txt"); Files.writeString(unrelated, "retain");
      assertThrows(IllegalStateException.class, () -> provider.close(root, "retry-owner", session));
      assertTrue(stopped.get()); assertEquals(1, callbacks.get()); assertEquals(1, confirmations.get());
      assertTrue(Files.exists(directory.resolve("profile-writer")));
      assertThrows("a successful no-op session close is not exit proof", IllegalStateException.class,
         () -> provider.close(root, "retry-owner", session));
      assertEquals(2, confirmations.get()); assertTrue(Files.exists(directory.resolve("profile-writer")));
      exited.set(true);
      provider.close(root, "retry-owner", session);
      assertEquals(3, confirmations.get()); assertEquals(3, closes.get()); assertEquals(1, callbacks.get());
      assertFalse(Files.exists(directory)); assertEquals("retain", Files.readString(unrelated));
      provider.close(root, "retry-owner", session);
      assertEquals("settled ownership removed only after confirmed exit and cleanup", 3, confirmations.get());
   }

   public static void assertPartialStartupCleanup(Path root) throws Exception {
      Files.createDirectories(root);
      var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(),
         "-cp", System.getProperty("java.class.path"), OwnedBrowserSafetyTest.class.getName(), root.toString(), "failed-start");
      process.environment().remove("KARATE_CDP_URL");
      // Child-only nonexistent display: no display server/configuration is changed, and no existing
      // desktop/browser can be attached. Real Chrome must fail after the owned profile is created.
      process.environment().put("DISPLAY", ":65530");
      process.environment().remove("WAYLAND_DISPLAY");
      process.environment().remove("XDG_RUNTIME_DIR");
      process.environment().put("XDG_SESSION_TYPE", "x11");
      Path output = root.resolve("child.log");
      var child = process.redirectErrorStream(true).redirectOutput(output.toFile()).start();
      try {
         assertTrue("partial-start child must terminate within the launch/cleanup bound", child.waitFor(35, TimeUnit.SECONDS));
         assertEquals(Files.readString(output), 0, child.exitValue());
         assertFalse(Files.exists(WebDriverSessionProvider.scratchDirectory(root, "failed-start")));
      } finally {
         if (child.isAlive()) child.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
      }
   }

   public static void assertOwnedClose(Path root) throws Exception {
      Files.createDirectories(root);
      var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(),
         "-cp", System.getProperty("java.class.path"), OwnedBrowserSafetyTest.class.getName(), root.toString(), "owned-close");
      Path output = root.resolve("child.log");
      var child = process.redirectErrorStream(true).redirectOutput(output.toFile()).start();
      try {
         assertTrue("owned-close child must terminate", child.waitFor(40, TimeUnit.SECONDS));
         assertEquals(Files.readString(output), 0, child.exitValue());
         assertFalse("profile must remain absent even after the child JVM exits", Files.exists(WebDriverSessionProvider.scratchDirectory(root, "owned-close")));
      } finally {
         if (child.isAlive()) child.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
      }
   }

   public static void main(String[] args) throws Exception {
      if (args.length > 1 && args[1].equals("slow-exit")) {
         Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try { new java.util.concurrent.CountDownLatch(1).await(); }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
         }));
         System.out.println("ready");
         new java.util.concurrent.CountDownLatch(1).await();
         return;
      }
      if (args.length > 1 && args[1].equals("owned-close")) {
         var root = Path.of(args[0]);
         var provider = WebDriverSessionProvider.robot();
         var session = provider.open(root, "owned-close");
         var processes = java.lang.ProcessHandle.current().descendants().toList();
         // Kill only the exact browser child launched by this otherwise idle child JVM. Its
         // helpers must still be owned/settled even if the browser dies before provider.close.
         try {
            var browser = java.lang.ProcessHandle.current().children().findFirst().orElseThrow();
            browser.destroyForcibly();
            browser.onExit().get(5, TimeUnit.SECONDS);
         } finally {
            provider.close(root, "owned-close", session);
         }
         var live = processes.stream().filter(java.lang.ProcessHandle::isAlive)
            .filter(handle -> handle.info().command().isPresent()).map(java.lang.ProcessHandle::pid).toList();
         if (!live.isEmpty()) throw new AssertionError("owned browser helpers still running after close: " + live);
         return;
      }
      if (args.length > 1 && args[1].equals("failed-start")) {
         var provider = WebDriverSessionProvider.robot();
         WebDriverSession session = null;
         try {
            session = provider.open(Path.of(args[0]), "failed-start");
            throw new AssertionError("inaccessible child-only desktop unexpectedly launched");
         } catch (RuntimeException expected) {
            if (!expected.getMessage().contains("chrome")) throw expected;
            if (io.karatelabs.ext.robot.RobotFactory.getActiveCount() != 0) throw new AssertionError("partial start registered a live bot");
         } finally {
            if (session != null) provider.close(Path.of(args[0]), "failed-start", session);
         }
         return;
      }
      try {
         WebDriverSessionProvider.robot().open(Path.of(args[0]), "guard");
         throw new AssertionError("ambient browser attachment was not refused");
      } catch (SecurityException expected) {
         if (!expected.getMessage().contains("launch-only")) throw expected;
      }
   }
}
