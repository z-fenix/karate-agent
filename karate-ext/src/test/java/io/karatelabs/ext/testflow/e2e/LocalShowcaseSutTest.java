package io.karatelabs.ext.testflow.e2e;

import io.karatelabs.common.Json;
import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import org.junit.Test;

import static org.junit.Assert.*;

/** Fixture checks only. These requests are not authoring/formal evidence or product acceptance. */
public class LocalShowcaseSutTest {
   @Test
   public void fixtureServesTheDocumentedGreenBoundaryNegativeAndDeliberateRedResponses() throws Exception {
      try (var sut = new LocalShowcaseSut()) {
         assertEquals(List.of(), sut.requests());
         Response red = get(sut.origin() + "/api/sum?a=2&b=3");
         assertEquals(200, red.status());
         assertEquals(Map.of("code", 0, "total", 4), Json.parseStrict(red.body()));
         Response boundary = get(sut.origin() + "/api/sum?a=0&b=0");
         assertEquals(200, boundary.status());
         assertEquals(Map.of("code", 0, "total", 0), Json.parseStrict(boundary.body()));
         Response invalid = get(sut.origin() + "/api/sum");
         assertEquals(400, invalid.status());
         assertEquals(Map.of("code", 4001, "error", "missing"), Json.parseStrict(invalid.body()));
         Response page = get(sut.origin() + "/showcase");
         assertEquals(200, page.status());
         try (var in = getClass().getResourceAsStream("/test-flow-e2e/showcase.html")) {
            assertNotNull(in);
            assertEquals(new String(in.readAllBytes(), StandardCharsets.UTF_8), page.body());
         }
         assertEquals(List.of("GET /api/sum?a=2&b=3", "GET /api/sum?a=0&b=0", "GET /api/sum", "GET /showcase"), sut.requests());
      }
   }

   @Test
   public void fixtureReleasesItsOwnedListenerEvenWhenTheTestBodyFails() throws Exception {
      var sut = new LocalShowcaseSut();
      String origin = sut.origin();
      assertThrows("sentinel body failure", IllegalStateException.class, () -> {
         try (sut) {
            assertEquals(200, get(origin + "/showcase").status());
            throw new IllegalStateException("sentinel");
         }
      });
      assertThrows("closed owned listener must not continue serving", IOException.class,
         () -> get(origin + "/showcase"));
   }

   private static Response get(String url) throws IOException {
      var connection = (HttpURLConnection) URI.create(url).toURL().openConnection(Proxy.NO_PROXY);
      connection.setConnectTimeout(2000);
      connection.setReadTimeout(2000);
      connection.setInstanceFollowRedirects(false);
      try {
         int status = connection.getResponseCode();
         try (var input = status >= 400 ? connection.getErrorStream() : connection.getInputStream()) {
            return new Response(status, new String(input.readAllBytes(), StandardCharsets.UTF_8));
         }
      } finally {
         connection.disconnect();
      }
   }

   private record Response(int status, String body) { }
}
