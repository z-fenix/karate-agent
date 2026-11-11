package io.karatelabs.ext.testflow.automation.web;

import com.sun.net.httpserver.HttpServer;
import io.karatelabs.common.Json;
import io.karatelabs.driver.cdp.CdpDriver;
import io.karatelabs.ext.robot.RobotFactory;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.Test;
import static org.junit.Assert.*;

/** Actual native-host characterization; controlled replacement, no synthetic error or proof. */
public class StaleWaitHostIT {
   @Test public void detachedWaitNodeProducesNativeCdpErrorInOwnedSession() throws Exception {
      var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/", exchange -> {
         byte[] html = "<html><title>Stale wait host</title><body><span id='total'>5</span></body></html>".getBytes(StandardCharsets.UTF_8);
         exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
         exchange.sendResponseHeaders(200, html.length);
         try (var output = exchange.getResponseBody()) { output.write(html); }
      });
      server.start();
      Path root = Path.of("target/test-flow-e2e/stale-wait-native", "run-" + UUID.randomUUID()).toAbsolutePath();
      Path scratch = WebDriverSessionProvider.scratchDirectory(root, "native");
      Files.createDirectories(scratch);
      io.karatelabs.ext.robot.Bot bot = null;
      try {
         bot = RobotFactory.createOwned(scratch, null);
         var driver = (CdpDriver) bot.getAgentDriver().getDriver();
         driver.setUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/");
         var client = driver.getCdpClient();
         var document = client.method("DOM.getDocument").send();
         var node = client.method("DOM.querySelector").param("nodeId", document.getResultAsInt("root.nodeId")).param("selector", "#total").send();
         var described = client.method("DOM.describeNode").param("nodeId", node.getResultAsInt("nodeId")).send();
         int backend = described.getResultAsInt("node.backendNodeId");
         var object = client.method("DOM.resolveNode").param("backendNodeId", backend).send();
         var replacement = client.method("Runtime.callFunctionOn").param("objectId", object.getResultAsString("object.objectId"))
            .param("functionDeclaration", "function(){this.replaceWith(this.cloneNode(true)); return this.isConnected;}")
            .param("returnByValue", true).send();
         assertEquals(Boolean.FALSE, replacement.getResultAsBoolean("result.value"));
         var request = client.method("DOM.scrollIntoViewIfNeeded").param("backendNodeId", backend).timeout(2000);
         var response = request.send();
         Files.writeString(root.resolve("native-response.json"), Json.stringifyStrict(Map.of(
            "sessionId", String.valueOf(client.getSessionId()), "request", request.toMap(), "response", response.getRaw(),
            "oldBackendNodeId", backend, "replacement", replacement.getRaw())));
         assertTrue("actual native response must reject detached helper node: " + response.getRaw(), response.isError());
         assertEquals(Integer.valueOf(-32000), response.getErrorCode());
         assertEquals("Node is detached from document", response.getErrorMessage());
         assertEquals("5", driver.text("#total"));
      } finally {
         try {
            if (bot != null) bot.stop();
            WebDriverSessionProvider.deleteOwnedScratch(scratch);
         } finally { server.stop(0); }
      }
   }

   @Test public void unchangedWaitFaultRemainsActiveAcrossNativeInvocations() throws Exception {
      var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/", exchange -> {
         byte[] html = "<html><title>Active wait fault</title><span id='total'>5</span></html>".getBytes(StandardCharsets.UTF_8);
         exchange.getResponseHeaders().set("Content-Type", "text/html; charset=utf-8");
         exchange.sendResponseHeaders(200, html.length);
         try (var output = exchange.getResponseBody()) { output.write(html); }
      });
      server.start();
      Path root = Path.of("target/test-flow-e2e/stale-wait-active", "run-" + UUID.randomUUID()).toAbsolutePath();
      var sessions = new StaleWaitFaultSessions(false);
      WebDriverSession session = null;
      try {
         session = sessions.open(root, "formal-web-active");
         session.go("http://127.0.0.1:" + server.getAddress().getPort() + "/");
         for (int invocation=0; invocation<2; invocation++) {
            try { session.waitFor("#total"); fail("the unchanged helper must remain faulty"); }
            catch (CdpWaitOperation.Failure nativeFailure) {
               var receipt = nativeFailure.observe();
               assertEquals("Node is detached from document", ((Map<?,?>)((Map<?,?>)receipt.get("response")).get("error")).get("message"));
               Files.writeString(root.resolve("native-" + invocation + ".json"), Json.of(receipt).toStringPretty());
            }
            assertEquals("5", session.text("#total"));
         }
         assertEquals(2, sessions.faultInvocations);
      } finally {
         try { if (session != null) sessions.close(root, "formal-web-active", session); }
         finally { server.stop(0); }
      }
   }
}
