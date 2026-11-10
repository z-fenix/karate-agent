package io.karatelabs.ext.testflow.design;

import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Deterministic evidence and canonical-case fixtures for the design coverage contract.
 *
 * <p>The evidence fixtures model the approved R snapshot projection: they declare the
 * deterministic coverage minima the Java gate must enforce. Cases reference a minimum through
 * {@code metadata.testPointIds}; the coverage ids are therefore explicit evidence, not a model
 * self-assessment.</p>
 */
public final class DesignFixtures {

   public static final String DIGEST = "0".repeat(64);
   public static final String DESIGN_CANDIDATE_SCHEMA = "karate-test-flow-design-candidate/v1";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final CanonicalCaseValidator CANONICAL = new CanonicalCaseValidator();

   private DesignFixtures() {
   }

   public static DesignEvidence apiWithRequiredNameAndErrorCodes(String... errorCodes) {
      List<DesignEvidence.CoverageRequirement> coverage = new ArrayList<>();
      coverage.add(requirement("TP-MODULE-USER", DesignEvidence.KIND_MODULE, "用户",
         "cover the complete PRD module"));
      coverage.add(requirement("TP-GEN-MAIN", DesignEvidence.KIND_GENERAL_MAIN_FLOW, "",
         "at least one positive main-flow case"));
      coverage.add(requirement("TP-GEN-NEG", DesignEvidence.KIND_GENERAL_NEGATIVE, "",
         "negative and exceptional cases"));
      coverage.add(requirement("TP-GEN-BOUNDARY", DesignEvidence.KIND_GENERAL_BOUNDARY, "",
         "boundary and equivalence classes"));
      coverage.add(requirement("TP-API-REQ-name", DesignEvidence.KIND_API_REQUIRED_PARAMETER,
         "name", "missing required parameter"));
      coverage.add(requirement("TP-API-OPT-nickname", DesignEvidence.KIND_API_OPTIONAL_PARAMETER,
         "nickname", "optional parameter absent/empty/valid"));
      for (String code : errorCodes) {
         coverage.add(requirement("TP-API-ERR-" + code, DesignEvidence.KIND_API_ERROR_CODE, code,
            "documented error code"));
      }
      for (String state : List.of("missing", "expired", "malformed")) {
         coverage.add(requirement("TP-API-CRED-" + state, DesignEvidence.KIND_API_CREDENTIAL,
            state, "credential state"));
      }
      coverage.add(requirement("TP-API-TENANT", DesignEvidence.KIND_API_TENANT_ISOLATION, "",
         "cross tenant/owner access must not leak data"));
      coverage.add(requirement("TP-API-IDEMP", DesignEvidence.KIND_API_IDEMPOTENCY, "",
         "documented idempotent retry"));
      coverage.add(requirement("TP-API-DIRTY", DesignEvidence.KIND_API_NO_DIRTY_DATA, "",
         "failure leaves no dirty data"));
      coverage.add(requirement("TP-STATE-INTERRUPT", DesignEvidence.KIND_STATE_INTERRUPTION, "",
         "interruption path"));
      coverage.add(requirement("TP-STATE-BACKTRACK", DesignEvidence.KIND_STATE_BACKTRACKING, "",
         "backtracking path"));
      return new DesignEvidence("L2", DIGEST, List.of("用户"), coverage, List.of(), List.of(),
         List.of());
   }

   public static DesignEvidence generalEvidence() {
      List<DesignEvidence.CoverageRequirement> coverage = new ArrayList<>();
      coverage.add(requirement("TP-MODULE-USER", DesignEvidence.KIND_MODULE, "用户",
         "cover the complete PRD module"));
      coverage.add(requirement("TP-GEN-MAIN", DesignEvidence.KIND_GENERAL_MAIN_FLOW, "",
         "at least one positive main-flow case"));
      coverage.add(requirement("TP-GEN-NEG", DesignEvidence.KIND_GENERAL_NEGATIVE, "",
         "negative and exceptional cases"));
      coverage.add(requirement("TP-GEN-BOUNDARY", DesignEvidence.KIND_GENERAL_BOUNDARY, "",
         "boundary and equivalence classes"));
      return new DesignEvidence("L2", DIGEST, List.of("用户"), coverage, List.of(), List.of(),
         List.of());
   }

   public static DesignEvidence generalMainOnlyEvidence() {
      return new DesignEvidence("L2", DIGEST, List.of("用户"),
         List.of(requirement("TP-GEN-MAIN", DesignEvidence.KIND_GENERAL_MAIN_FLOW, "",
            "main flow")), List.of(), List.of(), List.of());
   }

   public static DesignEvidence l0Evidence() {
      return new DesignEvidence("L0", DIGEST, List.of("用户"),
         List.of(requirement("TP-GEN-MAIN", DesignEvidence.KIND_GENERAL_MAIN_FLOW, "",
            "main flow")), List.of(), List.of(), List.of());
   }

   public static DesignEvidence performanceWithoutApprovedP99() {
      return new DesignEvidence("L2", DIGEST, List.of("登录"), List.of(),
         List.of(performanceTarget("TP-PERF-LOGIN", "登录接口基线",
            "P99", "", "预发环境 2 台 4C8G", "", "100 QPS 持续 10 分钟")),
         List.of(), List.of());
   }

   public static DesignEvidence performanceWithApprovedP99() {
      return new DesignEvidence("L2", DIGEST, List.of("登录"), List.of(),
         List.of(performanceTarget("TP-PERF-LOGIN", "登录接口基线",
            "P99", "200ms", "预发环境 2 台 4C8G", "成功率 >= 99.9%", "100 QPS 持续 10 分钟")),
         List.of(), List.of());
   }

   public static DesignEvidence withSourceConflict(String conflictId) {
      List<DesignEvidence.CoverageRequirement> coverage = new ArrayList<>();
      coverage.add(requirement("TP-GEN-MAIN", DesignEvidence.KIND_GENERAL_MAIN_FLOW, "",
         "main flow"));
      coverage.add(requirement(conflictId, DesignEvidence.KIND_SOURCE_CONFLICT, conflictId,
         "effective-rule conflict stays a candidate gap"));
      return new DesignEvidence("L1", DIGEST, List.of("订单"), coverage, List.of(),
         List.of(new DesignEvidence.SourceConflict(conflictId,
            "current and historical rules disagree")), List.of());
   }

   public static DesignEvidence withPageMatrix(String pageId, String caseId, String testPointId) {
      return new DesignEvidence("L2", DIGEST, List.of("用户"),
         List.of(requirement("TP-GEN-MAIN", DesignEvidence.KIND_GENERAL_MAIN_FLOW, "",
            "main flow")), List.of(), List.of(),
         List.of(new DesignEvidence.PageEvidence(pageId, "用户", List.of(testPointId),
            List.of(caseId))));
   }

   public static List<CanonicalCase> onlySuccessfulCreateUser() {
      return List.of(formalCase("USR-001", "api", "TP-API-SUCCESS"));
   }

   public static List<CanonicalCase> formalPerformanceWithPlaceholder() {
      ObjectNode document = CanonicalCaseFixtures.oneFormalCase();
      ObjectNode value = CanonicalCaseFixtures.caseAt(document, 0);
      value.put("caseId", "PERF-001").put("module", "登录").put("title", "登录接口 P99 基线");
      value.put("expectedResult", "P99 以产品/运维约定为准（占位，未批准）");
      ObjectNode metadata = CanonicalCaseFixtures.metadataAt(document, 0);
      metadata.put("caseType", "performance");
      metadata.put("protocol", "http");
      metadata.put("surface", "api");
      metadata.put("target", "login-service");
      metadata.putArray("testPointIds").add("TP-PERF-LOGIN");
      return List.of(CANONICAL.read(document).get(0));
   }

   public static List<CanonicalCase> candidatePerformanceWithGap() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("PERF-C-001"));
      ObjectNode value = CanonicalCaseFixtures.caseAt(document, 0);
      value.put("module", "登录").put("title", "登录接口 P99 基线");
      ObjectNode metadata = CanonicalCaseFixtures.metadataAt(document, 0);
      metadata.put("caseType", "performance");
      metadata.putArray("testPointIds").add("TP-PERF-LOGIN");
      return List.of(CANONICAL.read(document).get(0));
   }

   public static CanonicalCase formalCase(String caseId, String caseType, String... testPointIds) {
      ObjectNode document = CanonicalCaseFixtures.oneFormalCase();
      ObjectNode value = CanonicalCaseFixtures.caseAt(document, 0);
      value.put("caseId", caseId);
      ObjectNode metadata = CanonicalCaseFixtures.metadataAt(document, 0);
      metadata.put("caseType", caseType);
      ArrayNode ids = metadata.putArray("testPointIds");
      for (String id : testPointIds) {
         ids.add(id);
      }
      return CANONICAL.read(document).get(0);
   }

   public static CanonicalCase candidateCase(String caseId, String gap, String... testPointIds) {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase(caseId));
      ObjectNode metadata = CanonicalCaseFixtures.metadataAt(document, 0);
      metadata.putArray("testPointIds");
      ArrayNode ids = (ArrayNode) metadata.get("testPointIds");
      for (String id : testPointIds) {
         ids.add(id);
      }
      CanonicalCaseFixtures.caseAt(document, 0).put("gap", gap);
      return CANONICAL.read(document).get(0);
   }

   public static List<CanonicalCase> list(CanonicalCase... cases) {
      return List.of(cases);
   }

   /** Candidate stage output carrying only the cases; Java derives the other result parts. */
   public static String candidateJson(String evidenceLevel, List<CanonicalCase> cases) {
      ObjectNode document = MAPPER.createObjectNode();
      document.put("schema", DESIGN_CANDIDATE_SCHEMA);
      document.put("evidenceLevel", evidenceLevel);
      ArrayNode array = document.putArray("cases");
      for (CanonicalCase value : cases) {
         array.add(toNode(value));
      }
      return MAPPER.writeValueAsString(document) + "\n";
   }

   public static ObjectNode toNode(CanonicalCase value) {
      ObjectNode node = MAPPER.createObjectNode();
      node.put("caseId", value.caseId());
      node.put("module", value.module());
      node.put("title", value.title());
      node.put("preconditions", value.preconditions());
      node.put("steps", value.steps());
      node.put("expectedResult", value.expectedResult());
      node.put("priority", value.priority());
      node.put("executionResult", value.executionResult());
      node.put("caseSet", value.caseSet());
      if (value.gap() != null) {
         node.put("gap", value.gap());
      }
      node.set("metadata", MAPPER.valueToTree(value.metadata()));
      return node;
   }

   public static DesignEvidence.CoverageRequirement requirement(String id, String kind,
                                                                String value,
                                                                String description) {
      return new DesignEvidence.CoverageRequirement(id, kind, value, description);
   }

   public static DesignEvidence.PerformanceTarget performanceTarget(String id, String scenario,
                                                                    String metric, String threshold,
                                                                    String environment,
                                                                    String passCriteria,
                                                                    String load) {
      return new DesignEvidence.PerformanceTarget(id, scenario, metric, threshold, environment,
         passCriteria, load);
   }
}
