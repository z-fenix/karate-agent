package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.js.SimpleObject;
import java.util.List;
import java.util.Map;

/**
 * The desktop Web driver surface used by the Web channel.
 *
 * <p>The production implementation is {@link BotWebDriverSession}, backed by the existing
 * Robot/{@code BotDriver} integration. Tests may supply a controlled fake behind the same
 * interface; the channel itself never accepts caller-authored DOM/text/provenance maps. Capture
 * navigates the driver, reads its DOM/elements, takes real screenshots and records the reached URL.
 * Replay binds the same session as {@code bot} to the existing restricted {@code Check.run}
 * evaluator with a clean reset.</p>
 */
public interface WebDriverSession extends SimpleObject {

   String provider();

   String url();

   String title();

   String dom();

   List<Map<String, Object>> elements();

   void go(String url);

   void waitFor(String locator);

   String text(String locator);

   /**
    * Executes a recorded human action through the real driver ({@code bot.act}). Recording-backed
    * authoring replays the validated plan through this method; a driver that cannot act fails
    * closed instead of letting the recording become an inert authorization gate.
    */
   default void act(String locator, String action, String value) {
      throw new UnsupportedOperationException("the desktop driver has no act verb");
   }

   ArtifactRef screenshot(Workspace workspace, String relative, String title);

   /** True only after the driver's reset returned successfully. */
   boolean resetCalled();

   /**
    * Values observed from the real driver session (browser name/version, platform, user agent,
    * capabilities). A session that cannot report them returns an empty map; callers must never
    * substitute caller-authored configuration for these observed values.
    */
   default Map<String, Object> capabilities() {
      return Map.of();
   }

   /** The reset failure message, or an empty string when the last reset succeeded. */
   default String resetFailure() {
      return "";
   }

   void close();
}
