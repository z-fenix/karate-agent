package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.ApprovedAuthoring;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.diagnosis.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;
import tools.jackson.databind.json.JsonMapper;

/** Capability for one authenticated native transport diagnostic, never business observation. */
public final class NativeTransportProof {
   private static final JsonMapper JSON = JsonMapper.builder().build();
   private final FailureAnalysis analysis;
   private final String approvalId;
   private NativeTransportProof(FailureAnalysis analysis, String approvalId) {
      this.analysis = analysis; this.approvalId = approvalId;
   }
   public FailureAnalysis analysis() { return analysis; }

   /** Original authoring ownership is persisted by the runner bridge, not by a caller DTO. */
   static void retainAuthoring(Workspace workspace, RunRecord record) {
      var nativeReceipt = record.artifacts().stream().filter(a -> a.path().endsWith("/testflow-native-transport.json")).findFirst();
      if (nativeReceipt.isEmpty()) return;
      try {
         var path = original(workspace, record.runId(), nativeReceipt.get().path());
         require(Files.size(path) <= 65536);
         var value = ApprovedAuthoring.map(Json.parseStrict(Files.readString(path)));
         if (!"connection-refused".equals(value.get("condition"))) return;
      } catch (java.io.IOException e) { throw new SecurityException("native authoring receipt unavailable", e); }
      for (var artifact : record.artifacts()) {
         try {
            var original = original(workspace, record.runId(), artifact.path());
            require(Files.size(original) <= 1_048_576);
            byte[] bytes = Files.readAllBytes(original);
            require(bytes.length == artifact.size() && Sha256.a(bytes).equals(artifact.sha256()));
            workspace.replaceAtomic(artifact.path(), bytes);
         } catch (java.io.IOException e) { throw new SecurityException("native authoring mirror unavailable", e); }
      }
      var receipt = workspace.replaceAtomic("runs/" + record.runId() + "/original-authoring-record.json", JSON.writeValueAsBytes(record));
      var store = new FlowStore(workspace);
      store.update(flow -> {
         var data = new LinkedHashMap<>(flow.data());
         var owners = new LinkedHashMap<>(ApprovedAuthoring.map(data.get("nativeAuthoringRuns")));
         owners.put(record.runId(), Map.of("path", receipt.path(), "sha256", receipt.sha256(), "size", receipt.size())); data.put("nativeAuthoringRuns", owners); return flow.withData(data);
      });
   }

   public static Optional<NativeTransportProof> find(Workspace workspace, AutomationManifest manifest, String runId, String phase) {
      try {
         if ("authoring".equals(phase)) {
            require(manifest.authoringRunIds().contains(runId));
            var owners = ApprovedAuthoring.map(new FlowStore(workspace).load().data().get("nativeAuthoringRuns"));
            var ref = JSON.convertValue(owners.get(runId), ArtifactRef.class);
            var record = JSON.readValue(receipt(workspace, ref), RunRecord.class);
            require(record.runId().equals(runId));
            var evidence = JSON.readValue(ApprovedAuthoring.read(workspace, "runs/" + runId + "/testflow-run-evidence.json"), RunEvidence.class);
            return Optional.of(verifyOriginal(workspace, manifest, record, evidence, phase));
         }
         require("formal".equals(phase));
         Object history = new FlowStore(workspace).load().data().get(FormalRunBatch.HISTORY_DATA_KEY);
         if (history instanceof List<?> list) for (Object item : list) {
            var owner = FormalRunBatch.BatchHistory.fromMap(ApprovedAuthoring.map(item));
            if (owner.runs().stream().noneMatch(r -> r.runId().equals(runId) && r.caseId().equals(manifest.caseId()))) continue;
            var batch = FormalExecutionService.readDiagnosticHistory(workspace, owner.batchId());
            var run = batch.runs().stream().filter(r -> r.runId().equals(runId) && r.caseId().equals(manifest.caseId())).findFirst().orElseThrow();
            require(!run.observed() && run.incomplete());
            return Optional.of(verifyOriginal(workspace, manifest, run.record(), run.evidence(), phase));
         }
      } catch (RuntimeException invalid) { return Optional.empty(); }
      return Optional.empty();
   }

   /** Used only after the formal batch's exact flow/history receipt has been authenticated. */
   static NativeTransportProof verifyOriginal(Workspace workspace, AutomationManifest manifest,
                                               RunRecord record, RunEvidence evidence, String phase) {
      var approvals = new ApprovalService(workspace.projectRoot());
      var approval = approvals.casesApproval(workspace.flowId());
      require(approval != null && approvals.isCurrentCasesReadOnly(approval));
      var snapshot = ApprovedAuthoring.snapshot(workspace, approval);
      require(ApprovedAuthoring.strings(snapshot.get("selectedCaseIds")).contains(manifest.caseId()));
      var policy = ApprovedAuthoring.policy(ApprovedAuthoring.map(snapshot.get("executionPolicy")));
      var testCase = ApprovedAuthoring.cases(workspace).stream().filter(c -> c.caseId().equals(manifest.caseId())).findFirst().orElseThrow();
      require(AutomationManifest.caseDigest(testCase).equals(manifest.approvedCaseDigest()));
      require(record.origin().equals(phase) && record.mode().equals(phase));
      require(record.settled() && evidence.settled() && record.failed() == 1 && record.total() == 1 && record.passed() == 0);
      require("failed".equals(record.terminalStatus()) && "failed".equals(evidence.terminalStatus()));
      require(!record.dryRun() && !evidence.dryRun() && !evidence.simulated() && !evidence.modelInvoked());
      require("unsupported".equals(evidence.origin()) && !evidence.target().navigationReached());
      require(record.runId().equals(evidence.runId()) && manifest.sourceDigest().equals(record.sourceDigest())
         && manifest.sourceDigest().equals(evidence.sourceDigest()));
      require(approval.snapshot().sha256().equals(record.configVersion()) && policy.targetEnvironment().equals(record.environment()));
      require(record.provider().equals("rest") && policy.mockPolicy().equals(record.mockPolicy()));
      require(evidence.assertions().stream().noneMatch(a -> a.executed()));
      String base = "runs/" + record.runId() + "/";
      for (var artifact : record.artifacts()) {
         require(artifact.path().startsWith(base)); artifact(workspace, record, artifact.path());
      }
      byte[] originalEvidence = artifact(workspace, record, base + "testflow-run-evidence.json");
      require(JSON.readValue(originalEvidence, RunEvidence.class).equals(evidence));
      byte[] source = artifact(workspace, record, base + "testflow-source.feature");
      require(Sha256.a(source).equals(manifest.sourceDigest()));
      require(Arrays.equals(source, ApprovedAuthoring.read(workspace, manifest.scriptRef())));
      var nativeReceipt = ApprovedAuthoring.map(Json.parseStrict(new String(artifact(workspace, record, base + "testflow-native-transport.json"), StandardCharsets.UTF_8)));
      require("karate-test-flow-native-transport/v1".equals(nativeReceipt.get("schema"))
         && "connection-refused".equals(nativeReceipt.get("condition")) && Boolean.FALSE.equals(nativeReceipt.get("businessObserved")));
      require(workspace.flowId().equals(nativeReceipt.get("flowId")) && approval.approvalId().equals(nativeReceipt.get("approvalId"))
         && approval.snapshot().sha256().equals(nativeReceipt.get("approvalSnapshot"))
         && snapshot.get("selectedCaseIds").equals(nativeReceipt.get("selectedCaseIds")));
      require(record.runId().equals(nativeReceipt.get("runId")) && manifest.caseId().equals(nativeReceipt.get("caseId"))
         && phase.equals(nativeReceipt.get("purpose")) && manifest.sourceDigest().equals(nativeReceipt.get("sourceDigest"))
         && manifest.approvedCaseDigest().equals(nativeReceipt.get("approvedCaseDigest"))
         && record.configVersion().equals(nativeReceipt.get("configVersion")) && record.environment().equals(nativeReceipt.get("environment"))
         && record.provider().equals(nativeReceipt.get("provider")));
      require("io.karatelabs.http.ApacheHttpClient".equals(nativeReceipt.get("httpClientClass")));
      var causes = ApprovedAuthoring.strings(nativeReceipt.get("causeTypes"));
      require(causes.size() <= 8 && (causes.contains("org.apache.hc.client5.http.HttpHostConnectException") || causes.contains("java.net.ConnectException")));
      var expectedSequence = List.of("HTTP_ENTER", "ERROR", "FEATURE_EXIT", "SUITE_EXIT");
      require(expectedSequence.equals(nativeReceipt.get("sequence")));
      var parsed = ProductionFormalRunner.parseRequests(source);
      require(!parsed.unresolved() && parsed.requests().size() == 1);
      var request = parsed.requests().getFirst();
      require(request.url().equals(nativeReceipt.get("url")) && request.method().equals(nativeReceipt.get("method")));
      var uri = java.net.URI.create(request.url());
      require(uri.getUserInfo() == null && Set.of("127.0.0.1", "localhost", "[::1]", "::1").contains(uri.getHost()));
      require(policy.allowedHosts().stream().anyMatch(h -> h.equalsIgnoreCase(uri.getHost())));
      require(policy.protocols().stream().anyMatch(p -> p.equalsIgnoreCase(uri.getScheme()) || p.equals("rest")));
      require(record.target().isBlank() && phase.equals("authoring") || record.target().equals(request.url()));
      require(manifest.scenarioStableIds().equals(List.of(nativeReceipt.get("scenarioId"))));
      int line = ((Number) nativeReceipt.get("stepLine")).intValue();
      String[] lines = new String(source, StandardCharsets.UTF_8).split("\\R");
      require(line > 0 && line <= lines.length && lines[line - 1].strip().matches("(?i)(When|And|\\*) method " + request.method()));
      var sequence = new ArrayList<String>();
      String events = new String(artifact(workspace, record, base + "karate-json/karate-events.jsonl"), StandardCharsets.UTF_8);
      for (String eventLine : events.split("\\R")) {
         var event = ApprovedAuthoring.map(Json.parseStrict(eventLine));
         String type = String.valueOf(event.get("type"));
         var data = ApprovedAuthoring.map(event.get("data"));
         if (type.equals("HTTP_ENTER")) require(request.url().equals(data.get("url")) && request.method().equals(data.get("method")));
         if (type.equals("HTTP_EXIT")) throw new SecurityException("response is business evidence, not unavailable transport");
         if (type.equals("FEATURE_EXIT")) {
            require(manifest.sourceDigest().equals(data.get("sourceHash")));
            var scenarios = (List<?>) data.get("scenarioResults"); require(scenarios.size() == 1);
            var scenario = ApprovedAuthoring.map(scenarios.getFirst());
            require(Boolean.TRUE.equals(scenario.get("failed")) && ((List<?>) scenario.get("tags")).contains("scenario=" + nativeReceipt.get("scenarioId")));
            var failedSteps = ((List<?>) scenario.get("stepResults")).stream().map(ApprovedAuthoring::map)
               .filter(s -> "failed".equals(ApprovedAuthoring.map(s.get("result")).get("status"))).toList();
            require(failedSteps.size() == 1);
            var failedStep = ApprovedAuthoring.map(failedSteps.getFirst().get("step"));
            require("method".equals(failedStep.get("keyword")) && request.method().equalsIgnoreCase(String.valueOf(failedStep.get("text")))
               && line == ((Number) failedStep.get("line")).intValue());
         }
         if (expectedSequence.contains(type)) sequence.add(type);
      }
      // The native event journal intentionally omits HTTP_ENTER/EXIT; those actual typed events
      // are retained by our suite-scoped receipt. The journal independently binds terminal method,
      // failed scenario, exact source and suite settlement, without parsing its error prose.
      require(sequence.equals(List.of("ERROR", "FEATURE_EXIT", "SUITE_EXIT")));
      var analysis = new FailureAnalysis(FailureAnalysis.SCHEMA, manifest.caseId(), record.runId(), phase,
         FailureClassification.ENVIRONMENT_BLOCKER, "The exact approved native request encountered typed connection refusal before any response; business coverage remains incomplete.",
         "", "", "", manifest.approvedCaseDigest(), manifest.sourceDigest(), record.origin(),
         List.of("native.attempt", "native.typed-connection-refused", "native.no-http-response"), List.of("business.observation.unavailable"),
         List.of(base + "testflow-native-transport.json", base + "testflow-source.feature", base + "karate-json/karate-events.jsonl", base + "testflow-run-evidence.json"));
      return new NativeTransportProof(analysis, approval.approvalId());
   }

   public ArtifactRef save(Workspace workspace) {
      var document = new LinkedHashMap<String, Object>(JSON.convertValue(new FailureDiagnosisService().diagnoseUnavailableTarget(this), Map.class));
      document.put("classification", analysis.classification().wire()); document.put("approvalId", approvalId);
      document.put("diagnosticOnly", true);
      return workspace.replaceAtomic("failures/" + analysis.runId() + ".json", JSON.writeValueAsBytes(document));
   }

   /** Authenticated nonbusiness presentation; never joins business classifications. */
   public static List<Map<String, Object>> readHistory(Workspace workspace, List<String> issues) {
      var result = new ArrayList<Map<String, Object>>();
      var directory = workspace.resolve("failures");
      if (!Files.isDirectory(directory)) return result;
      try (var paths = Files.list(directory)) {
         for (var file : paths.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList()) {
            String path = "failures/" + file.getFileName();
            var document = ApprovedAuthoring.map(Json.parseStrict(new String(ApprovedAuthoring.read(workspace, path), StandardCharsets.UTF_8)));
            if (!Boolean.TRUE.equals(document.get("diagnosticOnly"))) continue;
            try {
               String caseId = (String) document.get("caseId"), runId = (String) document.get("runId"), phase = (String) document.get("phase");
               var manifestDocument = ApprovedAuthoring.map(Json.parseStrict(new String(ApprovedAuthoring.read(workspace, ApprovedEvidenceIndex.MANIFEST_FILE), StandardCharsets.UTF_8)));
               var selected = ((List<?>) manifestDocument.get("manifests")).stream().map(m -> JSON.convertValue(m, AutomationManifest.class))
                  .filter(m -> m.caseId().equals(caseId)).findFirst().orElseThrow();
               var proof = find(workspace, selected, runId, phase).orElseThrow();
               var expected = new LinkedHashMap<String, Object>(JSON.convertValue(proof.analysis, Map.class));
               expected.put("classification", "environment-blocker"); expected.put("approvalId", proof.approvalId); expected.put("diagnosticOnly", true);
               require(document.equals(expected));
               result.add(Map.of("kind", "native-transport", "caseId", caseId, "runId", runId, "phase", phase,
                  "classification", "environment-blocker", "businessVerdict", "INCOMPLETE", "diagnosisRef", path,
                  "diagnosisSha256", Sha256.a(ApprovedAuthoring.read(workspace, path)), "evidenceRefs", proof.analysis.evidenceRefs()));
            } catch (RuntimeException invalid) { issues.add("diagnosis.transport.invalid:" + file.getFileName()); }
         }
      } catch (java.io.IOException | RuntimeException invalid) { issues.add("diagnosis.transport.unreadable"); }
      return List.copyOf(result);
   }
   private static byte[] artifact(Workspace workspace, RunRecord record, String path) {
      byte[] bytes = receipt(workspace, record.artifacts().stream().filter(a -> a.path().equals(path)).findFirst().orElseThrow());
      try {
         var original = original(workspace, record.runId(), path);
         require(Files.size(original) == bytes.length);
         require(Arrays.equals(bytes, Files.readAllBytes(original)));
      } catch (java.io.IOException invalid) { throw new SecurityException("original native transport artifact unavailable", invalid); }
      return bytes;
   }
   private static java.nio.file.Path original(Workspace workspace, String runId, String relative) throws java.io.IOException {
      require(relative.startsWith("runs/" + runId + "/") && !relative.contains("..") && !relative.contains("\\"));
      var root = workspace.projectRoot().toRealPath();
      var path = root.resolve(relative);
      require(path.toRealPath().equals(path)); // No original-run or nested artifact symlink rebinding.
      require(Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS));
      return path;
   }
   private static byte[] receipt(Workspace workspace, ArtifactRef ref) {
      require(ref != null && ref.size() <= 1_048_576);
      byte[] bytes = ApprovedAuthoring.read(workspace, ref.path());
      require(bytes.length == ref.size() && Sha256.a(bytes).equals(ref.sha256())); return bytes;
   }
   private static void require(boolean condition) { if (!condition) throw new SecurityException("native transport proof unavailable or changed"); }
}
