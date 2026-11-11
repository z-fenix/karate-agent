package io.karatelabs.ext.testflow.automation;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex;
import io.karatelabs.ext.testflow.execution.FormalRunBatch;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Shared native predicate; execution and read-only history retain separate owning gates. */
public final class StaleWaitProof {
   private static final tools.jackson.databind.json.JsonMapper MAPPER = tools.jackson.databind.json.JsonMapper.builder().build();
   private StaleWaitProof() { }

   static Optional<Proof> authenticate(Workspace workspace, ApprovalRecord approval,
                                      AutomationManifest manifest, FormalRunBatch.FormalRun run) {
      try {
         // The execution/repair entry ALWAYS requires the current saved source. Historical
         // presentation below has its own owner/linkage validation and never returns this proof.
         require(new ApprovalService(workspace.projectRoot()).isCurrentCases(approval));
         byte[] saved = ApprovedAuthoring.read(workspace, manifest.scriptRef());
         require(Sha256.a(saved).equals(manifest.sourceDigest()));
         return authenticateOriginal(workspace, approval, manifest, run)
            .filter(proof -> Arrays.equals(saved, proof.source));
      } catch (RuntimeException unavailable) {
         return Optional.empty();
      }
   }

   private static Optional<Proof> authenticateOriginal(Workspace workspace, ApprovalRecord approval,
                                                       AutomationManifest manifest, FormalRunBatch.FormalRun run) {
      try {
         var evidence = run.evidence();
         require(!run.incomplete() && run.issues().isEmpty() && run.observed());
         require(evidence.realRun() && evidence.settled() && evidence.cleanReset()
            && !evidence.modelInvoked() && !evidence.simulated() && !evidence.dryRun());
         require(RunEvidence.ORIGIN_FORMAL.equals(evidence.origin())
            && RunEvidence.STATUS_FAILED.equals(evidence.terminalStatus()));
         require("cdp".equals(evidence.target().provider()) && evidence.target().navigationReached()
            && evidence.target().url().equals(evidence.target().reachedUrl()));
         require(evidence.assertions().stream().noneMatch(a -> RunEvidence.STATUS_FAILED.equals(a.status())));
         require(manifest.sourceDigest().equals(evidence.sourceDigest())
            && manifest.approvedCaseDigest().equals(evidence.approvedCaseDigest()));
         require(run.runId().equals(evidence.runId()) && manifest.caseId().equals(run.caseId()));
         var current = new ApprovalService(workspace.projectRoot());
         require(current.isCurrentCasesReadOnly(approval));
         require(current.casesApproval(workspace.flowId()).approvalId().equals(approval.approvalId()));

         String base = "runs/" + run.runId() + "/";
         String ref = base + "wait-failure.json";
         var receipt = map(Json.parseStrict(new String(artifact(workspace, run, ref, true), StandardCharsets.UTF_8)));
         require("karate-web-stale-wait-host/v1".equals(receipt.get("schema")) && "wait".equals(receipt.get("operation")));
         require(run.runId().equals(receipt.get("runId")) && run.caseId().equals(receipt.get("caseId")));
         require(manifest.sourceDigest().equals(receipt.get("sourceDigest"))
            && manifest.approvedCaseDigest().equals(receipt.get("approvedCaseDigest")));
         require(approval.approvalId().equals(receipt.get("approvalId"))
            && approval.snapshot().sha256().equals(receipt.get("approvalSnapshot")));
         require("cdp".equals(receipt.get("provider")) && evidence.target().url().equals(receipt.get("target")));
         require(base.concat("check.js").equals(receipt.get("sourceRef"))
            && base.concat("dom.html").equals(receipt.get("domRef")));
         byte[] source = artifact(workspace, run, (String) receipt.get("sourceRef"), false);
         require(Sha256.a(source).equals(manifest.sourceDigest()));
         byte[] dom = artifact(workspace, run, (String) receipt.get("domRef"), true);
         require(dom.length > 0 && Sha256.a(dom).equals(receipt.get("domSha256")));

         String selector = text(receipt.get("selector"));
         // This supported shape is deliberately only a stable ID, not general locator healing.
         require(selector.matches("#[A-Za-z_][A-Za-z0-9_-]*"));
         String statement = "bot.wait(\"" + selector + "\");";
         String[] lines = new String(source, StandardCharsets.UTF_8).split("\\n", -1);
         int failed = number(receipt.get("failedLine"));
         require(failed > 0 && failed <= lines.length && lines[failed - 1].equals(receipt.get("statement"))
            && lines[failed - 1].strip().equals(statement));
         List<Integer> waits = new ArrayList<>();
         for (int i = 0; i < lines.length; i++) {
            if (lines[i].strip().equals(statement)) waits.add(i + 1);
         }
         require(!waits.isEmpty() && waits.equals(((List<?>) receipt.get("redundantWaitLines"))
            .stream().map(StaleWaitProof::number).toList()));

         var frame = map(receipt.get("frame"));
         require(frame.equals(map(receipt.get("finalFrame"))));
         require(!text(frame.get("id")).isBlank() && !text(frame.get("loaderId")).isBlank()
            && evidence.target().url().equals(frame.get("url")));
         int old = number(receipt.get("oldBackendNodeId"));
         int document = number(receipt.get("documentBackendNodeId"));
         require(old > 0 && document > 0 && !text(receipt.get("oldObjectId")).isBlank()
            && !text(receipt.get("connectionId")).isBlank());
         var request = map(receipt.get("request"));
         var response = map(receipt.get("response"));
         require("DOM.scrollIntoViewIfNeeded".equals(request.get("method"))
            && old == number(map(request.get("params")).get("backendNodeId")));
         require(number(request.get("id")) > 0 && number(request.get("id")) == number(response.get("id")));
         var error = map(response.get("error"));
         require(number(error.get("code")) == -32000 && "Node is detached from document".equals(error.get("message")));
         var oldRead = map(receipt.get("oldConnectedResponse"));
         require(!oldRead.containsKey("error")
            && Boolean.FALSE.equals(map(map(oldRead.get("result")).get("result")).get("value")));
         require(!receipt.containsKey("probeError") && number(receipt.get("probeElapsedMillis")) >= 0
            && number(receipt.get("probeElapsedMillis")) <= 20000);

         var observations = (List<?>) receipt.get("observations");
         require(observations.size() == 2);
         int replacement = 0;
         String observedText = null;
         for (Object value : observations) {
            var sample = map(value);
            require(selector.equals(sample.get("selector")) && frame.equals(map(sample.get("frame")))
               && document == number(sample.get("documentBackendNodeId")));
            require(number(sample.get("count")) == 1 && Boolean.TRUE.equals(sample.get("connected"))
               && sample.get("text") instanceof String);
            int node = number(sample.get("backendNodeId"));
            require(node > 0 && node != old && (replacement == 0 || replacement == node));
            replacement = node;
            String content = (String) sample.get("text");
            require(observedText == null || observedText.equals(content));
            observedText = content;
            var read = map(sample.get("readResponse"));
            require(!read.containsKey("error"));
            var result = map(read.get("result"));
            require(!result.containsKey("exceptionDetails"));
            var nativeValue = map(map(result.get("result")).get("value"));
            require(Boolean.TRUE.equals(nativeValue.get("connected")) && content.equals(nativeValue.get("text")));
         }

         var trace = (List<?>) receipt.get("hostTrace");
         require(trace.size() >= 15 && trace.size() <= 32);
         int queries = 0;
         Set<Integer> ids = new HashSet<>();
         boolean original = false;
         boolean detached = false;
         for (Object item : trace) {
            var call = map(item);
            require(receipt.get("connectionId").equals(call.get("connectionId")));
            var sent = map(call.get("request"));
            var received = map(call.get("response"));
            int id = number(sent.get("id"));
            require(id > 0 && ids.add(id) && id == number(received.get("id")));
            require(text(receipt.get("protocolSessionId")).equals(text(sent.get("sessionId"))));
            String method = text(sent.get("method"));
            require(Set.of("Page.getFrameTree", "DOM.getDocument", "DOM.querySelector", "DOM.describeNode",
               "DOM.resolveNode", "DOM.scrollIntoViewIfNeeded", "DOM.querySelectorAll", "Runtime.callFunctionOn",
               "Runtime.evaluate").contains(method));
            if (method.equals("DOM.querySelectorAll")) {
               require(selector.equals(map(sent.get("params")).get("selector")));
               queries++;
            }
            if (sent.equals(request) && received.equals(response)) original = true;
            if (received.equals(oldRead)) {
               require(method.equals("Runtime.callFunctionOn")
                  && receipt.get("oldObjectId").equals(map(sent.get("params")).get("objectId")));
               detached = true;
            }
         }
         require(original && detached && queries == 2);
         return Optional.of(new Proof(source, Set.copyOf(waits),
            List.of(ref, (String) receipt.get("sourceRef"), (String) receipt.get("domRef"))));
      } catch (RuntimeException unsupported) {
         return Optional.empty();
      }
   }

   /**
    * Read-only non-business presentation. No caller evidence, source-mode flag or execution
    * proof is accepted/returned. A historical before-source is admitted only through the exact
    * completed repair journal, original formal owner and adopted regression linkage.
    */
   public static List<Map<String, Object>> readCompletedHistory(Workspace workspace, List<String> issues) {
      List<Map<String, Object>> result = new ArrayList<>();
      java.nio.file.Path directory = workspace.resolve("journal");
      if (!java.nio.file.Files.isDirectory(directory)) return List.of();
      try (var paths = java.nio.file.Files.list(directory)) {
         for (var path : paths.filter(p -> p.getFileName().toString().startsWith("post-repairing-")
               && p.getFileName().toString().endsWith(".json")).sorted().toList()) {
            try {
               var journal = read(workspace, "journal/" + path.getFileName());
               if (!"completed".equals(journal.get("status"))) continue;
               result.add(completedHistory(workspace, journal));
            } catch (RuntimeException unavailable) {
               issues.add("diagnosis.helper-history.invalid:" + path.getFileName());
            }
         }
      } catch (java.io.IOException unavailable) {
         issues.add("diagnosis.helper-history.unreadable");
      }
      return List.copyOf(result);
   }

   private static Map<String, Object> completedHistory(Workspace workspace, Map<?, ?> journal) {
      var approvals = new ApprovalService(workspace.projectRoot());
      var approval = approvals.casesApproval(workspace.flowId());
      require(approval != null && approvals.isCurrentCasesReadOnly(approval));
      require("post-REPAIRING".equals(journal.get("stage")));
      var inputs = map(journal.get("inputs"));
      var outputs = map(journal.get("outputs"));
      require(approval.approvalId().equals(inputs.get("approvalId"))
         && approval.digest().equals(inputs.get("approvalDigest")));
      require("EXECUTING".equals(outputs.get("nextState")));
      var completionRef = ((List<?>) outputs.get("artifacts")).stream().map(StaleWaitProof::map)
         .filter(ref -> text(ref.get("path")).startsWith("analyses/repairs/")
            && text(ref.get("path")).endsWith(".json.completion.json")).toList();
      require(completionRef.size() == 1);
      String completionPath = text(completionRef.getFirst().get("path"));
      verifyRef(workspace, completionRef.getFirst());
      String attemptPath = completionPath.substring(0, completionPath.length() - ".completion.json".length());
      var attempt = read(workspace, attemptPath);
      var completion = read(workspace, completionPath);
      String attemptId = text(attempt.get("attemptId"));
      String caseId = text(attempt.get("caseId"));
      String script = text(attempt.get("scriptRef"));
      String before = text(attempt.get("beforeSourceDigest"));
      String after = text(attempt.get("afterSourceDigest"));
      String runId = text(attempt.get("diagnosisRunId"));
      require(attemptId.equals(text(journal.get("id")) + "-candidate"));
      require("karate-test-flow-repair-attempt/v1".equals(attempt.get("schema"))
         && "formal".equals(attempt.get("phase")) && "automation-defect".equals(attempt.get("classification"))
         && "accepted".equals(attempt.get("decision")) && Boolean.TRUE.equals(attempt.get("accepted"))
         && Boolean.TRUE.equals(attempt.get("budgetConsumed")) && ((List<?>) attempt.get("issues")).isEmpty());
      require("".equals(attempt.get("failedAssertionId")) && "".equals(attempt.get("expected")) && "".equals(attempt.get("actual")));
      require(before.equals(map(inputs.get("sources")).get(script)) && after.equals(map(outputs.get("sources")).get(script)));
      require("karate-test-flow-repair-completion/v1".equals(completion.get("schema"))
         && "completed".equals(completion.get("decision")) && Boolean.TRUE.equals(completion.get("complete"))
         && attemptId.equals(completion.get("attemptId")) && caseId.equals(completion.get("caseId"))
         && script.equals(completion.get("scriptRef")) && after.equals(completion.get("afterSourceDigest"))
         && "verified-green".equals(completion.get("validationStatus"))
         && "passed".equals(completion.get("formalTerminalStatus"))
         && Boolean.FALSE.equals(completion.get("regressionIncomplete")) && ((List<?>) completion.get("issues")).isEmpty());

      var snapshot = ApprovedAuthoring.snapshot(workspace, approval);
      require(ApprovedAuthoring.strings(snapshot.get("selectedCaseIds")).contains(caseId));
      var manifests = (List<?>) read(workspace, ApprovedEvidenceIndex.MANIFEST_FILE).get("manifests");
      var manifest = manifests.stream().map(value -> MAPPER.convertValue(value, AutomationManifest.class))
         .filter(value -> caseId.equals(value.caseId()) && script.equals(value.scriptRef())).findFirst().orElseThrow();
      require(after.equals(manifest.sourceDigest()));
      require(manifest.approvedCaseDigest().equals(AutomationManifest.caseDigest(ApprovedAuthoring.cases(workspace)
         .stream().filter(value -> caseId.equals(value.caseId())).findFirst().orElseThrow())));
      var originalBatch = originalBatch(workspace, caseId, runId);
      var original = originalBatch.runs().stream().filter(value -> caseId.equals(value.caseId()) && runId.equals(value.runId())).findFirst().orElseThrow();
      require(script.equals(original.scriptRef()) && before.equals(original.evidence().sourceDigest())
         && original.evidence().assertions().isEmpty());
      var originalProof = authenticateOriginal(workspace, approval, manifest.withSourceDigest(before), original).orElseThrow();
      ownedOperation(workspace, approval, originalBatch.batchId(), script, before);

      String regressionId = text(completion.get("regressionBatchId"));
      var regression = io.karatelabs.ext.testflow.execution.FormalExecutionService.readOwnedHistory(workspace, regressionId);
      ownedOperation(workspace, approval, regressionId, script, after);
      journalArtifact(workspace, journal, "execution/formal/batches/" + regressionId + ".json");
      require(!regression.incomplete() && regression.issues().isEmpty()
         && regression.approvedCases() == number(completion.get("regressionApprovedCases"))
         && regression.executed() == number(completion.get("regressionExecuted"))
         && regression.blocked() == number(completion.get("regressionBlocked"))
         && regression.unimplemented() == number(completion.get("regressionUnimplemented")));
      String repairedId = text(completion.get("formalRunId"));
      var repaired = regression.runs().stream().filter(value -> caseId.equals(value.caseId()) && repairedId.equals(value.runId())).findFirst().orElseThrow();
      require(repaired.observed() && !repaired.incomplete() && repaired.issues().isEmpty()
         && "passed".equals(repaired.terminalStatus()) && repaired.evidence().realRun()
         && repaired.evidence().cleanReset() && script.equals(repaired.scriptRef())
         && after.equals(repaired.evidence().sourceDigest())
         && manifest.approvedCaseDigest().equals(repaired.evidence().approvedCaseDigest())
         && repaired.evidence().executedAssertionIds().containsAll(manifest.assertionIds()));
      byte[] repairedSource = artifact(workspace, repaired, "runs/" + repairedId + "/check.js", true);
      require(originalProof.permits(originalProof.source, repairedSource));
      require(Arrays.equals(repairedSource, ApprovedAuthoring.read(workspace, script)));

      String diagnosisPath = "failures/" + runId + ".json";
      var diagnosisJournal = completedJournal(workspace, "post-DIAGNOSING", diagnosisPath);
      require(approval.approvalId().equals(map(diagnosisJournal.get("inputs")).get("approvalId"))
         && before.equals(map(map(diagnosisJournal.get("inputs")).get("sources")).get(script)));
      var refs = new ArrayList<String>();
      refs.add("runs/" + runId + "/testflow-run-evidence.json");
      refs.addAll(originalProof.evidenceRefs());
      var corroboration = new io.karatelabs.ext.testflow.diagnosis.DiagnosisRequest.Corroboration(
         "", "", "", manifest.assertionIds(), original.observed(), original.evidence().realRun(),
         false, true, false, false, false, original.incomplete());
      var analysis = new io.karatelabs.ext.testflow.diagnosis.FailureDiagnosisService().diagnose(
         new io.karatelabs.ext.testflow.diagnosis.DiagnosisRequest(caseId, "formal", runId, original.evidence(),
            "", List.of(), corroboration, refs));
      Map<String, Object> expectedDiagnosis = new java.util.LinkedHashMap<>(MAPPER.convertValue(analysis, Map.class));
      expectedDiagnosis.put("classification", analysis.classification().wire());
      expectedDiagnosis.put("approvalId", approval.approvalId());
      require(expectedDiagnosis.equals(read(workspace, diagnosisPath)));

      var candidateRefs = ((List<?>) outputs.get("artifacts")).stream().map(StaleWaitProof::map)
         .filter(ref -> text(ref.get("path")).endsWith("/repair-candidate.json")).toList();
      require(candidateRefs.size() == 1);
      verifyRef(workspace, candidateRefs.getFirst());
      String candidatePath = text(candidateRefs.getFirst().get("path"));
      require(List.of(diagnosisPath, candidatePath).equals(attempt.get("evidenceRefs")));
      require(Arrays.equals(repairedSource, text(read(workspace, candidatePath).get("source")).getBytes(StandardCharsets.UTF_8)));
      String budgetPath = "analyses/repair-budgets/" + java.nio.file.Path.of(attemptPath).getParent().getFileName() + ".json";
      var budget = read(workspace, budgetPath);
      int limit = number(map(snapshot.get("executionPolicy")).get("maxRepairs"));
      int used = number(attempt.get("repairsUsed"));
      require("karate-test-flow-repair-budget/v1".equals(budget.get("schema")) && caseId.equals(budget.get("caseId"))
         && script.equals(budget.get("scriptRef")) && limit == number(budget.get("maxRepairs"))
         && limit == number(attempt.get("repairsLimit")) && used > 0 && used <= limit
         && limit - used == number(attempt.get("repairsRemaining")));
      try (var files = java.nio.file.Files.list(workspace.resolve(attemptPath).getParent())) {
         long consumed = files.filter(path -> path.getFileName().toString().endsWith(".json")
               && !path.getFileName().toString().endsWith(".completion.json"))
            .map(path -> read(workspace, workspace.root().relativize(path).toString()))
            .filter(value -> Boolean.TRUE.equals(value.get("budgetConsumed"))).count();
         require(consumed == used);
      } catch (java.io.IOException unavailable) { throw new IllegalStateException(unavailable); }

      Map<String, Object> row = new java.util.LinkedHashMap<>();
      row.put("kind", "stale-wait-helper"); row.put("caseId", caseId); row.put("scriptRef", script);
      row.put("classification", "automation-defect"); row.put("runId", runId); row.put("originalBatchId", originalBatch.batchId());
      row.put("beforeSourceDigest", before); row.put("afterSourceDigest", after); row.put("attemptId", attemptId);
      row.put("attemptRef", attemptPath); row.put("completionRef", completionPath); row.put("diagnosisRef", diagnosisPath);
      row.put("diagnosisSha256", Sha256.a(ApprovedAuthoring.read(workspace, diagnosisPath)));
      row.put("candidateRef", candidatePath); row.put("repairedRunId", repairedId); row.put("regressionBatchId", regressionId);
      row.put("repairsUsed", used); row.put("repairsLimit", limit); row.put("assertionCount", 0);
      row.put("businessResult", "PENDING"); row.put("evidenceRefs", List.copyOf(refs));
      return Map.copyOf(row);
   }

   private static FormalRunBatch originalBatch(Workspace workspace, String caseId, String runId) {
      var history = (List<?>) new io.karatelabs.ext.testflow.core.FlowStore(workspace).load().data().get(FormalRunBatch.HISTORY_DATA_KEY);
      var matches = history.stream().map(value -> FormalRunBatch.BatchHistory.fromMap(ApprovedAuthoring.map(value)))
         .filter(value -> workspace.flowId().equals(value.flowId()) && value.runs().stream()
            .anyMatch(run -> caseId.equals(run.caseId()) && runId.equals(run.runId()))).toList();
      require(matches.size() == 1);
      return io.karatelabs.ext.testflow.execution.FormalExecutionService.readOwnedHistory(workspace, matches.getFirst().batchId());
   }

   private static void ownedOperation(Workspace workspace, ApprovalRecord approval, String batchId, String script, String source) {
      var journal = completedJournal(workspace, "post-EXECUTING", "execution/formal/batches/" + batchId + ".json");
      String ownerId = text(journal.get("id"));
      require(ownerId.matches("post-executing-[A-Za-z0-9_-]{1,128}"));
      require(source.equals(map(map(journal.get("outputs")).get("sources")).get(script)));
      var inputs = map(journal.get("inputs"));
      require(approval.approvalId().equals(inputs.get("approvalId")));
      if (inputs.containsKey("reconciledOperation")) {
         // Production recovery emits one replacement receipt, not a new formal operation. Resolve
         // only that explicit shape, to its original interrupted journal and durable owner. Never
         // follow chains or use a completed journal as substitute execution authority.
         require(inputs.keySet().equals(Set.of("approvalId", "reconciledOperation")));
         String originalId = text(inputs.get("reconciledOperation"));
         require(originalId.matches("post-executing-[A-Za-z0-9_-]{1,128}") && !originalId.equals(ownerId));
         var original = read(workspace, "journal/" + originalId + ".json");
         require(originalId.equals(original.get("id")) && "post-EXECUTING".equals(original.get("stage"))
            && "interrupted".equals(original.get("status")) && map(original.get("outputs")).isEmpty());
         inputs = map(original.get("inputs"));
         require(!inputs.containsKey("reconciledOperation"));
         ownerId = originalId;
      }
      require(approval.approvalId().equals(inputs.get("approvalId")) && approval.digest().equals(inputs.get("approvalDigest"))
         && source.equals(map(inputs.get("sources")).get(script)));
      var operations = map(new io.karatelabs.ext.testflow.core.FlowStore(workspace).load().data().get("formalOperations"));
      var operation = map(operations.get(ownerId));
      require("completed".equals(operation.get("status")) && batchId.equals(operation.get("batchId")));
      require(operations.values().stream().map(StaleWaitProof::map)
         .filter(value -> batchId.equals(value.get("batchId")) && "completed".equals(value.get("status"))).count() == 1);
   }

   private static Map<?, ?> completedJournal(Workspace workspace, String stage, String artifact) {
      List<Map<?, ?>> matches = new ArrayList<>();
      try (var files = java.nio.file.Files.list(workspace.resolve("journal"))) {
         for (var path : files.filter(p -> p.getFileName().toString().endsWith(".json")).toList()) {
            var value = read(workspace, "journal/" + path.getFileName());
            if (!stage.equals(value.get("stage")) || !"completed".equals(value.get("status"))) continue;
            var refs = (List<?>) map(value.get("outputs")).get("artifacts");
            if (refs.stream().map(StaleWaitProof::map).anyMatch(ref -> artifact.equals(ref.get("path")))) {
               require(path.getFileName().toString().equals(text(value.get("id")) + ".json"));
               journalArtifact(workspace, value, artifact);
               matches.add(value);
            }
         }
      } catch (java.io.IOException unavailable) { throw new IllegalStateException(unavailable); }
      require(matches.size() == 1);
      return matches.getFirst();
   }

   private static void journalArtifact(Workspace workspace, Map<?, ?> journal, String path) {
      var refs = ((List<?>) map(journal.get("outputs")).get("artifacts")).stream().map(StaleWaitProof::map)
         .filter(value -> path.equals(value.get("path"))).toList();
      require(refs.size() == 1);
      verifyRef(workspace, refs.getFirst());
   }

   private static void verifyRef(Workspace workspace, Map<?, ?> ref) {
      byte[] bytes = ApprovedAuthoring.read(workspace, text(ref.get("path")));
      require(bytes.length == number(ref.get("size")) && Sha256.a(bytes).equals(ref.get("sha256")));
   }

   private static Map<?, ?> read(Workspace workspace, String path) {
      return map(Json.parseStrict(new String(ApprovedAuthoring.read(workspace, path), StandardCharsets.UTF_8)));
   }

   private static byte[] artifact(Workspace workspace, FormalRunBatch.FormalRun run, String path, boolean both) {
      var refs = run.record().artifacts().stream().filter(a -> a.path().equals(path)).distinct().toList();
      require(refs.size() == 1);
      ArtifactRef ref = refs.getFirst();
      require(!both || run.evidence().artifacts().contains(ref));
      byte[] bytes = ApprovedAuthoring.read(workspace, path);
      require(bytes.length == ref.size() && Sha256.a(bytes).equals(ref.sha256()));
      return bytes;
   }

   private static Map<?, ?> map(Object value) {
      require(value instanceof Map<?, ?>);
      return (Map<?, ?>) value;
   }

   private static int number(Object value) {
      require(value instanceof Number);
      return ((Number) value).intValue();
   }

   private static String text(Object value) { return value instanceof String s ? s : ""; }

   private static void require(boolean condition) {
      if (!condition) throw new SecurityException("unsupported stale-wait proof");
   }

   static final class Proof {
      private final byte[] source;
      private final Set<Integer> waits;
      private final List<String> refs;

      private Proof(byte[] source, Set<Integer> waits, List<String> refs) {
         this.source = source.clone();
         this.waits = waits;
         this.refs = refs;
      }

      List<String> evidenceRefs() { return refs; }

      boolean permits(byte[] before, byte[] after) {
         if (!Arrays.equals(source, before)) return false;
         String[] lines = new String(before, StandardCharsets.UTF_8).split("(?<=\\n)", -1);
         var expected = new StringBuilder();
         for (int i = 0; i < lines.length; i++) {
            if (!waits.contains(i + 1)) expected.append(lines[i]);
         }
         return Arrays.equals(expected.toString().getBytes(StandardCharsets.UTF_8), after);
      }
   }
}
