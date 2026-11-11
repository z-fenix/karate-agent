package io.karatelabs.ext.testflow.execution;

import io.karatelabs.core.*;
import io.karatelabs.ext.common.NativeProtocolCapture;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.ProtocolSource;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;

/** A single native Suite, exact deterministic scenario, and its retained native consumer handle. */
final class ProtocolRunCapture implements RunListener, NativeProtocolCapture.Sink, RunObservation.Adapter, AutoCloseable {
   private static final JsonMapper JSON = JsonMapper.builder().build();
   private final io.karatelabs.ext.testflow.core.Workspace workspace;
   private final CanonicalCase testCase;
   private final AutomationManifest manifest;
   private final String purpose;
   private final String environment;
   private Suite suite;
   private Session session;
   private String sourceHash = "";
   private boolean exited;
   private boolean invalid;
   private final List<RunEvidence.AssertionOutcome> assertions = new ArrayList<>();

   ProtocolRunCapture(io.karatelabs.ext.testflow.core.Workspace workspace, CanonicalCase testCase, AutomationManifest manifest, String purpose, String environment) {
      this.workspace = workspace;
      this.testCase = testCase; this.manifest = manifest; this.purpose = purpose; this.environment = environment;
   }
   @Override public synchronized boolean onEvent(RunEvent event) {
      if (exited) return true;
      if (event instanceof SuiteRunEvent e && e.getType() == RunEventType.SUITE_ENTER) {
         if (suite != null) throw new SecurityException("capture cannot be reused");
         suite = e.source(); NativeProtocolCapture.register(suite, this);
      } else if (event instanceof HttpRunEvent e && testCase.metadataText("protocol").equals("kafka")) {
         if (session == null || e.scenarioRuntime() != session.runtime) { invalid = true; return e.getType() != RunEventType.HTTP_ENTER; }
         var plan = ProtocolSource.evidence(testCase);
         var trigger = io.karatelabs.ext.testflow.automation.ApprovedAuthoring.map(plan.get("sutTrigger"));
         var correlation = ProtocolSource.correlation(plan);
         if (!trigger.get("url").equals(e.request().getUrlAndPath()) || !trigger.get("method").equals(e.request().getMethod())
            || !correlation.get("value").equals(e.request().getHeader(String.valueOf(correlation.get("triggerHeader"))))) {
            invalid = true; return e.getType() != RunEventType.HTTP_ENTER;
         }
         if (e.getType() == RunEventType.HTTP_ENTER) {
            if (invalid || !session.connected || session.triggerStarted != 0 || e.scenarioRuntime().getConfig().isFollowRedirects()) {
               invalid = true; return false;
            }
            session.triggerStarted = System.nanoTime();
            session.facts.put("trigger", Map.of("url", e.request().getUrlAndPath(), "method", e.request().getMethod(), "correlation", correlation.get("value")));
         } else if (e.getType() == RunEventType.HTTP_EXIT) {
            session.triggerCompleted = !invalid && session.triggerStarted != 0 && e.response() != null && e.response().getStatus() >= 200 && e.response().getStatus() < 300;
            if (!session.triggerCompleted) invalid = true;
            session.facts.put("triggerCompleted", session.triggerCompleted);
            session.facts.put("triggerHttpStatus", e.response() == null ? 0 : e.response().getStatus());
         }
      } else if (event instanceof MatchRunEvent e) {
         if (session == null || e.scenarioRuntime() != session.runtime || e.getCurrentStep() == null
            || !"observed".equals(e.actualExpr()) || !"match".equals(e.getCurrentStep().getKeyword())
            || !e.getCurrentStep().getText().startsWith("observed == ")) {
            invalid = true;
            if (session != null) session.facts.put("rejectedMatch", Map.of("expression", String.valueOf(e.actualExpr()), "step", String.valueOf(e.getCurrentStep()), "sameRuntime", e.scenarioRuntime() == session.runtime));
            return true;
         }
         Object expected = ProtocolSource.evidence(testCase).get(testCase.metadataText("protocol").equals("websocket") ? "expectedFrame" : "expected");
         if (!json(e.actual()).equals(session.consumed) || !json(e.expected()).equals(json(expected))
            || session.consumed.isEmpty() || !assertions.isEmpty()) { invalid = true; return true; }
         boolean pass = e.result().pass;
         assertions.add(new RunEvidence.AssertionOutcome(manifest.assertionIds().get(0), manifest.caseId(),
            ProtocolSource.scenarioId(testCase), "assertion", pass ? "passed" : "failed", true,
            json(e.expected()), json(e.actual()), pass ? "" : "match " + e.getCurrentStep().getText(),
            "testflow-native-protocol.json"));
      } else if (event instanceof FeatureRunEvent e && e.getType() == RunEventType.FEATURE_EXIT) {
         if (e.source().getSuite() != suite || !sourceHash.isEmpty()) invalid = true;
         sourceHash = String.valueOf(e.result().toJson().get("sourceHash"));
      } else if (event instanceof SuiteRunEvent e && e.getType() == RunEventType.SUITE_EXIT) {
         exited = e.source() == suite;
         NativeProtocolCapture.unregister(suite, this);
      }
      return true;
   }
   @Override public synchronized NativeProtocolCapture.Handle open(ScenarioRuntime runtime, String protocol) {
      if (session != null || runtime.getFeatureRuntime().getSuite() != suite
         || !protocol.equals(testCase.metadataText("protocol"))
         || runtime.getScenario().getTagsEffective().stream().noneMatch(t -> t.getText().equals("scenario=" + ProtocolSource.scenarioId(testCase))))
         throw new SecurityException("unexpected native protocol scenario/session");
      session = new Session(runtime); return session;
   }
   synchronized boolean valid() {
      if (session != null && testCase.metadataText("protocol").equals("grpc")) {
         Object messages = ProtocolSource.evidence(testCase).get("messages");
         if (!(messages instanceof List<?> list) || !session.sent.equals(list.stream().map(ProtocolRunCapture::json).toList())) return false;
      }
      if (session != null && testCase.metadataText("protocol").equals("kafka") && !session.triggerCompleted) return false;
      return exited && !invalid && manifest.sourceDigest().equals(sourceHash) && session != null
         && session.connected && session.closed && session.failure.isEmpty() && "OK".equals(session.status)
         && !session.consumed.isEmpty() && assertions.size() == 1;
   }
   synchronized List<RunEvidence.AssertionOutcome> assertions() { return List.copyOf(assertions); }
   synchronized Map<String, Object> proof(String runId) {
      Map<String, Object> proof = new LinkedHashMap<>();
      proof.put("schema", "karate-test-flow-native-protocol/v1"); proof.put("runId", runId);
      proof.put("purpose", purpose); proof.put("caseId", manifest.caseId()); proof.put("sourceDigest", sourceHash);
      proof.put("approvedCaseDigest", manifest.approvedCaseDigest()); proof.put("scenarioId", ProtocolSource.scenarioId(testCase));
      proof.put("assertionIds", manifest.assertionIds()); proof.put("valid", valid());
      proof.put("suiteExited", exited); proof.put("invalidEvent", invalid);
      proof.put("assertions", assertions); proof.put("facts", session == null ? Map.of() : JSON.convertValue(session.facts, Map.class));
      return proof;
   }
   @Override public synchronized RunObservation observe(SuiteRequest request, String runId, String digest) {
      if (!valid() || request.dryRun() || !purpose.equals(request.origin()) || !digest.equals(manifest.sourceDigest()))
         return RunObservation.unsupported();
      return RunObservation.observed(purpose, purpose, manifest.approvedCaseDigest(), testCase.metadataText("target"),
         testCase.metadataText("protocol"), environment, true, testCase.metadataText("target"), true);
   }
   @Override public synchronized void close() { if (suite != null) NativeProtocolCapture.unregister(suite, this); }
   static String json(Object value) { return JSON.writeValueAsString(canonical(value)); }
   private static Object canonical(Object value) {
      if (value instanceof Map<?, ?> map) {
         Map<String, Object> sorted = new TreeMap<>();
         map.forEach((key, item) -> sorted.put(String.valueOf(key), canonical(item))); return sorted;
      }
      if (value instanceof List<?> list) return list.stream().map(ProtocolRunCapture::canonical).toList();
      return value;
   }

   private final class Session implements NativeProtocolCapture.Handle {
      final ScenarioRuntime runtime;
      final Map<String, Object> facts = new LinkedHashMap<>();
      final List<String> received = new ArrayList<>();
      final List<String> sent = new ArrayList<>();
      final List<String> requestFrames = new ArrayList<>();
      final List<Map<String, Object>> messageIdentities = new ArrayList<>();
      String consumed = "", status = "", failure = "";
      boolean connected, closed;
      long triggerStarted;
      boolean triggerCompleted;
      Session(ScenarioRuntime runtime) { this.runtime = runtime; }
      @Override public void configure(String target, Map<String, Object> effective) {
         synchronized (ProtocolRunCapture.this) {
            if (exited) return;
            if (!target.equals(testCase.metadataText("target"))) throw new SecurityException("native-target-outside-approved-plan");
            if (target.startsWith("wss:")) throw new SecurityException("strict-wss-native-tls-proof-unsupported");
            if (testCase.metadataText("protocol").equals("grpc")) {
               var plan = ProtocolSource.evidence(testCase);
               var proto = io.karatelabs.ext.testflow.automation.IndexedAsset.read(workspace, String.valueOf(plan.get("proto")));
               if (!workspace.projectRoot().resolve(proto.path()).normalize().toString().equals(effective.get("protoPath"))
                  || !plan.get("service").equals(effective.get("service")) || !plan.get("method").equals(effective.get("method")))
                  throw new SecurityException("native-grpc-descriptor-plan-mismatch");
               facts.put("protoSha256", proto.sha256());
            }
            if (testCase.metadataText("protocol").equals("kafka") && effective.containsKey("topic")
               && !ProtocolSource.evidence(testCase).get("topic").equals(effective.get("topic"))) throw new SecurityException("Kafka topic differs from T");
            facts.put("target", target); facts.put("effective", new LinkedHashMap<>(effective));
         }
      }
      @Override public void connected(Map<String, Object> transport) {
         synchronized (ProtocolRunCapture.this) {
            if (exited) return;
            connected = !transport.isEmpty();
            if (testCase.metadataText("protocol").equals("grpc")) {
               if (!ProtocolSource.evidence(testCase).get("rpcKind").equals(transport.get("rpcKind"))
                  || "null".equals(transport.get("peer"))) failure = "unobserved-or-wrong-grpc-transport";
            }
            facts.put("transport", new LinkedHashMap<>(transport));
         }
      }
      @Override public void sent(Object value) {
         synchronized (ProtocolRunCapture.this) {
            if (exited) return;
            if (testCase.metadataText("protocol").equals("websocket")
               && !json(value).equals(json(ProtocolSource.evidence(testCase).get("frame")))) failure = "wrong-sent-frame";
            if (testCase.metadataText("protocol").equals("grpc")) {
               sent.add(json(io.karatelabs.ext.testflow.automation.ApprovedAuthoring.map(value).get("value")));
               facts.put("requests", List.copyOf(sent));
               requestFrames.add(json(value)); facts.put("requestFrames", List.copyOf(requestFrames));
            }
            facts.put("sent", json(value));
         }
      }
      @Override public void received(Object value, Map<String, Object> identity) {
         synchronized (ProtocolRunCapture.this) {
            if (exited) return;
            if (io.karatelabs.ext.testflow.automation.ChannelContext.containsRawSecret(json(value))
               || io.karatelabs.ext.testflow.automation.ChannelContext.containsRawSecret(json(identity))) {
               failure = "native-response-contains-raw-secret";
               facts.put("failure", failure);
               throw new SecurityException(failure);
            }
            if (testCase.metadataText("protocol").equals("kafka")) {
               var plan = ProtocolSource.evidence(testCase);
               var correlation = ProtocolSource.correlation(plan);
               var headers = io.karatelabs.ext.testflow.automation.ApprovedAuthoring.map(identity.get("headers"));
               if (triggerStarted == 0 || System.nanoTime() <= triggerStarted || !plan.get("topic").equals(identity.get("topic"))
                  || !correlation.get("value").equals(headers.get(String.valueOf(correlation.get("recordHeader"))))
                  || !(identity.get("offset") instanceof Number offset) || !(identity.get("baseline") instanceof Number baseline)
                  || offset.longValue() < baseline.longValue()) failure = "uncorrelated-or-pretrigger-kafka-record";
            }
            received.add(json(value)); facts.put("received", List.copyOf(received));
            messageIdentities.add(new LinkedHashMap<>(identity)); facts.put("messageIdentities", List.copyOf(messageIdentities));
            facts.put("messageIdentity", new LinkedHashMap<>(identity));
         }
      }
      @Override public void consumed(Object value) {
         synchronized (ProtocolRunCapture.this) {
            if (exited) return;
            boolean bound = received.contains(json(value));
            if (testCase.metadataText("protocol").equals("grpc") && value instanceof List<?> list)
               bound = list.stream().map(ProtocolRunCapture::json).toList().equals(received);
            if (!consumed.isEmpty() || !bound) failure = "unbound-consumed-output";
            consumed = json(value); facts.put("consumed", consumed);
         }
      }
      @Override public void completed(String value) { synchronized (ProtocolRunCapture.this) { if (exited) return; status = value; facts.put("status", value); } }
      @Override public void closed(boolean success) { synchronized (ProtocolRunCapture.this) { if (exited) return; closed = success; facts.put("closed", success); } }
      @Override public void failed(String reason) { synchronized (ProtocolRunCapture.this) { if (exited) return; failure = reason; facts.put("failure", reason); } }
   }
}
