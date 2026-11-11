package io.karatelabs.ext.testflow.design;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.PromptRequirementScope;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.TestFlowStateMachine;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.export.DesignExportRequest;
import io.karatelabs.ext.testflow.core.ApprovalFixtures;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
      ObjectNode automation = metadata.putObject("automation");
      automation.put("candidate", "yes");
      automation.put("layer", switch (caseType) {
         case "api" -> "api";
         case "performance" -> "performance";
         case "ui" -> "ui";
         default -> "ui";
      });
      automation.put("status", "not_implemented");
      automation.put("reason", "fixture formal case is authorized for automation");
      automation.put("script_ref", "");
      automation.put("evidence_ref", "");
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

   // ---- grouping, merge and analysis-projection fixtures ----

   /**
    * One formal API case that is simultaneously in a primary suite, an explicit smoke suite and
    * an automation reference view. These are three views of one unique case, not three cases.
    */
   public static CaseGrouper.Input oneApiCaseInPrimarySmokeAndAutomationViews() {
      CanonicalCase api = formalCase("API-001", MODULE_USER, "api", "TP-API-SUCCESS");
      return new CaseGrouper.Input(List.of(api),
         List.of(new CaseGrouper.SuiteReference("smoke",
            List.of("API-001"), Map.of("API-001", "critical API path selected for smoke"))));
   }

   /** Five formal verification targets plus one candidate for primary-partition assertions. */
   public static List<CanonicalCase> primaryPartitionCases() {
      return List.of(
         formalCase("FUN-001", MODULE_ORDER, "functional", "TP-GEN-MAIN"),
         formalCase("API-001", MODULE_USER, "api", "TP-API-SUCCESS"),
         formalCase("PERF-001", MODULE_LOGIN, "performance", "TP-PERF-LOGIN"),
         formalCase("UI-001", MODULE_ORDER, "ui", "TP-GEN-MAIN"),
         formalCase("UNC-001", MODULE_ORDER, "unclassified", "TP-GEN-MAIN"),
         candidateCase("CAND-001", MODULE_ORDER, "等待产品确认退款规则", "TP-GEN-NEG"));
   }

   /** Stable base list: one formal, one candidate, no duplicate IDs. */
   public static List<CanonicalCase> baseCases() {
      return List.of(
         formalCase("BASE-001", MODULE_ORDER, "functional", "TP-GEN-MAIN"),
         candidateCase("CAND-001", MODULE_ORDER, "等待产品确认退款规则", "TP-GEN-NEG"));
   }

   /**
    * One formal case whose module is the canonical hierarchy path
    * {@code Shop/订单/创建订单}. The product/root is {@code Shop}, the module node is
    * {@code 订单}, the group node is {@code 创建订单} and the case title is the scenario.
    */
   public static GroupedCases groupedOneCase() {
      ObjectNode document = CanonicalCaseFixtures.oneFormalCase();
      ObjectNode value = CanonicalCaseFixtures.caseAt(document, 0);
      value.put("caseId", "TC-001")
         .put("module", "Shop/订单/创建订单")
         .put("title", "创建成功")
         .put("preconditions", "已登录且拥有订单编辑权限")
         .put("steps", "1. 打开创建订单页面\n2. 输入有效订单数据\n3. 提交")
         .put("expectedResult", "1. 返回可观察的订单创建成功结果\n2. 订单可在列表中查询");
      return new CaseGrouper().group(List.of(CANONICAL.read(document).get(0)));
   }

   /** One formal case plus one explicit candidate with a visible gap in the same group. */
   public static GroupedCases groupedOneCaseWithCandidateGap() {
      GroupedCases formal = groupedOneCase();
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("TC-C-001"));
      ObjectNode value = CanonicalCaseFixtures.caseAt(document, 0);
      value.put("module", "Shop/订单/创建订单")
         .put("title", "金额阈值未知")
         .put("gap", "等待产品确认金额阈值与错误提示");
      CanonicalCase candidate = CANONICAL.read(document).get(0);
      return new CaseGrouper().group(
         List.of(formal.cases().get(0), candidate));
   }

   /** Untrusted case text containing markup, JSON/XML metacharacters, tabs and newlines. */
   public static GroupedCases groupedOneCaseWithUntrustedText() {
      ObjectNode document = CanonicalCaseFixtures.oneFormalCase();
      ObjectNode value = CanonicalCaseFixtures.caseAt(document, 0);
      value.put("caseId", "TC-002")
         .put("module", "Shop/订单/创建订单")
         .put("title", "注入<script>alert('x')</script> & <b>粗体</b>")
         .put("preconditions", "前置 <img src=x onerror=alert(1)>")
         .put("steps", "1. 打开 </outline><script>evil()</script>\n2.\t提交 & 确认 < >")
         .put("expectedResult", "1. 返回 \"安全\" & <结果>");
      return new CaseGrouper().group(List.of(CANONICAL.read(document).get(0)));
   }

   /** Normalized analysis-only document: analysis rows are retained but are never cases. */
   public static GroupedCases groupedAnalysisOnly() {
      return new CaseGrouper().group(analysisOnlyDocument());
   }

   /** No canonical cases at all; exporters must still produce a valid root-only view. */
   public static GroupedCases groupedNoCases() {
      return new CaseGrouper().group(List.of());
   }

   /** One module path segment: plain module under the default product root. */
   public static GroupedCases groupedOneSegmentModule() {
      return new CaseGrouper().group(List.of(
         formalCaseWithModule("TC-101", MODULE_ORDER, "创建成功", "functional")));
   }

   /** Two module path segments: module/group under the default product root. */
   public static GroupedCases groupedTwoSegmentModule() {
      return new CaseGrouper().group(List.of(
         formalCaseWithModule("TC-201", "订单/创建订单", "创建成功", "functional")));
   }

   /** Four segments: the remaining group text must stay lossless ({@code 创建订单/成功}). */
   public static GroupedCases groupedFourSegmentModule() {
      return new CaseGrouper().group(List.of(
         formalCaseWithModule("TC-401", "Shop/订单/创建订单/成功", "提交成功",
            "functional")));
   }

   /** Two explicit product roots: every exporter entry point must fail closed. */
   public static GroupedCases groupedHeterogeneousProducts() {
      return new CaseGrouper().group(List.of(
         formalCaseWithModule("SHOP-001", "Shop/订单/创建订单", "创建成功", "functional"),
         formalCaseWithModule("PAY-001", "Pay/退款/退款成功", "退款成功", "functional")));
   }

   /** An explicit product root mixed with default-root cases is still heterogeneous. */
   public static GroupedCases groupedExplicitAndDefaultProduct() {
      return new CaseGrouper().group(List.of(
         formalCaseWithModule("SHOP-001", "Shop/订单/创建订单", "创建成功", "functional"),
         formalCaseWithModule("ORD-001", "订单/创建订单", "创建成功", "functional")));
   }

   /** Distinct IDs with the same title must remain two distinct case nodes. */
   public static GroupedCases groupedDuplicateTitles() {
      return new CaseGrouper().group(List.of(
         formalCaseWithModule("TC-D1", "Shop/订单/创建订单", "创建成功", "functional"),
         formalCaseWithModule("TC-D2", "Shop/订单/创建订单", "创建成功", "functional")));
   }

   /** Direct GroupedCases with a duplicate ID; exporters must not silently collapse it. */
   public static GroupedCases groupedDuplicateIds() {
      CanonicalCase first = formalCaseWithModule("TC-DUP", "Shop/订单/创建订单",
         "创建成功", "functional");
      CanonicalCase second = new CanonicalCase(first.caseId(), first.module(), "创建失败",
         first.preconditions(), first.steps(), first.expectedResult(), first.priority(),
         first.executionResult(), first.caseSet(), first.gap(), first.metadata());
      return new GroupedCases(List.of(first, second), List.of(), List.of());
   }

   private static CanonicalCase formalCaseWithModule(String caseId, String module,
                                                     String title, String caseType) {
      ObjectNode document = CanonicalCaseFixtures.oneFormalCase();
      ObjectNode value = CanonicalCaseFixtures.caseAt(document, 0);
      value.put("caseId", caseId).put("module", module).put("title", title);
      CanonicalCaseFixtures.metadataAt(document, 0).put("caseType", caseType);
      return CANONICAL.read(document).get(0);
   }

   public static MergeSupplement supplementWithExistingId() {
      return MergeSupplement.fromDocument(CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.formalCase("BASE-001", "P1")));
   }

   public static MergeSupplement supplementWithDuplicateWithin() {
      return MergeSupplement.fromDocument(CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.formalCase("SUP-001", "P1"),
         CanonicalCaseFixtures.candidateCase("SUP-001")));
   }

   public static MergeSupplement supplementWithNewCases() {
      return MergeSupplement.fromDocument(CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.formalCase("SUP-001", "P1"),
         CanonicalCaseFixtures.candidateCase("SUP-C-001")));
   }

   /** Candidate supplement missing a metadata value that the caller explicitly defaults. */
   public static MergeSupplement supplementWithDefaults() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("SUP-C-001"));
      CanonicalCaseFixtures.metadataAt(document, 0).remove("mockPolicy");
      return MergeSupplement.fromDocument(document).withMetadataDefault("mockPolicy", "none");
   }

   /** A default never overwrites a value the supplement already declares. */
   public static MergeSupplement supplementWithExistingMetadataValue() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("SUP-C-001"));
      CanonicalCaseFixtures.metadataAt(document, 0).put("mockPolicy", "existing-policy");
      return MergeSupplement.fromDocument(document).withMetadataDefault("mockPolicy", "none");
   }

   /** Two absent metadata keys, only one default: the other still fails closed. */
   public static MergeSupplement supplementWithUnspecifiedMetadataGap() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("SUP-C-001"));
      ObjectNode metadata = CanonicalCaseFixtures.metadataAt(document, 0);
      metadata.remove("mockPolicy");
      metadata.remove("protocol");
      return MergeSupplement.fromDocument(document).withMetadataDefault("mockPolicy", "none");
   }

   /**
    * Supplement analysis rows: one new correlation plus one extra value at the same
    * sheet/row/column as a base legacy extra, which must both survive the merge.
    */
   public static MergeSupplement supplementWithAnalysis() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("SUP-A-001"));
      ArrayNode analysis = document.putArray("analysis");
      ObjectNode extra = analysis.addObject();
      extra.put("sheet", "补充分析");
      extra.put("row", 2);
      extra.put("column", "备注");
      extra.put("value", "补充保留值");
      ObjectNode sameCell = analysis.addObject();
      sameCell.put("sheet", "");
      sameCell.put("row", 1);
      sameCell.put("column", "附加列1");
      sameCell.put("value", "supplement-value");
      return MergeSupplement.fromDocument(document);
   }

   /** An exact duplicate of a base analysis row must not be double-counted. */
   public static MergeSupplement supplementWithDuplicateAnalysisRow() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("SUP-A-002"));
      ObjectNode row = document.putArray("analysis").addObject();
      row.put("sheet", "");
      row.put("row", 1);
      row.put("column", "附加列1");
      row.put("value", "legacy-8");
      return MergeSupplement.fromDocument(document);
   }

   public static ObjectNode staleIndexSupplementDocument() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("SUP-C-001"));
      document.put("uniqueFormalCount", 99);
      return document;
   }

   public static ObjectNode staleIndexViewsDocument() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("SUP-C-001"));
      document.putArray("views").addObject().put("name", "api").put("count", 99);
      return document;
   }

   public static MergeSupplement malformedSupplement() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("SUP-C-001"));
      CanonicalCaseFixtures.caseAt(document, 0).remove("expectedResult");
      return MergeSupplement.fromDocument(document);
   }

   /** Validated normalized legacy document for 10/11-column extra-column tests. */
   public static ObjectNode normalizedLegacy(int columnCount) {
      return CANONICAL.normalizeLegacy(CanonicalCaseFixtures.legacyCandidateDocument(columnCount));
   }

   public static ObjectNode dividerLegacyDocument() {
      ObjectNode legacy = CanonicalCaseFixtures.legacyCandidateDocument(10);
      ArrayNode rows = (ArrayNode) legacy.get("rows");
      rows.addObject().put("divider", true);
      return CANONICAL.normalizeLegacy(legacy);
   }

   public static ObjectNode analysisOnlyDocument() {
      ObjectNode document = MAPPER.createObjectNode();
      document.put("schema", CanonicalCaseValidator.SCHEMA);
      document.putArray("cases");
      ObjectNode row = document.putArray("analysis").addObject();
      row.put("sheet", "分析");
      row.put("row", 3);
      row.put("column", "备注");
      row.put("value", "只有分析行");
      return document;
   }

   public static ObjectNode malformedNormalizedDocument() {
      ObjectNode document = normalizedLegacy(10);
      ObjectNode row = (ObjectNode) document.get("analysis").get(0);
      row.remove("value");
      return document;
   }

   /** Normalized legacy formal rows stay invalid until explicitly imported as candidates. */
   public static ObjectNode invalidNormalizedFormalDocument() {
      return CANONICAL.normalizeLegacy(CanonicalCaseFixtures.legacyCaseDocument(8));
   }

   public static ObjectNode withStaleIndex(ObjectNode document) {
      document.put("uniqueFormalCount", 99);
      return document;
   }

   /** Two sheets, multiple rows and a divider, with nonempty sheet/row provenance. */
   public static ObjectNode multiSheetLegacyDocument() {
      ObjectNode document = MAPPER.createObjectNode();
      document.put("case_set", "candidate");
      ArrayNode sheets = document.putArray("sheets");

      ObjectNode orders = sheets.addObject();
      orders.put("name", "订单用例");
      orders.put("kind", "test_cases");
      ArrayNode orderColumns = orders.putArray("columns");
      for (String column : CanonicalCaseFixtures.EXTERNAL_COLUMNS) {
         orderColumns.add(column);
      }
      orderColumns.add("附加列1");
      orderColumns.add("附加列2");
      ArrayNode orderRows = orders.putArray("rows");
      candidateRow(orderRows, "PAY-001", "order-a1", "order-a2");
      orderRows.addObject().put("divider", true);
      candidateRow(orderRows, "PAY-002", "order-b1", "order-b2");

      ObjectNode candidates = sheets.addObject();
      candidates.put("name", "候选用例");
      candidates.put("kind", "test_cases");
      ArrayNode candidateColumns = candidates.putArray("columns");
      for (String column : CanonicalCaseFixtures.EXTERNAL_COLUMNS) {
         candidateColumns.add(column);
      }
      candidateColumns.add("附加列1");
      candidateColumns.add("附加列2");
      ArrayNode candidateRows = candidates.putArray("rows");
      candidateRow(candidateRows, "CAND-001", "cand-c1", "cand-c2");

      return CANONICAL.normalizeLegacy(document);
   }

   private static void candidateRow(ArrayNode rows, String caseId, String extra1,
                                    String extra2) {
      ObjectNode row = rows.addObject();
      row.put("case_set", "candidate");
      row.put("gap", "等待产品确认");
      ArrayNode values = row.putArray("values");
      values.add(caseId).add("订单").add("创建订单").add("已登录").add("1. 提交订单")
         .add("1. 返回可观察结果").add("P1").add("未执行").add(extra1).add(extra2);
   }

   /** Nonempty supplement provenance plus an extra value at a base sheet/row/column. */
   public static MergeSupplement supplementWithMultiSheetAnalysis() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("SUP-M-001"));
      ArrayNode analysis = document.putArray("analysis");
      ObjectNode supplementRow = analysis.addObject();
      supplementRow.put("sheet", "补充");
      supplementRow.put("row", 7);
      supplementRow.put("column", "备注");
      supplementRow.put("value", "补7");
      ObjectNode sameCell = analysis.addObject();
      sameCell.put("sheet", "订单用例");
      sameCell.put("row", 1);
      sameCell.put("column", "附加列1");
      sameCell.put("value", "supplement-order-a1");
      return MergeSupplement.fromDocument(document);
   }

   /** A malformed supplement row must not hide behind an exact base row during dedup. */
   public static MergeSupplement supplementWithUnknownAnalysisFieldCollision() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("SUP-X-001"));
      ObjectNode row = document.putArray("analysis").addObject();
      row.put("sheet", "");
      row.put("row", 1);
      row.put("column", "附加列1");
      row.put("value", "legacy-8");
      row.put("extra", "bypass");
      return MergeSupplement.fromDocument(document);
   }

   /** A textual row stringifies like a valid integral row and must still fail validation. */
   public static MergeSupplement supplementWithTextualRowCollision() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("SUP-X-002"));
      ObjectNode row = document.putArray("analysis").addObject();
      row.put("sheet", "");
      row.put("row", "1");
      row.put("column", "附加列1");
      row.put("value", "legacy-8");
      return MergeSupplement.fromDocument(document);
   }

   public static MergeSupplement supplementWithL0FormalCase() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.formalCase("L0-F-001", "P1"));
      document.put("evidenceLevel", "L0");
      return MergeSupplement.fromDocument(document);
   }

   public static ObjectNode baseDocumentWithEvidenceLevel(String level) {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("BASE-E-001"));
      document.put("evidenceLevel", level);
      return document;
   }

   public static MergeSupplement supplementWithEvidenceLevel(String level) {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("SUP-E-001"));
      document.put("evidenceLevel", level);
      return MergeSupplement.fromDocument(document);
   }

   public static MergeSupplement supplementWithoutEvidenceLevel() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("SUP-E-002"));
      document.remove("evidenceLevel");
      return MergeSupplement.fromDocument(document);
   }

   public static ObjectNode invalidSchemaSupplementDocument() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("SUP-S-001"));
      document.put("schema", "wrong/v1");
      return document;
   }

   public static ObjectNode invalidSchemaBaseDocument() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("BASE-S-001"));
      document.put("schema", "wrong/v1");
      return document;
   }

   public static CanonicalCase invalidCaseSetCase() {
      CanonicalCase valid = formalCase("BAD-001", MODULE_ORDER, "functional", "TP-GEN-MAIN");
      return new CanonicalCase(valid.caseId(), valid.module(), valid.title(),
         valid.preconditions(), valid.steps(), valid.expectedResult(), valid.priority(),
         valid.executionResult(), "not-a-case-set", valid.gap(), valid.metadata());
   }

   public static CaseGrouper.Input groupingInputWithMalformedAnalysis() {
      CanonicalCase api = formalCase("API-001", MODULE_USER, "api", "TP-API-SUCCESS");
      ArrayNode analysis = MAPPER.createArrayNode();
      ObjectNode row = analysis.addObject();
      row.put("sheet", "分析");
      row.put("row", 1);
      row.put("column", "备注");
      row.put("value", "保留");
      row.put("extra", "bypass");
      return new CaseGrouper.Input(List.of(api), List.of(), analysis);
   }

   public static CaseGrouper.Input automationEligibleCandidateInput() {
      ObjectNode document = CanonicalCaseFixtures.document(
         CanonicalCaseFixtures.candidateCase("CAND-AUTO-001"));
      CanonicalCaseFixtures.metadataAt(document, 0).set("automation",
         CanonicalCaseFixtures.automation("yes", "ui", "not_implemented",
            "candidate automation exploration", "", ""));
      CanonicalCase candidate = CANONICAL.read(document).get(0);
      return new CaseGrouper.Input(List.of(candidate), List.of());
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

   // ---- read-only audit, authorized revision and T gate fixtures ----

   public static final String FLOW_ID = ApprovalFixtures.FLOW_ID;

   private static Path projectRoot;
   private static Workspace workspace;
   private static ApprovalService approvals;

   public static void installCaseReview(Path root) {
      installBase(root, false, null);
   }

   /**
    * Installs the complete real R/T design fixture with an optional Prompt scope included in the
    * R definition digest. The flow remains at AWAITING_CASE_APPROVAL so the caller can approve T.
    */
   public static void installCaseReviewWithPromptScope(Path root,
                                                        PromptRequirementScope promptScope) {
      installBase(root, false, promptScope);
   }

   public static void installCaseReviewForReview(Path root) {
      installBase(root, true, null);
   }

   /**
    * Installs a real R approval and a canonical design whose audit is deterministically
    * {@code 修订后可执行} (a formal case omits an approved coverage minimum) without running the
    * design coverage gate. Used only to pin non-admissible resume idempotence.
    */
   public static void installNonAdmissibleAuditing(Path root) {
      ApprovalFixtures.install(root);
      projectRoot = root.toAbsolutePath().normalize();
      workspace = ApprovalFixtures.workspace();
      approvals = ApprovalFixtures.approvals();
      ApprovalRecord approval;
      try {
         approval = approvals.approveRequirements(FLOW_ID,
            ApprovalFixtures.validRWithDesignEvidence(generalDesignEvidence()));
      } catch (Exception e) {
         throw new IllegalStateException("cannot install non-admissible audit fixture", e);
      }
      FlowStore store = new FlowStore(workspace);
      TestFlowStateMachine machine = new TestFlowStateMachine();
      store.update(flow -> machine.transition(flow, TestFlowState.DESIGNING));
      store.update(flow -> machine.transition(flow, TestFlowState.AUDITING));
      writeCanonicalDocument(List.of(
         formalCase("REV-001", MODULE_ORDER, "functional",
            "TP-MODULE-" + MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG")), "L2");
      installDesignBindingAndData(approval);
   }

   public static void installL0Auditing(Path root) {
      ApprovalFixtures.install(root);
      projectRoot = root.toAbsolutePath().normalize();
      workspace = ApprovalFixtures.workspace();
      approvals = ApprovalFixtures.approvals();
      try {
         approvals.approveRequirements(FLOW_ID,
            ApprovalFixtures.validRWithDesignEvidence(l0DesignEvidence()));
      } catch (Exception e) {
         throw new IllegalStateException("cannot install L0 audit fixture", e);
      }
      FlowStore store = new FlowStore(workspace);
      TestFlowStateMachine machine = new TestFlowStateMachine();
      store.update(flow -> machine.transition(flow, TestFlowState.DESIGNING));
      store.update(flow -> machine.transition(flow, TestFlowState.AUDITING));
      writeCanonicalDocument(List.of(candidateCase("TC-CAND-001", MODULE_ORDER,
         "L0 evidence cannot produce formal cases", "TP-GEN-MAIN")), "L0");
      installDesignBindingAndData(approvals.requirementsApproval(FLOW_ID));
   }

   private static void installBase(Path root, boolean reviewOnly,
                                   PromptRequirementScope promptScope) {
      ApprovalFixtures.install(root);
      projectRoot = root.toAbsolutePath().normalize();
      workspace = ApprovalFixtures.workspace();
      approvals = ApprovalFixtures.approvals();
      ApprovalRecord approval;
      try {
         approval = approvals.approveRequirements(FLOW_ID, promptScope == null
            ? ApprovalFixtures.validRWithDesignEvidence(generalDesignEvidence())
            : ApprovalFixtures.validRWithDesignEvidenceAndPromptScope(
               generalDesignEvidence(), promptScope));
      } catch (Exception e) {
         throw new IllegalStateException("cannot install case review fixture", e);
      }
      FlowStore store = new FlowStore(workspace);
      TestFlowStateMachine machine = new TestFlowStateMachine();
      store.update(flow -> machine.transition(flow, TestFlowState.DESIGNING));
      store.update(flow -> machine.transition(flow, TestFlowState.AUDITING));
      writeCanonicalDocument(generalCases(), "L2");
      installDesignAfterR(approval, reviewOnly);
   }

   /**
    * Runs the real initial Design/Audit/export path after an externally (CLI/JS) approved R,
    * leaving the flow at AWAITING_CASE_APPROVAL. Used by adapter end-to-end tests.
    */
   public static void installDesignAfterRequirementsApproval(Path root) {
      projectRoot = root.toAbsolutePath().normalize();
      workspace = ApprovalFixtures.workspace();
      approvals = ApprovalFixtures.approvals();
      ApprovalRecord approval = approvals.requirementsApproval(FLOW_ID);
      if (approval == null) {
         throw new IllegalStateException("no real R approval exists for the design fixture");
      }
      FlowStore store = new FlowStore(workspace);
      TestFlowStateMachine machine = new TestFlowStateMachine();
      store.update(flow -> machine.transition(flow, TestFlowState.DESIGNING));
      store.update(flow -> machine.transition(flow, TestFlowState.AUDITING));
      writeCanonicalDocument(generalCases(), "L2");
      installDesignAfterR(approval, false);
   }

   private static void installDesignAfterR(ApprovalRecord approval, boolean reviewOnly) {
      DesignBinding binding = installDesignBindingAndData(approval);
      CaseAudit audit = new CaseAuditService().audit(AuditRequest.of(workspace, true));
      if (!audit.admissible()) {
         throw new IllegalStateException("fixture audit is not admissible: " + audit.toMap());
      }
      FlowStore store = new FlowStore(workspace);
      TestFlowStateMachine machine = new TestFlowStateMachine();
      store.update(flow -> machine.transition(flow, TestFlowState.AWAITING_CASE_REVIEW));
      if (!reviewOnly) {
         DesignExportRequest request = DesignExportRequest.all(workspace, approval);
         java.util.List<ArtifactRef> exported = new io.karatelabs.ext.testflow.export
            .DesignExportService().export(request);
         store.update(flow -> {
            TestFlowSnapshot next = machine.transition(flow, TestFlowState.AWAITING_CASE_APPROVAL);
            Map<String, Object> data = new LinkedHashMap<>(next.data());
            data.put("designExport", io.karatelabs.ext.testflow.export.DesignExportService
               .exportState(request, binding, audit, exported));
            return next.withData(data);
         });
      }
   }

   private static DesignBinding installDesignBindingAndData(ApprovalRecord approval) {
      if (approval == null) {
         throw new IllegalStateException("the fixture has no current R approval");
      }
      try {
         byte[] canonical = Files.readAllBytes(workspace.resolve("design/canonical-cases.json"));
         DesignBinding binding = DesignBinding.create(workspace, approval, "design-fixture",
            canonical);
         binding.write(workspace);
         FlowStore store = new FlowStore(workspace);
         store.update(flow -> {
            Map<String, Object> data = new LinkedHashMap<>(flow.data());
            data.put("designBinding", binding.toMap());
            return flow.withData(data);
         });
         return binding;
      } catch (IOException e) {
         throw new UncheckedIOException("cannot install the design binding fixture", e);
      }
   }

   public static ApprovalService approvals() {
      return approvals;
   }

   public static Workspace workspace() {
      return workspace;
   }

   public static Path projectRoot() {
      return projectRoot;
   }

   public static List<CanonicalCase> generalCases() {
      return List.of(
         formalCase("TC-FORMAL-001", MODULE_ORDER, "functional",
            "TP-MODULE-" + MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG", "TP-GEN-BOUNDARY"),
         distinctFormalCase("TC-FORMAL-002", MODULE_ORDER,
            "TP-MODULE-" + MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG", "TP-GEN-BOUNDARY"),
         candidateCase("TC-CAND-001", MODULE_ORDER, "等待产品确认金额阈值", "TP-GEN-MAIN"));
   }

   /** A second formal case with a genuinely different action/expectation (not a duplicate). */
   private static CanonicalCase distinctFormalCase(String caseId, String module,
                                                   String... testPointIds) {
      ObjectNode document = CanonicalCaseFixtures.oneFormalCase();
      ObjectNode value = CanonicalCaseFixtures.caseAt(document, 0);
      value.put("caseId", caseId).put("module", module)
         .put("title", "取消待处理订单")
         .put("preconditions", "已登录且存在一条待处理订单")
         .put("steps", "1. 打开待处理订单\n2. 取消订单\n3. 刷新列表")
         .put("expectedResult", "1. 订单状态变为已取消\n2. 列表中不再出现待处理操作");
      ObjectNode metadata = CanonicalCaseFixtures.metadataAt(document, 0);
      metadata.put("caseType", "functional");
      ObjectNode automation = metadata.putObject("automation");
      automation.put("candidate", "yes");
      automation.put("layer", "ui");
      automation.put("status", "not_implemented");
      automation.put("reason", "fixture formal case is authorized for automation");
      automation.put("script_ref", "");
      automation.put("evidence_ref", "");
      ArrayNode ids = metadata.putArray("testPointIds");
      for (String id : testPointIds) {
         ids.add(id);
      }
      return CANONICAL.read(document).get(0);
   }

   private static void writeCanonicalDocument(List<CanonicalCase> cases, String level) {
      writeCanonicalDocument(cases, level, List.of());
   }

   public static void writeCanonicalDocument(List<CanonicalCase> cases, String level,
                                             List<Map<String, Object>> analysisRows) {
      ObjectNode document = MAPPER.createObjectNode();
      document.put("schema", CanonicalCaseValidator.SCHEMA);
      document.put("evidenceLevel", level);
      ArrayNode array = document.putArray("cases");
      for (CanonicalCase value : cases) {
         array.add(toNode(value));
      }
      ArrayNode analysis = document.putArray("analysis");
      for (Map<String, Object> row : analysisRows) {
         analysis.add(MAPPER.valueToTree(row));
      }
      workspace.replaceAtomic("design/canonical-cases.json",
         (MAPPER.writeValueAsString(document) + "\n").getBytes(StandardCharsets.UTF_8));
   }

   // ---- offline design export fixtures ----

   /**
    * Installs a real R approval and a current, admissible canonical design outcome plus the
    * durable design binding. Export tests exercise the same production path the review handoff
    * uses; there is no synthetic caller evidence or bypass binding.
    */
   public static void installExport(Path root) {
      ApprovalFixtures.install(root);
      projectRoot = root.toAbsolutePath().normalize();
      workspace = ApprovalFixtures.workspace();
      approvals = ApprovalFixtures.approvals();
      ApprovalRecord approval;
      try {
         approval = approvals.approveRequirements(FLOW_ID,
            ApprovalFixtures.validRWithDesignEvidence(generalDesignEvidence()));
      } catch (ApprovalRequiredException e) {
         throw new IllegalStateException("cannot install the R approval for export", e);
      }
      writeCanonicalDocument(exportCases(), "L2", exportAnalysisRows());
      persistExportBinding(approval);
      CaseAudit audit = new CaseAuditService().audit(AuditRequest.of(workspace, true));
      if (!audit.admissible()) {
         throw new IllegalStateException("export fixture audit is not admissible: "
            + audit.toMap());
      }
   }

   /** Canonical cases with candidate gaps and automation metadata that must survive export. */
   public static List<CanonicalCase> exportCases() {
      return List.of(
         formalCase("GEN-001", MODULE_ORDER, "functional",
            "TP-MODULE-" + MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG", "TP-GEN-BOUNDARY"),
         distinctFormalCase("GEN-002", MODULE_ORDER,
            "TP-MODULE-" + MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG", "TP-GEN-BOUNDARY"),
         candidateCase("GEN-C-001", MODULE_ORDER,
            "等待产品确认金额阈值", "TP-GEN-MAIN"));
   }

   /** Normalized legacy analysis rows that are not cases and must keep their provenance. */
   public static List<Map<String, Object>> exportAnalysisRows() {
      Map<String, Object> first = new LinkedHashMap<>();
      first.put("sheet", "分析");
      first.put("row", 2);
      first.put("column", "备注");
      first.put("value", "保留的额外分析行");
      Map<String, Object> second = new LinkedHashMap<>();
      second.put("sheet", "分析");
      second.put("row", 3);
      second.put("column", "额外列");
      second.put("value", "第二行");
      return List.of(first, second);
   }

   /**
    * Rewrites the first formal case title as a new persisted design attempt (canonical bytes,
    * binding and audit are all refreshed) and returns an all-format export request.
    */
   public static DesignExportRequest withTitle(String title) {
      if (workspace == null || approvals == null) {
         throw new IllegalStateException("installExport must be called before withTitle");
      }
      Map<String, Object> document;
      try {
         document = readJson("design/canonical-cases.json");
      } catch (RuntimeException e) {
         throw new IllegalStateException("the export fixture has no canonical cases", e);
      }
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> cases = (List<Map<String, Object>>) document.get("cases");
      cases.get(0).put("title", title);
      writeJson("design/canonical-cases.json", document);
      ApprovalRecord approval = approvals.requirementsApproval(FLOW_ID);
      if (approval == null) {
         throw new IllegalStateException("the export fixture lost its R approval");
      }
      persistExportBinding(approval);
      new CaseAuditService().audit(AuditRequest.of(workspace, true));
      return DesignExportRequest.all(workspace, approval);
   }

   public static DesignExportRequest exportRequest() {
      if (workspace == null || approvals == null) {
         throw new IllegalStateException("installExport must be called before exportRequest");
      }
      ApprovalRecord approval = approvals.requirementsApproval(FLOW_ID);
      if (approval == null) {
         throw new IllegalStateException("the export fixture lost its R approval");
      }
      return DesignExportRequest.all(workspace, approval);
   }

   /**
    * Adds hostile source/evidence text to the export fixture: newlines, Markdown link/table
    * metacharacters, a scheme and a path escape. The canonical schema is unchanged; only the
    * renderer must neutralise these values. The binding and audit are refreshed for the new bytes.
    */
   public static DesignExportRequest withHostileEvidence() {
      if (workspace == null || approvals == null) {
         throw new IllegalStateException("installExport must be called before withHostileEvidence");
      }
      Map<String, Object> document = readJson("design/canonical-cases.json");
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> cases = (List<Map<String, Object>>) document.get("cases");
      @SuppressWarnings("unchecked")
      Map<String, Object> metadata = (Map<String, Object>) cases.get(0).get("metadata");
      metadata.put("sourceCitations", List.of(
         citation("docs/ok.md", "v1", "safe section", "CHG-001", true),
         citation("javascript:alert(1)", "v1", "scheme", "CHG-002", true),
         citation("../../etc/passwd", "v1", "escape", "CHG-003", true),
         citation("docs/line\n### injected | pipe", "v1\n## heading | pipe",
            "section | pipe\n### injected", "CHG-004\n| ---", true),
         citation("docs/a)b.md", "v1", "paren", "CHG-005", true),
         citation("docs/%2e%2e/secret.md", "v1", "encoded traversal", "CHG-006", true),
         citation("docs/a%2fb.md", "v1", "encoded separator", "CHG-007", true),
         citation("docs/`tick`.md", "v1", "backtick", "CHG-008", true)));
      metadata.put("sourceVersions", List.of("v1", "v1\n## heading | pipe"));
      metadata.put("changeIds", List.of("CHG-001", "CHG-002", "CHG-003",
         "CHG-004\n| ---", "CHG-005", "CHG-006", "CHG-007", "CHG-008"));
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> analysis =
         (List<Map<String, Object>>) document.get("analysis");
      Map<String, Object> hostile = new LinkedHashMap<>();
      hostile.put("sheet", "分析 | sheet\n### injected");
      hostile.put("row", 9);
      hostile.put("column", "列 | col");
      hostile.put("value", "值 | value\n| fake | row |");
      analysis.add(hostile);
      writeJson("design/canonical-cases.json", document);
      ApprovalRecord approval = approvals.requirementsApproval(FLOW_ID);
      if (approval == null) {
         throw new IllegalStateException("the export fixture lost its R approval");
      }
      persistExportBinding(approval);
      new CaseAuditService().audit(AuditRequest.of(workspace, true));
      return DesignExportRequest.all(workspace, approval);
   }

   private static Map<String, Object> citation(String sourceId, String version, String section,
                                               String changeId, boolean effective) {
      Map<String, Object> citation = new LinkedHashMap<>();
      citation.put("sourceId", sourceId);
      citation.put("version", version);
      citation.put("section", section);
      citation.put("changeId", changeId);
      citation.put("rule", "fixture rule");
      citation.put("effective", effective);
      return citation;
   }

   private static void persistExportBinding(ApprovalRecord approval) {
      try {
         byte[] canonical = Files.readAllBytes(workspace.resolve("design/canonical-cases.json"));
         DesignBinding.create(workspace, approval, "design-export-fixture", canonical)
            .write(workspace);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot persist the export design binding", e);
      }
   }

   /** Deterministic digest of the in-memory duplicate-intent fixture document. */
   public static String digest() {
      return Sha256.a(Json.of(fixtureDocument()).toString());
   }

   public static String canonicalDefinitionDigest(Workspace target) {
      return CaseRevisionService.definitionDigest(target);
   }

   public static AuditRequest auditWithDuplicateIntent() {
      return AuditRequest.inMemory(FLOW_ID, cases(fixtureDocument()),
         generalDesignEvidence());
   }

   public static AuditRequest auditWithSimilarTitles() {
      ObjectNode document = MAPPER.createObjectNode();
      document.put("schema", CanonicalCaseValidator.SCHEMA);
      document.put("evidenceLevel", "L2");
      ArrayNode array = document.putArray("cases");
      ObjectNode first = toNode(formalCase("TC-FORMAL-001", MODULE_ORDER, "functional",
         "TP-MODULE-" + MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG", "TP-GEN-BOUNDARY"));
      ObjectNode second = toNode(formalCase("TC-FORMAL-002", MODULE_ORDER, "functional",
         "TP-MODULE-" + MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG", "TP-GEN-BOUNDARY"));
      second.put("title", first.get("title").asText());
      second.put("preconditions", "另一个独立的前置条件");
      second.put("steps", "1. 使用不同数据提交\n2. 校验不同结果");
      second.put("expectedResult", "1. 返回不同的可观察结果");
      array.add(first);
      array.add(second);
      return AuditRequest.inMemory(FLOW_ID, cases(document), generalDesignEvidence());
   }

   public static AuditRequest auditWithClearAreaConflict() {
      ObjectNode document = MAPPER.createObjectNode();
      document.put("schema", CanonicalCaseValidator.SCHEMA);
      document.put("evidenceLevel", "L1");
      ArrayNode array = document.putArray("cases");
      array.add(toNode(formalCase("TC-FORMAL-001", MODULE_ORDER, "functional",
         "TP-MODULE-" + MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG", "TP-GEN-BOUNDARY",
         "CHG-002")));
      return AuditRequest.inMemory(FLOW_ID, cases(document),
         conflictDesignEvidence("CHG-002"));
   }

   public static AuditRequest auditWithL0Evidence() {
      ObjectNode document = MAPPER.createObjectNode();
      document.put("schema", CanonicalCaseValidator.SCHEMA);
      document.put("evidenceLevel", "L0");
      document.putArray("cases");
      return AuditRequest.inMemory(FLOW_ID, cases(document), l0DesignEvidence());
   }

   private static ObjectNode fixtureDocument() {
      ObjectNode document = MAPPER.createObjectNode();
      document.put("schema", CanonicalCaseValidator.SCHEMA);
      document.put("evidenceLevel", "L2");
      ArrayNode array = document.putArray("cases");
      array.add(toNode(formalCase("TC-FORMAL-001", MODULE_ORDER, "functional",
         "TP-MODULE-" + MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG", "TP-GEN-BOUNDARY")));
      array.add(toNode(formalCase("TC-FORMAL-002", MODULE_ORDER, "functional",
         "TP-MODULE-" + MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG", "TP-GEN-BOUNDARY")));
      return document;
   }

   private static List<CanonicalCase> cases(ObjectNode document) {
      return CANONICAL.read(document);
   }

   public static RevisionRequest renameRequest() {
      CanonicalCase replacement = formalCase("TC-FORMAL-003", MODULE_ORDER, "functional",
         "TP-MODULE-" + MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG", "TP-GEN-BOUNDARY");
      return new RevisionRequest(null, "tester", "cli", DIGEST,
         List.of(new RevisionRequest.CaseRevision("TC-FORMAL-001", "TC-FORMAL-003", replacement,
            "rename for clarity")),
         "rename for clarity", "authorized external revision");
   }

   public static RevisionRequest validRenameRequest() {
      return renameAgainstWorkspace("TC-FORMAL-003", false);
   }

   public static RevisionRequest duplicateReplacementRequest() {
      return renameAgainstWorkspace("TC-CAND-001", false);
   }

   public static RevisionRequest dropSourceLinksRequest() {
      return renameAgainstWorkspace("TC-FORMAL-004", true);
   }

   private static RevisionRequest renameAgainstWorkspace(String newId, boolean dropSourceLinks) {
      CanonicalCase original = readWorkspaceCases().stream()
         .filter(value -> "TC-FORMAL-001".equals(value.caseId()))
         .findFirst().orElseThrow();
      Map<String, Object> metadata = new LinkedHashMap<>(original.metadata());
      if (dropSourceLinks) {
         metadata.put("sourceCitations", List.of());
      }
      CanonicalCase replacement = new CanonicalCase(newId, original.module(), original.title(),
         original.preconditions(), original.steps(), original.expectedResult(),
         original.priority(), original.executionResult(), original.caseSet(), original.gap(),
         metadata);
      return new RevisionRequest(workspace, "tester", "cli",
         CaseRevisionService.definitionDigest(workspace),
         List.of(new RevisionRequest.CaseRevision("TC-FORMAL-001", newId, replacement,
            "rename for clarity")),
         "rename for clarity", "authorized external revision");
   }

   private static List<CanonicalCase> readWorkspaceCases() {
      return new CanonicalCaseValidator().read(readNode(workspace.resolve(
         "design/canonical-cases.json")));
   }

   public static void changeCandidateGap(String caseId, String gap) {
      Map<String, Object> document = readJson("design/canonical-cases.json");
      for (Object element : (List<?>) document.get("cases")) {
         @SuppressWarnings("unchecked")
         Map<String, Object> value = (Map<String, Object>) element;
         if (caseId.equals(value.get("caseId"))) {
            value.put("gap", gap);
            writeJson("design/canonical-cases.json", document);
            return;
         }
      }
      throw new IllegalStateException("fixture case not found: " + caseId);
   }

   public static void changeExecutionResult(String caseId, String result) {
      Map<String, Object> document = readJson("design/canonical-cases.json");
      caseMap(document, caseId).put("executionResult", result);
      writeJson("design/canonical-cases.json", document);
   }

   public static void changeAutomationStatus(String caseId, String status) {
      Map<String, Object> document = readJson("design/canonical-cases.json");
      Map<String, Object> metadata = directMap(caseMap(document, caseId).get("metadata"));
      Map<String, Object> automation = directMap(metadata.get("automation"));
      automation.put("status", status);
      automation.put("script_ref", "automation/tests/fixture.feature");
      automation.put("evidence_ref", "runs/authoring/fixture.json");
      metadata.put("automation", automation);
      writeJson("design/canonical-cases.json", document);
   }

   public static void changeCaseType(String caseId, String caseType) {
      Map<String, Object> document = readJson("design/canonical-cases.json");
      Map<String, Object> metadata = directMap(caseMap(document, caseId).get("metadata"));
      metadata.put("caseType", caseType);
      writeJson("design/canonical-cases.json", document);
   }

   public static void changeAutomationCandidate(String caseId, String candidate) {
      Map<String, Object> document = readJson("design/canonical-cases.json");
      Map<String, Object> metadata = directMap(caseMap(document, caseId).get("metadata"));
      Map<String, Object> automation = directMap(metadata.get("automation"));
      automation.put("candidate", candidate);
      metadata.put("automation", automation);
      writeJson("design/canonical-cases.json", document);
   }

   public static CaseAudit refreshAudit() {
      return new CaseAuditService().audit(AuditRequest.of(workspace, true));
   }

   public static void tamperRevisionMappingChangeReason(String newReason) {
      Map<String, Object> document = readJson("design/case-revisions.json");
      Object mappings = document.get("mappings");
      if (!(mappings instanceof List<?> list) || list.isEmpty()) {
         throw new IllegalStateException("no revision mapping to tamper");
      }
      directMap(list.get(0)).put("changeReason", newReason);
      writeJson("design/case-revisions.json", document);
   }

   public static Map<String, Object> readJson(String relative) {
      try {
         Object parsed = Json.parseStrict(Files.readString(workspace.resolve(relative),
            StandardCharsets.UTF_8));
         return asMap(parsed);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read fixture artifact: " + relative, e);
      }
   }

   private static void writeJson(String relative, Map<String, Object> value) {
      workspace.replaceAtomic(relative,
         (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8));
   }

   private static ObjectNode readNode(Path path) {
      try {
         return (ObjectNode) MAPPER.readTree(Files.readAllBytes(path));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read fixture json: " + path, e);
      }
   }

   private static Map<String, Object> caseMap(Map<String, Object> document, String caseId) {
      for (Object element : (List<?>) document.get("cases")) {
         Map<String, Object> value = directMap(element);
         if (caseId.equals(value.get("caseId"))) {
            return value;
         }
      }
      throw new IllegalStateException("fixture case not found: " + caseId);
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> directMap(Object value) {
      if (!(value instanceof Map<?, ?>)) {
         throw new IllegalStateException("expected a JSON object");
      }
      return (Map<String, Object>) value;
   }

   private static Map<String, Object> asMap(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         throw new IllegalStateException("expected a JSON object");
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }
}
