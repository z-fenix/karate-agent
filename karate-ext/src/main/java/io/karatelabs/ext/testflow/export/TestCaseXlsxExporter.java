package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.GroupedCases;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import tools.jackson.databind.JsonNode;

/**
 * Deterministic eight-column human-readable test-case workbook over {@link GroupedCases}.
 *
 * <p>Formal and candidate cases are written to separate case sheets without extending the fixed
 * eight-column contract. The normalized legacy analysis projection is written to a dedicated
 * analysis sheet with its source sheet, one-based source row, extra column and value. Analysis and
 * divider rows never become cases and never change the case counts.</p>
 */
public final class TestCaseXlsxExporter {

   public static final String FORMAL_SHEET = "正式用例";
   public static final String CANDIDATE_SHEET = "候选用例";
   public static final String ANALYSIS_SHEET = "分析记录";
   public static final List<String> CASE_COLUMNS = List.of(
      "用例 ID", "所属模块", "用例标题", "前置条件",
      "测试步骤", "预期结果", "优先级", "执行结果");
   public static final List<String> ANALYSIS_COLUMNS = List.of(
      "来源 Sheet", "来源行", "来源列", "值");

   private static final int HEADER_ROW = 4;
   private static final List<Double> CASE_WIDTHS = List.of(
      14.0, 14.0, 36.0, 30.0, 50.0, 40.0, 10.0, 12.0);
   private static final List<Double> ANALYSIS_WIDTHS = List.of(
      20.0, 12.0, 24.0, 50.0);

   private final ArtifactLimits limits;

   public TestCaseXlsxExporter() {
      this(ArtifactLimits.defaults());
   }

   public TestCaseXlsxExporter(ArtifactLimits limits) {
      this.limits = Objects.requireNonNull(limits, "limits");
   }

   public ArtifactRef write(GroupedCases groupedCases, Path target) {
      Objects.requireNonNull(groupedCases, "groupedCases");
      Objects.requireNonNull(target, "target");
      byte[] bytes = XlsxSupport.write(workbook(groupedCases));
      if (isDirectoryTarget(target)) {
         return XlsxSupport.writeUnique(target, "test-cases.xlsx", bytes, limits);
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

   private XlsxSupport.Workbook workbook(GroupedCases groupedCases) {
      List<CanonicalCase> formal = new ArrayList<>();
      List<CanonicalCase> candidate = new ArrayList<>();
      for (CanonicalCase value : groupedCases.cases()) {
         if (value.formal()) {
            formal.add(value);
         } else if (value.candidate()) {
            candidate.add(value);
         }
      }
      return new XlsxSupport.Workbook(List.of(
         caseSheet(FORMAL_SHEET, true, formal),
         caseSheet(CANDIDATE_SHEET, false, candidate),
         analysisSheet(groupedCases.analysis())));
   }

   private XlsxSupport.Sheet caseSheet(String sheetName, boolean approved,
                                       List<CanonicalCase> cases) {
      List<XlsxSupport.Row> rows = new ArrayList<>();
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_TITLE, sheetName));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE,
         approved
            ? "来源：已批准 canonical cases　共 " + cases.size() + " 条"
            : "来源：未批准候选 canonical cases　共 " + cases.size() + " 条"));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE,
         "说明：外部八列契约；gap、证据和追踪信息保留在 canonical sidecar，不在此处扩展列。"));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_HEADER,
         CASE_COLUMNS.toArray(String[]::new)));
      for (CanonicalCase value : cases) {
         rows.add(XlsxSupport.row(XlsxSupport.STYLE_WRAP,
            value.caseId(), value.module(), value.title(), value.preconditions(),
            value.steps(), value.expectedResult(), value.priority(),
            value.executionResult()));
      }
      return new XlsxSupport.Sheet(sheetName, HEADER_ROW, rows, CASE_WIDTHS,
         "A4:H" + Math.max(HEADER_ROW, HEADER_ROW + cases.size()), List.of());
   }

   private XlsxSupport.Sheet analysisSheet(List<JsonNode> analysis) {
      List<XlsxSupport.Row> rows = new ArrayList<>();
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_TITLE, ANALYSIS_SHEET));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE,
         "来源：normalized legacy analysis projection　共 " + analysis.size() + " 行"));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE,
         "说明：分析行和分隔行不是用例，不参与正式/候选用例计数。"));
      rows.add(XlsxSupport.row(XlsxSupport.STYLE_HEADER,
         ANALYSIS_COLUMNS.toArray(String[]::new)));
      for (JsonNode row : analysis) {
         rows.add(XlsxSupport.row(XlsxSupport.STYLE_WRAP,
            text(row, "sheet"), text(row, "row"), text(row, "column"),
            text(row, "value")));
      }
      return new XlsxSupport.Sheet(ANALYSIS_SHEET, HEADER_ROW, rows, ANALYSIS_WIDTHS,
         "A4:D" + Math.max(HEADER_ROW, HEADER_ROW + analysis.size()), List.of());
   }

   private static String text(JsonNode row, String field) {
      JsonNode value = row == null ? null : row.get(field);
      return value == null || value.isNull() ? "" : value.asText();
   }
}
