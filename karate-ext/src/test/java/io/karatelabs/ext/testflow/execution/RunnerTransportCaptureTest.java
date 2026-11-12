package io.karatelabs.ext.testflow.execution;

import com.sun.net.httpserver.HttpServer;
import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Actual native producer tests; no constructed RunRecord or synthetic positive Throwable. */
public class RunnerTransportCaptureTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();

   @Test public void refusedRequestCapturesActualTypedCauseWithoutRetryOrBusinessPromotion() throws Exception {
      var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.start(); String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/one"; server.stop(0);
      Path project = temp.newFolder().toPath();
      var run = execute(project, url, "", "* status 200\n");
      var receipt = receipt(project, run.runId());
      assertEquals("connection-refused", receipt.get("condition"));
      assertEquals(List.of("HTTP_ENTER", "ERROR", "FEATURE_EXIT", "SUITE_EXIT"), receipt.get("sequence"));
      assertTrue(((List<?>) receipt.get("causeTypes")).contains("org.apache.hc.client5.http.HttpHostConnectException"));
      assertEquals("io.karatelabs.http.ApacheHttpClient", receipt.get("httpClientClass"));
      assertEquals(false, receipt.get("businessObserved"));
      assertEquals(url, receipt.get("url")); assertEquals("GET", receipt.get("method"));
      var evidence = new KarateRunGateway(project).readEvidence(run.runId());
      assertEquals("unsupported", evidence.origin()); assertFalse(evidence.target().navigationReached());
      assertTrue(evidence.assertions().stream().noneMatch(a -> a.executed()));
      assertEquals(1, run.failed());
   }

   @Test public void completed500CannotBecomeUnavailableEvenWithMisleadingResponseText() throws Exception {
      var calls = new AtomicInteger();
      var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/one", exchange -> {
         calls.incrementAndGet(); byte[] bytes = "HttpHostConnectException: connection refused".getBytes(java.nio.charset.StandardCharsets.UTF_8);
         exchange.sendResponseHeaders(500, bytes.length); exchange.getResponseBody().write(bytes); exchange.close();
      });
      server.start();
      try {
         Path project = temp.newFolder().toPath();
         var run = execute(project, "http://127.0.0.1:" + server.getAddress().getPort() + "/one", "", "* status 200\n");
         var receipt = receipt(project, run.runId());
         assertEquals("unsupported", receipt.get("condition"));
         assertTrue(((List<?>) receipt.get("sequence")).contains("HTTP_EXIT"));
         assertFalse(((List<?>) receipt.get("causeTypes")).contains("org.apache.hc.client5.http.HttpHostConnectException"));
         assertEquals(1, calls.get());
      } finally { server.stop(0); }
   }

   @Test public void scriptErrorNamingConnectExceptionWithoutAttemptCreatesNoTransportReceipt() throws Exception {
      Path project = temp.newFolder().toPath();
      var run = execute(project, "http://127.0.0.1:1/never-contacted", "* assert false // java.net.ConnectException: connection refused\n", "* status 200\n");
      assertEquals(1, run.failed());
      assertFalse(Files.exists(project.resolve("runs/" + run.runId() + "/testflow-native-transport.json")));
      assertEquals("unsupported", new KarateRunGateway(project).readEvidence(run.runId()).origin());
   }

   @Test public void captureCannotRebindPriorSuiteFactsToANewRun() throws Exception {
      var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      server.start(); String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/one"; server.stop(0);
      Path project = temp.newFolder().toPath(); Path source = project.resolve("one.feature");
      Files.writeString(source, "Feature: one\n@scenario=one @assertion=A1\nScenario: one\n* url '" + url + "'\n* method get\n* status 200\n");
      String digest = Sha256.a(Files.readAllBytes(source));
      var adapter = new RunnerFormalObservationAdapter(project, digest, "a".repeat(64), "local", "rest", List.of("127.0.0.1"), List.of("http"), url, "authoring", "authoring");
      var gateway = new KarateRunGateway(project, adapter);
      var request = SuiteRequest.builder().paths(source.toString()).caseId("ONE").sourceDigest(digest).approvedCaseDigest("a".repeat(64)).origin("authoring").mode("authoring").build();
      var first = gateway.suite(request); var second = gateway.suite(request);
      assertNotEquals(first.runId(), second.runId());
      assertEquals("connection-refused", receipt(project, first.runId()).get("condition"));
      assertEquals("unsupported", receipt(project, second.runId()).get("condition"));
   }

   @Test public void typedTimeoutBaseConnectAndContradictoryCauseChainsCannotBecomeRefusal() throws Exception {
      var timeout = new org.apache.hc.client5.http.ConnectTimeoutException("negative fixture");
      timeout.initCause(new java.net.ConnectException("negative fixture"));
      var contradictory = new org.apache.hc.client5.http.HttpHostConnectException("negative fixture");
      contradictory.initCause(new java.net.SocketTimeoutException("negative fixture"));
      var deep = new org.apache.hc.client5.http.HttpHostConnectException("negative fixture");
      Throwable tail = new java.net.SocketTimeoutException("negative fixture");
      for (int i = 0; i < 10; i++) tail = new RuntimeException(tail);
      deep.initCause(tail);
      for (Throwable nativeCause : List.of(timeout, new java.net.ConnectException("negative fixture"), contradictory, deep)) {
         var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
         server.start(); String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/one"; server.stop(0);
         Path project = temp.newFolder().toPath(); Path file = project.resolve("one.feature");
         byte[] source = ("Feature: one\n@scenario=one @assertion=A1\nScenario: one\n* url '" + url + "'\n* method get\n* status 200\n").getBytes(java.nio.charset.StandardCharsets.UTF_8);
         Files.write(file, source); String digest = Sha256.a(source);
         var capture = new RunnerFormalObservationAdapter(project, digest, "a".repeat(64), "local", "rest", List.of("127.0.0.1"), List.of("http"), url, "authoring", "authoring");
         var nativeRunner = new io.karatelabs.ext.max.jsapi.Runner(project).withRunListener(event -> {
            // Negative-only native event fixture, not positive authority or a real timeout probe.
            if (event instanceof io.karatelabs.core.ErrorRunEvent error)
               return capture.onEvent(io.karatelabs.core.ErrorRunEvent.of(new RuntimeException(nativeCause), error.scenarioRuntime()));
            return capture.onEvent(event);
         });
         var result = (Map<?, ?>) ((io.karatelabs.js.JavaInvokable) nativeRunner.jsGet("suite")).invoke(file.toString(), Map.of());
         var request = SuiteRequest.builder().paths(file.toString()).caseId("ONE").sourceDigest(digest).origin("authoring").mode("authoring").build();
         var receipt = capture.transportReceipt(request, String.valueOf(result.get("runId")), source);
         assertEquals(nativeCause.getClass().getName() + receipt, "unsupported", receipt.get("condition"));
      }
   }

   private RunRecord execute(Path project, String url, String before, String after) throws Exception {
      String source = "Feature: native transport\n@scenario=one @assertion=A1\nScenario: one\n" + before + "* url '" + url + "'\n* method get\n" + after;
      Path file = project.resolve("one.feature"); Files.writeString(file, source);
      String digest = Sha256.a(Files.readAllBytes(file));
      var adapter = new RunnerFormalObservationAdapter(project, digest, "a".repeat(64), "local", "rest",
         List.of("127.0.0.1"), List.of("http"), url, "authoring", "authoring");
      return new KarateRunGateway(project, adapter).suite(SuiteRequest.builder().paths(file.toString()).caseId("ONE")
         .sourceDigest(digest).approvedCaseDigest("a".repeat(64)).origin("authoring").mode("authoring").target(url).provider("rest").environment("local").build());
   }
   @SuppressWarnings("unchecked") private Map<String, Object> receipt(Path project, String runId) throws Exception {
      return (Map<String, Object>) Json.parseStrict(Files.readString(project.resolve("runs/" + runId + "/testflow-native-transport.json")));
   }
}
