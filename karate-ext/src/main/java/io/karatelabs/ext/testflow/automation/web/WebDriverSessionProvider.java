package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.ext.robot.Bot;
import io.karatelabs.ext.robot.RobotFactory;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Opens and owns the desktop driver session used by the production authoring service.
 *
 * <p>The production provider creates an owned Robot {@link Bot} through the existing BotDriver
 * integration in a unique per-batch scratch directory, and removes that owned directory after the
 * batch closes. Unit tests may supply a controlled provider through the service constructor; the
 * {@code ChannelContext} protocol assets are never a driver-trust channel.</p>
 */
@FunctionalInterface
public interface WebDriverSessionProvider {

   Logger LOGGER = LoggerFactory.getLogger(WebDriverSessionProvider.class);
   String SCRATCH_PREFIX = "web-authoring-browser-";

   WebDriverSession open(Path projectRoot);

   /**
    * Batch-aware open. The default keeps the simple single-argument seam used by controlled tests;
    * the production provider overrides it with an isolated scratch directory.
    */
   default WebDriverSession open(Path projectRoot, String batchId) {
      return open(projectRoot);
   }

   /**
    * Closes and cleans up a session owned by this provider. The default closes the session; the
    * production provider also deletes its own per-batch browser run directory.
    */
   default void close(Path projectRoot, String batchId, WebDriverSession session) {
      if (session != null) {
         session.close();
      }
   }

   static WebDriverSessionProvider robot() {
      return new OwnedRobotSessionProvider(directory -> {
         var owner = RobotFactory.createOwnedLaunch(directory, null);
         return new OwnedRobotSessionProvider.Launch(BotWebDriverSession.owned(owner.bot()), owner::settleExit);
      });
   }

   static Path scratchDirectory(Path projectRoot, String batchId) {
      String safe = batchId == null ? "batch" : batchId.replaceAll("[^A-Za-z0-9._-]", "_");
      if (safe.isBlank()) {
         safe = "batch";
      }
      return projectRoot.toAbsolutePath().normalize().resolve("runs")
         .resolve(SCRATCH_PREFIX + safe);
   }

   /** Removes only a directory this provider created; never walks outside the runs store. */
   static void deleteOwnedScratch(Path directory) {
      if (directory == null || directory.getFileName() == null
         || !directory.getFileName().toString().startsWith(SCRATCH_PREFIX)
         || directory.getParent() == null
         || directory.getParent().getFileName() == null
         || !"runs".equals(directory.getParent().getFileName().toString())) {
         return;
      }
      if (Files.isSymbolicLink(directory) || Files.isSymbolicLink(directory.getParent())) {
         throw new SecurityException("owned browser scratch path became symbolic; cleanup refused");
      }
      if (!Files.isDirectory(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
      try {
         if (!directory.getParent().toRealPath().equals(directory.getParent().toAbsolutePath().normalize()))
            throw new SecurityException("owned browser scratch parent became noncanonical; cleanup refused");
      } catch (IOException unavailable) {
         throw new IllegalStateException("owned browser scratch parent unavailable during cleanup", unavailable);
      }
      // Chrome's short-lived owned helpers may finish flushing just after its parent exits.
      // Re-enumerate only this captured directory for at most three seconds, without following links.
      for (int attempt = 0; attempt < 30; attempt++) {
         try (Stream<Path> walk = Files.walk(directory)) {
            walk.sorted(Comparator.reverseOrder()).forEach(path -> {
               try { Files.deleteIfExists(path); }
               catch (IOException pendingFlush) { /* bounded re-enumeration below */ }
            });
         } catch (IOException pendingFlush) { /* bounded re-enumeration below */ }
         if (!Files.exists(directory, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
         try { Thread.sleep(100); }
         catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("owned browser cleanup interrupted", interrupted);
         }
      }
      throw new IllegalStateException("owned browser scratch cleanup did not settle within three seconds");
   }
}

/** Launch-scoped ownership, with a trusted Java settlement dependency, never a model capability. */
final class OwnedRobotSessionProvider implements WebDriverSessionProvider {
   record Launch(WebDriverSession session, Runnable settleExit) { }
   private record Owned(Path directory, Launch launch) { }
   private final java.util.function.Function<Path, Launch> launcher;
   private final java.util.Map<WebDriverSession, Owned> owned =
      java.util.Collections.synchronizedMap(new java.util.IdentityHashMap<>());

   OwnedRobotSessionProvider(java.util.function.Function<Path, Launch> launcher) {
      this.launcher = launcher;
   }

   @Override public WebDriverSession open(Path projectRoot) { return open(projectRoot, "single"); }

   @Override public WebDriverSession open(Path projectRoot, String batchId) {
      String attach = System.getenv("KARATE_CDP_URL");
      if (attach != null && !attach.isBlank())
         throw new SecurityException("launch-only browser refuses ambient CDP attachment");
      Path directory = WebDriverSessionProvider.scratchDirectory(projectRoot, batchId);
      try {
         Path root = projectRoot.toRealPath();
         Files.createDirectories(directory.getParent());
         Path parent = directory.getParent();
         if (Files.isSymbolicLink(parent) || !parent.toRealPath().equals(parent.toAbsolutePath().normalize())
            || !parent.toRealPath().startsWith(root)
            || Files.exists(directory) || Files.isSymbolicLink(directory))
            throw new SecurityException("owned browser scratch must be fresh and confined");
         Files.createDirectory(directory);
      } catch (IOException e) { throw new IllegalStateException("cannot create owned browser scratch", e); }
      try {
         Launch launch = launcher.apply(directory);
         owned.put(launch.session(), new Owned(directory, launch));
         return launch.session();
      } catch (RuntimeException | Error failure) {
         if (!(failure instanceof io.karatelabs.driver.cdp.CdpLauncher.CleanupIncompleteException)) {
            try { WebDriverSessionProvider.deleteOwnedScratch(directory); }
            catch (RuntimeException cleanupFailure) { failure.addSuppressed(cleanupFailure); }
         }
         throw failure;
      }
   }

   @Override public void close(Path projectRoot, String batchId, WebDriverSession session) {
      Owned owner = owned.get(session);
      if (owner == null) return; // A path/batch name alone never establishes ownership.
      session.close();
      // Bot.stop may now be a successful no-op after an earlier callback failed. Only the
      // separately retained exact launcher can affirm exit, on every deletion attempt.
      owner.launch().settleExit().run();
      WebDriverSessionProvider.deleteOwnedScratch(owner.directory());
      owned.remove(session);
   }
}
