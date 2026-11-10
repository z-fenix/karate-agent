package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.testflow.clarification.ClarificationReport;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Deterministic, safe JVM-only exporter for the two-sheet product clarification workbook.
 *
 * <p>The question sheet keeps the fixed eight-column external contract. Answers and notes are
 * editable product input, but the workbook is not a control surface: importing a filled workbook
 * only records raw {@code answered} data. Rows are written as inline strings, so formula-looking
 * text never becomes an executable formula.</p>
 */
public final class ClarificationXlsxExporter {

   public static final String QUESTION_SHEET = "产品核对问题表";
   public static final String SUMMARY_SHEET = "需求澄清摘要";
   public static final List<String> QUESTION_COLUMNS = List.of(
      "问题 ID", "问题分类", "需要产品确认的问题", "影响范围",
      "优先级", "阻断状态", "产品答复", "备注");

   private static final int HEADER_ROW = 4;
   private static final String FILE_PREFIX = "需求澄清问题表_";
   private static final String FILE_EXTENSION = ".xlsx";
   private static final int DEDUP_SUFFIX_RESERVE_BYTES = "-10000".length();
   private static final int MAX_FILE_NAME_BYTES = 200;
   private static final List<Double> QUESTION_WIDTHS = List.of(
      12.0, 12.0, 50.0, 18.0, 10.0, 14.0, 40.0, 30.0);

   private final ArtifactLimits limits;

   public ClarificationXlsxExporter() {
      this(ArtifactLimits.defaults());
   }

   public ClarificationXlsxExporter(ArtifactLimits limits) {
      this.limits = Objects.requireNonNull(limits, "limits");
   }

   public ArtifactRef write(ClarificationReport report, Path target) {
      Objects.requireNonNull(report, "report");
      Objects.requireNonNull(target, "target");
      byte[] bytes = XlsxSupport.write(workbook(report));
      if (isDirectoryTarget(target)) {
         return XlsxSupport.writeUnique(target, defaultFileName(report), bytes, limits);
      }
      return XlsxSupport.writeAtomic(target, bytes, limits);
   }

   private static boolean isDirectoryTarget(Path target) {
      if (Files.isDirectory(target)) {
         return true;
      }
      Path fileName = target.getFileName();
      return fileName == null
         || !fileName.toString().toLowerCase(java.util.Locale.ROOT).endsWith(".xlsx");
   }

   /** Safe report-derived name used when the target is a directory. */
   public String defaultFileName(ClarificationReport report) {
      int nameBudget = MAX_FILE_NAME_BYTES
         - XlsxSupport.utf8Length(FILE_PREFIX)
         - XlsxSupport.utf8Length(FILE_EXTENSION)
         - DEDUP_SUFFIX_RESERVE_BYTES;
      return FILE_PREFIX
         + XlsxSupport.safeFileName(report.requirementName(), "需求", nameBudget)
         + FILE_EXTENSION;
   }

   private XlsxSupport.Workbook workbook(ClarificationReport report) {
      List<ClarificationReport.Question> questions = report.questions();
      List<XlsxSupport.Row> questionRows = new ArrayList<>();
      questionRows.add(XlsxSupport.row(XlsxSupport.STYLE_TITLE, QUESTION_SHEET));
      questionRows.add(XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE,
         "需求：" + report.requirementName() + "　来源：" + sourceName(report)));
      questionRows.add(XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE,
         "填写说明：产品答复只记录为 answered；确认 P0 仍需外部控制面的 basis 和 actor。"
            + "报告摘要：" + shortDigest(report.digest())));
      questionRows.add(XlsxSupport.row(XlsxSupport.STYLE_HEADER,
         QUESTION_COLUMNS.toArray(String[]::new)));
      for (ClarificationReport.Question question : questions) {
         int style = question.isUnresolvedP0()
            ? XlsxSupport.STYLE_WARNING : XlsxSupport.STYLE_WRAP;
         questionRows.add(new XlsxSupport.Row(List.of(
            new XlsxSupport.Cell(question.id(), style),
            new XlsxSupport.Cell(question.category(), style),
            new XlsxSupport.Cell(question.question(), style),
            new XlsxSupport.Cell(question.impactScope(), style),
            new XlsxSupport.Cell(question.priority(), style),
            new XlsxSupport.Cell(question.blockingStatus(), style),
            new XlsxSupport.Cell(question.productAnswer(), style),
            new XlsxSupport.Cell(question.note(), style))));
      }

      List<XlsxSupport.Validation> validations = new ArrayList<>();
      if (!questions.isEmpty()) {
         int last = HEADER_ROW + questions.size();
         validations.add(new XlsxSupport.Validation("E5:E" + last,
            XlsxSupport.listFormula("P0", "P1", "P2")));
         validations.add(new XlsxSupport.Validation("F5:F" + last,
            XlsxSupport.listFormula("⛔ BLOCKING", "非阻断")));
      }
      int lastQuestionRow = Math.max(HEADER_ROW, HEADER_ROW + questions.size());
      XlsxSupport.Sheet questionSheet = new XlsxSupport.Sheet(QUESTION_SHEET,
         HEADER_ROW, questionRows, QUESTION_WIDTHS,
         "A4:H" + lastQuestionRow, validations);

      return new XlsxSupport.Workbook(List.of(questionSheet, summarySheet(report)));
   }

   private XlsxSupport.Sheet summarySheet(ClarificationReport report) {
      Map<String, Object> admission = asMap(report.value().get("admission"));
      List<ClarificationReport.Question> questions = report.questions();
      int unresolvedP0 = (int) questions.stream()
         .filter(ClarificationReport.Question::isUnresolvedP0).count();
      int p1 = (int) questions.stream()
         .filter(question -> "P1".equals(question.priority())
            && question.isUnresolved()).count();
      int p2 = (int) questions.stream()
         .filter(question -> "P2".equals(question.priority())
            && question.isUnresolved()).count();
      int confirmed = sizeOf(report.value().get("confirmed_items"));
      int excluded = sizeOf(report.value().get("excluded_items"));

      List<XlsxSupport.Row> rows = new ArrayList<>();
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_TITLE, SUMMARY_SHEET));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE,
         "需求：" + report.requirementName() + "　来源：" + sourceName(report)));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE,
         "报告摘要：" + shortDigest(report.digest())));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_HEADER, "项目", "内容"));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_WRAP,
         "开测准入", text(admission.get("result"))));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_WRAP,
         "是否进入用例生成",
         Boolean.TRUE.equals(admission.get("can_generate_test_cases")) ? "是" : "否"));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_WRAP,
         "P0 阻断", String.valueOf(unresolvedP0)));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_WRAP, "P1 风险", String.valueOf(p1)));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_WRAP, "P2 细节", String.valueOf(p2)));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_WRAP,
         "当前最大风险", text(admission.get("largest_risk"))));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_WRAP,
         "已确认事项数量", String.valueOf(confirmed)));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_WRAP,
         "排除事项数量", String.valueOf(excluded)));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_WRAP,
         "报告摘要", report.digest()));

      return new XlsxSupport.Sheet(SUMMARY_SHEET, HEADER_ROW, rows,
         List.of(24.0, 60.0), "A4:B" + rows.size(), List.of());
   }

   private static String sourceName(ClarificationReport report) {
      return text(asMap(report.value().get("report_meta")).get("source_name"));
   }

   private static String shortDigest(String digest) {
      return digest.length() <= 16 ? digest : digest.substring(0, 16);
   }

   private static int sizeOf(Object value) {
      return value instanceof List<?> list ? list.size() : 0;
   }

   private static String text(Object value) {
      return value instanceof String text ? text : "";
   }

   private static Map<String, Object> asMap(Object value) {
      if (value instanceof Map<?, ?> map) {
         @SuppressWarnings("unchecked")
         Map<String, Object> cast = (Map<String, Object>) map;
         return cast;
      }
      return Collections.emptyMap();
   }
}
