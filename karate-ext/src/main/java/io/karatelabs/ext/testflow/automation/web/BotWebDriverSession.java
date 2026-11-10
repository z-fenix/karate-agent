package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.driver.cdp.CdpDriver;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.robot.Bot;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.js.JavaInvokable;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Production driver session backed by an existing Robot {@link Bot}/{@code BotDriver}.
 *
 * <p>It performs real navigation, DOM/element reads and PNG screenshots through the existing
 * {@code bot.*} JSAPI. It borrows the bot and never destroys it.</p>
 */
public final class BotWebDriverSession implements WebDriverSession {

   private final Bot bot;
   private boolean resetCalled;

   private BotWebDriverSession(Bot bot) {
      this.bot = Objects.requireNonNull(bot, "bot");
   }

   public static WebDriverSession of(Bot bot) {
      return new BotWebDriverSession(bot);
   }

   @Override
   public String provider() {
      return bot.getAgentDriver().getDriver() instanceof CdpDriver ? "cdp" : "w3c";
   }

   @Override
   public String url() {
      return script("location.href");
   }

   @Override
   public String title() {
      return script("document.title");
   }

   @Override
   public String dom() {
      return script("document.documentElement.outerHTML");
   }

   @Override
   public List<Map<String, Object>> elements() {
      Object result = invoke("look", Map.of("full", true, "viewport", false));
      if (!(result instanceof Map<?, ?> map)
         || !(map.get("elements") instanceof List<?> list)) {
         return List.of();
      }
      List<Map<String, Object>> elements = new ArrayList<>();
      for (Object item : list) {
         if (item instanceof Map<?, ?> element) {
            Map<String, Object> copy = new LinkedHashMap<>();
            element.forEach((key, value) -> copy.put(String.valueOf(key), value));
            elements.add(copy);
         }
      }
      return List.copyOf(elements);
   }

   @Override
   public void go(String url) {
      invoke("go", url);
   }

   @Override
   public void waitFor(String locator) {
      invoke("wait", locator);
   }

   @Override
   public String text(String locator) {
      Object value = invoke("text", locator);
      return value == null ? "" : String.valueOf(value);
   }

   @Override
   public ArtifactRef screenshot(Workspace workspace, String relative, String title) {
      Path target = workspace.resolve(relative);
      Path directory = target.getParent();
      try {
         Files.createDirectories(directory);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot create screenshot directory", e);
      }
      bot.getAgentDriver().setScreenshotsDir(directory);
      Object result = invoke("screenshot", title);
      if (!(result instanceof Map<?, ?> map) || !(map.get("filename") instanceof String name)) {
         throw new IllegalStateException("the driver did not capture a screenshot");
      }
      Path captured = directory.resolve(name);
      if (!Files.isRegularFile(captured)) {
         throw new IllegalStateException("the driver screenshot file is missing: " + captured);
      }
      try {
         byte[] bytes = Files.readAllBytes(captured);
         ArtifactRef ref = workspace.replaceAtomic(relative, bytes);
         if (!captured.equals(target)) {
            Files.deleteIfExists(captured);
         }
         return ref;
      } catch (IOException e) {
         throw new UncheckedIOException("cannot publish the driver screenshot", e);
      }
   }

   @Override
   public boolean resetCalled() {
      return resetCalled;
   }

   @Override
   public void close() {
      // Borrowed bot: the caller owns its lifecycle.
   }

   @Override
   public Object jsGet(String name) {
      if ("reset".equals(name)) {
         return (JavaInvokable) args -> {
            resetCalled = true;
            return bot.jsGet("reset") instanceof JavaInvokable reset
               ? reset.invoke(args) : null;
         };
      }
      return bot.jsGet(name);
   }

   @Override
   public Collection<String> jsKeys() {
      return bot.jsKeys();
   }

   private Object invoke(String verb, Object... args) {
      Object member = bot.jsGet(verb);
      if (member instanceof JavaInvokable callable) {
         return callable.invoke(args);
      }
      throw new IllegalStateException("the Robot driver has no '" + verb + "' verb");
   }

   private String script(String expression) {
      Object value = bot.evalDirect(expression);
      if (value instanceof Map<?, ?> map && map.get("error") != null) {
         throw new IllegalStateException(String.valueOf(map.get("error")));
      }
      return value == null ? "" : String.valueOf(value);
   }
}
