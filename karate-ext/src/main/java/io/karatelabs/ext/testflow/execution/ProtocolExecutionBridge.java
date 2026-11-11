package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.automation.*;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.nio.file.Path;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;

/** Shared production native path. Preparation never calls this: verification is explicit. */
public final class ProtocolExecutionBridge {
   private ProtocolExecutionBridge() { }
   public record Verification(AutomationManifest manifest, RunRecord record, RunEvidence evidence, TechnicalValidation validation) { }
   public record Summary(List<Verification> results) { public Summary { results = List.copyOf(results); } }

   public static Summary verifyAuthoring(Path root, String flowId) {
      Workspace workspace = Workspace.open(root, flowId);
      try {
         return new FlowStore(workspace).withLock(() -> {
            var flow = new FlowStore(workspace).load();
            if (flow.state() != TestFlowState.AUTHORING || flow.mode() == TestFlowMode.ANALYSIS)
               throw new SecurityException("conditional verification requires persisted post-T AUTHORING state");
            var approvals = new ApprovalService(root);
            var approval = approvals.casesApproval(flowId);
            if (approval == null || !approvals.isCurrentCases(approval)) throw new SecurityException("current R/T required");
            var snapshot = ApprovedAuthoring.snapshot(workspace, approval);
            var selected = ApprovedAuthoring.strings(snapshot.get("selectedCaseIds"));
            var policy = ApprovedAuthoring.policy(ApprovedAuthoring.map(snapshot.get("executionPolicy")));
            var document = ApprovedAuthoring.map(Json.parseStrict(new String(ApprovedAuthoring.read(workspace, ApprovedEvidenceIndex.MANIFEST_FILE), java.nio.charset.StandardCharsets.UTF_8)));
            if (!ApprovedEvidenceIndex.MANIFEST_SCHEMA.equals(document.get("schema")) || !(document.get("manifests") instanceof List<?> entries))
               throw new SecurityException("invalid manifest inventory");
            List<Object> updated = new ArrayList<>(); List<Verification> results = new ArrayList<>();
            var mapper = JsonMapper.builder().build();
            for (Object entry : entries) {
               AutomationManifest manifest = mapper.convertValue(entry, AutomationManifest.class);
               CanonicalCase testCase = ApprovedAuthoring.cases(workspace).stream().filter(c -> c.caseId().equals(manifest.caseId())).findFirst().orElseThrow();
               if (!selected.contains(testCase.caseId()) || !ProtocolSource.PROTOCOLS.contains(testCase.metadataText("protocol"))
                  || AutomationManifest.NOT_IMPLEMENTED.equals(manifest.automationStatus())) { updated.add(entry); continue; }
               ApprovedAuthoring.requireCurrent(new AuthoringContext(workspace, approval, selected, policy, testCase, manifest.approvedCaseDigest(), ChannelContext.empty()));
               var execution = start(workspace, testCase, manifest, policy, "authoring", "", Map.of()).complete().get();
               var validation = new TechnicalValidationService().validateSaved(workspace, testCase, manifest, execution.evidence());
               workspace.replaceAtomic("automation/validation/" + manifest.caseId() + "-technical-validation.json", mapper.writeValueAsBytes(validation));
               var published = manifest.withTechnicalValidation(validation.status()).withAutomationStatus(validation.automationStatus())
                  .withAuthoringRunIds(List.of(execution.record().runId())).withEvidenceRef("runs/" + execution.record().runId() + "/testflow-run-evidence.json");
               results.add(new Verification(published, execution.record(), execution.evidence(), validation));
               updated.add(mapper.convertValue(published, Map.class));
            }
            workspace.replaceAtomic(ApprovedEvidenceIndex.MANIFEST_FILE, Json.toBytes(Map.of("schema", ApprovedEvidenceIndex.MANIFEST_SCHEMA, "manifests", updated)));
            return new Summary(results);
         });
      } catch (RuntimeException e) { throw e; }
      catch (Exception e) { throw new IllegalStateException("native conditional verification failed", e); }
   }

   /** Preserve the gateway's exact receipt-owned bytes, not a semantically equal reserialization. */
   private static void mirrorEvidence(Workspace workspace, RunRecord record) {
      String relative = "runs/" + record.runId() + "/testflow-run-evidence.json";
      ArtifactRef receipt = record.artifacts().stream().filter(ref -> relative.equals(ref.path()))
         .findFirst().orElseThrow(() -> new SecurityException("native evidence artifact missing"));
      try {
         workspace.replaceAtomic(relative, ProtocolProof.projectBytes(workspace, receipt));
      } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
   }

   record Executed(RunRecord record, RunEvidence evidence) { }
   record Started(RunRecord record, java.util.function.Supplier<Executed> complete) { }
   static Started start(Workspace workspace, CanonicalCase testCase, AutomationManifest manifest,
                       CaseApprovalRequest.ExecutionPolicy policy, String purpose, String configVersion, Map<String, String> props) {
      var approvals = new ApprovalService(workspace.projectRoot());
      var approval = approvals.casesApproval(workspace.flowId());
      var requirements = approvals.requirementsApproval(workspace.flowId());
      if (approval == null || !approvals.isCurrentCases(approval)) throw new SecurityException("current R/T required");
      var snapshot = ApprovedAuthoring.snapshot(workspace, approval);
      if (!ApprovedAuthoring.policy(ApprovedAuthoring.map(snapshot.get("executionPolicy"))).equals(policy)
         || !ApprovedAuthoring.strings(snapshot.get("selectedCaseIds")).contains(testCase.caseId())) throw new SecurityException("native execution differs from T");
      var current = ApprovedAuthoring.cases(workspace).stream().filter(c -> c.caseId().equals(testCase.caseId())).findFirst().orElseThrow();
      if (!AutomationManifest.caseDigest(current).equals(manifest.approvedCaseDigest()) || !current.equals(testCase)) throw new SecurityException("stale protocol case");
      var binding = SourceBinding.check(workspace, current, manifest);
      if (binding.shape() != SourceBinding.Shape.PROTOCOL_FEATURE || !binding.issues().isEmpty()) throw new SecurityException("protocol-source-binding:" + binding.issues());
      if (!"none".equals(policy.mockPolicy()) || policy.targetEnvironment().isBlank() || !props.isEmpty()) throw new SecurityException("unsupported native execution policy/props");
      ProtocolSource.authorize(workspace, current, policy);
      if (current.metadataText("target").startsWith("wss:")) throw new SecurityException("strict-wss-native-tls-proof-unsupported");
      try (var capture = new ProtocolRunCapture(workspace, current, manifest, purpose, policy.targetEnvironment())) {
         var gateway = new KarateRunGateway(workspace.projectRoot(), capture);
         var request = SuiteRequest.builder().paths(workspace.resolve(manifest.scriptRef()).toString())
            .origin(purpose).mode(purpose).formal("formal".equals(purpose)).caseId(manifest.caseId())
            .approvedCaseDigest(manifest.approvedCaseDigest()).sourceDigest(manifest.sourceDigest())
            .env(policy.targetEnvironment()).target(current.metadataText("target")).provider(current.metadataText("protocol"))
            .environment(policy.targetEnvironment()).protocol(current.metadataText("protocol"))
            .configVersion(configVersion).mockPolicy(policy.mockPolicy()).build();
         RunRecord record = gateway.suite(request);
         return new Started(record, () -> {
            if (record.attributes().containsKey(KarateRunGateway.PROTOCOL_PERSISTENCE_FAILURE))
               throw new IllegalStateException("native protocol evidence persistence failed: " + record.attributes().get(KarateRunGateway.PROTOCOL_PERSISTENCE_FAILURE));
            RunEvidence evidence = gateway.readEvidence(record.runId());
            mirrorEvidence(workspace, record);
            ProtocolProof.commit(workspace, manifest, record, capture, approval, requirements);
            if (evidence.realRun() && !ProtocolProof.verify(workspace, manifest, evidence))
               throw new SecurityException("native protocol completion receipt/inventory mismatch");
            return new Executed(record, evidence);
         });
      }
   }
}
