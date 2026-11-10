package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.js.JavaInvokable;
import io.karatelabs.js.SimpleObject;
import io.karatelabs.js.Terms;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Controlled driver session for unit tests. It implements the same {@link WebDriverSession}
 * interface as the production {@link BotWebDriverSession}, so the channel exercises the real
 * Check.run replay path without an external browser.
 */
class FakeWebDriverSession implements WebDriverSession {

   private static final byte[] PNG = java.util.Base64.getDecoder().decode(
      "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");

   private final String target;
   private final String dom;
   private final Map<String, String> locators;
   private final Map<String, String> elementTexts;
   private final Map<String, String> actualTexts;
   private final boolean reachesTarget;
   private final String provider;
   private final boolean png;
   private boolean escapeScreenshot;
   private boolean foreignScreenshot;
   private boolean resetThrows;
   private String currentUrl = "about:blank";
   private boolean resetCalled;
   private String resetFailure = "";
   int domReads;
   int detailVersion;
   private final List<String> acted = new ArrayList<>();

   FakeWebDriverSession(String target, String dom, Map<String, String> locators,
                        Map<String, String> elementTexts, Map<String, String> actualTexts,
                        boolean reachesTarget, String provider) {
      this(target, dom, locators, elementTexts, actualTexts, reachesTarget, provider, true);
   }

   FakeWebDriverSession(String target, String dom, Map<String, String> locators,
                        Map<String, String> elementTexts, Map<String, String> actualTexts,
                        boolean reachesTarget, String provider, boolean png) {
      this.target = target;
      this.dom = dom;
      this.locators = Map.copyOf(locators);
      this.elementTexts = Map.copyOf(elementTexts);
      this.actualTexts = Map.copyOf(actualTexts);
      this.reachesTarget = reachesTarget;
      this.provider = provider;
      this.png = png;
      this.escapeScreenshot = false;
   }

   static FakeWebDriverSession escapingScreenshot() {
      FakeWebDriverSession session = new FakeWebDriverSession(WebFixtures.PAGE_URL,
         WebFixtures.defaultDom(), WebFixtures.defaultLocators(), WebFixtures.defaultTexts(),
         WebFixtures.defaultTexts(), true, "cdp");
      session.escapeScreenshot = true;
      return session;
   }

   static FakeWebDriverSession foreignScreenshot() {
      FakeWebDriverSession session = new FakeWebDriverSession(WebFixtures.PAGE_URL,
         WebFixtures.defaultDom(), WebFixtures.defaultLocators(), WebFixtures.defaultTexts(),
         WebFixtures.defaultTexts(), true, "cdp");
      session.foreignScreenshot = true;
      return session;
   }

   static FakeWebDriverSession throwingReset() {
      FakeWebDriverSession session = valid();
      session.resetThrows = true;
      return session;
   }

   /** A dynamic page whose DOM/text change between reads; capture must happen exactly once. */
   static FakeWebDriverSession dynamicPage() {
      return new FakeWebDriverSession(WebFixtures.PAGE_URL,
         WebFixtures.defaultDom(), WebFixtures.defaultLocators(), WebFixtures.defaultTexts(),
         WebFixtures.defaultTexts(), true, "cdp") {
         @Override
         public String dom() {
            this.domReads++;
            this.detailVersion++;
            return WebFixtures.defaultDom().replace(">Paid<", ">Paid-v" + this.detailVersion + "<");
         }

         @Override
         public String text(String locator) {
            String value = super.text(locator);
            return WebFixtures.LOCATOR_1.equals(locator) ? "Paid-v" + this.detailVersion : value;
         }
      };
   }

   int domReads() {
      return domReads;
   }

   static FakeWebDriverSession nonPng() {
      return new FakeWebDriverSession(WebFixtures.PAGE_URL, WebFixtures.defaultDom(),
         WebFixtures.defaultLocators(), WebFixtures.defaultTexts(), WebFixtures.defaultTexts(),
         true, "cdp", false);
   }

   static FakeWebDriverSession valid() {
      return new FakeWebDriverSession(WebFixtures.PAGE_URL, WebFixtures.defaultDom(),
         WebFixtures.defaultLocators(), WebFixtures.defaultTexts(), WebFixtures.defaultTexts(),
         true, "cdp");
   }

   /** Navigation resets Pending; click #reveal changes the live DOM/text to Paid. */
   static FakeWebDriverSession stateChangingRecordingPage() {
      Map<String, String> locators = new LinkedHashMap<>(WebFixtures.defaultLocators());
      locators.put("reveal", "#reveal");
      Map<String, String> texts = new LinkedHashMap<>(WebFixtures.defaultTexts());
      texts.put(WebFixtures.ASSERTION_1, "Pending");
      texts.put("reveal", "Reveal");
      String initialDom = WebFixtures.defaultDom().replace(">Paid<", ">Pending<")
         .replace("</body>", "<button id=\"reveal\">Reveal</button></body>");
      return new FakeWebDriverSession(WebFixtures.PAGE_URL, initialDom, locators, texts, texts,
         true, "cdp") {
         private boolean revealed;

         @Override
         public void go(String url) {
            revealed = false;
            super.go(url);
         }

         @Override
         public void act(String locator, String action, String value) {
            super.act(locator, action, value);
            if ("#reveal".equals(locator) && "click".equals(action)) {
               revealed = true;
            }
         }

         @Override
         public String dom() {
            String value = super.dom();
            return revealed ? value.replace(">Pending<", ">Paid<") : value;
         }

         @Override
         public String text(String locator) {
            return revealed && WebFixtures.LOCATOR_1.equals(locator) ? "Paid" : super.text(locator);
         }
      };
   }

   static FakeWebDriverSession actualText(String assertionId, String actual) {
      Map<String, String> actuals = new LinkedHashMap<>(WebFixtures.defaultTexts());
      actuals.put(assertionId, actual);
      String dom = assertionId.equals(WebFixtures.ASSERTION_1)
         ? WebFixtures.defaultDom().replace(">Paid<", ">" + actual + "<")
         : WebFixtures.defaultDom().replace(">$124.00<", ">" + actual + "<");
      return new FakeWebDriverSession(WebFixtures.PAGE_URL, dom,
         WebFixtures.defaultLocators(), WebFixtures.defaultTexts(), actuals, true, "cdp");
   }

   static FakeWebDriverSession missingElements() {
      return new FakeWebDriverSession(WebFixtures.PAGE_URL, WebFixtures.defaultDom(),
         Map.of(), Map.of(), Map.of(), true, "cdp");
   }

   static FakeWebDriverSession missingSecondElement() {
      return new FakeWebDriverSession(WebFixtures.PAGE_URL, WebFixtures.defaultDom(),
         Map.of(WebFixtures.ASSERTION_1, WebFixtures.LOCATOR_1),
         Map.of(WebFixtures.ASSERTION_1, WebFixtures.EXPECTED_1),
         Map.of(WebFixtures.ASSERTION_1, WebFixtures.EXPECTED_1), true, "cdp");
   }

   static FakeWebDriverSession appium() {
      return new FakeWebDriverSession(WebFixtures.PAGE_URL, WebFixtures.defaultDom(),
         WebFixtures.defaultLocators(), WebFixtures.defaultTexts(), WebFixtures.defaultTexts(),
         true, "appium");
   }

   static FakeWebDriverSession navigationMiss() {
      return new FakeWebDriverSession(WebFixtures.PAGE_URL, WebFixtures.defaultDom(),
         WebFixtures.defaultLocators(), WebFixtures.defaultTexts(), WebFixtures.defaultTexts(),
         false, "cdp");
   }

   /** Fails like a crashed/blocked driver when the supplied target is reached. */
   static FakeWebDriverSession failingTarget(String target) {
      return new FakeWebDriverSession(WebFixtures.PAGE_URL, WebFixtures.defaultDom(),
         WebFixtures.defaultLocators(), WebFixtures.defaultTexts(), WebFixtures.defaultTexts(),
         true, "cdp") {
         @Override
         public void go(String url) {
            if (target.equals(url)) {
               throw new IllegalStateException("the driver failed to reach " + url);
            }
            super.go(url);
         }
      };
   }

   /**
    * Product-red replay driver that deletes the saved check immediately after the replay
    * navigation. The deletion happens inside the running replay, after the channel has read the
    * exact check bytes, so a later workspace re-read observes a run that has already completed.
    */
   static FakeWebDriverSession productRedDeletingCheck(Path check,
                                                       AtomicInteger navigations) {
      return new FakeWebDriverSession(WebFixtures.PAGE_URL, WebFixtures.defaultDom(),
         WebFixtures.defaultLocators(), WebFixtures.defaultTexts(), WebFixtures.defaultTexts(),
         true, "cdp") {
         @Override
         public void go(String url) {
            super.go(url);
            navigations.incrementAndGet();
            try {
               Files.deleteIfExists(check);
            } catch (IOException e) {
               throw new UncheckedIOException("cannot delete the replay check", e);
            }
         }

         @Override
         public String text(String locator) {
            return WebFixtures.LOCATOR_1.equals(locator) ? "Refunded" : super.text(locator);
         }
      };
   }

   List<String> actedActions() {
      return List.copyOf(acted);
   }

   @Override
   public String provider() {
      return provider;
   }

   @Override
   public Map<String, Object> capabilities() {
      Map<String, Object> values = new LinkedHashMap<>();
      values.put("browser", "chrome");
      values.put("browserVersion", "120.0.0.0");
      values.put("platform", "Linux");
      values.put("userAgent",
         "Mozilla/5.0 (X11; Linux x86_64) Chrome/120.0.0.0 Safari/537.36");
      return values;
   }

   @Override
   public String url() {
      return currentUrl;
   }

   @Override
   public String title() {
      return "Order ORD-001";
   }

   @Override
   public String dom() {
      domReads++;
      return dom;
   }

   @Override
   public List<Map<String, Object>> elements() {
      List<Map<String, Object>> elements = new ArrayList<>();
      for (Map.Entry<String, String> entry : locators.entrySet()) {
         Map<String, Object> element = new LinkedHashMap<>();
         element.put("locator", entry.getValue());
         element.put("text", elementTexts.getOrDefault(entry.getKey(), ""));
         element.put("name", entry.getKey());
         elements.add(element);
      }
      return List.copyOf(elements);
   }

   @Override
   public void go(String url) {
      currentUrl = reachesTarget ? url : "https://app.example.test/unreached";
   }

   @Override
   public void waitFor(String locator) {
      if (!locators.containsValue(locator)) {
         throw new IllegalStateException("unknown locator: " + locator);
      }
   }

   @Override
   public String text(String locator) {
      for (Map.Entry<String, String> entry : locators.entrySet()) {
         if (entry.getValue().equals(locator)) {
            return actualTexts.get(entry.getKey());
         }
      }
      throw new IllegalStateException("unknown locator: " + locator);
   }

   @Override
   public void act(String locator, String action, String value) {
      if (!locators.containsValue(locator)) {
         throw new IllegalStateException("unknown locator: " + locator);
      }
      acted.add(action + " " + locator + (value == null || value.isEmpty() ? "" : " " + value));
   }

   @Override
   public ArtifactRef screenshot(Workspace workspace, String relative, String title) {
      String path = escapeScreenshot ? "../escape.png"
         : foreignScreenshot ? "runs/other-capture/screenshots/other.png" : relative;
      workspace.replaceAtomic(foreignScreenshot
         ? "runs/other-capture/screenshots/other.png" : relative,
         png ? PNG : "not an image".getBytes(StandardCharsets.UTF_8));
      byte[] bytes = read(workspace, foreignScreenshot
         ? "runs/other-capture/screenshots/other.png" : relative);
      return new ArtifactRef(path, Sha256.a(bytes), bytes.length);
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
   }

   @Override
   public Object jsGet(String name) {
      return switch (name) {
         case "go" -> (JavaInvokable) args -> {
            go(string(args, 0));
            return Map.of("url", currentUrl);
         };
         case "wait" -> (JavaInvokable) args -> {
            waitFor(string(args, 0));
            return true;
         };
         case "text" -> (JavaInvokable) args -> text(string(args, 0));
         case "screenshot" -> (JavaInvokable) args -> Map.of("captured", true);
         case "reset" -> (JavaInvokable) args -> {
            resetCalled = false;
            resetFailure = "";
            if (resetThrows) {
               resetFailure = "reset failed";
               throw new IllegalStateException(resetFailure);
            }
            resetCalled = true;
            currentUrl = "about:blank";
            return Map.of("url", currentUrl);
         };
         case "act" -> (JavaInvokable) args -> {
            act(string(args, 0), string(args, 1), string(args, 2));
            return Map.of("ok", true);
         };
         case "look" -> (JavaInvokable) args -> Map.of("url", currentUrl,
            "title", title(), "elements", elements());
         default -> Terms.UNDEFINED;
      };
   }

   @Override
   public Collection<String> jsKeys() {
      return List.of("go", "wait", "text", "screenshot", "reset", "act", "look");
   }

   private static String string(Object[] args, int index) {
      return index < args.length && args[index] != null ? String.valueOf(args[index]) : "";
   }

   private static byte[] read(Workspace workspace, String relative) {
      try {
         return Files.readAllBytes(workspace.resolve(relative));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }
}
