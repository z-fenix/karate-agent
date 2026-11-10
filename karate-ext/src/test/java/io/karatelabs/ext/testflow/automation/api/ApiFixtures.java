package io.karatelabs.ext.testflow.automation.api;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.AuthoringContext;
import io.karatelabs.ext.testflow.automation.ChannelContext;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic fixtures for restricted REST authoring.
 *
 * <p>The approved case is a formal API case whose observable expectation is pinned in its
 * {@code expectedResult}/{@code assertionPlan}. Imported assets deliberately assert an invented
 * 500 response so tests can prove they remain evidence and never create approval.</p>
 */
public final class ApiFixtures {

   public static final String FLOW_ID = "flow-1";
   public static final String CASE_ID = "USR-001";
   public static final String CRITERION_1 = "REQ-001/criterion-1";
   public static final String CRITERION_2 = "REQ-001/criterion-2";
   public static final String APPROVAL_ID = "approval-1";
   public static final String APPROVAL_DIGEST = "a".repeat(64);
   public static final String FEATURE_ASSET = "feature";

   private static final String METHOD_PATH = "GET /api/users/USR-001";
   private static final String REQUEST_BODY = "{\"name\":\"alice\"}";

   private ApiFixtures() {
   }

   // ---- approved case ----

   public static CanonicalCase approvedCase() {
      return caseWithExpectedResult(
         "1. 响应状态 200\n2. 业务码 0\n3. 响应体 id 等于 USR-001\n4. 响应体 name 等于 alice");
   }

   /** The same approved expectation with no 500 anywhere in its definition. */
   public static CanonicalCase caseWithout500Expectation() {
      return approvedCase();
   }

   private static CanonicalCase caseWithExpectedResult(String expectedResult) {
      Map<String, Object> metadata = new LinkedHashMap<>();
      metadata.put("requirementCriteria", List.of(CRITERION_1, CRITERION_2));
      metadata.put("testPointIds", List.of("TP-API-001"));
      metadata.put("sourceCitations", List.of(citation()));
      metadata.put("sourceVersions", List.of("v1"));
      metadata.put("changeIds", List.of("CHG-001"));
      metadata.put("priorityRationale", "fixture approved API priority");
      metadata.put("protocol", "rest");
      metadata.put("surface", "api");
      metadata.put("target", "user-service");
      metadata.put("fixtures", List.of("alice user"));
      metadata.put("assertionPlan", List.of(
         METHOD_PATH, "request body " + REQUEST_BODY, "status 200", "business.code 0",
         "body.id USR-001", "body.name alice", CRITERION_1, CRITERION_2));
      metadata.put("oracle", "docs/prd.md#USR-001");
      metadata.put("mockPolicy", "none");
      metadata.put("destructive", false);
      metadata.put("evidencePlan", List.of("authoring run evidence"));
      metadata.put("caseType", "api");
      Map<String, Object> automation = new LinkedHashMap<>();
      automation.put("candidate", "yes");
      automation.put("layer", "api");
      automation.put("status", "not_implemented");
      automation.put("reason", "fixture formal API case is authorized for automation");
      automation.put("script_ref", "");
      automation.put("evidence_ref", "");
      metadata.put("automation", automation);
      return new CanonicalCase(CASE_ID, "用户", "按用户 ID 查询", "已登录用户",
         "1. 发送 " + METHOD_PATH + "\n2. 请求体 " + REQUEST_BODY,
         expectedResult, "P0", "未执行", CanonicalCase.FORMAL, null, metadata);
   }

   private static Map<String, Object> citation() {
      Map<String, Object> citation = new LinkedHashMap<>();
      citation.put("sourceId", "docs/prd.md");
      citation.put("version", "v1");
      citation.put("section", "USR-001 按用户 ID 查询");
      citation.put("changeId", "CHG-001");
      citation.put("rule", "查询返回已批准的用户");
      citation.put("effective", true);
      return citation;
   }

   // ---- feature sources ----

   public static FeatureSource approvedFeature() {
      return FeatureSource.of(feature(false, true));
   }

   public static FeatureSource featureWithBareParentAnchor() {
      return FeatureSource.of(feature(true, true));
   }

   public static FeatureSource featureAssertingInvented500() {
      return FeatureSource.of("""
         Feature: USR-001 evidence-only imported asset

           @scenario=USR-001-main
           @req=REQ-001/criterion-1 @req=REQ-001/criterion-2
           Scenario: imported contract asserts an unapproved 500
             * method get
             * url '/api/users/USR-001'
             * request {"name":"alice"}
             * status 500
             * match response.code == 500
             * match response.error == 'invented'
         """);
   }

   public static FeatureSource weakFeature() {
      return FeatureSource.of("""
         Feature: USR-001 weak assertions

           @scenario=USR-001-main
           @req=REQ-001/criterion-1 @req=REQ-001/criterion-2
           Scenario: only the status is asserted
             * method get
             * url '/api/users/USR-001'
             * request {"name":"alice"}
             * status 200
         """);
   }

   public static FeatureSource featureWithoutRequestEvidence() {
      return FeatureSource.of("""
         Feature: USR-001 no request evidence

           @scenario=USR-001-main
           @req=REQ-001/criterion-1 @req=REQ-001/criterion-2
           Scenario: no method, path or request
             * status 200
             * match response.code == 0
             * match response.id == 'USR-001'
         """);
   }

   /** The exported shape of a Postman/curl/HAR import: an untrusted observation only. */
   public static String importedContractWithInvented500() {
      return featureAssertingInvented500().text();
   }

   private static String feature(boolean bareParentAnchor, boolean strong) {
      String anchors = bareParentAnchor
         ? "    @req=REQ-001" : "    @req=" + CRITERION_1 + " @req=" + CRITERION_2;
      StringBuilder text = new StringBuilder();
      text.append("Feature: USR-001 approved REST scenario\n\n");
      text.append("  @scenario=USR-001-main\n");
      text.append(anchors).append('\n');
      text.append("  @assertion=USR-001-A1 @assertion=USR-001-A2 @assertion=USR-001-A3\n");
      text.append("  Scenario: approved user lookup\n");
      text.append("    * method get\n");
      text.append("    * url '/api/users/USR-001'\n");
      text.append("    * request ").append(REQUEST_BODY).append('\n');
      text.append("    * status 200\n");
      text.append("    * match response.code == 0\n");
      if (strong) {
         text.append("    * match response.id == 'USR-001'\n");
         text.append("    * match response.name == 'alice'\n");
      }
      return text.toString();
   }

   // ---- workspace and authorization fixture ----

   public static Fixture installAuthoringWorkspace(Path root) {
      return installAuthoringWorkspace(root, approvedCase(),
         new CaseApprovalRequest.ExecutionPolicy("staging", List.of("api.example.test"),
            List.of("rest"), List.of(), List.of("qa"), List.of("secret://qa/user"),
            List.of(), List.of(), "none", 0, 2));
   }

   public static Fixture installAuthoringWorkspace(Path root, CanonicalCase approvedCase,
                                                   CaseApprovalRequest.ExecutionPolicy policy) {
      Path projectRoot = root.toAbsolutePath().normalize();
      Workspace workspace = Workspace.create(projectRoot, FLOW_ID);
      FlowStore store = new FlowStore(workspace);
      store.create(TestFlowMode.REQUIREMENT_TO_AUTOMATION);
      store.update(flow -> flow.withState(TestFlowState.AUTHORING));
      writeCanonicalCases(workspace, approvedCase);

      byte[] snapshotBytes = pretty(map(
         "schema", "karate-test-flow-approval/v1",
         "kind", ApprovalRecord.KIND_CASES,
         "digest", APPROVAL_DIGEST,
         "flowId", FLOW_ID));
      ArtifactRef snapshot = workspace.writeNew(
         "approvals/cases-" + APPROVAL_ID + ".snapshot.json", snapshotBytes);
      ApprovalRecord approval = new ApprovalRecord(APPROVAL_ID, ApprovalRecord.KIND_CASES,
         "qa", "cli", "2026-11-10T00:00:00Z", APPROVAL_DIGEST, snapshot);

      List<String> selected = List.of(approvedCase.caseId());
      Map<String, Object> record = new LinkedHashMap<>();
      record.put("approvalId", APPROVAL_ID);
      record.put("kind", ApprovalRecord.KIND_CASES);
      record.put("actor", approval.actor());
      record.put("origin", approval.origin());
      record.put("approvedAt", approval.approvedAt());
      record.put("digest", approval.digest());
      record.put("snapshot", artifactMap(snapshot));
      record.put("selectedCaseIds", selected);
      record.put("executionPolicy", policyMap(policy));
      workspace.writeNew("approvals/cases-" + APPROVAL_ID + ".json", pretty(record));

      Map<String, Object> flowApproval = new LinkedHashMap<>(record);
      store.update(flow -> {
         Map<String, Object> data = new LinkedHashMap<>(flow.data());
         data.put("casesApproval", flowApproval);
         return flow.withData(data);
      });

      AuthoringContext context = new AuthoringContext(workspace, approval, selected, policy,
         approvedCase, AutomationManifest.caseDigest(approvedCase), channelContext());
      return new Fixture(workspace, approval, policy, context);
   }

   public static ChannelContext channelContext() {
      return ChannelContext.of(Map.of(), Map.of("target", "user-service"), java.util.Set.of(),
         List.of("secret://qa/user"));
   }

   public static void writeCanonicalCases(Workspace workspace, CanonicalCase value) {
      Map<String, Object> document = new LinkedHashMap<>();
      document.put("schema", "karate-test-flow-canonical-cases/v1");
      document.put("evidenceLevel", "L2");
      document.put("cases", List.of(caseMap(value)));
      document.put("analysis", List.of());
      workspace.replaceAtomic("design/canonical-cases.json", pretty(document));
   }

   public static void changeCurrentExpectedResult(Workspace workspace, String expectedResult) {
      CanonicalCase current = approvedCase();
      Map<String, Object> metadata = new LinkedHashMap<>(current.metadata());
      CanonicalCase changed = new CanonicalCase(current.caseId(), current.module(),
         current.title(), current.preconditions(), current.steps(), expectedResult,
         current.priority(), current.executionResult(), current.caseSet(), current.gap(),
         metadata);
      writeCanonicalCases(workspace, changed);
   }

   public static byte[] pretty(Object value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   public static Map<String, Object> caseMap(CanonicalCase value) {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("caseId", value.caseId());
      map.put("module", value.module());
      map.put("title", value.title());
      map.put("preconditions", value.preconditions());
      map.put("steps", value.steps());
      map.put("expectedResult", value.expectedResult());
      map.put("priority", value.priority());
      map.put("executionResult", value.executionResult());
      map.put("caseSet", value.caseSet());
      if (value.gap() != null) {
         map.put("gap", value.gap());
      }
      map.put("metadata", value.metadata());
      return map;
   }

   public static Map<String, Object> policyMap(CaseApprovalRequest.ExecutionPolicy policy) {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("targetEnvironment", policy.targetEnvironment());
      map.put("allowedHosts", policy.allowedHosts());
      map.put("protocols", policy.protocols());
      map.put("browsers", policy.browsers());
      map.put("accountRoles", policy.accountRoles());
      map.put("secretReferences", policy.secretReferences());
      map.put("allowedWriteCaseIds", policy.allowedWriteCaseIds());
      map.put("allowedCleanupCaseIds", policy.allowedCleanupCaseIds());
      map.put("mockPolicy", policy.mockPolicy());
      map.put("maxRetries", policy.maxRetries());
      map.put("maxRepairs", policy.maxRepairs());
      return map;
   }

   public static Map<String, Object> artifactMap(ArtifactRef artifact) {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("path", artifact.path());
      map.put("sha256", artifact.sha256());
      map.put("size", artifact.size());
      return map;
   }

   public static Map<String, Object> map(Object... pairs) {
      Map<String, Object> map = new LinkedHashMap<>();
      for (int index = 0; index < pairs.length; index += 2) {
         map.put(String.valueOf(pairs[index]), pairs[index + 1]);
      }
      return map;
   }

   public static byte[] read(Workspace workspace, String relative) {
      try {
         return Files.readAllBytes(workspace.resolve(relative));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   public static String sha(byte[] bytes) {
      return Sha256.a(bytes);
   }

   public static List<String> fileNames(Path directory) {
      if (!Files.isDirectory(directory)) {
         return List.of();
      }
      try (var stream = Files.list(directory)) {
         List<String> names = new ArrayList<>();
         stream.forEach(path -> names.add(path.getFileName().toString()));
         names.sort(String::compareTo);
         return List.copyOf(names);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   public record Fixture(Workspace workspace, ApprovalRecord approval,
                         CaseApprovalRequest.ExecutionPolicy policy,
                         AuthoringContext context) {
   }
}
