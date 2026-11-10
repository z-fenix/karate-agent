package io.karatelabs.ext.testflow.design;

import java.util.List;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Canonical-case fixtures for the design contract tests.
 *
 * <p>The fixtures deliberately build raw Jackson trees instead of models so that the validator is
 * exercised through the same JSON boundary later design and export stages will use.</p>
 */
public final class CanonicalCaseFixtures {

   public static final List<String> EXTERNAL_COLUMNS = List.of(
      "用例 ID", "所属模块", "用例标题", "前置条件", "测试步骤", "预期结果", "优先级", "执行结果");

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private CanonicalCaseFixtures() {
   }

   public static ObjectNode oneFormalCase() {
      return document(formalCase("PAY-001", "P1"));
   }

   public static ObjectNode document(ObjectNode... cases) {
      ObjectNode document = MAPPER.createObjectNode();
      document.put("schema", "karate-test-flow-canonical-cases/v1");
      document.put("evidenceLevel", "L2");
      ArrayNode array = document.putArray("cases");
      for (ObjectNode value : cases) {
         array.add(value);
      }
      return document;
   }

   public static ObjectNode formalCase(String caseId, String priority) {
      ObjectNode value = commonCase(caseId, "formal", priority);
      value.put("preconditions", "已登录且拥有订单编辑权限");
      value.put("steps", "1. 打开创建订单页面\n2. 输入有效订单数据\n3. 提交");
      value.put("expectedResult", "1. 返回可观察的订单创建成功结果\n2. 订单可在列表中查询");
      return value;
   }

   public static ObjectNode candidateCase(String caseId) {
      ObjectNode value = commonCase(caseId, "candidate", "待确认");
      value.put("preconditions", "已进入订单页面");
      value.put("steps", "1. 提交订单");
      value.put("expectedResult", "1. 返回可观察结果");
      value.put("gap", "等待产品确认金额阈值与错误提示");
      return value;
   }

   private static ObjectNode commonCase(String caseId, String caseSet, String priority) {
      ObjectNode value = MAPPER.createObjectNode();
      value.put("caseId", caseId);
      value.put("module", "订单");
      value.put("title", "创建订单");
      value.put("preconditions", "");
      value.put("steps", "");
      value.put("expectedResult", "");
      value.put("priority", priority);
      value.put("executionResult", "未执行");
      value.put("caseSet", caseSet);
      value.set("metadata", metadata());
      return value;
   }

   public static ObjectNode metadata() {
      ObjectNode value = MAPPER.createObjectNode();
      value.putArray("requirementCriteria").add("REQ-001/criterion-1");
      value.putArray("testPointIds").add("TP-001");
      ArrayNode citations = value.putArray("sourceCitations");
      citations.add(citation("docs/prd.md", "v1.2", "9.3 创建订单", "CHG-001", true));
      value.putArray("sourceVersions").add("v1.2");
      value.putArray("changeIds").add("CHG-001");
      value.put("priorityRationale", "single-user inconvenience; no blocking scope");
      value.put("protocol", "rest");
      value.put("surface", "api");
      value.put("target", "order-service");
      value.putArray("fixtures").add("order fixture");
      value.putArray("assertionPlan").add("assert status 200").add("assert order id returned");
      value.put("oracle", "docs/prd.md#9.3");
      value.put("mockPolicy", "none");
      value.put("destructive", false);
      value.putArray("evidencePlan").add("formal run evidence");
      value.put("caseType", "functional");
      value.set("automation", automation("no", "none", "not_implemented",
         "manual exploratory coverage is preferable", "", ""));
      return value;
   }

   public static ObjectNode automation(String candidate, String layer, String status,
                                       String reason, String scriptRef, String evidenceRef) {
      ObjectNode value = MAPPER.createObjectNode();
      value.put("candidate", candidate);
      value.put("layer", layer);
      value.put("status", status);
      value.put("reason", reason);
      value.put("script_ref", scriptRef);
      value.put("evidence_ref", evidenceRef);
      return value;
   }

   public static ObjectNode citation(String sourceId, String version, String section,
                                     String changeId, boolean effective) {
      ObjectNode value = MAPPER.createObjectNode();
      value.put("sourceId", sourceId);
      value.put("version", version);
      value.put("section", section);
      value.put("changeId", changeId);
      value.put("rule", "创建订单返回可观察的成功结果");
      value.put("effective", effective);
      return value;
   }

   /**
    * Built-in reference-compatible legacy table. Columns 8, 10 and 11 are accepted; any other
    * width is rejected by the unified normalizer.
    */
   public static ObjectNode legacyCaseDocument(int columnCount) {
      return legacyTable(columnCount);
   }

   /** Legacy candidate table; candidates must carry an explicit gap before they can be read. */
   public static ObjectNode legacyCandidateDocument(int columnCount) {
      ObjectNode document = legacyTable(columnCount);
      document.put("case_set", "candidate");
      row(document, 0).put("case_set", "candidate")
         .put("gap", "等待产品确认阈值");
      return document;
   }

   /** Report-shaped legacy input used to exercise sheet names and row numbers. */
   public static ObjectNode legacySheetDocument(String sheetName, int columnCount,
                                                boolean withGap) {
      ObjectNode document = MAPPER.createObjectNode();
      ArrayNode sheets = document.putArray("sheets");
      ObjectNode sheet = legacyTable(columnCount);
      sheet.put("name", sheetName);
      sheet.put("kind", "test_cases");
      if (withGap) {
         row(sheet, 0).put("gap", "等待产品确认阈值");
      }
      sheets.add(sheet);
      return document;
   }

   public static ObjectNode legacyTable(int columnCount) {
      ObjectNode document = MAPPER.createObjectNode();
      ArrayNode columns = document.putArray("columns");
      for (String column : EXTERNAL_COLUMNS) {
         columns.add(column);
      }
      for (int index = EXTERNAL_COLUMNS.size(); index < columnCount; index++) {
         columns.add("附加列" + (index - EXTERNAL_COLUMNS.size() + 1));
      }
      ArrayNode rows = document.putArray("rows");
      ObjectNode row = rows.addObject();
      ArrayNode values = row.putArray("values");
      values.add("PAY-001");
      values.add("订单");
      values.add("创建订单");
      values.add("已登录");
      values.add("1. 提交订单");
      values.add("1. 返回可观察结果");
      values.add("P1");
      values.add("未执行");
      for (int index = EXTERNAL_COLUMNS.size(); index < columnCount; index++) {
         values.add("legacy-" + index);
      }
      return document;
   }

   public static ObjectNode row(ObjectNode table, int index) {
      return (ObjectNode) table.get("rows").get(index);
   }

   public static ObjectNode caseAt(ObjectNode document, int index) {
      return (ObjectNode) document.get("cases").get(index);
   }

   public static ObjectNode metadataAt(ObjectNode document, int index) {
      return (ObjectNode) caseAt(document, index).get("metadata");
   }

   public static ObjectNode citationAt(ObjectNode document, int index) {
      return (ObjectNode) metadataAt(document, index).get("sourceCitations").get(0);
   }
}
