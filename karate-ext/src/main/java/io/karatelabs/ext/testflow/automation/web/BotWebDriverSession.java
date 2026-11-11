package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.driver.cdp.CdpDriver;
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
 * <p>It performs real navigation, DOM reads and PNG screenshots through the existing
 * {@code bot.*} JSAPI. Text assertions use the driver's own {@code bot.text(locator)} API, which
 * reads value-only regions that {@code look()} intentionally omits. It borrows the bot and never
 * destroys it unless it was created as an owned session.</p>
 */
public final class BotWebDriverSession implements WebDriverSession {

   /** Minimal driver surface so unit tests can model the real BotDriver verb shape. */
   interface Surface {
      String provider();

      Object jsGet(String name);

      Object evalDirect(String expression);

      Collection<String> jsKeys();

      void setScreenshotsDir(Path directory);
   }

   private final Surface surface;
   private final Bot ownedBot;
   private final CdpWaitOperation waitOperation;
   private boolean resetCalled;
   private String resetFailure = "";

   private BotWebDriverSession(Surface surface, Bot ownedBot) {
      this(surface, ownedBot, null);
   }

   private BotWebDriverSession(Surface surface, Bot ownedBot, CdpWaitOperation waitOperation) {
      this.surface = Objects.requireNonNull(surface, "surface");
      this.ownedBot = ownedBot;
      this.waitOperation = waitOperation;
   }

   // Session-scoped trusted-Java native-operation dependency, never a stage/model capability.
   static WebDriverSession owned(Bot bot, java.util.function.Consumer<CdpWaitOperation.Node> beforeRequest) {
      var driver = (CdpDriver) bot.getAgentDriver().getDriver();
      return new BotWebDriverSession(new BotSurface(bot), bot,
         new CdpWaitOperation(driver.getCdpClient(), beforeRequest));
   }

   public static WebDriverSession of(Bot bot) {
      return new BotWebDriverSession(new BotSurface(Objects.requireNonNull(bot, "bot")), null);
   }

   /** An owned session closes its bot; used by the production authoring service. */
   public static WebDriverSession owned(Bot bot) {
      return new BotWebDriverSession(new BotSurface(Objects.requireNonNull(bot, "bot")), bot);
   }

   /** Package-private test seam: a surface shaped exactly like the real BotDriver verbs. */
   static WebDriverSession of(Surface surface) {
      return new BotWebDriverSession(surface, null);
   }

   @Override
   public String provider() {
      return surface.provider();
   }

   /** Real navigator values observed through the driver; never caller-supplied. */
   @Override
   public Map<String, Object> capabilities() {
      Map<String, Object> values = new LinkedHashMap<>();
      putObserved(values, "userAgent", "navigator.userAgent");
      putObserved(values, "platform", "navigator.platform");
      putObserved(values, "language", "navigator.language");
      putObserved(values, "vendor", "navigator.vendor");
      putObserved(values, "hardwareConcurrency", "navigator.hardwareConcurrency");
      return Map.copyOf(values);
   }

   private void putObserved(Map<String, Object> values, String key, String expression) {
      try {
         String observed = script(expression);
         if (!observed.isBlank()) {
            values.put(key, observed);
         }
      } catch (RuntimeException ignored) {
         // A navigator value the driver cannot expose is simply absent.
      }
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

   /**
    * Interactables only, exactly as the driver's {@code look()} reports them. Assertions never use
    * this as the DOM: value-only regions are read with {@link #text(String)}.
    */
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
      if (waitOperation == null) invoke("wait", locator);
      else waitOperation.waitFor(locator, () -> invoke("wait", locator));
   }

   @Override
   public String text(String locator) {
      Object value = invoke("text", locator);
      return value == null ? "" : String.valueOf(value);
   }

   @Override
   public void act(String locator, String action, String value) {
      if (value == null || value.isEmpty()) {
         invoke("act", locator, action);
      } else {
         invoke("act", locator, action, value);
      }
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
      surface.setScreenshotsDir(directory);
      try {
         Object result = invoke("screenshot", title);
         if (!(result instanceof Map<?, ?> map) || !(map.get("filename") instanceof String name)) {
            throw new IllegalStateException("the driver did not capture a screenshot");
         }
         Path captured = directory.resolve(name).normalize();
         if (!captured.startsWith(directory.normalize()) || !Files.isRegularFile(captured)) {
            throw new IllegalStateException("the driver screenshot file is missing: " + captured);
         }
         byte[] bytes = Files.readAllBytes(captured);
         ArtifactRef ref = workspace.replaceAtomic(relative, bytes);
         if (!captured.equals(target.normalize())) {
            Files.deleteIfExists(captured);
         }
         return ref;
      } catch (IOException e) {
         throw new UncheckedIOException("cannot publish the driver screenshot", e);
      } finally {
         surface.setScreenshotsDir(directory.getParent());
      }
   }

   @Override
   public boolean resetCalled() {
      return resetCalled;
   }

   @Override
   public String resetFailure() {
      return resetFailure;
   }

   @Override
   public void close() {
      if (ownedBot != null) {
         ownedBot.stop();
      }
   }

   @Override
   public Object jsGet(String name) {
      if ("reset".equals(name)) {
         return (JavaInvokable) args -> {
            resetCalled = false;
            resetFailure = "";
            Object reset = surface.jsGet("reset");
            if (!(reset instanceof JavaInvokable callable)) {
               resetFailure = "the Robot driver has no 'reset' verb";
               throw new IllegalStateException(resetFailure);
            }
            Object value;
            try {
               value = callable.invoke(args);
            } catch (RuntimeException e) {
               resetFailure = e.getMessage() == null ? e.getClass().getSimpleName()
                  : e.getMessage();
               throw e;
            }
            if (value instanceof Map<?, ?> map && map.get("error") != null) {
               resetFailure = String.valueOf(map.get("error"));
               throw new IllegalStateException(resetFailure);
            }
            resetCalled = true;
            return value;
         };
      }
      return surface.jsGet(name);
   }

   @Override
   public Collection<String> jsKeys() {
      return surface.jsKeys();
   }

   private Object invoke(String verb, Object... args) {
      Object member = surface.jsGet(verb);
      if (member instanceof JavaInvokable callable) {
         return callable.invoke(args);
      }
      throw new IllegalStateException("the Robot driver has no '" + verb + "' verb");
   }

   private String script(String expression) {
      Object value = surface.evalDirect(expression);
      if (value instanceof Map<?, ?> map && map.get("error") != null) {
         throw new IllegalStateException(String.valueOf(map.get("error")));
      }
      return value == null ? "" : String.valueOf(value);
   }

   private static final class BotSurface implements Surface {
      private final Bot bot;

      private BotSurface(Bot bot) {
         this.bot = bot;
      }

      @Override
      public String provider() {
         return bot.getAgentDriver().getDriver() instanceof CdpDriver ? "cdp" : "w3c";
      }

      @Override
      public Object jsGet(String name) {
         return bot.jsGet(name);
      }

      @Override
      public Object evalDirect(String expression) {
         return bot.evalDirect(expression);
      }

      @Override
      public Collection<String> jsKeys() {
         return bot.jsKeys();
      }

      @Override
      public void setScreenshotsDir(Path directory) {
         bot.getAgentDriver().setScreenshotsDir(directory);
      }
   }
}
