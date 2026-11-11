package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.driver.cdp.CdpDriver;
import io.karatelabs.ext.robot.Bot;
import io.karatelabs.ext.robot.RobotFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.IdentityHashMap;
import java.util.Map;

/** Controlled real-host fault: active for EVERY formal wait, never a one-shot error or proof DTO. */
public final class StaleWaitFaultSessions implements WebDriverSessionProvider {
   private final WebDriverSessionProvider ordinary = WebDriverSessionProvider.robot();
   private record Owned(Path scratch, RobotFactory.OwnedLaunch launch) { }
   private final Map<WebDriverSession, Owned> owned = new IdentityHashMap<>();
   private final boolean nonunique;
   public int faultInvocations;
   public int formalSessions;
   public StaleWaitFaultSessions(boolean nonunique) { this.nonunique = nonunique; }
   @Override public WebDriverSession open(Path root) { return open(root, "single"); }
   @Override public WebDriverSession open(Path root, String batch) {
      if (!batch.startsWith("formal-web-")) return ordinary.open(root, batch);
      formalSessions++;
      Path scratch = WebDriverSessionProvider.scratchDirectory(root, batch);
      try { Files.createDirectories(scratch.getParent()); Files.createDirectory(scratch); }
      catch (java.io.IOException failure) { throw new java.io.UncheckedIOException(failure); }
      Bot bot = null;
      try {
         var launch = RobotFactory.createOwnedLaunch(scratch, null);
         bot = launch.bot();
         var client = ((CdpDriver) bot.getAgentDriver().getDriver()).getCdpClient();
         var session = BotWebDriverSession.owned(bot, node -> {
            faultInvocations++;
            var replaced = client.method("Runtime.callFunctionOn").param("objectId", node.objectId())
               .param("functionDeclaration", nonunique ? "function(){this.replaceWith(this.cloneNode(true),this.cloneNode(true));}" : "function(){this.replaceWith(this.cloneNode(true));}").timeout(1000).send();
            if (replaced.isError()) throw new IllegalStateException("actual fixture replacement failed: " + replaced.getRaw());
         });
         owned.put(session, new Owned(scratch, launch));
         return session;
      } catch (RuntimeException | Error failure) {
         if (failure instanceof io.karatelabs.driver.cdp.CdpLauncher.CleanupIncompleteException) throw failure;
         if (bot != null) bot.stop();
         WebDriverSessionProvider.deleteOwnedScratch(scratch);
         throw failure;
      }
   }
   @Override public void close(Path root, String batch, WebDriverSession session) {
      Owned owner = owned.get(session);
      if (owner == null) { ordinary.close(root, batch, session); return; }
      session.close(); owner.launch().settleExit();
      WebDriverSessionProvider.deleteOwnedScratch(owner.scratch()); owned.remove(session);
   }
}
