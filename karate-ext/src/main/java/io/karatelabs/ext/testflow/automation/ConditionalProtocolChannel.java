package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Offline post-T protocol authoring; capability hints never authorize or establish SUT facts. */
public abstract class ConditionalProtocolChannel implements AutomationChannel {
   private final String protocol;
   private final String extensionClass;
   protected ConditionalProtocolChannel(String protocol, String extensionClass) {
      this.protocol = protocol; this.extensionClass = extensionClass;
   }
   @Override public final String id() { return protocol + "-api"; }
   @Override public final boolean supports(CanonicalCase c) {
      return c != null && c.formal() && "yes".equals(c.metadataMap("automation").get("candidate"))
         && protocol.equals(c.metadataText("protocol")) && "api".equals(c.metadataText("surface"))
         && "api".equals(c.metadataMap("automation").get("layer"))
         && !"performance".equals(c.metadataText("caseType"));
   }
   private boolean installed() {
      try { Class.forName(extensionClass, false, getClass().getClassLoader()); return true; }
      catch (ClassNotFoundException | LinkageError e) { return false; }
   }
   @Override public final ChannelCapabilities capabilities(ChannelContext hints) {
      Map<String, String> limitations = new LinkedHashMap<>();
      boolean extension = installed();
      if (!extension) limitations.put("extension", "extension-unavailable:" + protocol);
      boolean prerequisites;
      boolean declared = false;
      switch (protocol) {
         case "grpc" -> {
            boolean proto = hints.protocolAssets().get("proto") instanceof String s && !s.isBlank();
            if (!proto) limitations.put("declaredCoverage", "proto-required");
            limitations.put("mock", "no-built-in-grpc-mock");
            limitations.put("rpc", "unary,server-streaming,client-streaming,bidi");
            if (!proto) limitations.put("authoring", "durable-feature-proto-required;reflection-is-live-only");
            prerequisites = proto && hints.targetEvidence().containsKey("target");
            declared = extension && proto;
         }
         case "kafka" -> {
            prerequisites = hints.protocolAssets().containsKey("asyncapi")
               && hints.targetEvidence().containsKey("broker") && hints.targetEvidence().containsKey("sutTrigger");
            if (!prerequisites) limitations.put("prerequisites", "asyncapi-topic-broker-sut-trigger-required");
            limitations.put("trigger", "expected-event-must-be-triggered-through-SUT");
            limitations.put("execution", "single-plaintext-broker;approved-correlation-and-native-baseline-required;no-negotiated-TLS-or-full-socket-destination-proof");
         }
         default -> {
            prerequisites = hints.targetEvidence().containsKey("target")
               && hints.protocolAssets().containsKey("frame") && hints.protocolAssets().containsKey("lifecycle");
            if (!prerequisites) limitations.put("prerequisites", "url-frame-lifecycle-required");
            limitations.put("observedCoverage", "observed-coverage-weaker-than-kafka");
            limitations.put("exploration", "feature-DSL-only;no-live-Websocket-namespace");
         }
      }
      // Presence is eligibility, not availability of a real service or permission to contact it.
      limitations.put("authority", "hints-not-authorization-or-real-provider-proof");
      limitations.putIfAbsent("execution", "native-capture;approved-exact-source-and-effective-boot-required");
      limitations.put("receipt", "flow-owned-committed-index;exact-current-approval-source-and-artifact-inventory");
      if (protocol.equals("websocket")) limitations.put("tls", "strict-wss-native-tls-proof-unsupported");
      return new ChannelCapabilities(id(), protocol, List.of("api"), protocol, extension,
         extension && prerequisites, extension, extension,
         extension, declared, false, declared, limitations);
   }
   @Override public final AuthoringResult author(AuthoringContext context) {
      try {
         return new FlowStore(context.workspace()).withLock(() -> {
            CanonicalCase current = ApprovedAuthoring.requireCurrent(context);
            if (!supports(current)) throw new SecurityException("approved protocol/surface does not match this channel");
            if (protocol.equals("kafka")) ProtocolSource.rejectDirectProduction(ProtocolSource.evidence(current));
            if (!installed()) return blocked(current, "extension-unavailable:" + protocol);
            String source;
            try { source = ProtocolSource.render(current); }
            catch (IllegalArgumentException e) { return blocked(current, e.getMessage()); }
            ProtocolSource.authorize(context.workspace(), current, context.executionPolicy());
            var feature = FeatureSource.of(source);
            if (!feature.editable() || feature.feature() == null) return blocked(current, "protocol-source-invalid");
            String relative = "automation/protocols/" + current.caseId() + ".feature";
            byte[] bytes = source.getBytes(StandardCharsets.UTF_8);
            var manifest = new AutomationManifest(current.caseId(), context.approvedCaseDigest(), relative,
               List.of(ProtocolSource.scenarioId(current)), current.metadataStrings("requirementCriteria"),
               ProtocolSource.assertionIds(current), Sha256.a(bytes), AutomationManifest.IMPLEMENTED,
               AutomationManifest.NOT_VALIDATED, "", List.of(), protocol.equals("websocket")
                  ? List.of("observed-coverage-weaker-than-kafka", "feature-DSL-only", "native-observation-required", "strict-wss-native-tls-proof-unsupported", "durable-flow-owned-receipt")
                  : List.of("native-observation-required", "durable-flow-owned-receipt"), AutomationManifest.RunProjection.empty());
            if (!new AutomationManifestValidator().validate(manifest).isEmpty()) throw new IllegalStateException("invalid conditional manifest");
            var saved = context.workspace().replaceAtomic(relative, bytes);
            if (!saved.sha256().equals(Sha256.a(ApprovedAuthoring.read(context.workspace(), relative))))
               throw new SecurityException("saved protocol source changed");
            return new AuthoringResult(manifest, List.of(saved), false, "yes");
         });
      } catch (RuntimeException e) { throw e; }
      catch (Exception e) { throw new IllegalStateException("conditional authoring failed", e); }
   }
   private static AuthoringResult blocked(CanonicalCase c, String limitation) {
      return new AuthoringResult(AutomationManifest.notImplemented(c, limitation), List.of(), false, "yes");
   }
}
