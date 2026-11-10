package io.karatelabs.ext.testflow.design;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Deterministic design fixtures.
 *
 * <p>Approved evidence is built as the real production shape: the clarification report's
 * {@code requirement_understanding.design_evidence}, copied by RequirementDraftService into the
 * requirements snapshot and hashed by the R definition digest. Tests never inject a separate
 * caller-controlled evidence channel.</p>
 */
public final class DesignFixtures {

   public static final String DIGEST = "0".repeat(64);
   public static final String DESIGN_CANDIDATE_SCHEMA = "karate-test-flow-design-candidate/v1";
   public static final String MODULE_ORDER = "订单";
   public static final String MODULE_USER = "用户";
   public static final String MODULE_LOGIN = "登录";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final CanonicalCaseValidator CANONICAL = new CanonicalCaseValidator();

   private DesignFixtures() {
   }

   public static Map<String, Object> generalDesignEvidence() {
      return designEvidence("L2", List.of(MODULE_ORDER), coverageGeneral(MODULE_ORDER),
         List.of(), List.of(), List.of());
   }

   public static Map<String, Object> apiDesignEvidence(String... errorCodes) {
      List<Map<String, Object>> coverage = coverageGeneral(MODULE_USER);
      coverage.add(coverage("TP-API-REQ-name", DesignEvidence.KIND_API_REQUIRED_PARAMETER,
         "name", "missing required parameter"));
      coverage.add(coverage("TP-API-OPT-nickname", DesignEvidence.KIND_API_OPTIONAL_PARAMETER,
         "nickname", "optional parameter absent/empty/valid"));
      for (String code : errorCodes) {
         coverage.add(coverage("TP-API-ERR-" + code, DesignEvidence.KIND_API_ERROR_CODE, code,
            "documented error code"));
      }
      for (String state : List.of("missing", "expired", "malformed")) {
         coverage.add(coverage("TP-API-CRED-" + state, DesignEvidence.KIND_API_CREDENTIAL, state,
            "credential state"));
      }
      coverage.add(coverage("TP-API-TENANT", DesignEvidence.KIND_API_TENANT_ISOLATION, "",
         "cross tenant/owner access must not leak data"));
      coverage.add(coverage("TP-API-IDEMP", DesignEvidence.KIND_API_IDEMPOTENCY, "",
         "documented idempotent retry"));
      coverage.add(coverage("TP-API-DIRTY", DesignEvidence.KIND_API_NO_DIRTY_DATA, "",
         "failure leaves no dirty data"));
      coverage.add(coverage("TP-STATE-INTERRUPT", DesignEvidence.KIND_STATE_INTERRUPTION, "",
         "interruption path"));
      coverage.add(coverage("TP-STATE-BACKTRACK", DesignEvidence.KIND_STATE_BACKTRACKING, "",
         "backtracking path"));
      return designEvidence("L2", List.of(MODULE_USER), coverage, List.of(), List.of(), List.of());
   }

   public static Map<String, Object> performanceDesignEvidence(boolean measurable) {
      Map<String, Object> target = new LinkedHashMap<>();
      target.put("id", "TP-PERF-LOGIN");
      target.put("scenario", "登录接口基线");
      target.put("metric", "P99");
      target.put("threshold", measurable ? "200ms" : "");
      target.put("environment", "预发环境 2 台 4C8G");
      target.put("passCriteria", measurable ? "成功率 >= 99.9%" : "");
      target.put("load", "100 QPS 持续 10 分钟");
      return designEvidence("L2", List.of(MODULE_LOGIN), coverageGeneral(MODULE_LOGIN),
         List.of(target), List.of(), List.of());
   }

   public static Map<String, Object> conflictDesignEvidence(String conflictId) {
      return designEvidence("L1", List.of(MODULE_ORDER), coverageGeneral(MODULE_ORDER),
         List.of(), List.of(conflict(conflictId, "current and historical rules disagree")),
         List.of());
   }

   public static Map<String, Object> pageDesignEvidence(String pageId, String module,
                                                        String testPointId, String caseId) {
      List<Map<String, Object>> coverage = coverageGeneral(module);
      coverage.add(coverage(testPointId, DesignEvidence.KIND_API_OPTIONAL_PARAMETER,
         "uncovered", "declared but intentionally uncovered test point"));
      return designEvidence("L2", List.of(module), coverage, List.of(), List.of(),
         List.of(page(pageId, module, List.of(testPointId), List.of(caseId))));
   }

   public static Map<String, Object> l0DesignEvidence() {
      return designEvidence("L0", List.of(MODULE_ORDER), coverageGeneral(MODULE_ORDER),
         List.of(), List.of(), List.of());
   }

   public static Map<String, Object> designEvidence(String evidenceLevel, List<String> modules,
                                                    List<Map<String, Object>> coverageRequirements,
                                                    List<Map<String, Object>> performanceTargets,
                                                    List<Map<String, Object>> sourceConflicts,
                                                    List<Map<String, Object>> pageMatrix) {
      Map<String, Object> evidence = new LinkedHashMap<>();
      evidence.put("evidenceLevel", evidenceLevel);
      evidence.put("modules", List.copyOf(modules));
      evidence.put("coverageRequirements", List.copyOf(coverageRequirements));
      evidence.put("performanceTargets", List.copyOf(performanceTargets));
      evidence.put("sourceConflicts", List.copyOf(sourceConflicts));
      evidence.put("pageMatrix", List.copyOf(pageMatrix));
      return evidence;
   }

   public static List<Map<String, Object>> coverageGeneral(String module) {
      List<Map<String, Object>> coverage = new ArrayList<>();
      coverage.add(coverageModuleOnly(module));
      coverage.add(coverage("TP-GEN-MAIN", DesignEvidence.KIND_GENERAL_MAIN_FLOW, "",
         "at least one positive main-flow case"));
      coverage.add(coverage("TP-GEN-NEG", DesignEvidence.KIND_GENERAL_NEGATIVE, "",
         "negative and exceptional cases"));
      coverage.add(coverage("TP-GEN-BOUNDARY", DesignEvidence.KIND_GENERAL_BOUNDARY, "",
         "boundary and equivalence classes"));
      return coverage;
   }

   public static Map<String, Object> coverageModuleOnly(String module) {
      return coverage("TP-MODULE-" + module, DesignEvidence.KIND_MODULE, module,
         "cover the complete PRD module");
   }

   public static Map<String, Object> coverage(String id, String kind, String value,
                                              String description) {
      Map<String, Object> requirement = new LinkedHashMap<>();
      requirement.put("id", id);
      requirement.put("kind", kind);
      requirement.put("value", value == null ? "" : value);
      requirement.put("description", description == null ? "" : description);
      return requirement;
   }

   public static Map<String, Object> conflict(String id, String description) {
      Map<String, Object> conflict = new LinkedHashMap<>();
      conflict.put("id", id);
      conflict.put("description", description);
      return conflict;
   }

   public static Map<String, Object> page(String pageId, String module,
                                          List<String> testPointIds, List<String> caseIds) {
      Map<String, Object> page = new LinkedHashMap<>();
      page.put("pageId", pageId);
      page.put("module", module);
      page.put("testPointIds", List.copyOf(testPointIds));
      page.put("caseIds", List.copyOf(caseIds));
      return page;
   }

   // ---- validated evidence projections for the standalone coverage validator ----

   public static DesignEvidence evidence(Map<String, Object> approvedEvidence) {
      return DesignEvidence.fromApprovedMap(approvedEvidence, DIGEST);
   }

   public static DesignEvidence apiWithRequiredNameAndErrorCodes(String... errorCodes) {
      return evidence(apiDesignEvidence(errorCodes));
   }

   public static DesignEvidence generalEvidence() {
      return evidence(generalDesignEvidence());
   }

   public static DesignEvidence performanceWithoutApprovedP99() {
      return evidence(performanceDesignEvidence(false));
   }

   public static DesignEvidence performanceWithApprovedP99() {
      return evidence(performanceDesignEvidence(true));
   }

   public static DesignEvidence withSourceConflict(String conflictId) {
      return evidence(conflictDesignEvidence(conflictId));
   }

   public static DesignEvidence withPageMatrix(String pageId, String caseId, String testPointId) {
      return evidence(pageDesignEvidence(pageId, MODULE_ORDER, testPointId, caseId));
   }

   public static DesignEvidence l0Evidence() {
      return evidence(l0DesignEvidence());
   }

   // ---- canonical cases ----

   public static List<CanonicalCase> onlySuccessfulCreateUser() {
      return List.of(formalCase("USR-001", MODULE_USER, "api", "TP-API-SUCCESS"));
   }

   public static List<CanonicalCase> formalPerformanceWithPlaceholder() {
      ObjectNode document = CanonicalCaseFixtures.oneFormalCase();
      ObjectNode value = CanonicalCaseFixtures.caseAt(document, 0);
      value.put("caseId", "PERF-001").put("module", MODULE_LOGIN)
         .put("title", "登录接口 P99 基线");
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
      return List.of(candidateCase("PERF-C-001", MODULE_LOGIN,
         "P99 阈值未批准；notMeasured", "TP-PERF-LOGIN"));
   }

   public static List<CanonicalCase> generalFormalCases(String module) {
      return List.of(formalCase("GEN-001", module, "functional",
         "TP-MODULE-" + module, "TP-GEN-MAIN", "TP-GEN-NEG", "TP-GEN-BOUNDARY"));
   }

   public static CanonicalCase formalCase(String caseId, String module, String caseType,
                                          String... testPointIds) {
      ObjectNode document = CanonicalCaseFixtures.oneFormalCase();
      ObjectNode value = CanonicalCaseFixtures.caseAt(document, 0);
      value.put("caseId", caseId).put("module", module);
      ObjectNode metadata = CanonicalCaseFixtures.metadataAt(document, 0);
      metadata.put("caseType", caseType);
      ArrayNode ids = metadata.putArray("testPointIds");
      for (String id : testPointIds) {
         ids.add(id);
      }
      return CANONICAL.read(document).get(0);
   }

   public static CanonicalCase candidateCase(String caseId, String module, String gap,
                                             String... testPointIds) {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase(caseId));
      ObjectNode value = CanonicalCaseFixtures.caseAt(document, 0);
      value.put("module", module).put("gap", gap);
      ObjectNode metadata = CanonicalCaseFixtures.metadataAt(document, 0);
      ArrayNode ids = metadata.putArray("testPointIds");
      for (String id : testPointIds) {
         ids.add(id);
      }
      return CANONICAL.read(document).get(0);
   }

   public static List<CanonicalCase> list(CanonicalCase... cases) {
      return List.of(cases);
   }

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
}
