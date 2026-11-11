package io.karatelabs.ext.testflow.automation.api;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.AuthoringContext;
import io.karatelabs.ext.testflow.automation.ChannelContext;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.design.AuditRequest;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CaseAudit;
import io.karatelabs.ext.testflow.design.CaseAuditService;
import io.karatelabs.ext.testflow.design.DesignBinding;
import io.karatelabs.ext.testflow.export.DesignExportRequest;
import io.karatelabs.ext.testflow.export.DesignExportService;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import tools.jackson.databind.json.JsonMapper;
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
   public static final String RAW_SECRET = "AIzaSyD-1234567890abcdef";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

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
      metadata.put("testPointIds", List.of("TP-MODULE-订单", "TP-GEN-MAIN"));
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
         METHOD_PATH + "\nrequest body " + REQUEST_BODY,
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

   // ---- approved-case regressions ----

   /** Approved case whose prose never pins a method or path: must be rejected, not guessed. */
   public static CanonicalCase caseWithUnparseableRequestEvidence() {
      return withTexts(approvedCase(),
         "1. 响应状态 200\n2. 业务码 0\n3. 响应体 id 等于 USR-001\n4. 响应体 name 等于 alice",
         "1. 按业务描述调用接口",
         List.of("status 200", "business.code 0", "body.id USR-001", "body.name alice",
            CRITERION_1, CRITERION_2));
   }

   /** Approved request JSON with nested objects and whitespace inside a string literal. */
   public static CanonicalCase caseWithNestedSpacedRequestBody() {
      String body = "{\"filter\":{\"name\":\"alice smith\"}}";
      return withTexts(approvedCase(),
         "1. 响应状态 200\n2. 业务码 0\n3. 响应体 id 等于 USR-001\n4. 响应体 name 等于 alice",
         METHOD_PATH + "\nrequest body " + body,
         List.of(METHOD_PATH, "request body " + body, "status 200", "business.code 0",
            "body.id USR-001", "body.name alice", CRITERION_1, CRITERION_2));
   }

   /** Negated prose must never become an approved positive oracle. */
   public static CanonicalCase caseWithNegativeExpectation() {
      return withTexts(approvedCase(),
         "1. 响应状态 200\n2. 业务码 0\n3. 响应体 id 等于 USR-001\n"
            + "4. 不应返回响应状态 500",
         METHOD_PATH + "\nrequest body " + REQUEST_BODY,
         List.of(METHOD_PATH, "request body " + REQUEST_BODY, "status 200",
            "business.code 0", "body.id USR-001", "should not return status 500",
            CRITERION_1, CRITERION_2));
   }

   /** Chinese negative expectedResult (不要...) must not become an approved positive status. */
   public static CanonicalCase caseWithChineseNegativeExpectedResult() {
      return withTexts(approvedCase(), "不要返回响应状态 500",
         METHOD_PATH + "\nrequest body " + REQUEST_BODY,
         List.of(METHOD_PATH, "request body " + REQUEST_BODY, "business.code 0",
            "body.id USR-001", "body.name alice", CRITERION_1, CRITERION_2));
   }

   /** Negative action prose in steps must never become the approved method/path. */
   public static CanonicalCase caseWithNegativeStepsAction() {
      return withTexts(approvedCase(),
         "1. 响应状态 200\n2. 业务码 0\n3. 响应体 id 等于 USR-001\n4. 响应体 name 等于 alice",
         "不应调用 GET /api/admin/delete",
         List.of(METHOD_PATH, "request body " + REQUEST_BODY, "status 200",
            "business.code 0", "body.id USR-001", "body.name alice",
            CRITERION_1, CRITERION_2));
   }

   /**
    * Explicit quoted literal value containing negation words must remain a valid body oracle.
    * Unquoted multiword prose is no longer a literal under the restricted token grammar.
    */
   public static CanonicalCase caseWithNotLiteralBodyMessage() {
      return withTexts(approvedCase(), approvedCase().expectedResult(),
         approvedCase().steps(),
         List.of(METHOD_PATH, "request body " + REQUEST_BODY, "status 200", "business.code 0",
            "body.id USR-001", "body.name alice", "body.message \"not found\"",
            CRITERION_1, CRITERION_2));
   }

   /** Response literals that look like URLs/templates/secrets are oracles, not request targets. */
   public static CanonicalCase caseWithResponseUrlAndSecretLikeLiterals() {
      return withTexts(approvedCase(), approvedCase().expectedResult(),
         approvedCase().steps(),
         List.of(METHOD_PATH, "request body " + REQUEST_BODY, "status 200", "business.code 0",
            "body.id USR-001", "body.name alice",
            "body.url https://cdn.example.test/avatar.png",
            "body.template ${user-id}",
            "body.token AIzaSyD-1234567890abcdef",
            CRITERION_1, CRITERION_2));
   }

   /** Approved request body is pinned only in steps; it must be rendered and required. */
   public static CanonicalCase caseWithStepsOnlyRequestBody() {
      return withTexts(approvedCase(),
         "1. 响应状态 200\n2. 业务码 0\n3. 响应体 id 等于 USR-001\n4. 响应体 name 等于 alice",
         METHOD_PATH + "\nrequest body " + REQUEST_BODY,
         List.of(METHOD_PATH, "status 200", "business.code 0", "body.id USR-001",
            "body.name alice", CRITERION_1, CRITERION_2));
   }

   /** Combined body clauses must yield separate oracles, never one combined literal. */
   public static CanonicalCase caseWithCombinedBodyClauses() {
      return withTexts(approvedCase(),
         "1. 响应状态 200\n2. 业务码 0",
         METHOD_PATH + "\nrequest body " + REQUEST_BODY,
         List.of(METHOD_PATH, "request body " + REQUEST_BODY, "status 200",
            "business.code 0", "body.id USR-001 且 name 等于 alice",
            CRITERION_1, CRITERION_2));
   }

   /** Approved contract with one additional body clause appended to the assertion plan. */
   public static CanonicalCase caseWithAssertionPlanClause(String bodyClause) {
      return withTexts(approvedCase(),
         "1. 响应状态 200\n2. 业务码 0",
         METHOD_PATH + "\nrequest body " + REQUEST_BODY,
         List.of(METHOD_PATH, "request body " + REQUEST_BODY, "status 200",
            "business.code 0", bodyClause, CRITERION_1, CRITERION_2));
   }

   /** A negative body comparison must never be captured as a literal value. */
   public static CanonicalCase caseWithNegativeComparisonBody() {
      return withTexts(approvedCase(), approvedCase().expectedResult(),
         approvedCase().steps(),
         List.of(METHOD_PATH, "request body " + REQUEST_BODY, "status 200",
            "business.code 0", "body.id not equals WRONG",
            CRITERION_1, CRITERION_2));
   }

   /** Unambiguous response.code/response.status/响应状态码 aliases are positive clauses. */
   public static CanonicalCase caseWithResponseAliases() {
      return withTexts(approvedCase(),
         "1. 响应状态码 200\n2. 业务码 0\n3. 响应体 id 等于 USR-001\n4. 响应体 name 等于 alice",
         approvedCase().steps(),
         List.of(METHOD_PATH, "request body " + REQUEST_BODY, "response.status 200",
            "response.code 0", "body.id USR-001", "body.name alice",
            CRITERION_1, CRITERION_2));
   }

   /** Action only in expectedResult: recognized but intentionally rejected for clarification. */
   public static CanonicalCase caseWithExpectedResultOnlyAction() {
      return withTexts(approvedCase(),
         "1. 响应状态 200\n2. 业务码 0\n3. 响应体 id 等于 USR-001\n"
            + "4. 响应体 name 等于 alice\n5. GET /api/users/USR-001",
         "",
         List.of("status 200", "business.code 0", "body.id USR-001", "body.name alice",
            CRITERION_1, CRITERION_2));
   }

   /** An approved bare parent next to a leaf sibling must be rejected, not silently dropped. */
   public static CanonicalCase caseWithBareParentCriterion() {
      Map<String, Object> changes = new LinkedHashMap<>();
      changes.put("requirementCriteria", List.of("REQ-001", CRITERION_1));
      return withMetadata(approvedCase(), changes);
   }

   public static CanonicalCase withTexts(CanonicalCase base, String expectedResult, String steps,
                                         List<String> assertionPlan) {
      Map<String, Object> changes = new LinkedHashMap<>();
      changes.put("assertionPlan", assertionPlan);
      CanonicalCase changed = withMetadata(base, changes);
      return new CanonicalCase(changed.caseId(), changed.module(), changed.title(),
         changed.preconditions(), steps, expectedResult, changed.priority(),
         changed.executionResult(), changed.caseSet(), changed.gap(), changed.metadata());
   }

   public static CanonicalCase withMetadata(CanonicalCase base, Map<String, Object> changes) {
      Map<String, Object> metadata = new LinkedHashMap<>(base.metadata());
      metadata.putAll(changes);
      return new CanonicalCase(base.caseId(), base.module(), base.title(), base.preconditions(),
         base.steps(), base.expectedResult(), base.priority(), base.executionResult(),
         base.caseSet(), base.gap(), metadata);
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

   /** Comments and a no-op step contain every approved-looking token but assert nothing. */
   public static FeatureSource commentsOnlyNoOpFeature() {
      return FeatureSource.of("""
         Feature: USR-001 comment-only false green

           @scenario=USR-001-main
           @req=REQ-001/criterion-1 @req=REQ-001/criterion-2
           @assertion=USR-001-A1 @assertion=USR-001-A2 @assertion=USR-001-A3
             @assertion=USR-001-A4
           Scenario: no assertions at all
             # * method get
             # * url '/api/users/USR-001'
             # * request {"name":"alice"}
             # * status 200
             # * match response.code == 0
             # * match response.id == 'USR-001'
             # * match response.name == 'alice'
             * print 'noop'
         """);
   }

   /** A wrong approved body literal must not pass; presence markers are not the oracle. */
   public static FeatureSource wrongBodyLiteralFeature() {
      return FeatureSource.of(approvedFeature().text()
         .replace("match response.id == 'USR-001'", "match response.id == 'WRONG'")
         .replace("match response.name == 'alice'", "match response.name == '#notnull'"));
   }

   /** Stable ids must be in the source; they are never synthesized for the manifest. */
   public static FeatureSource featureWithoutStableIds() {
      String source = approvedFeature().text();
      StringBuilder text = new StringBuilder();
      for (String line : source.split("\\R")) {
         if (!line.trim().startsWith("@scenario=")
            && !line.trim().startsWith("@assertion=")) {
            text.append(line).append('\n');
         }
      }
      return FeatureSource.of(text.toString());
   }

   /** A second request in the same scenario is an extra, unapproved observation. */
   public static FeatureSource featureWithSecondInventedRequest() {
      return FeatureSource.of(approvedFeature().text().replace(
         "    * status 200\n",
         "    * method post\n"
            + "    * url '/api/admin/delete'\n"
            + "    * request {\"target\":\"all\"}\n"
            + "    * status 200\n"));
   }

   /** Assertions without request evidence: must fail closed when approval has no method/path. */
   public static FeatureSource featureWithExpectationsOnly() {
      return FeatureSource.of("""
         Feature: USR-001 expectations without a request

           @scenario=USR-001-main
           @req=REQ-001/criterion-1 @req=REQ-001/criterion-2
           @assertion=USR-001-A1 @assertion=USR-001-A2 @assertion=USR-001-A3
             @assertion=USR-001-A4
           Scenario: no request
             * status 200
             * match response.code == 0
             * match response.id == 'USR-001'
             * match response.name == 'alice'
         """);
   }

   public static FeatureSource featureWithHugeBusinessCode() {
      return FeatureSource.of(approvedFeature().text()
         .replace("match response.code == 0",
            "match response.code == 999999999999999999999999"));
   }

   /** @id/@criterion aliases are not the specified stable-id/anchor syntax. */
   public static FeatureSource featureWithAliasTagsOnly() {
      return FeatureSource.of(approvedFeature().text()
         .replace("@scenario=", "@id=")
         .replace("@assertion=", "@assertionAlias="));
   }

   /** More assertion ids than approved observable assertions is an inconsistent mapping. */
   public static FeatureSource featureWithExtraAssertionTag() {
      return FeatureSource.of(approvedFeature().text().replace(
         "@assertion=USR-001-A4\n",
         "@assertion=USR-001-A4 @assertion=USR-001-A5\n"));
   }

   /** An unapproved assertion id must not appear in the manifest. */
   public static FeatureSource featureWithForeignAssertionTag() {
      return FeatureSource.of(approvedFeature().text().replace(
         "@assertion=USR-001-A4", "@assertion=OTHER-999-A1"));
   }

   /** Adds an arbitrary scenario-scope tag to the otherwise valid approved source. */
   public static FeatureSource featureWithScenarioTag(String tag) {
      return FeatureSource.of(approvedFeature().text().replace("  Scenario:",
         "  " + tag + "\n  Scenario:"));
   }

   /** Adds an arbitrary feature-scope tag to the otherwise valid approved source. */
   public static FeatureSource featureWithFeatureTag(String tag) {
      return FeatureSource.of(tag + "\n" + approvedFeature().text());
   }

   /** Same approved assertion ids reused by a second scenario must be rejected globally. */
   public static FeatureSource featureWithDuplicateAssertionAcrossScenarios() {
      String base = approvedFeature().text();
      String scenario = base.substring(base.indexOf("  Scenario:"));
      String tags = "  @scenario=USR-001-second\n"
         + "  @req=" + CRITERION_1 + " @req=" + CRITERION_2 + "\n"
         + "  @assertion=USR-001-A1 @assertion=USR-001-A2 @assertion=USR-001-A3\n"
         + "  @assertion=USR-001-A4\n";
      return FeatureSource.of(base + "\n" + tags + scenario);
   }

   public static FeatureSource featureWithPrintSecret() {
      return FeatureSource.of(approvedFeature().text().replace("    * status 200\n",
         "    * print '" + RAW_SECRET + "'\n    * status 200\n"));
   }

   public static FeatureSource featureWithCommentSecret() {
      return FeatureSource.of(approvedFeature().text().replace("    * method get\n",
         "    # " + RAW_SECRET + "\n    * method get\n"));
   }

   public static FeatureSource featureWithFeatureTitleSecret() {
      return FeatureSource.of(approvedFeature().text().replace(
         "Feature: USR-001 approved REST scenario",
         "Feature: " + RAW_SECRET + " approved REST scenario"));
   }

   public static FeatureSource featureWithScenarioNameSecret() {
      return FeatureSource.of(approvedFeature().text().replace(
         "Scenario: approved user lookup",
         "Scenario: " + RAW_SECRET + " approved user lookup"));
   }

   public static FeatureSource featureWithScenarioTagSecret() {
      return FeatureSource.of(approvedFeature().text().replace(
         "@scenario=USR-001-main", "@scenario=" + RAW_SECRET));
   }

   /** Adds an executable step that is outside the restricted supported set. */
   public static FeatureSource featureWithUnsupportedExecutableStep(String step) {
      return FeatureSource.of(approvedFeature().text().replace("    * status 200\n",
         "    * " + step + "\n    * status 200\n"));
   }

   private static String feature(boolean bareParentAnchor, boolean strong) {
      String anchors = bareParentAnchor
         ? "    @req=REQ-001" : "    @req=" + CRITERION_1 + " @req=" + CRITERION_2;
      StringBuilder text = new StringBuilder();
      text.append("Feature: USR-001 approved REST scenario\n\n");
      text.append("  @scenario=USR-001-main\n");
      text.append(anchors).append('\n');
      text.append("  @assertion=USR-001-A1 @assertion=USR-001-A2 @assertion=USR-001-A3\n");
      text.append("  @assertion=USR-001-A4\n");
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
      return installAuthoringWorkspace(root, approvedCase(), defaultPolicy());
   }

   public static CaseApprovalRequest.ExecutionPolicy defaultPolicy() {
      return new CaseApprovalRequest.ExecutionPolicy("staging", List.of("api.example.test"),
         List.of("rest"), List.of(), List.of("qa"), List.of("secret://qa/user"),
         List.of(), List.of(), "none", 0, 2);
   }

   public static Fixture installAuthoringWorkspace(Path root, CanonicalCase approvedCase,
                                                   CaseApprovalRequest.ExecutionPolicy policy) {
      return installAuthoringWorkspace(root, approvedCase, policy, null);
   }

   /** Allows explicit indexed inputs to be installed before the real R digest is approved. */
   public static Fixture installAuthoringWorkspace(Path root, CanonicalCase approvedCase,
                                                   CaseApprovalRequest.ExecutionPolicy policy,
                                                   java.util.function.Consumer<Workspace> beforeR) {
      Path projectRoot = root.toAbsolutePath().normalize();
      if (beforeR == null) {
         DesignFixtures.installCaseReview(projectRoot);
      } else {
         io.karatelabs.ext.testflow.core.ApprovalFixtures.install(projectRoot);
         var base = io.karatelabs.ext.testflow.core.ApprovalFixtures.validRWithDesignEvidence(DesignFixtures.generalDesignEvidence());
         Workspace initial = io.karatelabs.ext.testflow.core.ApprovalFixtures.workspace();
         beforeR.accept(initial);
         var service = new ApprovalService(projectRoot);
         try {
            service.approveRequirements(FLOW_ID, base.withExpectedDigest(service.currentRequirementsDigest(FLOW_ID)));
         } catch (Exception e) { throw new IllegalStateException("cannot approve indexed asset fixture R", e); }
         DesignFixtures.installDesignAfterRequirementsApproval(projectRoot);
      }
      Workspace workspace = DesignFixtures.workspace();
      ApprovalService approvals = new ApprovalService(projectRoot);

      List<CanonicalCase> cases = new ArrayList<>(DesignFixtures.generalCases());
      cases.add(approvedCase);
      DesignFixtures.writeCanonicalDocument(cases, "L2", List.of());
      DesignBinding binding = refreshDesignBinding(workspace, approvals);
      CaseAudit audit = new CaseAuditService().audit(AuditRequest.of(workspace, true));
      if (!audit.admissible()) {
         throw new IllegalStateException("REST authoring fixture audit is not admissible: "
            + audit.toMap());
      }
      refreshDesignExport(workspace, approvals, binding, audit);
      List<String> selected = new ArrayList<>();
      List<String> candidates = new ArrayList<>();
      for (CanonicalCase value : cases) {
         if (value.formal()) {
            selected.add(value.caseId());
         } else if (value.candidate()) {
            candidates.add(value.caseId());
         }
      }
      ApprovalRecord approval;
      try {
         String digest = approvals.currentCasesDigest(FLOW_ID, selected, policy);
         CaseApprovalRequest request = new CaseApprovalRequest("tester", "cli", digest,
            audit.nonBlockingFindingIds(), candidates, selected, policy,
            "fixture T approval of the REST authoring case");
         approval = approvals.approveCases(FLOW_ID, request);
         new TestFlowService(projectRoot).resume(FLOW_ID);
      } catch (Exception e) {
         throw new IllegalStateException("cannot install the full REST authoring fixture", e);
      }

      AuthoringContext context = new AuthoringContext(workspace, approval, selected, policy,
         approvedCase, AutomationManifest.caseDigest(approvedCase), channelContext());
      return new Fixture(workspace, approval, policy, context);
   }

   public static ChannelContext channelContext() {
      return ChannelContext.of(Map.of(), Map.of("target", "user-service"), java.util.Set.of(),
         List.of("secret://qa/user"));
   }

   public static CanonicalCase currentCase(Workspace workspace) {
      Map<String, Object> document = parseObject(read(workspace,
         "design/canonical-cases.json"));
      List<CanonicalCase> cases = new CanonicalCaseValidator().read(MAPPER.valueToTree(document));
      for (CanonicalCase value : cases) {
         if (CASE_ID.equals(value.caseId())) {
            return value;
         }
      }
      throw new IllegalStateException("fixture case is missing from canonical cases");
   }

   public static List<String> currentSelectedCaseIds(Workspace workspace) {
      Map<String, Object> flow = parseObject(read(workspace, FlowStore.FLOW_FILE));
      Map<String, Object> data = asMap(flow.get("data"));
      Map<String, Object> approval = asMap(data.get("casesApproval"));
      List<String> selected = new ArrayList<>();
      if (approval.get("selectedCaseIds") instanceof List<?> list) {
         for (Object item : list) {
            selected.add(String.valueOf(item));
         }
      }
      return List.copyOf(selected);
   }

   private static Map<String, Object> asMap(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         return Map.of();
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }

   public static void writeCanonicalCases(Workspace workspace, CanonicalCase value) {
      List<CanonicalCase> cases = new ArrayList<>(DesignFixtures.generalCases());
      cases.add(value);
      DesignFixtures.writeCanonicalDocument(cases, "L2", List.of());
   }

   public static void changeCurrentExpectedResult(Workspace workspace, String expectedResult) {
      CanonicalCase changed = withTexts(approvedCase(), expectedResult,
         approvedCase().steps(), approvedCase().metadataStrings("assertionPlan"));
      writeCanonicalCases(workspace, changed);
   }

   /**
    * Rewrites the persisted record and flow pointer with a doctored policy while keeping the
    * original approval digest/snapshot. A recomputed T digest must reject this.
    */
   public static void doctorPersistedPolicy(Workspace workspace, ApprovalRecord approval,
                                            CaseApprovalRequest.ExecutionPolicy policy) {
      Path recordPath = workspace.resolve("approvals/cases-" + approval.approvalId() + ".json");
      Map<String, Object> record = parseObject(read(workspace,
         "approvals/cases-" + approval.approvalId() + ".json"));
      record.put("executionPolicy", policyMap(policy));
      workspace.replaceAtomic("approvals/cases-" + approval.approvalId() + ".json",
         pretty(record));
      Map<String, Object> flowApproval = new LinkedHashMap<>(record);
      FlowStore store = new FlowStore(workspace);
      store.update(flow -> {
         Map<String, Object> data = new LinkedHashMap<>(flow.data());
         data.put("casesApproval", flowApproval);
         return flow.withData(data);
      });
   }

   private static DesignBinding refreshDesignBinding(Workspace workspace,
                                                     ApprovalService approvals) {
      ApprovalRecord requirements = approvals.requirementsApproval(FLOW_ID);
      byte[] canonical = read(workspace, "design/canonical-cases.json");
      DesignBinding binding = DesignBinding.create(workspace, requirements,
         "rest-authoring-fixture", canonical);
      binding.write(workspace);
      FlowStore store = new FlowStore(workspace);
      store.update(flow -> {
         Map<String, Object> data = new LinkedHashMap<>(flow.data());
         data.put("designBinding", binding.toMap());
         return flow.withData(data);
      });
      return binding;
   }

   private static void refreshDesignExport(Workspace workspace, ApprovalService approvals,
                                           DesignBinding binding, CaseAudit audit) {
      ApprovalRecord requirements = approvals.requirementsApproval(FLOW_ID);
      DesignExportRequest request = DesignExportRequest.all(workspace, requirements);
      List<ArtifactRef> exported = new DesignExportService().export(request);
      FlowStore store = new FlowStore(workspace);
      store.update(flow -> {
         Map<String, Object> data = new LinkedHashMap<>(flow.data());
         data.put("designExport", DesignExportService.exportState(request, binding, audit,
            exported));
         return flow.withData(data);
      });
   }

   /**
    * Rewrites the record <em>and</em> snapshot with a doctored policy, keeping their hashes
    * mutually consistent and preserving the original approval digest. Only T recomputation can
    * reject this.
    */
   public static ApprovalRecord doctorPersistedPolicySelfConsistent(
      Workspace workspace, ApprovalRecord approval, CaseApprovalRequest.ExecutionPolicy policy) {
      String snapshotPath = approval.snapshot().path();
      Map<String, Object> snapshot = parseObject(read(workspace, snapshotPath));
      snapshot.put("executionPolicy", policyMap(policy));
      ArtifactRef snapshotRef = workspace.replaceAtomic(snapshotPath, pretty(snapshot));
      ApprovalRecord doctored = new ApprovalRecord(approval.approvalId(), approval.kind(),
         approval.actor(), approval.origin(), approval.approvedAt(), approval.digest(),
         snapshotRef);

      String recordPath = "approvals/cases-" + approval.approvalId() + ".json";
      Map<String, Object> record = parseObject(read(workspace, recordPath));
      record.put("snapshot", artifactMap(snapshotRef));
      record.put("executionPolicy", policyMap(policy));
      workspace.replaceAtomic(recordPath, pretty(record));

      Map<String, Object> flowApproval = new LinkedHashMap<>(record);
      FlowStore store = new FlowStore(workspace);
      store.update(flow -> {
         Map<String, Object> data = new LinkedHashMap<>(flow.data());
         data.put("casesApproval", flowApproval);
         return flow.withData(data);
      });
      return doctored;
   }

   private static Map<String, Object> parseObject(byte[] bytes) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException("expected a JSON object");
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, value) -> copy.put(String.valueOf(key), value));
      return copy;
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
