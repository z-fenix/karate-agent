package io.karatelabs.ext.testflow.e2e;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.karatelabs.common.Json;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** Real bounded local REST + HTML SUT. Receipts are observations, never formal run evidence. */
final class LocalShowcaseSut implements AutoCloseable {
   private final HttpServer server;
   private final ExecutorService workers;
   private final List<String> requests = new CopyOnWriteArrayList<>();
   private final byte[] html;
   private volatile int boundaryTotal;
   private final java.util.concurrent.atomic.AtomicBoolean closed = new java.util.concurrent.atomic.AtomicBoolean();

   /** Explicit owned-SUT fault, not an execution/evidence hook. Existing fixtures retain zero. */
   void boundaryTotal(int total) { boundaryTotal = total; }

   LocalShowcaseSut() throws IOException {
      try (var in = getClass().getResourceAsStream("/test-flow-e2e/showcase.html")) {
         if (in == null) throw new IOException("missing showcase HTML resource");
         html = in.readAllBytes();
      }
      server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 8);
      workers = Executors.newFixedThreadPool(2, task -> {
         Thread thread = new Thread(task, "test-flow-owned-http");
         thread.setDaemon(true);
         return thread;
      });
      server.setExecutor(workers);
      server.createContext("/", this::serve);
      server.start();
   }

   String origin() { return "http://127.0.0.1:" + server.getAddress().getPort(); }
   List<String> requests() { return List.copyOf(requests); }

   private void serve(HttpExchange exchange) throws IOException {
      requests.add(exchange.getRequestMethod() + " " + exchange.getRequestURI());
      try (exchange) {
         if (!"GET".equals(exchange.getRequestMethod())) {
            reply(exchange, 405, "application/json", "{\"error\":\"method\"}".getBytes(StandardCharsets.UTF_8));
         } else if ("/showcase".equals(exchange.getRequestURI().getPath())) {
            reply(exchange, 200, "text/html; charset=utf-8", html);
         } else if ("/api/sum".equals(exchange.getRequestURI().getPath())) {
            String query = exchange.getRequestURI().getRawQuery();
            if ("a=2&b=3".equals(query)) {
               json(exchange, 200, Map.of("code", 0, "total", 4)); // deliberate local product-red behavior
            } else if ("a=0&b=0".equals(query)) {
               json(exchange, 200, Map.of("code", 0, "total", boundaryTotal));
            } else {
               json(exchange, 400, Map.of("code", 4001, "error", "missing"));
            }
         } else {
            json(exchange, 404, Map.of("error", "notfound"));
         }
      }
   }

   private static void json(HttpExchange exchange, int status, Map<String, Object> value) throws IOException {
      reply(exchange, status, "application/json", Json.of(value).toString().getBytes(StandardCharsets.UTF_8));
   }

   private static void reply(HttpExchange exchange, int status, String type, byte[] bytes) throws IOException {
      exchange.getResponseHeaders().set("Content-Type", type);
      exchange.getResponseHeaders().set("Cache-Control", "no-store");
      exchange.sendResponseHeaders(status, bytes.length);
      exchange.getResponseBody().write(bytes);
   }

   @Override public void close() throws InterruptedException {
      if (!closed.compareAndSet(false, true)) return;
      server.stop(0);
      workers.shutdownNow();
      if (!workers.awaitTermination(5, TimeUnit.SECONDS)) {
         throw new IllegalStateException("owned HTTP workers did not terminate");
      }
   }
}
