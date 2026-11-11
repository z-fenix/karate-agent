package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.driver.cdp.CdpClient;
import io.karatelabs.driver.cdp.CdpResponse;
import io.karatelabs.ext.common.Sha256;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/** Session-owned native wait observation, not a JS/stage proof interface. */
final class CdpWaitOperation {
   record Node(int backendNodeId, String objectId) { }

   private final CdpClient client;
   private final String connectionId = UUID.randomUUID().toString();
   private final Consumer<Node> beforeRequest;
   private final List<Map<String, Object>> hostTrace = new ArrayList<>();

   CdpWaitOperation(CdpClient client, Consumer<Node> beforeRequest) {
      this.client = client;
      this.beforeRequest = beforeRequest;
   }

   void waitFor(String selector, Runnable ordinaryWait) {
      ordinaryWait.run();
      if (beforeRequest == null) return; // Ordinary production Robot behavior is unchanged.
      var frame = frame();
      var document = send("DOM.getDocument", Map.of());
      var selected = send("DOM.querySelector", Map.of(
         "nodeId", document.getResultAsInt("root.nodeId"), "selector", selector));
      var described = send("DOM.describeNode", Map.of("nodeId", selected.getResultAsInt("nodeId")));
      int backend = described.getResultAsInt("node.backendNodeId");
      var resolved = send("DOM.resolveNode", Map.of("backendNodeId", backend));
      Node node = new Node(backend, resolved.getResultAsString("object.objectId"));
      beforeRequest.accept(node); // Immutable trusted-Java fault seam, below the native producer.
      var request = client.method("DOM.scrollIntoViewIfNeeded").param("backendNodeId", backend).timeout(2000);
      var response = request.send();
      hostTrace.add(Map.of("request", request.toMap(), "response", response.getRaw(), "connectionId", connectionId));
      if (response.isError()) {
         throw new Failure(this, selector, node, frame, document.getResultAsInt("root.backendNodeId"),
            request.toMap(), response.getRaw());
      }
   }

   private CdpResponse send(String method, Map<String, Object> params) {
      var request = client.method(method).params(params).timeout(1000);
      var response = request.send();
      hostTrace.add(Map.of("request", request.toMap(), "response", response.getRaw(), "connectionId", connectionId));
      if (response.isError()) throw new IllegalStateException("native wait observation failed: " + response.getRaw());
      return response;
   }

   private Map<String, Object> frame() {
      Map<String, Object> value = send("Page.getFrameTree", Map.of()).getResult("frameTree.frame");
      return Map.of("id", value.get("id"), "loaderId", value.get("loaderId"), "url", value.get("url"));
   }

   private Map<String, Object> sample(String selector) {
      var document = send("DOM.getDocument", Map.of());
      var nodes = send("DOM.querySelectorAll", Map.of(
         "nodeId", document.getResultAsInt("root.nodeId"), "selector", selector));
      List<Number> ids = nodes.getResult("nodeIds");
      Map<String, Object> result = new LinkedHashMap<>();
      result.put("selector", selector);
      result.put("frame", frame());
      result.put("documentBackendNodeId", document.getResultAsInt("root.backendNodeId"));
      result.put("count", ids.size());
      if (ids.size() != 1) return result;
      var described = send("DOM.describeNode", Map.of("nodeId", ids.getFirst().intValue()));
      int backend = described.getResultAsInt("node.backendNodeId");
      var object = send("DOM.resolveNode", Map.of("backendNodeId", backend));
      var read = send("Runtime.callFunctionOn", Map.of("objectId", object.getResultAsString("object.objectId"),
         "functionDeclaration", "function(){return {connected:this.isConnected,text:this.innerText};}", "returnByValue", true));
      Map<String, Object> observed = read.getResult("result.value");
      if (observed == null || read.getResult("exceptionDetails") != null) {
         throw new IllegalStateException("native text read unavailable");
      }
      result.put("backendNodeId", backend);
      result.put("connected", observed.get("connected"));
      result.put("text", observed.get("text"));
      result.put("readResponse", read.getRaw());
      return result;
   }

   /** Only actual native responses construct this type; no public proof-mint constructor. */
   static final class Failure extends RuntimeException {
      private final CdpWaitOperation owner;
      private final String selector;
      private final Node node;
      private final Map<String, Object> frame;
      private final int document;
      private final Map<String, Object> request;
      private final Map<String, Object> response;

      private Failure(CdpWaitOperation owner, String selector, Node node, Map<String, Object> frame,
                      int document, Map<String, Object> request, Map<String, Object> response) {
         super("native wait operation failed: " + response);
         this.owner = owner;
         this.selector = selector;
         this.node = node;
         this.frame = frame;
         this.document = document;
         this.request = Map.copyOf(request);
         this.response = Map.copyOf(response);
      }

      Map<String, Object> observe() {
         Map<String, Object> result = new LinkedHashMap<>();
         result.put("schema", "karate-web-stale-wait-host/v1");
         result.put("operation", "wait");
         result.put("selector", selector);
         result.put("connectionId", owner.connectionId);
         // A direct-page WebSocket has no flattened protocol session ID; the private client
         // connection identity still binds every command and both independent observations.
         result.put("protocolSessionId", owner.client.getSessionId() == null ? "" : owner.client.getSessionId());
         result.put("frame", frame);
         result.put("documentBackendNodeId", document);
         result.put("oldBackendNodeId", node.backendNodeId());
         result.put("oldObjectId", node.objectId());
         result.put("request", request);
         result.put("response", response);
         long start = System.nanoTime();
         try {
            var detached = owner.send("Runtime.callFunctionOn", Map.of("objectId", node.objectId(),
               "functionDeclaration", "function(){return this.isConnected;}", "returnByValue", true));
            result.put("oldConnectedResponse", detached.getRaw());
            // No expected text participates in selection. These are troubleshooting reads,
            // not substitutes for the still-unexecuted approved business assertion.
            result.put("observations", List.of(owner.sample(selector), owner.sample(selector)));
            var dom = owner.send("Runtime.evaluate", Map.of(
               "expression", "document.documentElement.outerHTML", "returnByValue", true));
            String html = dom.getResultAsString("result.value");
            if (html == null || dom.getResult("exceptionDetails") != null) {
               throw new IllegalStateException("native DOM unavailable");
            }
            result.put("domSha256", Sha256.a(html.getBytes(StandardCharsets.UTF_8)));
            result.put("finalFrame", owner.frame());
         } catch (RuntimeException missing) {
            result.put("probeError", "same-session native probe unavailable");
         }
         result.put("hostTrace", List.copyOf(owner.hostTrace));
         result.put("probeElapsedMillis", (System.nanoTime() - start) / 1_000_000L);
         return result;
      }
   }
}
