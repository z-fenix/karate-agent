package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.*;
import io.karatelabs.ext.testflow.core.Workspace;
import java.nio.file.*;
import java.util.*;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.security.MessageDigest;
import java.security.SecureRandom;
import tools.jackson.databind.json.JsonMapper;

/** Gateway-issued receipts. The signing capability is Java-private, never a script/global API.
 * Receipts intentionally expire on process restart: reverify the source rather than trust an
 * untrusted workspace's self-signed files or load a signing secret from that workspace. */
final class ProtocolProof {
   private static final byte[] KEY = new byte[32];
   private static final JsonMapper JSON = JsonMapper.builder().build();
   static { new SecureRandom().nextBytes(KEY); }
   private ProtocolProof() { }
   static void issue(Workspace workspace, RunRecord record, ProtocolRunCapture capture) {
      if (!capture.valid()) return;
      String body = JSON.writeValueAsString(record);
      workspace.replaceAtomic(receipt(record.runId()), Json.toBytes(Map.of("body", body, "mac", mac(body))));
   }
   static boolean verify(Workspace workspace, AutomationManifest manifest, RunEvidence evidence) {
      try {
         if (evidence == null || !evidence.runId().matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}") || evidence.runId().contains("..")) return false;
         var receipt = ApprovedAuthoring.map(Json.parseStrict(new String(ApprovedAuthoring.read(workspace, receipt(evidence.runId())), java.nio.charset.StandardCharsets.UTF_8)));
         String body = String.valueOf(receipt.get("body"));
         if (!MessageDigest.isEqual(mac(body).getBytes(java.nio.charset.StandardCharsets.US_ASCII), String.valueOf(receipt.get("mac")).getBytes(java.nio.charset.StandardCharsets.US_ASCII))) return false;
         RunRecord record = JSON.readValue(body, RunRecord.class);
         if (!record.runId().equals(evidence.runId()) || !record.origin().equals(evidence.origin())
            || !record.sourceDigest().equals(manifest.sourceDigest()) || !record.settled() || record.dryRun()) return false;
         Set<String> inventory = new HashSet<>();
         for (var artifact : record.artifacts()) {
            Path path = workspace.projectRoot().resolve(artifact.path()).normalize();
            if (!path.startsWith(workspace.projectRoot()) || !path.toRealPath().equals(path) || !Files.isRegularFile(path)) return false;
            byte[] bytes = Files.readAllBytes(path);
            if (bytes.length != artifact.size() || !Sha256.a(bytes).equals(artifact.sha256())) return false;
            inventory.add(artifact.path());
         }
         String prefix = "runs/" + record.runId() + "/";
         for (String file : List.of("testflow-run-evidence.json", "testflow-native-protocol.json", "karate-json/karate-events.jsonl", "karate-summary.html", "karate-timeline.html"))
            if (!inventory.contains(prefix + file)) return false;
         RunEvidence persisted = JSON.readValue(Files.readAllBytes(workspace.projectRoot().resolve(prefix + "testflow-run-evidence.json")), RunEvidence.class);
         if (!persisted.equals(evidence) || !manifest.approvedCaseDigest().equals(evidence.approvedCaseDigest())) return false;
         var proof = ApprovedAuthoring.map(Json.parseStrict(Files.readString(workspace.projectRoot().resolve(prefix + "testflow-native-protocol.json"))));
         return Boolean.TRUE.equals(proof.get("valid")) && record.runId().equals(proof.get("runId"))
            && evidence.origin().equals(proof.get("purpose")) && manifest.caseId().equals(proof.get("caseId"))
            && manifest.sourceDigest().equals(proof.get("sourceDigest")) && manifest.approvedCaseDigest().equals(proof.get("approvedCaseDigest"))
            && manifest.scenarioStableIds().equals(List.of(proof.get("scenarioId"))) && manifest.assertionIds().equals(proof.get("assertionIds"));
      } catch (Exception e) { return false; }
   }
   private static String receipt(String id) { return "automation/protocol-receipts/" + id + ".json"; }
   private static String mac(String body) {
      try {
         Mac mac = Mac.getInstance("HmacSHA256"); mac.init(new SecretKeySpec(KEY, "HmacSHA256"));
         return HexFormat.of().formatHex(mac.doFinal(body.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
      } catch (Exception e) { throw new IllegalStateException(e); }
   }
}
