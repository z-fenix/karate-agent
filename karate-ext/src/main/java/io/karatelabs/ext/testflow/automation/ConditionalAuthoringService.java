package io.karatelabs.ext.testflow.automation;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/** Owning post-T conditional authoring path, retaining blocked cases in the manifest denominator. */
public final class ConditionalAuthoringService {
   private final Path projectRoot;
   public ConditionalAuthoringService(Path projectRoot) { this.projectRoot = projectRoot.toAbsolutePath().normalize(); }
   public Summary author(String flowId) {
      Workspace workspace = Workspace.open(projectRoot, flowId);
      try {
         return new FlowStore(workspace).withLock(() -> {
            var flow = new FlowStore(workspace).load();
            if (flow.state() != TestFlowState.AUTHORING || flow.mode() == TestFlowMode.ANALYSIS)
               throw new SecurityException("conditional authoring requires the persisted post-T AUTHORING state");
            var approvals = new ApprovalService(projectRoot);
            var approval = approvals.casesApproval(flowId);
            if (approval == null || !approvals.isCurrentCases(approval)) throw new SecurityException("current R/T required");
            var snapshot = ApprovedAuthoring.snapshot(workspace, approval);
            var selected = ApprovedAuthoring.strings(snapshot.get("selectedCaseIds"));
            var policy = ApprovedAuthoring.policy(ApprovedAuthoring.map(snapshot.get("executionPolicy")));
            List<AuthoringResult> results = new ArrayList<>();
            for (var assignment : ChannelRegistry.standard().route(ApprovedAuthoring.cases(workspace))) {
               var testCase = assignment.testCase();
               if (!selected.contains(testCase.caseId()) || !ProtocolSource.PROTOCOLS.contains(testCase.metadataText("protocol"))) continue;
               AuthoringResult result;
               if (assignment.channel() == null) result = new AuthoringResult(assignment.manifest(), List.of(), false,
                  String.valueOf(testCase.metadataMap("automation").get("candidate")));
               else result = assignment.channel().author(new AuthoringContext(workspace, approval, selected,
                  policy, testCase, AutomationManifest.caseDigest(testCase), ChannelContext.empty()));
               results.add(result);
            }
            publish(workspace, results);
            return new Summary(results);
         });
      } catch (RuntimeException e) { throw e; }
      catch (Exception e) { throw new IllegalStateException("conditional authoring failed", e); }
   }

   /** Shared sidecar publisher for channel authoring and trusted repair completion. Publication
    * alone grants no eligibility: static/formal owners independently recheck R/T and saved bytes. */
   public static void publish(Workspace workspace, List<AuthoringResult> results) {
      if (results.isEmpty()) return;
      List<Object> entries = new ArrayList<>();
      if (Files.exists(workspace.resolve(ApprovedEvidenceIndex.MANIFEST_FILE))) {
         var existing = ApprovedAuthoring.map(Json.parseStrict(new String(ApprovedAuthoring.read(workspace,
            ApprovedEvidenceIndex.MANIFEST_FILE), java.nio.charset.StandardCharsets.UTF_8)));
         if (!ApprovedEvidenceIndex.MANIFEST_SCHEMA.equals(existing.get("schema"))
            || !(existing.get("manifests") instanceof List<?> list)) throw new SecurityException("invalid automation manifest inventory");
         for (Object item : list) {
            String id = String.valueOf(ApprovedAuthoring.map(item).get("caseId"));
            if (results.stream().noneMatch(x -> x.manifest().caseId().equals(id))) entries.add(item);
         }
      }
      var mapper = JsonMapper.builder().build();
      for (var result : results) entries.add(mapper.convertValue(result.manifest(), Map.class));
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("schema", ApprovedEvidenceIndex.MANIFEST_SCHEMA);
      value.put("manifests", entries);
      workspace.replaceAtomic(ApprovedEvidenceIndex.MANIFEST_FILE, Json.toBytes(value));
   }
   public record Summary(List<AuthoringResult> results) {
      public Summary { results = List.copyOf(results); }
   }
}
