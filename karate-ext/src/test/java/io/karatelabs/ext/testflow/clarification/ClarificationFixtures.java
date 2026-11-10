package io.karatelabs.ext.testflow.clarification;

import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.export.ClarificationXlsxExporter;
import io.karatelabs.ext.testflow.export.XlsxSupport;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic clarification-report fixtures shared by the clarification and requirement tests.
 * The fixtures are deliberately plain {@code Map} values so the validator is exercised as a
 * contract validator rather than through a convenience model.
 */
public final class ClarificationFixtures {

   private ClarificationFixtures() {
   }

   public static Map<String, Object> baseReport() {
      Map<String, Object> report = new LinkedHashMap<>();
      report.put("report_meta", reportMeta());
      report.put("admission", admission("可开测", true, false, "无阻断风险"));
      report.put("requirement_understanding", understanding());
      report.put("confirmed_items", new ArrayList<>());
      report.put("excluded_items", new ArrayList<>());
      report.put("questions", new ArrayList<>());
      return report;
   }

   /** Zero-question report: a valid clarification result with no product rows. */
   public static ClarificationReport zeroQuestions() {
      return ClarificationReport.from(baseReport());
   }

   /**
    * A product-filled workbook for {@code Q001}. The answer is only raw data; importing it must
    * never upgrade the question to {@code confirmed}.
    */
   public static Path filledAnswerWorkbook() {
      List<XlsxSupport.Row> questionRows = new ArrayList<>();
      questionRows.add(XlsxSupport.row(XlsxSupport.STYLE_TITLE, "产品核对问题表"));
      questionRows.add(XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE, "需求：订单管理"));
      questionRows.add(XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE, "填写说明"));
      questionRows.add(XlsxSupport.row(XlsxSupport.STYLE_HEADER,
         ClarificationXlsxExporter.QUESTION_COLUMNS.toArray(String[]::new)));
      questionRows.add(XlsxSupport.row(XlsxSupport.STYLE_WRAP,
         "Q001", "主流程", "删除订单是否只有主管可以操作？", "订单管理", "P0",
         "⛔ BLOCKING", "raw product answer", ""));
      List<XlsxSupport.Sheet> sheets = List.of(
         new XlsxSupport.Sheet("产品核对问题表", 4, questionRows,
            List.of(12.0, 12.0, 50.0, 18.0, 10.0, 14.0, 40.0, 30.0),
            "A4:H5", List.of()),
         new XlsxSupport.Sheet("需求澄清摘要", 4, List.of(
            XlsxSupport.row(XlsxSupport.STYLE_TITLE, "需求澄清摘要"),
            XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE, "需求：订单管理"),
            XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE, "摘要"),
            XlsxSupport.row(XlsxSupport.STYLE_HEADER, "项目", "内容"),
            XlsxSupport.row(XlsxSupport.STYLE_WRAP, "开测准入", "不建议开测")),
            List.of(24.0, 60.0), "A4:B5", List.of()));
      try {
         Path file = Files.createTempFile("clarification-filled-", ".xlsx");
         XlsxSupport.writeAtomic(file, XlsxSupport.write(new XlsxSupport.Workbook(sheets)),
            ArtifactLimits.defaults());
         file.toFile().deleteOnExit();
         return file;
      } catch (IOException e) {
         throw new UncheckedIOException("cannot create filled answer workbook", e);
      }
   }

   /**
    * The brief's answered/unconfirmed P0 fixture: a non-empty raw product answer exists, but the
    * resolution is only {@code answered} (or the basis is empty), so the P0 must stay blocking.
    */
   public static Map<String, Object> p0WithAnswer(String status, String basis) {
      Map<String, Object> report = baseReport();
      report.put("admission", admission("不建议开测", false, true, "P0 未确认"));
      report.put("questions", new ArrayList<>(List.of(
         question("Q001", "主流程", "删除订单是否只有主管可以操作？", "订单管理", "P0",
            "⛔ BLOCKING", "产品答复：只有主管可以删除", "",
            resolution(status, basis, "tester")))));
      return report;
   }

   public static Map<String, Object> openP0() {
      Map<String, Object> report = baseReport();
      report.put("admission", admission("不可开测", false, true, "P0 未回答"));
      report.put("questions", new ArrayList<>(List.of(
         question("Q001", "主流程", "删除订单是否只有主管可以操作？", "订单管理", "P0",
            "⛔ BLOCKING", "", "", resolution("open", "", "")))));
      return report;
   }

   public static Map<String, Object> confirmedP0() {
      Map<String, Object> report = baseReport();
      report.put("admission", admission("有条件开测", true, false, "P1 风险待跟踪"));
      report.put("confirmed_items", new ArrayList<>(List.of(
         confirmedItem("C001", "主管可以删除任何待处理订单", "docs/prd.md#L7", "订单管理",
            "P0 已确认"))));
      report.put("questions", new ArrayList<>(List.of(
         question("Q001", "主流程", "删除订单是否只有主管可以操作？", "订单管理", "P0",
            "非阻断", "主管可删除", "产品纪要 C-017",
            resolution("confirmed", "产品纪要 C-017", "tester")))));
      return report;
   }

   public static Map<String, Object> answeredDocument() {
      Map<String, Object> report = baseReport();
      report.put("admission", admission("有条件开测", true, false, "P1 答复已记录"));
      report.put("confirmed_items", new ArrayList<>(List.of(
         confirmedItem("C001", "订单列表默认按创建时间倒序", "docs/prd.md#L3", "订单列表", ""))));
      report.put("questions", new ArrayList<>(List.of(
         question("Q001", "展示", "列表为空时展示什么？", "订单列表", "P1",
            "非阻断", "展示空状态文案", "",
            resolution("answered", "", "tester")))));
      return report;
   }

   public static Map<String, Object> withQuestions(List<Map<String, Object>> questions) {
      Map<String, Object> report = baseReport();
      report.put("questions", new ArrayList<>(questions));
      return report;
   }

   public static Map<String, Object> withBulkQuestions(int count) {
      List<Map<String, Object>> questions = new ArrayList<>();
      for (int index = 1; index <= count; index++) {
         questions.add(question(String.format(java.util.Locale.ROOT, "Q%03d", index), "展示",
            "第 " + index + " 个展示细节是否按现有规则执行？", "订单列表", "P2",
            "非阻断", "", "", resolution("open", "", "")));
      }
      return withQuestions(questions);
   }

   public static Map<String, Object> withConfirmedAndExcluded(int confirmedCount, int excludedCount) {
      Map<String, Object> report = baseReport();
      List<Map<String, Object>> confirmed = new ArrayList<>();
      for (int index = 1; index <= confirmedCount; index++) {
         confirmed.add(confirmedItem(String.format(java.util.Locale.ROOT, "C%03d", index),
            "已确认规则 " + index, "docs/prd.md#L" + (index + 4), "订单管理", ""));
      }
      List<Map<String, Object>> excluded = new ArrayList<>();
      for (int index = 1; index <= excludedCount; index++) {
         excluded.add(excludedItem(String.format(java.util.Locale.ROOT, "N%03d", index),
            "不纳入范围 " + index, "本期不做", "后续版本"));
      }
      report.put("confirmed_items", new ArrayList<>(confirmed));
      report.put("excluded_items", new ArrayList<>(excluded));
      return report;
   }

   public static Map<String, Object> admission(String result, boolean canGenerate, boolean hasP0,
                                               String largestRisk) {
      Map<String, Object> admission = new LinkedHashMap<>();
      admission.put("result", result);
      admission.put("can_generate_test_cases", canGenerate);
      admission.put("has_p0_blocking", hasP0);
      admission.put("largest_risk", largestRisk);
      return admission;
   }

   public static Map<String, Object> reportMeta() {
      Map<String, Object> meta = new LinkedHashMap<>();
      meta.put("requirement_name", "订单管理");
      meta.put("source_name", "docs/prd.md");
      meta.put("generated_at", "2026-11-09T00:00:00Z");
      return meta;
   }

   public static Map<String, Object> understanding() {
      Map<String, Object> understanding = new LinkedHashMap<>();
      understanding.put("business_goal", "让运营安全地管理订单");
      understanding.put("roles", "运营、主管");
      understanding.put("entry_path", "订单列表 -> 详情");
      understanding.put("operation_object", "订单");
      understanding.put("main_flow", "查询订单并执行删除");
      understanding.put("success_result", "订单状态更新且审计留痕");
      understanding.put("failure_result", "提示原因且不改变数据");
      understanding.put("design_evidence", designEvidence());
      return understanding;
   }

   /**
    * Structured design evidence extracted before R. It is untrusted candidate data until the
    * human R approval copies it into the immutable requirements snapshot. General methods are
    * always required, and each module declares its own coverage minimum.
    */
   public static Map<String, Object> designEvidence() {
      Map<String, Object> evidence = new LinkedHashMap<>();
      evidence.put("evidenceLevel", "L2");
      evidence.put("modules", new ArrayList<>(List.of("订单管理")));
      List<Map<String, Object>> coverage = new ArrayList<>();
      coverage.add(coverage("TP-MODULE-订单管理", "module", "订单管理",
         "complete PRD module extraction"));
      coverage.add(coverage("TP-GEN-MAIN", "general.main-flow", "", "positive main flow"));
      coverage.add(coverage("TP-GEN-NEG", "general.negative", "", "negative and exceptional"));
      coverage.add(coverage("TP-GEN-BOUNDARY", "general.boundary", "", "boundary and equivalence"));
      evidence.put("coverageRequirements", coverage);
      evidence.put("performanceTargets", new ArrayList<>());
      evidence.put("sourceConflicts", new ArrayList<>());
      evidence.put("pageMatrix", new ArrayList<>());
      return evidence;
   }

   public static Map<String, Object> coverage(String id, String kind, String value,
                                              String description) {
      Map<String, Object> coverage = new LinkedHashMap<>();
      coverage.put("id", id);
      coverage.put("kind", kind);
      coverage.put("value", value);
      coverage.put("description", description);
      return coverage;
   }

   public static Map<String, Object> confirmedItem(String id, String content, String source,
                                                   String scope, String note) {
      Map<String, Object> item = new LinkedHashMap<>();
      item.put("id", id);
      item.put("content", content);
      item.put("source", source);
      item.put("scope", scope);
      item.put("note", note);
      return item;
   }

   public static Map<String, Object> excludedItem(String id, String content, String reason,
                                                  String followUp) {
      Map<String, Object> item = new LinkedHashMap<>();
      item.put("id", id);
      item.put("content", content);
      item.put("reason", reason);
      item.put("follow_up", followUp);
      return item;
   }

   public static Map<String, Object> question(String id, String category, String text,
                                              String impactScope, String priority,
                                              String blockingStatus, String productAnswer,
                                              String note, Map<String, Object> resolution) {
      Map<String, Object> question = new LinkedHashMap<>();
      question.put("id", id);
      question.put("category", category);
      question.put("question", text);
      question.put("impact_scope", impactScope);
      question.put("priority", priority);
      question.put("blocking_status", blockingStatus);
      question.put("product_answer", productAnswer);
      question.put("note", note);
      question.put("resolution", resolution);
      return question;
   }

   public static Map<String, Object> resolution(String status, String basis, String actor) {
      Map<String, Object> resolution = new LinkedHashMap<>();
      resolution.put("status", status);
      if (basis != null) {
         resolution.put("basis", basis);
      }
      if (actor != null && !actor.isBlank()) {
         resolution.put("actor", actor);
      }
      return resolution;
   }
}
