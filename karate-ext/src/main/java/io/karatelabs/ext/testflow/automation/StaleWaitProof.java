package io.karatelabs.ext.testflow.automation;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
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

/** ONE closed-world proof predicate, used only after current formal-owner reconciliation. */
final class StaleWaitProof {
   private StaleWaitProof() { }

   static Optional<Proof> authenticate(Workspace workspace, ApprovalRecord approval,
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
         require(current.isCurrentCases(approval));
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
         require(Arrays.equals(source, ApprovedAuthoring.read(workspace, manifest.scriptRef())));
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
