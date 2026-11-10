package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.ext.robot.Bot;
import io.karatelabs.ext.robot.RobotFactory;
import java.nio.file.Path;

/**
 * Opens the channel-owned desktop driver session used by the production authoring service.
 *
 * <p>The production provider creates an owned Robot {@link Bot} through the existing BotDriver
 * integration. Unit tests may supply a controlled provider through the service's package-private
 * constructor; the {@code ChannelContext} protocol assets are never a driver-trust channel.</p>
 */
@FunctionalInterface
public interface WebDriverSessionProvider {

   WebDriverSession open(Path projectRoot);

   static WebDriverSessionProvider robot() {
      return projectRoot -> {
         Path directory = projectRoot.resolve("runs/web-authoring-browser");
         Bot bot = RobotFactory.createDirect(false, false, directory, null);
         return BotWebDriverSession.owned(bot);
      };
   }
}
