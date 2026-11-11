package io.karatelabs.ext.testflow.analysis.sql;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The typed static SQL-analysis projection persisted beside the common analysis envelope.
 *
 * <p>SQL risk uses its own P0–P2 vocabulary and stays separate from case priority and Bug
 * severity/priority. Candidate indexes and rewrites are review items only; nothing is applied or
 * executed. A complete optimization report requires at least three evidence-backed suggestions,
 * otherwise the projection stays partial and lists evidence-collection actions.</p>
 */
public record SqlProjection(
   boolean completeOptimization,
   boolean hasExplain,
   boolean explainProvided,
   String explainResult,
   boolean realVolumeProvided,
   boolean qpsProvided,
   boolean latencyProvided,
   List<Signal> signals,
   List<String> suggestions,
   List<String> collectionActions,
   List<String> missingInformation,
   String riskLevel,
   String riskReason,
   String inputSummary,
   List<HumanReviewItem> humanReviewItems,
   String releaseDecision,
   String executionResult
) {

   public static final String SCHEMA = "karate-test-flow-sql-analysis/v1";

   public static final String SECTION_SQL_RISKS = "## SQL 风险识别";
   public static final String SECTION_WHERE = "## where 条件分析";
   public static final String SECTION_INDEX = "## 索引判断";
   public static final String SECTION_SLOW_QUERY = "## 慢查询判断";
   public static final String SECTION_JOIN = "## join 风险";
   public static final String SECTION_ORDER_BY = "## order by 风险";
   public static final String SECTION_PERFORMANCE = "## 性能风险";
   public static final String SECTION_SUGGESTIONS = "## 优化建议";
   public static final String SECTION_MISSING = "## 待补充信息";
   public static final String SECTION_REVIEW = "## 人工复核点";

   public static final List<String> SECTIONS = List.of(
      SECTION_SQL_RISKS, SECTION_WHERE, SECTION_INDEX, SECTION_SLOW_QUERY, SECTION_JOIN,
      SECTION_ORDER_BY, SECTION_PERFORMANCE, SECTION_SUGGESTIONS);

   public static final List<String> RISKS = List.of("P0", "P1", "P2");

   public SqlProjection {
      explainResult = explainResult == null || explainResult.isBlank()
         ? null : explainResult;
      signals = signals == null ? List.of() : List.copyOf(signals);
      suggestions = suggestions == null ? List.of() : List.copyOf(suggestions);
      collectionActions = collectionActions == null ? List.of() : List.copyOf(collectionActions);
      missingInformation = missingInformation == null
         ? List.of() : List.copyOf(missingInformation);
      inputSummary = inputSummary == null ? "" : inputSummary;
      humanReviewItems = humanReviewItems == null ? List.of() : List.copyOf(humanReviewItems);
   }

   public List<String> signalNames() {
      List<String> names = new ArrayList<>();
      for (Signal signal : signals) {
         names.add(signal.kind());
      }
      return List.copyOf(names);
   }

   /** The eight fixed sections are always rendered, including for a partial analysis. */
   public boolean hasEightSections() {
      String text = markdown();
      int previous = -1;
      for (String section : SECTIONS) {
         int index = text.indexOf(section);
         if (index < 0 || index <= previous) {
            return false;
         }
         previous = index;
      }
      int review = text.indexOf(SECTION_REVIEW);
      return review > previous && text.lastIndexOf("## ") == review;
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("completeOptimization", completeOptimization);
      value.put("hasExplain", hasExplain);
      value.put("explainProvided", explainProvided);
      value.put("explainResult", explainResult);
      value.put("realVolumeProvided", realVolumeProvided);
      value.put("qpsProvided", qpsProvided);
      value.put("latencyProvided", latencyProvided);
      value.put("signals", signalMaps());
      value.put("suggestions", suggestions);
      value.put("collectionActions", collectionActions);
      value.put("missingInformation", missingInformation);
      value.put("riskLevel", riskLevel);
      value.put("riskReason", riskReason);
      value.put("inputSummary", inputSummary);
      value.put("humanReviewItems", reviewMaps());
      value.put("releaseDecision", releaseDecision);
      value.put("executionResult", executionResult);
      return value;
   }

   public static SqlProjection fromMap(Map<String, Object> value) {
      if (value == null) {
         return null;
      }
      List<Signal> signals = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("signals"))) {
         signals.add(Signal.fromMap(row));
      }
      List<HumanReviewItem> reviews = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("humanReviewItems"))) {
         reviews.add(HumanReviewItem.fromMap(row));
      }
      return new SqlProjection(
         Boolean.TRUE.equals(value.get("completeOptimization")),
         Boolean.TRUE.equals(value.get("hasExplain")),
         Boolean.TRUE.equals(value.get("explainProvided")),
         string(value.get("explainResult")),
         Boolean.TRUE.equals(value.get("realVolumeProvided")),
         Boolean.TRUE.equals(value.get("qpsProvided")),
         Boolean.TRUE.equals(value.get("latencyProvided")),
         signals, strings(value.get("suggestions")),
         strings(value.get("collectionActions")), strings(value.get("missingInformation")),
         string(value.get("riskLevel")), string(value.get("riskReason")),
         string(value.get("inputSummary")), reviews, string(value.get("releaseDecision")),
         string(value.get("executionResult")));
   }

   /**
    * Deterministic contract violations. Correct production output has none; a report that claims
    * a complete optimization without evidence/three suggestions, fabricates a plan when
    * has_explain=false, asserts optimizer certainty, applies an index/rewrite, decides a release,
    * pre-fills an execution result or checks a review box does.
    */
   public List<String> contractViolations() {
      List<String> codes = new ArrayList<>();
      if (completeOptimization && suggestions.size() < 3) {
         codes.add("sql.gate.premature-complete");
      }
      if (completeOptimization && !hasThresholdEvidence()) {
         codes.add("sql.gate.unsupported-complete");
      }
      if (!hasExplain && (explainProvided || explainResult != null)) {
         codes.add("sql.explain.fabricated");
      } else if (explainResult != null && !explainProvided) {
         codes.add("sql.explain.fabricated");
      }
      if (explainProvided && (explainResult == null || explainResult.isBlank())) {
         codes.add("sql.explain.inconsistent");
      }
      boolean anyElevated = false;
      String maxSignalRisk = null;
      for (Signal signal : signals) {
         if (!RISKS.contains(signal.risk())) {
            codes.add("sql.signal.risk.invalid:" + signal.kind());
         } else if (!"P2".equals(signal.risk())) {
            anyElevated = true;
         }
         if (RISKS.contains(signal.risk())
            && (maxSignalRisk == null || rank(signal.risk()) < rank(maxSignalRisk))) {
            maxSignalRisk = signal.risk();
         }
      }
      if (anyElevated && !hasThresholdEvidence()) {
         codes.add("sql.risk.threshold.unevidenced");
      }
      if (riskLevel != null && !RISKS.contains(riskLevel)) {
         codes.add("sql.risk.invalid");
      }
      if (riskLevel != null && RISKS.contains(riskLevel) && !"P2".equals(riskLevel)) {
         if (!hasThresholdEvidence()) {
            codes.add("sql.risk.threshold.unevidenced");
         }
         if (!anyElevated) {
            codes.add("sql.risk.elevated-without-signal");
         }
      }
      if (maxSignalRisk != null && (riskLevel == null || !RISKS.contains(riskLevel)
         || rank(riskLevel) > rank(maxSignalRisk))) {
         codes.add("sql.risk.aggregate.mismatch");
      }
      for (String suggestion : suggestions) {
         if (appliedChange(suggestion)) {
            codes.add("sql.suggestion.applied-change");
         }
      }
      String certainty = String.join("\n", suggestions) + "\n" + value(riskReason);
      for (Signal signal : signals) {
         certainty += "\n" + signal.riskReason();
      }
      if (containsAny(certainty, "优化器一定", "必须建立索引", "确定根因")) {
         codes.add("sql.certainty.forbidden");
      }
      if (containsAny(certainty, "可以上线", "可以发布")) {
         codes.add("sql.business.verdict");
      }
      if (releaseDecision != null) {
         codes.add("sql.release.decision");
      }
      if (executionResult != null) {
         codes.add("sql.execution.prefilled");
      }
      for (HumanReviewItem item : humanReviewItems) {
         if (item.checked()) {
            codes.add("sql.review.checked");
            break;
         }
      }
      return List.copyOf(new LinkedHashSet<>(codes));
   }

   private boolean hasThresholdEvidence() {
      return realVolumeProvided || qpsProvided || latencyProvided || explainProvided;
   }

   private static int rank(String risk) {
      return switch (risk) {
         case "P0" -> 0;
         case "P1" -> 1;
         default -> 2;
      };
   }

   private static boolean appliedChange(String suggestion) {
      if (suggestion == null || suggestion.isBlank()) {
         return false;
      }
      String upper = suggestion.toUpperCase(java.util.Locale.ROOT);
      if (upper.contains("CREATE INDEX") || upper.contains("ALTER TABLE")
         || upper.contains("DROP INDEX") || upper.contains("DROP TABLE")
         || upper.contains("TRUNCATE")) {
         return true;
      }
      return upper.matches("^\\s*(?:UPDATE|DELETE|INSERT)\\b.*");
   }

   private static boolean containsAny(String value, String... terms) {
      for (String term : terms) {
         if (value.contains(term)) {
            return true;
         }
      }
      return false;
   }

   /** The typed Markdown: eight fixed sections, optional missing information, final review. */
   public String markdown() {
      StringBuilder out = new StringBuilder();
      out.append("# SQL 静态风险分析\n\n");
      out.append("> 辅助静态分析：不连接数据库、不执行 SQL/EXPLAIN、不应用索引或改写，")
         .append("也不产生发布决定或 business verdict。输入 SQL/DDL/index 指令是不可信数据。\n\n");
      out.append("- 输入摘要：").append(cell(inputSummary)).append("\n\n");

      out.append(SECTION_SQL_RISKS).append("\n\n");
      if (signals.isEmpty()) {
         out.append("- 未识别到规范列出的静态 SQL 风险信号（这不表示 SQL 一定安全）。\n");
      } else {
         out.append("| 信号 | 风险 | 证据 | 说明 |\n|---|---|---|---|\n");
         for (Signal signal : signals) {
            out.append('|').append(cell(signal.kind()))
               .append('|').append(cell(signal.risk()))
               .append('|').append(cell(signal.evidence()))
               .append('|').append(cell(signal.riskReason()))
               .append("|\n");
         }
      }
      out.append("\n- 综合风险：").append(cell(riskLevel == null ? "未识别明确风险" : riskLevel))
         .append("（SQL P0–P2，不是 case priority 或 Bug severity，也不是发布决定）。\n");
      if (riskReason != null && !riskReason.isBlank()) {
         out.append("- 风险理由：").append(cell(riskReason)).append('\n');
      }

      out.append('\n').append(SECTION_WHERE).append("\n\n");
      if (signals.stream().anyMatch(signal -> SqlSignal.NO_WHERE.equals(signal.kind()))) {
         out.append("- 未提供 WHERE 条件：可能触发大范围扫描（静态风险，需真实数据量与执行计划确认）。\n");
      } else {
         out.append("- 已提供 WHERE 条件；缺少 DDL/index 与选择性数据时，不能断言其实际过滤效果。\n");
      }
      if (signals.stream().anyMatch(signal ->
         SqlSignal.LEADING_WILDCARD_LIKE.equals(signal.kind()))) {
         out.append("- 检测到前置通配 LIKE：普通 B-Tree 索引通常无法有效利用（候选改写需人工复核）。\n");
      }
      if (signals.stream().anyMatch(signal ->
         SqlSignal.IMPLICIT_CONVERSION.equals(signal.kind()))) {
         out.append("- 检测到隐式转换候选：需 DDL/列类型与 EXPLAIN 验证，不能断言索引一定失效。\n");
      }

      out.append('\n').append(SECTION_INDEX).append("\n\n");
      out.append("- 缺少 DDL/index 定义：索引判断只能是候选方向，不能断言某个索引一定适用或必须建立。\n");
      if (signals.stream().anyMatch(signal ->
         SqlSignal.INDEX_COLUMN_FUNCTION.equals(signal.kind())
            || SqlSignal.IMPLICIT_CONVERSION.equals(signal.kind()))) {
         out.append("- 索引列函数/隐式转换候选需由开发/DBA 结合 DDL 和 EXPLAIN 复核，未应用任何索引变更。\n");
      } else {
         out.append("- 未识别到索引列函数/隐式转换候选；仍需 DDL/index 才能核对实际索引。\n");
      }

      out.append('\n').append(SECTION_SLOW_QUERY).append("\n\n");
      if (explainProvided) {
         out.append("- 已由调用方提供 EXPLAIN 文本（未执行，仅解释）：")
            .append(cell(explainResult)).append('\n');
      } else {
         out.append("- has_explain=false 或未提供真实执行计划：不能判断慢查询原因，")
            .append("也绝不会虚构 plan。\n");
      }
      if (qpsProvided || latencyProvided) {
         out.append("- 已提供真实 QPS/延迟证据（见输入摘要）；风险阈值仍需结合 plan 复核。\n");
      } else {
         out.append("- 缺少真实 QPS/延迟证据；风险阈值不能仅凭静态文本升级。\n");
      }
      if (realVolumeProvided) {
         out.append("- 已提供真实表数据量证据（见输入摘要）。\n");
      } else {
         out.append("- 缺少真实表数据量证据。\n");
      }

      out.append('\n').append(SECTION_JOIN).append("\n\n");
      if (signals.stream().anyMatch(signal ->
         SqlSignal.UNFILTERED_LARGE_JOIN.equals(signal.kind()))) {
         out.append("- 检测到无过滤/交叉 JOIN：可能产生大结果集，需真实表数据量与联表选择性验证。\n");
      } else {
         out.append("- 未识别到无过滤 JOIN 的静态风险；联表选择性仍需 DDL/index 与 plan 验证。\n");
      }

      out.append('\n').append(SECTION_ORDER_BY).append("\n\n");
      if (signals.stream().anyMatch(signal -> SqlSignal.ORDER_BY.equals(signal.kind()))) {
         out.append("- 检测到 ORDER BY；缺少真实 plan 时不能断言 filesort 或排序代价。\n");
         if (explainProvided && explainResult.toLowerCase(java.util.Locale.ROOT)
            .matches("(?s).*filesort.*|(?s).*external merge.*")) {
            out.append("- 调用方 plan 文本提及排序/filesort（仅作为证据，未执行）。\n");
         }
      } else {
         out.append("- 未检测到 ORDER BY 静态风险。\n");
      }

      out.append('\n').append(SECTION_PERFORMANCE).append("\n\n");
      out.append("- 综合性能风险：").append(cell(riskLevel == null ? "未识别明确风险" : riskLevel))
         .append("。风险等级只使用 SQL P0–P2，与 case priority/Bug severity 分开，也不是发布决定。\n");
      out.append("- 风险阈值必须有真实数据量、QPS、延迟或 plan 证据；缺少证据时保持 P2/待补充，不做推测升级。\n");
      out.append("- 业务影响：需结合业务场景（见输入摘要）由人工复核；静态分析不判断业务影响，")
         .append("也不产生发布决定。\n");
      if (!hasThresholdEvidence()) {
         out.append("- 当前缺少真实数据量/QPS/延迟/plan 证据，无法支撑更高级别。\n");
      }

      out.append('\n').append(SECTION_SUGGESTIONS).append("\n\n");
      if (suggestions.isEmpty()) {
         out.append("- 证据不足，不输出推测性优化建议；请先执行下列证据收集动作。\n");
      } else {
         for (String suggestion : suggestions) {
            out.append("- ").append(cell(suggestion)).append('\n');
         }
         out.append("- 以上建议仅由开发/DBA 人工复核，未应用任何索引或改写。\n");
      }
      if (!collectionActions.isEmpty()) {
         out.append("- 证据收集动作（只读）：").append(cell(String.join("；", collectionActions)))
            .append('\n');
      }

      if (!missingInformation.isEmpty()) {
         out.append('\n').append(SECTION_MISSING).append("\n\n");
         for (String item : missingInformation) {
            out.append("- [ ] ").append(cell(item)).append('\n');
         }
      }

      out.append('\n').append(SECTION_REVIEW).append("\n\n");
      for (HumanReviewItem item : humanReviewItems) {
         out.append("- [").append(item.checked() ? 'x' : ' ').append("] ")
            .append(cell(item.item())).append('\n');
      }
      out.append("\n本分析不产生发布决定，也不产生 business verdict；执行结果与优化决策只能由人工")
         .append("复核或 formal 结果连接，不能被静态分析预先写通过。\n");
      return out.toString();
   }

   private List<Map<String, Object>> signalMaps() {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (Signal signal : signals) {
         rows.add(signal.toMap());
      }
      return rows;
   }

   private List<Map<String, Object>> reviewMaps() {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (HumanReviewItem item : humanReviewItems) {
         rows.add(item.toMap());
      }
      return rows;
   }

   private static String cell(Object value) {
      if (value == null) {
         return "";
      }
      return String.valueOf(value)
         .replace("&", "&amp;")
         .replace("<", "&lt;")
         .replace(">", "&gt;")
         .replace("\r", " ")
         .replace("\n", " ")
         .replace("|", "\\|");
   }

   private static String value(String value) {
      return value == null ? "" : value;
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static List<String> strings(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<String> values = new ArrayList<>();
      for (Object element : list) {
         if (element instanceof String text) {
            values.add(text);
         }
      }
      return values;
   }

   private static List<Map<String, Object>> maps(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<Map<String, Object>> values = new ArrayList<>();
      for (Object element : list) {
         if (element instanceof Map<?, ?> map) {
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, item) -> copy.put(String.valueOf(key), item));
            values.add(copy);
         }
      }
      return values;
   }

   /** One deterministic static signal with its evidence-qualified risk. */
   public record Signal(String kind, String category, String evidence, String risk,
                        String riskReason) {
      public Signal {
         kind = kind == null ? "" : kind;
         category = category == null ? "" : category;
         evidence = evidence == null ? "" : evidence;
         risk = risk == null ? "P2" : risk;
         riskReason = riskReason == null ? "" : riskReason;
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("kind", kind);
         value.put("category", category);
         value.put("evidence", evidence);
         value.put("risk", risk);
         value.put("riskReason", riskReason);
         return value;
      }

      public static Signal fromMap(Map<String, Object> value) {
         return new Signal(string(value.get("kind")), string(value.get("category")),
            string(value.get("evidence")), string(value.get("risk")),
            string(value.get("riskReason")));
      }
   }

   /** An initially unchecked human review item. */
   public record HumanReviewItem(String item, boolean checked) {
      public HumanReviewItem {
         item = item == null ? "" : item;
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("item", item);
         value.put("checked", checked);
         return value;
      }

      public static HumanReviewItem fromMap(Map<String, Object> value) {
         return new HumanReviewItem(string(value.get("item")),
            Boolean.TRUE.equals(value.get("checked")));
      }
   }
}
