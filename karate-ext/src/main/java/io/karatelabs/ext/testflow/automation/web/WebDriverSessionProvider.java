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
      return new WebDriverSessionProvider() {
         @Override
         public WebDriverSession open(Path projectRoot) {
            return open(projectRoot, "single");
         }

         @Override
         public WebDriverSession open(Path projectRoot, String batchId) {
            Path directory = scratchDirectory(projectRoot, batchId);
            Bot bot = RobotFactory.createDirect(false, false, directory, null);
            return BotWebDriverSession.owned(bot);
         }

         @Override
         public void close(Path projectRoot, String batchId, WebDriverSession session) {
            try {
               if (session != null) {
                  session.close();
               }
            } finally {
               deleteOwnedScratch(scratchDirectory(projectRoot, batchId));
            }
         }
      };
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
      if (!Files.isDirectory(directory)) {
         return;
      }
      try (Stream<Path> walk = Files.walk(directory)) {
         walk.sorted(Comparator.reverseOrder()).forEach(path -> {
            try {
               Files.deleteIfExists(path);
            } catch (IOException e) {
               LOGGER.debug("could not remove owned Web browser scratch {}: {}",
                  path, e.getMessage());
            }
         });
      } catch (IOException e) {
         LOGGER.debug("could not enumerate owned Web browser scratch {}: {}",
            directory, e.getMessage());
      }
   }
}
