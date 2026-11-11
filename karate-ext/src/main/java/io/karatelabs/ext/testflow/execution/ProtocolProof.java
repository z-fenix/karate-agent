package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.*;
import io.karatelabs.ext.testflow.core.*;
import java.nio.file.*;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;

/** Durable native-run ownership, committed only by the native gateway completion path.
 * Like other flow-owned indexes, authority is the exact flow pointer plus immutable receipt and
 * artifact inventory, not a caller DTO or a sidecar's valid flag. This does not cryptographically
 * defend against a privileged local writer coherently rewriting flow state AND all artifacts. */
final class ProtocolProof {
   private static final JsonMapper JSON = JsonMapper.builder().build();
   private static final String DIRECTORY = "automation/protocol-receipts/";
   private static final String POINTER = "nativeProtocolEvidence";
   private static final String INDEX_SCHEMA = "karate-test-flow-native-protocol-index/v1";
   private static final String RECEIPT_SCHEMA = "karate-test-flow-native-protocol-receipt/v1";
   private ProtocolProof() { }

   private record Entry(String runId, String purpose, ArtifactRef receipt) { }
   private record Index(String schema, String flowId, List<Entry> entries) { }
   private record Receipt(String schema, String flowId, ApprovalRecord requirementsApproval,
                          ApprovalRecord casesApproval, String caseId, String approvedCaseDigest,
                          List<String> scenarios, List<String> assertions, ArtifactRef source,
                          ArtifactRef evidenceMirror, RunRecord record) { }

   static void commit(Workspace workspace, AutomationManifest manifest, RunRecord record,
                      ProtocolRunCapture capture, ApprovalRecord cases, ApprovalRecord requirements) {
      if (!capture.valid()) return;
      try {
         new FlowStore(workspace).withLock(() -> {
            var entries = new ArrayList<>(index(workspace, true).entries());
            if (entries.stream().anyMatch(e -> e.runId().equals(record.runId())))
               throw new SecurityException("native run already has committed ownership");
            var source = workspaceArtifact(workspace, manifest.scriptRef());
            var mirror = workspaceArtifact(workspace, "runs/" + record.runId() + "/testflow-run-evidence.json");
            var receipt = new Receipt(RECEIPT_SCHEMA, workspace.flowId(), requirements, cases,
               manifest.caseId(), manifest.approvedCaseDigest(), manifest.scenarioStableIds(),
               manifest.assertionIds(), source, mirror, record);
            RunEvidence evidence = JSON.readValue(workspaceBytes(workspace, mirror), RunEvidence.class);
            if (!matches(workspace, manifest, evidence, receipt))
               throw new SecurityException("native run receipt/inventory is not complete and current");
            String path = receipt(record.runId());
            if (Files.exists(workspace.resolve(path), LinkOption.NOFOLLOW_LINKS))
               throw new SecurityException("native run receipt path already exists");
            ArtifactRef saved = workspace.writeNew(path, JSON.writeValueAsBytes(receipt));
            if (!saved.path().equals(path)) throw new SecurityException("conflicting native receipt path");
            entries.add(new Entry(record.runId(), record.origin(), saved));
            ArtifactRef savedIndex = workspace.writeNew(DIRECTORY + "index.json",
               JSON.writeValueAsBytes(new Index(INDEX_SCHEMA, workspace.flowId(), List.copyOf(entries))));
            // The single flow-owned pointer is published LAST. Orphan receipts/indexes never grant authority.
            new FlowStore(workspace).update(flow -> {
               Map<String, Object> data = new LinkedHashMap<>(flow.data());
               data.put(POINTER, JSON.convertValue(savedIndex, Map.class));
               return flow.withData(data);
            });
            return null;
         });
      } catch (RuntimeException e) { throw e; }
      catch (Exception e) { throw new IllegalStateException("cannot commit native protocol evidence", e); }
   }

   static boolean verify(Workspace workspace, AutomationManifest manifest, RunEvidence evidence) {
      try {
         return new FlowStore(workspace).withLock(() -> {
            if (evidence == null || !runId(evidence.runId())) return false;
            List<Entry> entries = index(workspace, false).entries().stream()
               .filter(e -> e.runId().equals(evidence.runId())).toList();
            if (entries.size() != 1 || !entries.get(0).purpose().equals(evidence.origin())) return false;
            Receipt receipt = JSON.readValue(workspaceBytes(workspace, entries.get(0).receipt()), Receipt.class);
            return matches(workspace, manifest, evidence, receipt);
         });
      } catch (Exception e) { return false; }
   }

   private static Index index(Workspace workspace, boolean allowAbsent) throws Exception {
      Object pointer = new FlowStore(workspace).load().data().get(POINTER);
      if (pointer == null && allowAbsent) return new Index(INDEX_SCHEMA, workspace.flowId(), List.of());
      ArtifactRef ref = JSON.convertValue(pointer, ArtifactRef.class);
      if (ref == null || !ref.path().matches("automation/protocol-receipts/index(?:-[1-9][0-9]*)?\\.json"))
         throw new SecurityException("native protocol index is not flow-committed");
      Index index = JSON.readValue(workspaceBytes(workspace, ref), Index.class);
      if (!INDEX_SCHEMA.equals(index.schema()) || !workspace.flowId().equals(index.flowId()) || index.entries() == null)
         throw new SecurityException("native index belongs to another flow/schema");
      Set<String> runs = new HashSet<>(); Set<String> paths = new HashSet<>();
      for (Entry entry : index.entries()) {
         if (!runId(entry.runId()) || !Set.of("authoring", "formal").contains(entry.purpose())
            || entry.receipt() == null || !receipt(entry.runId()).equals(entry.receipt().path())
            || !runs.add(entry.runId()) || !paths.add(entry.receipt().path()))
            throw new SecurityException("duplicate/conflicting native run ownership");
         Receipt receipt = JSON.readValue(workspaceBytes(workspace, entry.receipt()), Receipt.class);
         if (!RECEIPT_SCHEMA.equals(receipt.schema()) || !workspace.flowId().equals(receipt.flowId())
            || receipt.record() == null || !entry.runId().equals(receipt.record().runId())
            || !entry.purpose().equals(receipt.record().origin()))
            throw new SecurityException("native index entry and receipt ownership differ");
      }
      return index;
   }

   private static boolean matches(Workspace workspace, AutomationManifest manifest,
                                  RunEvidence evidence, Receipt receipt) throws Exception {
      if (!RECEIPT_SCHEMA.equals(receipt.schema()) || !workspace.flowId().equals(receipt.flowId())
         || !manifest.caseId().equals(receipt.caseId()) || !manifest.approvedCaseDigest().equals(receipt.approvedCaseDigest())
         || !manifest.scenarioStableIds().equals(receipt.scenarios()) || !manifest.assertionIds().equals(receipt.assertions())
         || !manifest.scriptRef().equals(receipt.source().path()) || !manifest.sourceDigest().equals(receipt.source().sha256())) return false;
      var approvals = new ApprovalService(workspace.projectRoot());
      if (!Objects.equals(receipt.casesApproval(), approvals.casesApproval(workspace.flowId()))
         || !Objects.equals(receipt.requirementsApproval(), approvals.requirementsApproval(workspace.flowId()))
         || receipt.casesApproval() == null || receipt.requirementsApproval() == null
         || !approvals.isCurrentCasesReadOnly(receipt.casesApproval())) return false;
      workspaceBytes(workspace, receipt.requirementsApproval().snapshot());
      var snapshot = ApprovedAuthoring.snapshot(workspace, receipt.casesApproval());
      if (!ApprovedAuthoring.strings(snapshot.get("selectedCaseIds")).contains(manifest.caseId())) return false;
      var current = ApprovedAuthoring.cases(workspace).stream().filter(c -> c.caseId().equals(manifest.caseId())).findFirst().orElseThrow();
      var binding = SourceBinding.check(workspace, current, manifest);
      if (binding.shape() != SourceBinding.Shape.PROTOCOL_FEATURE || !binding.issues().isEmpty()) return false;
      var policy = ApprovedAuthoring.policy(ApprovedAuthoring.map(snapshot.get("executionPolicy")));
      ProtocolSource.authorize(workspace, current, policy);
      workspaceBytes(workspace, receipt.source());
      RunRecord record = receipt.record();
      if (!record.target().equals(current.metadataText("target")) || !record.target().equals(evidence.target().url())
         || !record.protocol().equals(current.metadataText("protocol")) || !record.provider().equals(record.protocol())
         || !record.provider().equals(evidence.target().provider()) || !record.environment().equals(policy.targetEnvironment())
         || !record.environment().equals(evidence.target().environment()) || !record.mockPolicy().equals(policy.mockPolicy())) return false;
      if (!runId(record.runId()) || !record.runId().equals(evidence.runId()) || !record.origin().equals(evidence.origin())
         || !record.mode().equals(evidence.mode()) || !Set.of("authoring", "formal").contains(record.origin())
         || !record.sourceDigest().equals(manifest.sourceDigest()) || !record.settled() || record.dryRun()
         || !record.terminalStatus().equals(evidence.terminalStatus()) || !evidence.realRun()) return false;
      Set<String> inventory = new HashSet<>(); String prefix = "runs/" + record.runId() + "/";
      for (var artifact : record.artifacts()) {
         if (!artifact.path().startsWith(prefix) || !inventory.add(artifact.path())) return false;
         projectBytes(workspace, artifact);
      }
      for (String file : List.of("testflow-run-evidence.json", "testflow-native-protocol.json", "karate-json/karate-events.jsonl", "karate-summary.html", "karate-timeline.html"))
         if (!inventory.contains(prefix + file)) return false;
      RunEvidence persisted = JSON.readValue(projectBytes(workspace, record.artifacts().stream()
         .filter(a -> a.path().equals(prefix + "testflow-run-evidence.json")).findFirst().orElseThrow()), RunEvidence.class);
      if (!persisted.equals(evidence) || !manifest.approvedCaseDigest().equals(evidence.approvedCaseDigest())
         || !(prefix + "testflow-run-evidence.json").equals(receipt.evidenceMirror().path())
         || !JSON.readValue(workspaceBytes(workspace, receipt.evidenceMirror()), RunEvidence.class).equals(persisted)) return false;
      var proofArtifact = record.artifacts().stream().filter(a -> a.path().equals(prefix + "testflow-native-protocol.json")).findFirst().orElseThrow();
      var proof = ApprovedAuthoring.map(Json.parseStrict(new String(projectBytes(workspace, proofArtifact), java.nio.charset.StandardCharsets.UTF_8)));
      return "karate-test-flow-native-protocol/v1".equals(proof.get("schema")) && Boolean.TRUE.equals(proof.get("valid"))
         && record.runId().equals(proof.get("runId")) && evidence.origin().equals(proof.get("purpose"))
         && manifest.caseId().equals(proof.get("caseId")) && manifest.sourceDigest().equals(proof.get("sourceDigest"))
         && manifest.approvedCaseDigest().equals(proof.get("approvedCaseDigest"))
         && manifest.scenarioStableIds().equals(List.of(proof.get("scenarioId"))) && manifest.assertionIds().equals(proof.get("assertionIds"))
         && JSON.valueToTree(evidence.assertions()).equals(JSON.valueToTree(proof.get("assertions")));
   }

   private static ArtifactRef workspaceArtifact(Workspace workspace, String relative) throws Exception {
      byte[] bytes = checkedFile(workspace.root(), relative);
      return new ArtifactRef(relative, Sha256.a(bytes), bytes.length);
   }
   private static byte[] workspaceBytes(Workspace workspace, ArtifactRef ref) throws Exception {
      return checkDigest(checkedFile(workspace.root(), ref.path()), ref);
   }
   static byte[] projectBytes(Workspace workspace, ArtifactRef ref) throws java.io.IOException {
      return checkDigest(checkedFile(workspace.projectRoot(), ref.path()), ref);
   }
   private static byte[] checkDigest(byte[] bytes, ArtifactRef ref) {
      if (bytes.length != ref.size() || !Sha256.a(bytes).equals(ref.sha256())) throw new SecurityException("native committed artifact changed");
      return bytes;
   }
   private static byte[] checkedFile(Path root, String relative) throws java.io.IOException {
      Path part = Path.of(relative);
      if (part.isAbsolute() || relative.contains("\\") || !part.normalize().toString().equals(relative)) throw new SecurityException("non-confined native artifact path");
      Path path = root.resolve(part).normalize();
      if (!path.startsWith(root) || path.equals(root)) throw new SecurityException("native artifact escapes its owner");
      Path current = root;
      for (Path component : part) { current = current.resolve(component); if (Files.isSymbolicLink(current)) throw new SecurityException("symlink in native artifact path"); }
      if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > 67_108_864) throw new SecurityException("native artifact unavailable or too large");
      return Files.readAllBytes(path);
   }
   private static boolean runId(String id) { return id != null && id.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}") && !id.contains(".."); }
   private static String receipt(String id) { if (!runId(id)) throw new SecurityException("invalid native run id"); return DIRECTORY + id + ".json"; }
}
