package io.karatelabs.ext.testflow.automation;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;

/** Shared post-T guard for conditional authoring. Caller must hold the owning flow lock. */
public final class ApprovedAuthoring {
   private ApprovedAuthoring() { }

   public static CanonicalCase requireCurrent(AuthoringContext context) {
      Workspace workspace = context.workspace();
      var flow = new FlowStore(workspace).load();
      if (flow.state() != TestFlowState.AUTHORING || flow.mode() == TestFlowMode.ANALYSIS
         || !flow.flowId().equals(workspace.flowId())) {
         throw new SecurityException("conditional authoring requires the persisted post-T AUTHORING state");
      }
      ApprovalService approvals = new ApprovalService(workspace.projectRoot());
      ApprovalRecord persisted = approvals.casesApproval(workspace.flowId());
      if (!context.approval().equals(persisted) || !approvals.isCurrentCases(persisted)) {
         throw new SecurityException("the exact current persisted R/T approval is required");
      }
      Map<String, Object> snapshot = snapshot(workspace, persisted);
      if (!snapshot.get("selectedCaseIds").equals(context.selectedCaseIds())
         || !policy(map(snapshot.get("executionPolicy"))).equals(context.executionPolicy())) {
         throw new SecurityException("authoring selection/policy differs from the persisted T snapshot");
      }
      if (!context.selectedCaseIds().contains(context.testCase().caseId())) {
         throw new SecurityException("case is outside T selection");
      }
      CanonicalCase current = cases(workspace).stream()
         .filter(c -> c.caseId().equals(context.testCase().caseId())).findFirst()
         .orElseThrow(() -> new SecurityException("approved canonical case is missing"));
      if (!AutomationManifest.caseDigest(current).equals(context.approvedCaseDigest())
         || !AutomationManifest.caseDigest(current).equals(AutomationManifest.caseDigest(context.testCase()))
         || !current.formal() || !"yes".equals(current.metadataMap("automation").get("candidate"))) {
         throw new SecurityException("the exact current approved case digest and candidate=yes are required");
      }
      if (!context.executionPolicy().protocols().contains(current.metadataText("protocol"))) {
         throw new SecurityException("protocol is outside the approved execution policy");
      }
      if (!context.executionPolicy().secretReferences().containsAll(context.channelContext().secretReferences())) {
         throw new SecurityException("secret references are outside the approved execution policy");
      }
      return current;
   }

   public static Map<String, Object> snapshot(Workspace workspace, ApprovalRecord approval) {
      byte[] bytes = read(workspace, approval.snapshot().path());
      if (!Sha256.a(bytes).equals(approval.snapshot().sha256()) || bytes.length != approval.snapshot().size()) {
         throw new SecurityException("T snapshot bytes changed");
      }
      Map<String, Object> value = map(Json.parseStrict(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)));
      if (!"karate-test-flow-approval/v1".equals(value.get("schema"))
         || !ApprovalRecord.KIND_CASES.equals(value.get("kind"))
         || !workspace.flowId().equals(value.get("flowId")) || !approval.digest().equals(value.get("digest"))) {
         throw new SecurityException("T snapshot identity changed");
      }
      return value;
   }

   public static List<CanonicalCase> cases(Workspace workspace) {
      return new CanonicalCaseValidator().read(JsonMapper.builder().build().readTree(read(workspace,
         "design/canonical-cases.json")));
   }

   public static CaseApprovalRequest.ExecutionPolicy policy(Map<String, Object> value) {
      return new CaseApprovalRequest.ExecutionPolicy(text(value.get("targetEnvironment")),
         strings(value.get("allowedHosts")), strings(value.get("protocols")), strings(value.get("browsers")),
         strings(value.get("accountRoles")), strings(value.get("secretReferences")),
         strings(value.get("allowedWriteCaseIds")), strings(value.get("allowedCleanupCaseIds")),
         text(value.get("mockPolicy")), number(value.get("maxRetries")), number(value.get("maxRepairs")));
   }

   public static byte[] read(Workspace workspace, String path) {
      try {
         var confined = workspace.resolve(path);
         try (var input = Files.newInputStream(confined)) {
            byte[] bytes = input.readNBytes(1_048_577);
            if (bytes.length > 1_048_576) throw new SecurityException("conditional input exceeds byte limit");
            return bytes;
         }
      } catch (IOException e) { throw new SecurityException("conditional input is unavailable", e); }
   }

   @SuppressWarnings("unchecked")
   public static Map<String, Object> map(Object value) {
      return value instanceof Map<?, ?> ? (Map<String, Object>) value : Map.of();
   }
   public static List<String> strings(Object value) {
      if (!(value instanceof List<?> list) || list.stream().anyMatch(x -> !(x instanceof String)))
         throw new SecurityException("expected a string list in the persisted approval");
      return list.stream().map(String.class::cast).toList();
   }
   private static int number(Object value) {
      if (!(value instanceof Number n)) throw new SecurityException("expected a policy bound");
      return n.intValue();
   }
   private static String text(Object value) { return value instanceof String s ? s : ""; }
}
