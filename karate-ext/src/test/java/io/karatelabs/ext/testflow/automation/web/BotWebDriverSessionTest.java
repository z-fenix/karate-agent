package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.js.JavaInvokable;
import io.karatelabs.js.Terms;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * The production driver adapter must use the real BotDriver DOM/text verbs and must not depend on
 * {@code look()} interactables for value-only regions.
 */
public class BotWebDriverSessionTest {

   private static final byte[] PNG = Base64.getDecoder().decode(
      "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   @Test
   public void textReadsValueOnlyRegionThatLookNeverLists() throws Exception {
      DriverSurface surface = new DriverSurface();
      WebDriverSession session = BotWebDriverSession.of(surface);

      assertTrue(session.elements().stream()
         .noneMatch(element -> "#order-status".equals(element.get("locator"))));
      assertEquals("Refunded", session.text("#order-status"));

      Workspace workspace = Workspace.create(temp.newFolder("flow").toPath(), "flow-1");
      CanonicalCase testCase = WebFixtures.approvedCase();
      WebBrowserChannel.PageEvidence page = WebBrowserChannel.PageEvidence.capture(session, workspace,
         testCase, WebFixtures.defaultPolicy(),
         WebBrowserChannel.approvedAssertions(testCase));

      assertEquals("Refunded", page.texts().get(WebFixtures.ASSERTION_1));
      assertEquals(WebFixtures.LOCATOR_1, page.locators().get(WebFixtures.ASSERTION_1));
      assertEquals("$124.00", page.texts().get(WebFixtures.ASSERTION_2));
   }

   @Test
   public void resetIsReportedCleanOnlyAfterTheDriverResetSucceeds() {
      DriverSurface surface = new DriverSurface();
      WebDriverSession session = BotWebDriverSession.of(surface);
      JavaInvokable reset = (JavaInvokable) session.jsGet("reset");
      reset.invoke(new Object[0]);
      assertTrue(session.resetCalled());
      assertEquals("", session.resetFailure());

      DriverSurface failing = new DriverSurface();
      failing.resetThrows = true;
      WebDriverSession broken = BotWebDriverSession.of(failing);
      assertThrows(IllegalStateException.class,
         () -> ((JavaInvokable) broken.jsGet("reset")).invoke(new Object[0]));
      assertFalse(broken.resetCalled());
      assertEquals("reset failed", broken.resetFailure());
   }

   @Test
   public void screenshotIsWrittenOnlyInsideTheRequestedCaptureDirectory() throws Exception {
      DriverSurface surface = new DriverSurface();
      WebDriverSession session = BotWebDriverSession.of(surface);
      Workspace workspace = Workspace.create(temp.newFolder("shots").toPath(), "flow-1");

      ArtifactRef ref = session.screenshot(workspace,
         "runs/capture-1/screenshots/ASSERT-001.png", "ASSERT-001 WEB-001");

      assertEquals("runs/capture-1/screenshots/ASSERT-001.png", ref.path());
      assertTrue(Files.isRegularFile(workspace.resolve(ref.path())));
   }

   /** A surface shaped exactly like the real BotDriver verbs and look element payload. */
   private static final class DriverSurface implements BotWebDriverSession.Surface {
      private String url = "about:blank";
      private Path screenshotsDir;
      private boolean resetThrows;

      @Override
      public String provider() {
         return "cdp";
      }

      @Override
      public Object jsGet(String name) {
         return switch (name) {
            case "go" -> (JavaInvokable) args -> {
               url = String.valueOf(args[0]);
               return Map.of("url", url);
            };
            case "wait" -> (JavaInvokable) args -> {
               if (!"#order-status".equals(args[0])
                  && !"[data-testid=order-total]".equals(args[0])) {
                  throw new IllegalStateException("no element: " + args[0]);
               }
               return true;
            };
            case "text" -> (JavaInvokable) args -> {
               String locator = String.valueOf(args[0]);
               if ("#order-status".equals(locator)) {
                  return "Refunded";
               }
               if ("[data-testid=order-total]".equals(locator)) {
                  return "$124.00";
               }
               throw new IllegalStateException("no element: " + locator);
            };
            case "look" -> (JavaInvokable) args -> {
               Map<String, Object> button = new LinkedHashMap<>();
               button.put("role", "button");
               button.put("name", "Pay now");
               button.put("locator", "#pay");
               button.put("actions", List.of("click"));
               return Map.of("url", url, "title", "Order ORD-001",
                  "elements", List.of(button), "text", List.of("Paid"));
            };
            case "reset" -> (JavaInvokable) args -> {
               if (resetThrows) {
                  throw new IllegalStateException("reset failed");
               }
               url = "about:blank";
               return Map.of("url", url);
            };
            case "screenshot" -> (JavaInvokable) args -> {
               try {
                  Files.createDirectories(screenshotsDir);
                  Files.write(screenshotsDir.resolve("capture.png"), PNG);
               } catch (IOException e) {
                  throw new IllegalStateException(e);
               }
               return Map.of("filename", "capture.png");
            };
            default -> Terms.UNDEFINED;
         };
      }

      @Override
      public Object evalDirect(String expression) {
         return switch (expression) {
            case "location.href" -> url;
            case "document.title" -> "Order ORD-001";
            case "document.documentElement.outerHTML" -> WebFixtures.defaultDom();
            default -> "";
         };
      }

      @Override
      public Collection<String> jsKeys() {
         return List.of("go", "wait", "text", "look", "reset", "screenshot");
      }

      @Override
      public void setScreenshotsDir(Path directory) {
         this.screenshotsDir = directory;
      }
   }
}
