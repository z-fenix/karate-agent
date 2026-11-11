package io.karatelabs.ext.testflow.automation;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Restricted deterministic protocol DSL. Only the T-digested protocol: evidence-plan entry is read.
 * No candidate executable source, live namespace, custom codec, or instruction from an input is run.
 */
public final class ProtocolSource {
   public static final Set<String> PROTOCOLS = Set.of("grpc", "kafka", "websocket");
   private ProtocolSource() { }

   public static Map<String, Object> evidence(CanonicalCase testCase) {
      var entries = testCase.metadataStrings("evidencePlan").stream().filter(x -> x.startsWith("protocol:")).toList();
      if (entries.size() != 1) return Map.of();
      return ApprovedAuthoring.map(Json.parseStrict(entries.get(0).substring(9)));
   }

   public static String render(CanonicalCase testCase) {
      String protocol = testCase.metadataText("protocol");
      if (!PROTOCOLS.contains(protocol)) throw new IllegalArgumentException("unsupported conditional protocol");
      if (!testCase.caseId().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}"))
         throw new SecurityException("unsafe case id");
      Map<String, Object> plan = evidence(testCase);
      String target = testCase.metadataText("target");
      URI uri = target(target, protocol);
      List<String> commands = new ArrayList<>();
      Object expected;
      switch (protocol) {
         case "websocket" -> {
            if (!(plan.get("frame") instanceof String) || !(plan.get("expectedFrame") instanceof String)
               || !"start-send-pop-stop".equals(plan.get("lifecycle"))) {
               throw new IllegalArgumentException("url-frame-lifecycle-required");
            }
            commands.add("def session = karate.channel('websocket')");
            commands.add("session.url = " + literal(target));
            commands.add("session.ssl = false");
            commands.add("session.timeout = 5000");
            commands.add("session.start()");
            commands.add("session.send(" + literal(plan.get("frame")) + ")");
            commands.add("def observed = session.pop()");
            expected = plan.get("expectedFrame");
         }
         case "grpc" -> {
            required(plan, "proto"); required(plan, "service"); required(plan, "method");
            String kind = required(plan, "rpcKind");
            if (!Set.of("unary", "server-streaming", "client-streaming", "bidi").contains(kind))
               throw new IllegalArgumentException("grpc-rpc-kind-required");
            Object messages = plan.get("messages");
            if (!(messages instanceof List<?> list) || list.isEmpty() || list.size() > 100)
               throw new IllegalArgumentException("grpc-messages-required");
            commands.add("def session = karate.channel('grpc')");
            commands.add("session.host = " + literal(uri.getHost()));
            commands.add("session.port = " + uri.getPort());
            commands.add("session.proto = " + literal(required(plan, "proto")));
            commands.add("session.service = " + literal(required(plan, "service")));
            commands.add("session.method = " + literal(required(plan, "method")));
            commands.add("session.timeout = 5000");
            boolean streaming = kind.equals("bidi") || kind.equals("client-streaming");
            boolean replies = kind.equals("bidi") || kind.equals("server-streaming");
            if (streaming) commands.add("session.stream = true");
            if (!streaming && ((List<?>) messages).size() != 1) throw new IllegalArgumentException("grpc-single-request-required");
            if (replies) {
               if (!(plan.get("expected") instanceof List<?> replyList) || replyList.isEmpty() || replyList.size() > 100)
                  throw new IllegalArgumentException("grpc-expected-replies-required");
               commands.add("session.count = " + ((List<?>) plan.get("expected")).size());
            }
            for (Object message : (List<?>) messages) commands.add("session.send(" + literal(message) + ")");
            if (streaming) commands.add("session.flush()");
            commands.add("def observed = session." + (replies ? "collect()" : "pop()"));
            expected = plan.get("expected");
         }
         default -> {
            rejectDirectProduction(plan);
            required(plan, "asyncapi"); required(plan, "topic");
            Map<String, Object> trigger = ApprovedAuthoring.map(plan.get("sutTrigger"));
            if (trigger.isEmpty()) throw new SecurityException("sut-trigger-required");
            String method = required(trigger, "method");
            if (!Set.of("GET", "POST", "PUT", "PATCH", "DELETE").contains(method))
               throw new SecurityException("unsupported-sut-trigger");
            URI.create(required(trigger, "url"));
            var correlation = correlation(plan);
            commands.add("def channel = karate.channel('kafka')");
            commands.add("def consumer = channel.consumer()");
            commands.add("consumer.topic = " + literal(required(plan, "topic")));
            commands.add("consumer.count = 1");
            commands.add("consumer.timeout = 5000");
            commands.add("consumer.start()");
            commands.add("configure followRedirects = false");
            commands.add("url " + literal(required(trigger, "url")));
            commands.add("header " + correlation.get("triggerHeader") + " = " + literal(correlation.get("value")));
            if (trigger.containsKey("body")) commands.add("request " + literal(trigger.get("body")));
            commands.add("method " + method.toLowerCase(java.util.Locale.ROOT));
            commands.add("def observed = consumer.pop().value");
            expected = plan.get("expected");
         }
      }
      if (expected == null) throw new IllegalArgumentException("approved-protocol-expectation-required");
      List<String> criteria = testCase.metadataStrings("requirementCriteria");
      if (criteria.size() != 1) throw new IllegalArgumentException("conditional-plan-requires-one-explicit-observation-criterion");
      if (criteria.stream().anyMatch(x -> !x.matches("[A-Za-z0-9][A-Za-z0-9._-]*/[A-Za-z0-9][A-Za-z0-9._:-]*")))
         throw new IllegalArgumentException("approved-leaf-criteria-required");
      StringBuilder source = new StringBuilder("Feature: " + testCase.caseId() + " conditional protocol\n\n");
      source.append("  @scenario=").append(scenarioId(testCase)).append('\n');
      for (String criterion : criteria) source.append("  @req=").append(criterion).append('\n');
      for (String assertion : assertionIds(testCase)) source.append("  @assertion=").append(assertion).append('\n');
      source.append("  Scenario: approved protocol observation\n");
      for (String command : commands) source.append("    * ").append(command).append('\n');
      for (int i = 0; i < criteria.size(); i++) source.append("    * match observed == ").append(literal(expected)).append('\n');
      if (protocol.equals("websocket")) source.append("    * session.stop()\n");
      String result = source.toString();
      if (ChannelContext.containsRawSecret(result) || result.contains("secret://"))
         throw new SecurityException("protocol-source-credentials-require-a-trusted-secret-adapter");
      return result;
   }

   public static void authorize(Workspace workspace, CanonicalCase testCase, CaseApprovalRequest.ExecutionPolicy policy) {
      String protocol = testCase.metadataText("protocol");
      checkTarget(testCase.metadataText("target"), protocol, policy);
      Map<String, Object> plan = evidence(testCase);
      if (Boolean.TRUE.equals(testCase.metadata().get("destructive"))
         && !policy.allowedWriteCaseIds().contains(testCase.caseId())) throw new SecurityException("write-case-not-authorized");
      if (protocol.equals("grpc")) {
         IndexedAsset proto = IndexedAsset.read(workspace, required(plan, "proto"));
         // The addon compiler can follow imports. Until a confined indexed descriptor closure is
         // available, do not let a prepared source open additional project/classpath files.
         if (java.util.regex.Pattern.compile("\\bimport\\s+(?:(?:public|weak)\\s+)?[\"']").matcher(proto.text()).find())
            throw new SecurityException("proto-import-descriptor-closure-unavailable");
      }
      if (protocol.equals("kafka")) {
         rejectDirectProduction(plan);
         correlation(plan);
         IndexedAsset.read(workspace, required(plan, "asyncapi"));
         var trigger = ApprovedAuthoring.map(plan.get("sutTrigger"));
         if (trigger.isEmpty()) throw new SecurityException("sut-trigger-required");
         String url = required(trigger, "url");
         String scheme = URI.create(url).getScheme();
         if (!Set.of("http", "https").contains(scheme)) throw new SecurityException("http-sut-trigger-required");
         checkTarget(url, scheme, policy);
         if ("DELETE".equals(trigger.get("method")) && !policy.allowedCleanupCaseIds().contains(testCase.caseId()))
            throw new SecurityException("sut-trigger-cleanup-not-authorized");
         if (!"GET".equals(trigger.get("method")) && !policy.allowedWriteCaseIds().contains(testCase.caseId()))
            throw new SecurityException("sut-trigger-write-not-authorized");
      }
   }

   public static Map<String, Object> correlation(Map<String, Object> plan) {
      var value = ApprovedAuthoring.map(plan.get("correlation"));
      if (!(value.get("triggerHeader") instanceof String trigger) || !trigger.matches("[A-Za-z][A-Za-z0-9-]{0,63}")
         || !(value.get("recordHeader") instanceof String record) || !record.matches("[A-Za-z][A-Za-z0-9._-]{0,63}")
         || !(value.get("value") instanceof String id) || !id.matches("[A-Za-z0-9][A-Za-z0-9._-]{7,127}"))
         throw new SecurityException("approved-kafka-event-correlation-required");
      if (Set.of("authorization", "cookie", "host", "connection", "content-length").contains(trigger.toLowerCase(java.util.Locale.ROOT)))
         throw new SecurityException("unsafe-kafka-correlation-header");
      return value;
   }

   public static void rejectDirectProduction(Map<String, Object> plan) {
      if (Boolean.TRUE.equals(plan.get("produceExpectedEvent")) || plan.containsKey("producer") || plan.containsKey("produce"))
         throw new SecurityException("sut-trigger-required: directly producing the expected Kafka event is not SUT evidence");
   }
   public static String scenarioId(CanonicalCase c) { return c.caseId() + "-protocol"; }
   public static List<String> assertionIds(CanonicalCase c) {
      List<String> result = new ArrayList<>();
      for (int i = 0; i < c.metadataStrings("requirementCriteria").size(); i++) result.add(c.caseId() + "-A" + (i + 1));
      return List.copyOf(result);
   }
   private static URI target(String target, String protocol) {
      URI uri;
      try { uri = URI.create(target); } catch (RuntimeException e) { throw new IllegalArgumentException("protocol-target-required"); }
      Set<String> schemes = protocol.equals("websocket") ? Set.of("ws", "wss") : Set.of(protocol);
      if (!schemes.contains(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null
         || uri.getFragment() != null || uri.getQuery() != null || (!protocol.equals("websocket") && uri.getPort() < 1))
         throw new IllegalArgumentException("protocol-target-required");
      return uri;
   }
   private static void checkTarget(String target, String protocol, CaseApprovalRequest.ExecutionPolicy policy) {
      URI uri;
      if (Set.of("http", "https").contains(protocol)) {
         uri = URI.create(target);
         if (uri.getHost() == null || uri.getUserInfo() != null || uri.getFragment() != null)
            throw new SecurityException("invalid-sut-target");
      } else uri = target(target, protocol);
      if (!policy.protocols().contains(protocol) || policy.allowedHosts().stream().noneMatch(x -> x.equalsIgnoreCase(uri.getHost())))
         throw new SecurityException("protocol-target-outside-T-policy");
   }
   private static String required(Map<String, Object> map, String key) {
      if (!(map.get(key) instanceof String s) || s.isBlank()) throw new IllegalArgumentException(key + "-required");
      return s;
   }
   private static void rejectMatcher(Object value) {
      if (value instanceof String s && (s.stripLeading().startsWith("#") || s.contains("#(")))
         throw new SecurityException("fuzzy-or-executable-protocol-value-is-not-a-literal-oracle");
      if (value instanceof Map<?, ?> map) for (var entry : map.entrySet()) {
         rejectMatcher(entry.getKey()); rejectMatcher(entry.getValue());
      }
      if (value instanceof List<?> list) for (Object item : list) rejectMatcher(item);
   }
   private static String literal(Object value) {
      rejectMatcher(value);
      String json = tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(value);
      if (json.contains("\n") || json.contains("\r") || json.contains("#(")) throw new SecurityException("executable-or-multiline-protocol-value");
      return json;
   }
}
