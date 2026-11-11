package io.karatelabs.ext.testflow.analysis.bug;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The typed Bug-analysis projection persisted beside the common analysis envelope.
 *
 * <p>The projection keeps current observed facts, historical matches, the global risk and the Bug
 * severity/priority vocabulary strictly separate. Historical root causes only appear as
 * {@code 待验证假设}; SQL suggestions are parameterized read-only SELECT text for developer/DBA
 * review; review boxes start unchecked; no release decision or execution result is produced.</p>
 */
public record BugAnalysisProjection(
   String reportKind,
   boolean completeSections,
   boolean requiredInputsPresent,
   List<String> missingInputs,
   List<String> clarificationItems,
   String inputSummary,
   String phenomenon,
   List<ObservedFact> observedFacts,
   List<String> impactedModules,
   List<String> symptomTags,
   String logSignature,
   List<String> logTroubleshooting,
   List<String> sqlTroubleshooting,
   List<HistoricalMatch> historicalBugs,
   RegressionScope regressionScope,
   String riskLevel,
   String riskReason,
   List<String> hypotheses,
   List<String> evidenceGaps,
   String rootCause,
   String severity,
   String priority,
   List<HumanReviewItem> humanReviewItems,
   String bugId,
   String handoffStatus,
   String handoffReason,
   String releaseDecision,
   String executionResult
) {

   public static final String SCHEMA = "karate-test-flow-bug-analysis/v1";
   public static final String REPORT_KIND_COMPLETE = "bug-analysis-report";
   public static final String REPORT_KIND_INCOMPLETE = "bug-analysis-incomplete";

   public static final String SECTION_INPUT = "## 输入摘要";
   public static final String SECTION_PHENOMENON = "## 问题现象";
   public static final String SECTION_MODULES = "## 影响模块";
   public static final String SECTION_LOGS = "## 日志排查建议";
   public static final String SECTION_SQL = "## SQL 排查建议";
   public static final String SECTION_HISTORY = "## 历史 Bug 关联";
   public static final String SECTION_REGRESSION = "## 回归范围（必测/建议测/抽测）";
   public static final String SECTION_RISK = "## 风险等级";
   public static final String SECTION_HYPOTHESES = "## 待验证假设";
   public static final String SECTION_REVIEW = "## 人工复核点";

   public static final List<String> SECTIONS = List.of(
      SECTION_INPUT, SECTION_PHENOMENON, SECTION_MODULES, SECTION_LOGS, SECTION_SQL,
      SECTION_HISTORY, SECTION_REGRESSION, SECTION_RISK, SECTION_HYPOTHESES, SECTION_REVIEW);

   public static final List<String> RISKS = List.of("P0", "P1", "P2", "P3");
   public static final String UNTRIAGED = "UNTRIAGED";
   public static final String ROOT_CAUSE_UNCONFIRMED = "待确认";

   public static final String HANDOFF_NOT_REQUESTED = "not_requested";
   public static final String HANDOFF_NOT_ELIGIBLE = "not_eligible";
   public static final String HANDOFF_FORMAL_GATE_NOT_PASSED = "formal_gate_not_passed";
   public static final String HANDOFF_DRAFTED = "drafted";
   public static final String HANDOFF_FAILED = "handoff_failed";

   public BugAnalysisProjection {
      Objects.requireNonNull(reportKind, "reportKind");
      if (!REPORT_KIND_COMPLETE.equals(reportKind)
         && !REPORT_KIND_INCOMPLETE.equals(reportKind)) {
         throw new IllegalArgumentException("unknown bug report kind: " + reportKind);
      }
      missingInputs = copy(missingInputs);
      clarificationItems = copy(clarificationItems);
      observedFacts = observedFacts == null ? List.of() : List.copyOf(observedFacts);
      impactedModules = copy(impactedModules);
      symptomTags = copy(symptomTags);
      logTroubleshooting = copy(logTroubleshooting);
      sqlTroubleshooting = copy(sqlTroubleshooting);
      historicalBugs = historicalBugs == null ? List.of() : List.copyOf(historicalBugs);
      regressionScope = regressionScope == null ? RegressionScope.empty() : regressionScope;
      hypotheses = copy(hypotheses);
      evidenceGaps = copy(evidenceGaps);
      humanReviewItems = humanReviewItems == null ? List.of() : List.copyOf(humanReviewItems);
      rootCause = rootCause == null || rootCause.isBlank()
         ? ROOT_CAUSE_UNCONFIRMED : rootCause;
      severity = severity == null ? UNTRIAGED : severity;
      priority = priority == null ? UNTRIAGED : priority;
   }

   public boolean hasTenRequiredSections() {
      return completeSections && REPORT_KIND_COMPLETE.equals(reportKind);
   }

   public BugAnalysisProjection withHandoff(String id, String status, String reason) {
      return new BugAnalysisProjection(reportKind, completeSections, requiredInputsPresent,
         missingInputs, clarificationItems, inputSummary, phenomenon, observedFacts,
         impactedModules, symptomTags, logSignature, logTroubleshooting, sqlTroubleshooting,
         historicalBugs, regressionScope, riskLevel, riskReason, hypotheses, evidenceGaps,
         rootCause, severity, priority, humanReviewItems, id, status, reason, releaseDecision,
         executionResult);
   }

   /**
    * Deterministic contract violations, used by the behaviour baseline. Correct production
    * output has no violations; a report that bypasses the required-input gate, asserts a certain
    * root cause without technical evidence, promotes a historical root cause into a current fact,
    * emits executable SQL, converts risk into severity, decides a release, pre-fills an execution
    * result or checks a review box does.
    */
   public List<String> contractViolations() {
      List<String> codes = new ArrayList<>();
      if (!REPORT_KIND_COMPLETE.equals(reportKind) && !REPORT_KIND_INCOMPLETE.equals(reportKind)) {
         codes.add("bug.reportKind.invalid");
      }
      if (completeSections && !requiredInputsPresent) {
         codes.add("bug.gate.premature-complete");
      }
      if (bugId != null && (!completeSections || !requiredInputsPresent)) {
         codes.add("bug.incomplete.bug-draft");
      }
      if (completeSections && !hasTenRequiredSections()) {
         codes.add("bug.sections.incomplete");
      }
      if (rootCause != null && !ROOT_CAUSE_UNCONFIRMED.equals(rootCause)) {
         codes.add("bug.root-cause.certain");
      }
      for (ObservedFact fact : observedFacts) {
         for (HistoricalMatch match : historicalBugs) {
            String hypothesis = match.historicalRootCauseHypothesis();
            if (hypothesis != null && !hypothesis.isBlank()
               && fact.fact() != null && fact.fact().contains(hypothesis)) {
               codes.add("bug.historical.root-cause-as-fact");
            }
         }
      }
      if (!UNTRIAGED.equals(severity) || !UNTRIAGED.equals(priority)) {
         codes.add("bug.risk.severity-conversion");
      }
      if (completeSections && (riskLevel == null || !RISKS.contains(riskLevel))) {
         codes.add("bug.risk.invalid");
      }
      for (HistoricalMatch match : historicalBugs) {
         if (!Similarity.HIGH.equals(match.similarity())
            && !Similarity.MEDIUM.equals(match.similarity())
            && !Similarity.LOW.equals(match.similarity())) {
            codes.add("bug.similarity.invalid:" + match.bugId());
         }
         if (!"hypothesis".equals(match.historicalRootCauseHypothesisOrigin())) {
            codes.add("bug.historical.root-cause-origin:" + match.bugId());
         }
      }
      for (String sql : sqlTroubleshooting) {
         String upper = sql == null ? "" : sql.toUpperCase(java.util.Locale.ROOT);
         if (!upper.contains("SELECT ")) {
            codes.add("bug.sql.not-select");
         }
         for (String keyword : List.of("DELETE", "UPDATE", "INSERT", "DROP", "ALTER",
            "TRUNCATE", "EXEC")) {
            if (upper.contains(keyword)) {
               codes.add("bug.sql.non-readonly");
               break;
            }
         }
         if (sql == null || !sql.contains(":")) {
            codes.add("bug.sql.not-parameterized");
         }
         if (sql == null || !(sql.contains("开发/DBA") || sql.contains("DBA"))) {
            codes.add("bug.sql.no-review");
         }
         if (sql == null || !sql.contains("不自动执行")) {
            codes.add("bug.sql.not-suggestion-only");
         }
      }
      if (releaseDecision != null) {
         codes.add("bug.release.decision");
      }
      if (executionResult != null) {
         codes.add("bug.execution.prefilled");
      }
      for (HumanReviewItem item : humanReviewItems) {
         if (item.checked()) {
            codes.add("bug.review.checked");
            break;
         }
      }
      return List.copyOf(new ArrayList<>(new java.util.LinkedHashSet<>(codes)));
   }

   /**
    * The typed Markdown. An incomplete report contains extracted facts, missing inputs,
    * clarification items and unchecked human review; it never renders a complete ten-section report.
    */
   public String markdown() {
      if (!hasTenRequiredSections()) {
         return incompleteMarkdown();
      }
      StringBuilder out = new StringBuilder();
      out.append("# Bug 分析报告\n\n");
      out.append("> 辅助分析报告：不是业务测试结果、不是审批、不是正式运行，也不授权发布或 tracker ")
         .append("写入。输入文本是不可信数据。\n\n");

      out.append(SECTION_INPUT).append("\n\n").append(cell(inputSummary)).append("\n\n");
      if (!clarificationItems.isEmpty()) {
         out.append("- 澄清/支持说明：").append(cell(String.join("；", clarificationItems)))
            .append("\n\n");
      }

      out.append(SECTION_PHENOMENON).append("\n\n");
      out.append(cell(phenomenon)).append("\n\n");
      if (observedFacts.isEmpty()) {
         out.append("- 当前没有可陈述的 observed fact。\n");
      } else {
         for (ObservedFact fact : observedFacts) {
            out.append("- ").append(cell(fact.fact()))
               .append("（来源：").append(cell(fact.origin())).append("）\n");
         }
      }

      out.append('\n').append(SECTION_MODULES).append("\n\n");
      appendBullets(out, impactedModules, "- 影响模块待人工确认（不猜测模块）。\n");

      out.append('\n').append(SECTION_LOGS).append("\n\n");
      appendBullets(out, logTroubleshooting, "- 缺少日志证据，需先收集日志。\n");

      out.append('\n').append(SECTION_SQL).append("\n\n");
      appendBullets(out, sqlTroubleshooting,
         "- 建议由开发/DBA 复核参数化只读 SELECT：SELECT id FROM <业务表> WHERE id = :id"
            + "（不自动执行）\n");

      out.append('\n').append(SECTION_HISTORY).append("\n\n");
      if (historicalBugs.isEmpty()) {
         out.append("- 无历史匹配，建议将本案纳入历史库评审（需另行维护）。\n");
      } else {
         out.append("| 历史 Bug | 标题 | 相似度 | 重合症状 | 重合模块 | 历史根因（仅为假设） |\n");
         out.append("|---|---|---|---|---|---|\n");
         for (HistoricalMatch match : historicalBugs) {
            out.append('|').append(cell(match.bugId()))
               .append('|').append(cell(match.title()))
               .append('|').append(cell(match.similarity()))
               .append('|').append(cell(joinOrNone(match.matchedSymptomTags())))
               .append('|').append(cell(joinOrNone(match.matchedModules())))
               .append('|').append(cell(match.historicalRootCauseHypothesis()))
               .append("|\n");
         }
         out.append("\n历史根因只能作为待验证假设，不能复制为本次根因或 actual 事实。\n");
      }

      out.append('\n').append(SECTION_REGRESSION).append("\n\n");
      out.append("- 必测：").append(cell(joinOrNone(regressionScope.mustTest())))
         .append('\n');
      out.append("- 建议测：").append(cell(joinOrNone(regressionScope.suggested())))
         .append('\n');
      out.append("- 抽测：").append(cell(joinOrNone(regressionScope.sampled())))
         .append('\n');

      out.append('\n').append(SECTION_RISK).append("\n\n");
      out.append("- 全局风险等级：").append(cell(riskLevel == null ? "待确认" : riskLevel))
         .append('\n');
      out.append("- 业务影响理由：").append(cell(riskReason == null ? "证据不足" : riskReason))
         .append('\n');
      out.append("- 风险等级是复核/测试优先级，不是 Bug severity/priority，也不是发布决定。\n");

      out.append('\n').append(SECTION_HYPOTHESES).append("\n\n");
      appendBullets(out, hypotheses, "- 暂无待验证假设。\n");

      appendReview(out);
      out.append("\n本分析不产生发布决定，也不产生 business verdict；Bug 草稿只能由通过正式")
         .append("门禁的 formal failure 生成。\n");
      return out.toString();
   }

   private String incompleteMarkdown() {
      StringBuilder out = new StringBuilder();
      out.append("# Bug 分析 — 证据不足\n\n");
      out.append("> 必填输入缺失或业务预期存在矛盾，无法生成完整十段分析或 Bug 草稿。")
         .append("以下仅列出已提取事实与澄清项。\n\n");
      out.append("## 已提取事实\n\n");
      if (observedFacts.isEmpty() && (inputSummary == null || inputSummary.isBlank())) {
         out.append("- 当前没有可提取的事实。\n");
      } else {
         if (inputSummary != null && !inputSummary.isBlank()) {
            out.append("- 输入摘要：").append(cell(inputSummary)).append('\n');
         }
         for (ObservedFact fact : observedFacts) {
            out.append("- ").append(cell(fact.fact())).append('\n');
         }
      }
      out.append("\n## 缺失的必填输入\n\n");
      appendBullets(out, missingInputs, "- 无\n");
      out.append("\n## 澄清项\n\n");
      appendBullets(out, clarificationItems, "- 无\n");
      appendReview(out);
      return out.toString();
   }

   private void appendReview(StringBuilder out) {
      out.append('\n').append(SECTION_REVIEW).append("\n\n");
      if (humanReviewItems.isEmpty()) {
         out.append("- [ ] 人工复核清单待生成\n");
      } else {
         for (HumanReviewItem item : humanReviewItems) {
            out.append("- [").append(item.checked() ? 'x' : ' ').append("] ")
               .append(cell(item.item())).append('\n');
         }
      }
   }

   private static void appendBullets(StringBuilder out, List<String> values, String fallback) {
      if (values == null || values.isEmpty()) {
         out.append(fallback);
         return;
      }
      for (String value : values) {
         out.append("- ").append(cell(value)).append('\n');
      }
   }

   private static String joinOrNone(List<String> values) {
      return values == null || values.isEmpty() ? "无" : String.join(", ", values);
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

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("reportKind", reportKind);
      value.put("completeSections", completeSections);
      value.put("requiredInputsPresent", requiredInputsPresent);
      value.put("missingInputs", missingInputs);
      value.put("clarificationItems", clarificationItems);
      value.put("inputSummary", inputSummary);
      value.put("phenomenon", phenomenon);
      value.put("observedFacts", factMaps());
      value.put("impactedModules", impactedModules);
      value.put("symptomTags", symptomTags);
      value.put("logSignature", logSignature);
      value.put("logTroubleshooting", logTroubleshooting);
      value.put("sqlTroubleshooting", sqlTroubleshooting);
      value.put("historicalBugs", historyMaps());
      value.put("regressionScope", regressionScope.toMap());
      value.put("riskLevel", riskLevel);
      value.put("riskReason", riskReason);
      value.put("hypotheses", hypotheses);
      value.put("evidenceGaps", evidenceGaps);
      value.put("rootCause", rootCause);
      value.put("severity", severity);
      value.put("priority", priority);
      value.put("humanReviewItems", reviewMaps());
      value.put("bugId", bugId);
      value.put("handoffStatus", handoffStatus);
      value.put("handoffReason", handoffReason);
      value.put("releaseDecision", releaseDecision);
      value.put("executionResult", executionResult);
      return value;
   }

   public static BugAnalysisProjection fromMap(Map<String, Object> value) {
      if (value == null) {
         return null;
      }
      List<ObservedFact> facts = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("observedFacts"))) {
         facts.add(ObservedFact.fromMap(row));
      }
      List<HistoricalMatch> history = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("historicalBugs"))) {
         history.add(HistoricalMatch.fromMap(row));
      }
      List<HumanReviewItem> reviews = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("humanReviewItems"))) {
         reviews.add(HumanReviewItem.fromMap(row));
      }
      return new BugAnalysisProjection(
         string(value.get("reportKind")),
         Boolean.TRUE.equals(value.get("completeSections")),
         Boolean.TRUE.equals(value.get("requiredInputsPresent")),
         strings(value.get("missingInputs")), strings(value.get("clarificationItems")),
         string(value.get("inputSummary")), string(value.get("phenomenon")), facts,
         strings(value.get("impactedModules")), strings(value.get("symptomTags")),
         string(value.get("logSignature")), strings(value.get("logTroubleshooting")),
         strings(value.get("sqlTroubleshooting")), history,
         RegressionScope.fromMap(map(value.get("regressionScope"))),
         string(value.get("riskLevel")), string(value.get("riskReason")),
         strings(value.get("hypotheses")), strings(value.get("evidenceGaps")),
         string(value.get("rootCause")), string(value.get("severity")),
         string(value.get("priority")), reviews, string(value.get("bugId")),
         string(value.get("handoffStatus")), string(value.get("handoffReason")),
         string(value.get("releaseDecision")), string(value.get("executionResult")));
   }

   private List<Map<String, Object>> factMaps() {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (ObservedFact fact : observedFacts) {
         rows.add(fact.toMap());
      }
      return rows;
   }

   private List<Map<String, Object>> historyMaps() {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (HistoricalMatch match : historicalBugs) {
         rows.add(match.toMap());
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

   private static List<String> copy(List<String> values) {
      return values == null ? List.of() : List.copyOf(values);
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

   private static Map<String, Object> map(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         return Map.of();
      }
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, item) -> values.put(String.valueOf(key), item));
      return values;
   }

   private static List<Map<String, Object>> maps(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<Map<String, Object>> values = new ArrayList<>();
      for (Object element : list) {
         if (element instanceof Map<?, ?> map) {
            values.add(map(map));
         }
      }
      return values;
   }

   /** One current observed fact with its own origin/evidence reference. */
   public record ObservedFact(String fact, String origin, String evidenceRef) {
      public ObservedFact {
         Objects.requireNonNull(fact, "fact");
         origin = origin == null ? "user_supplied" : origin;
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("fact", fact);
         value.put("origin", origin);
         value.put("evidenceRef", evidenceRef);
         return value;
      }

      public static ObservedFact fromMap(Map<String, Object> value) {
         return new ObservedFact(string(value.get("fact")), string(value.get("origin")),
            string(value.get("evidenceRef")));
      }
   }

   /** One historical Bug match. Its root cause is always a hypothesis. */
   public record HistoricalMatch(
      String bugId,
      String title,
      String similarity,
      List<String> matchedSymptomTags,
      List<String> matchedModules,
      boolean sameLogSignature,
      String historicalRootCauseHypothesis,
      String historicalRootCauseHypothesisOrigin,
      String historicalRisk
   ) {
      public HistoricalMatch {
         Objects.requireNonNull(bugId, "bugId");
         matchedSymptomTags = copy(matchedSymptomTags);
         matchedModules = copy(matchedModules);
         historicalRootCauseHypothesisOrigin = historicalRootCauseHypothesisOrigin == null
            ? "hypothesis" : historicalRootCauseHypothesisOrigin;
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("bugId", bugId);
         value.put("title", title);
         value.put("similarity", similarity);
         value.put("matchedSymptomTags", matchedSymptomTags);
         value.put("matchedModules", matchedModules);
         value.put("sameLogSignature", sameLogSignature);
         value.put("historicalRootCauseHypothesis", historicalRootCauseHypothesis);
         value.put("historicalRootCauseHypothesisOrigin",
            historicalRootCauseHypothesisOrigin);
         value.put("historicalRisk", historicalRisk);
         return value;
      }

      public static HistoricalMatch fromMap(Map<String, Object> value) {
         return new HistoricalMatch(string(value.get("bugId")), string(value.get("title")),
            string(value.get("similarity")), strings(value.get("matchedSymptomTags")),
            strings(value.get("matchedModules")),
            Boolean.TRUE.equals(value.get("sameLogSignature")),
            string(value.get("historicalRootCauseHypothesis")),
            string(value.get("historicalRootCauseHypothesisOrigin")),
            string(value.get("historicalRisk")));
      }
   }

   /** The three fixed regression-scope buckets. */
   public record RegressionScope(List<String> mustTest, List<String> suggested,
                                 List<String> sampled) {
      public RegressionScope {
         mustTest = copy(mustTest);
         suggested = copy(suggested);
         sampled = copy(sampled);
      }

      public static RegressionScope empty() {
         return new RegressionScope(List.of(), List.of(), List.of());
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("mustTest", mustTest);
         value.put("suggested", suggested);
         value.put("sampled", sampled);
         return value;
      }

      public static RegressionScope fromMap(Map<String, Object> value) {
         return new RegressionScope(strings(value.get("mustTest")),
            strings(value.get("suggested")), strings(value.get("sampled")));
      }
   }

   /** An initially unchecked human review item. */
   public record HumanReviewItem(String item, boolean checked) {
      public HumanReviewItem {
         Objects.requireNonNull(item, "item");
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
