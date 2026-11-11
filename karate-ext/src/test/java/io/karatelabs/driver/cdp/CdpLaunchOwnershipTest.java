package io.karatelabs.driver.cdp;

import io.karatelabs.process.ProcessBuilder;
import io.karatelabs.process.ProcessHandle;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.Test;

import static org.junit.Assert.*;

/** Real owned processes, deterministic discovery faults; no browser, port or ambient state. */
public class CdpLaunchOwnershipTest {
   private static ProcessHandle child() {
      var process = ProcessHandle.start(ProcessBuilder.create().args(List.of(
         Path.of(System.getProperty("java.home"), "bin/java").toString(), "-cp",
         System.getProperty("java.class.path"), Child.class.getName())).logToContext(false).build());
      process.waitForOutput("ready"::equals, 5000);
      return process;
   }

   @Test public void noPageTargetRetainsOwnershipUntilForcedChildExit() throws Exception {
      var process = child();
      var owned = java.lang.ProcessHandle.of(process.getPid()).orElseThrow();
      try {
         var failure = assertThrows(RuntimeException.class,
            () -> CdpLauncher.start(process, "127.0.0.1", 1, 1000, launcher -> null));
         assertTrue(failure.getMessage(), failure.getMessage().contains("no page targets"));
         assertFalse("startup must not return failure while its writer is alive", process.isAlive());
         assertNotEquals(-1, process.getExitCode());
      } finally { settle(owned); }
   }

   @Test public void discoveryExceptionPreservesOriginalFailureAfterOwnedChildExit() throws Exception {
      var process = child();
      var owned = java.lang.ProcessHandle.of(process.getPid()).orElseThrow();
      var original = new SecurityException("owned discovery failure");
      try {
         assertSame(original, assertThrows(SecurityException.class,
            () -> CdpLauncher.start(process, "127.0.0.1", 1, 1000, launcher -> { throw original; })));
         assertFalse("exception path retains the same process owner through exit", process.isAlive());
      } finally { settle(owned); }
   }

   @Test public void closeAndWaitStillSettlesAfterAnEarlierCloseRequest() throws Exception {
      var process = child();
      var owned = java.lang.ProcessHandle.of(process.getPid()).orElseThrow();
      try {
         var launcher = CdpLauncher.start(process, "127.0.0.1", 1, 1000, value -> "owned-test-target");
         launcher.close();
         launcher.closeAndWait();
         assertFalse("closed flag is not proof of actual exit", process.isAlive());
         assertNotEquals(-1, process.getExitCode());
      } finally { settle(owned); }
   }

   private static void settle(java.lang.ProcessHandle owned) throws Exception {
      if (owned.isAlive()) owned.destroyForcibly();
      owned.onExit().get(5, TimeUnit.SECONDS);
   }

   public static class Child {
      public static void main(String[] args) throws Exception {
         Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try { new CountDownLatch(1).await(); }
            catch (InterruptedException failure) { Thread.currentThread().interrupt(); }
         }));
         System.out.println("ready");
         new CountDownLatch(1).await();
      }
   }
}
