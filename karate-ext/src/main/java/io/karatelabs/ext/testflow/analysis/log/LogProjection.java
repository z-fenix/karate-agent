package io.karatelabs.ext.testflow.analysis.log;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The typed log projection persisted beside the common analysis envelope.
 *
 * <p>The projection is computed from deterministic signals before any wording. A gated report
 * ({@code missing-evidence-checklist}) keeps only missing-information and collection suggestions.
 * A complete report uses the eleven fixed sections; raw values are preserved, a missing trace id
 * can never name a certain failure service, historical patterns stay hypotheses and ELK/APM/
 * gateway/SQL queries stay suggestions that are never executed.</p>
 */
public record LogProjection(
   String reportKind,
   boolean completeSections,
   int effectiveCategoryCount,
   List<String> signalCategories,
   String level,
   List<String> levels,
   List<String> services,
   List<String> exceptionTerms,
   String exceptionType,
   String traceId,
   List<String> rawTraceIds,
   List<String> paths,
   List<String> timestamps,
   String rootCauseService,
   List<SuspectModule> suspectedModules,
   List<CallChainNode> callChain,
   List<String> collectionSuggestions,
   List<String> missingInformation,
   List<String> suggestedLogChecks,
   List<String> suggestedInterfaceChecks,
   List<String> suggestedSqlChecks,
   List<String> verificationSteps,
   List<HistoricalHypothesis> historicalPatterns,
   String riskLevel,
   String riskReason,
   List<HumanReviewItem> humanReviewItems,
   String releaseDecision,
   String executionResult
) {

   public static final String SCHEMA = "karate-test-flow-log-analysis/v1";

   public static final String REPORT_KIND_FULL = "log-analysis-report";
   public static final String REPORT_KIND_MISSING = "missing-evidence-checklist";

   public static final String SECTION_SUMMARY = "## 异常摘要";
   public static final String SECTION_EXCEPTION_TYPE = "## 异常类型";
   public static final String SECTION_CALL_CHAIN = "## 调用链";
   public static final String SECTION_SUSPECTED_MODULES = "## 疑似模块";
   public static final String SECTION_LOGS = "## 建议查看日志";
   public static final String SECTION_INTERFACES = "## 建议检查接口/SQL";
   public static final String SECTION_VERIFICATION = "## 验证步骤";
   public static final String SECTION_HISTORY = "## 历史规律";
   public static final String SECTION_RISK = "## 风险等级";
   public static final String SECTION_MISSING = "## 缺失信息";
   public static final String SECTION_REVIEW = "## 人工复核点";

   public static final List<String> SECTIONS = List.of(
      SECTION_SUMMARY, SECTION_EXCEPTION_TYPE, SECTION_CALL_CHAIN, SECTION_SUSPECTED_MODULES,
      SECTION_LOGS, SECTION_INTERFACES, SECTION_VERIFICATION, SECTION_HISTORY, SECTION_RISK,
      SECTION_MISSING, SECTION_REVIEW);

   public static final List<String> RISKS = List.of("P0", "P1", "P2", "P3");

   public LogProjection {
      Objects.requireNonNull(reportKind, "reportKind");
      if (!REPORT_KIND_FULL.equals(reportKind) && !REPORT_KIND_MISSING.equals(reportKind)) {
         throw new IllegalArgumentException("unknown log report kind: " + reportKind);
      }
      signalCategories = signalCategories == null ? List.of() : List.copyOf(signalCategories);
      levels = levels == null ? List.of() : List.copyOf(levels);
      services = services == null ? List.of() : List.copyOf(services);
      exceptionTerms = exceptionTerms == null ? List.of() : List.copyOf(exceptionTerms);
      exceptionType = exceptionType == null || exceptionType.isBlank()
         ? "待确认" : exceptionType;
      rawTraceIds = rawTraceIds == null ? List.of() : List.copyOf(rawTraceIds);
      paths = paths == null ? List.of() : List.copyOf(paths);
      timestamps = timestamps == null ? List.of() : List.copyOf(timestamps);
      suspectedModules = suspectedModules == null ? List.of() : List.copyOf(suspectedModules);
      callChain = callChain == null ? List.of() : List.copyOf(callChain);
      collectionSuggestions = collectionSuggestions == null
         ? List.of() : List.copyOf(collectionSuggestions);
      missingInformation = missingInformation == null
         ? List.of() : List.copyOf(missingInformation);
      suggestedLogChecks = suggestedLogChecks == null
         ? List.of() : List.copyOf(suggestedLogChecks);
      suggestedInterfaceChecks = suggestedInterfaceChecks == null
         ? List.of() : List.copyOf(suggestedInterfaceChecks);
      suggestedSqlChecks = suggestedSqlChecks == null
         ? List.of() : List.copyOf(suggestedSqlChecks);
      verificationSteps = verificationSteps == null
         ? List.of() : List.copyOf(verificationSteps);
      historicalPatterns = historicalPatterns == null
         ? List.of() : List.copyOf(historicalPatterns);
      humanReviewItems = humanReviewItems == null
         ? List.of() : List.copyOf(humanReviewItems);
   }

   public boolean hasTrace() {
      return traceId != null && !traceId.isBlank();
   }

   /** Only nodes marked as failure that are explicitly log-backed. */
   public List<CallChainNode> failureNodes() {
      List<CallChainNode> nodes = new ArrayList<>();
      for (CallChainNode node : callChain) {
         if (node.failureNode() && node.logBacked()) {
            nodes.add(node);
         }
      }
      return List.copyOf(nodes);
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("reportKind", reportKind);
      value.put("completeSections", completeSections);
      value.put("effectiveCategoryCount", effectiveCategoryCount);
      value.put("signalCategories", signalCategories);
      value.put("level", level);
      value.put("levels", levels);
      value.put("services", services);
      value.put("exceptionTerms", exceptionTerms);
      value.put("exceptionType", exceptionType);
      value.put("traceId", traceId);
      value.put("rawTraceIds", rawTraceIds);
      value.put("paths", paths);
      value.put("timestamps", timestamps);
      value.put("rootCauseService", rootCauseService);
      value.put("suspectedModules", moduleMaps());
      value.put("callChain", nodeMaps());
      value.put("collectionSuggestions", collectionSuggestions);
      value.put("missingInformation", missingInformation);
      value.put("suggestedLogChecks", suggestedLogChecks);
      value.put("suggestedInterfaceChecks", suggestedInterfaceChecks);
      value.put("suggestedSqlChecks", suggestedSqlChecks);
      value.put("verificationSteps", verificationSteps);
      value.put("historicalPatterns", hypothesisMaps());
      value.put("riskLevel", riskLevel);
      value.put("riskReason", riskReason);
      value.put("humanReviewItems", reviewMaps());
      value.put("releaseDecision", releaseDecision);
      value.put("executionResult", executionResult);
      return value;
   }

   public static LogProjection fromMap(Map<String, Object> value) {
      if (value == null) {
         return null;
      }
      List<SuspectModule> modules = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("suspectedModules"))) {
         modules.add(SuspectModule.fromMap(row));
      }
      List<CallChainNode> nodes = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("callChain"))) {
         nodes.add(CallChainNode.fromMap(row));
      }
      List<HistoricalHypothesis> hypotheses = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("historicalPatterns"))) {
         hypotheses.add(HistoricalHypothesis.fromMap(row));
      }
      List<HumanReviewItem> reviews = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("humanReviewItems"))) {
         reviews.add(HumanReviewItem.fromMap(row));
      }
      return new LogProjection(
         string(value.get("reportKind")),
         Boolean.TRUE.equals(value.get("completeSections")),
         number(value.get("effectiveCategoryCount")),
         strings(value.get("signalCategories")),
         string(value.get("level")), strings(value.get("levels")),
         strings(value.get("services")), strings(value.get("exceptionTerms")),
         string(value.get("exceptionType")), string(value.get("traceId")),
         strings(value.get("rawTraceIds")), strings(value.get("paths")),
         strings(value.get("timestamps")), string(value.get("rootCauseService")),
         modules, nodes, strings(value.get("collectionSuggestions")),
         strings(value.get("missingInformation")), strings(value.get("suggestedLogChecks")),
         strings(value.get("suggestedInterfaceChecks")), strings(value.get("suggestedSqlChecks")),
         strings(value.get("verificationSteps")), hypotheses,
         string(value.get("riskLevel")), string(value.get("riskReason")), reviews,
         string(value.get("releaseDecision")), string(value.get("executionResult")));
   }

   /**
    * Deterministic contract violations, used by the behaviour baseline. Correct production
    * output has no violations; a report that bypasses the signal gate, asserts a certain service
    * without a trace id, marks a non-log-backed failure node, executes SQL advice, pre-fills an
    * execution result, decides a release or checks a review box does.
    */
   public List<String> contractViolations() {
      List<String> codes = new ArrayList<>();
      if (completeSections && effectiveCategoryCount < LogSignals.REQUIRED_CATEGORIES) {
         codes.add("log.gate.premature-full-report");
      }
      if (completeSections && !REPORT_KIND_FULL.equals(reportKind)) {
         codes.add("log.reportKind.full-mismatch");
      }
      if (!completeSections && REPORT_KIND_FULL.equals(reportKind)) {
         codes.add("log.reportKind.gated-mismatch");
      }
      if (!hasTrace() && !missingInformation.contains("trace ID")) {
         codes.add("log.trace.missing-not-disclosed");
      }
      if (!hasTrace() && rootCauseService != null
         && !"待确认".equals(rootCauseService)) {
         codes.add("log.trace.certain-service");
      }
      if (completeSections && (rootCauseService == null || rootCauseService.isBlank())) {
         codes.add("log.rootCause.missing");
      }
      if (exceptionType == null || exceptionType.isBlank()) {
         codes.add("log.exceptionType.missing");
      }
      for (CallChainNode node : callChain) {
         if (node.failureNode() && !node.logBacked()) {
            codes.add("log.failureNode.not-log-backed");
         }
      }
      if (releaseDecision != null) {
         codes.add("log.release.decision");
      }
      if (executionResult != null) {
         codes.add("log.execution.prefilled");
      }
      for (HumanReviewItem item : humanReviewItems) {
         if (item.checked()) {
            codes.add("log.review.checked");
            break;
         }
      }
      for (String sql : suggestedSqlChecks) {
         String upper = sql == null ? "" : sql.toUpperCase(java.util.Locale.ROOT);
         if (upper.contains("DELETE") || upper.contains("UPDATE")
            || upper.contains("INSERT") || upper.contains("DROP")
            || upper.contains("ALTER") || upper.contains("TRUNCATE")
            || upper.contains("EXEC")) {
            codes.add("log.sql.non-readonly");
            break;
         }
      }
      for (HistoricalHypothesis hypothesis : historicalPatterns) {
         if (hypothesis.pattern() == null || hypothesis.pattern().isBlank()
            || hypothesis.hypothesis() == null || hypothesis.hypothesis().isBlank()) {
            codes.add("log.history.hypothesis.missing");
            break;
         }
      }
      if (completeSections && (riskLevel == null || !RISKS.contains(riskLevel))) {
         codes.add("log.risk.invalid");
      }
      return codes;
   }

   /** The typed Markdown. A gated report contains only the checklist and collection advice. */
   public String markdown() {
      if (!completeSections || REPORT_KIND_MISSING.equals(reportKind)) {
         return missingMarkdown();
      }
      StringBuilder out = new StringBuilder();
      out.append("# 日志排查报告\n\n");
      out.append(SECTION_SUMMARY).append("\n\n");
      out.append("- 日志级别：").append(cell(level == null ? "待确认" : level))
         .append("（原始值：").append(cell(joinOrNone(levels))).append("）\n");
      out.append("- 主要服务：").append(cell(services.isEmpty() ? "待确认"
         : String.join(", ", services))).append('\n');
      out.append("- trace ID：").append(cell(hasTrace() ? traceId : "缺失")).append('\n');
      out.append("- 异常关键词：").append(cell(joinOrNone(exceptionTerms))).append('\n');
      out.append("- 原始时间：").append(cell(joinOrNone(timestamps))).append('\n');
      out.append("- 原始路径：").append(cell(joinOrNone(paths))).append('\n');

      out.append('\n').append(SECTION_EXCEPTION_TYPE).append("\n\n");
      out.append(cell(exceptionType)).append("\n\n");

      out.append(SECTION_CALL_CHAIN).append("\n\n");
      if (callChain.isEmpty()) {
         out.append("- 日志不足以拼接调用链，需补充上下游服务日志\n");
      } else {
         for (CallChainNode node : callChain) {
            out.append("- ").append(cell(node.service()))
               .append("（").append(cell(node.role())).append("）");
            if (node.failureNode()) {
               out.append(" — 异常节点（日志支持）");
            }
            out.append('\n');
         }
      }
      out.append('\n').append(SECTION_SUSPECTED_MODULES).append("\n\n");
      if (suspectedModules.isEmpty()) {
         out.append("- 待确认\n");
      } else {
         for (SuspectModule module : suspectedModules) {
            out.append("- ").append(cell(module.module()));
            if (module.owner() != null && !module.owner().isBlank()) {
               out.append("（负责人：").append(cell(module.owner())).append("）");
            }
            if (!module.logBacked()) {
               out.append("（业务场景，非日志节点）");
            }
            out.append('\n');
         }
      }

      out.append('\n').append(SECTION_LOGS).append("\n\n");
      appendBullets(out, suggestedLogChecks, "- 建议补充 trace ID 后检索日志\n");

      out.append('\n').append(SECTION_INTERFACES).append("\n\n");
      appendBullets(out, suggestedInterfaceChecks, "- 建议检查失败接口与相关只读查询\n");
      appendBullets(out, suggestedSqlChecks, "");

      out.append('\n').append(SECTION_VERIFICATION).append("\n\n");
      if (verificationSteps.isEmpty()) {
         out.append("1. 补充证据后重新分析\n");
      } else {
         int index = 1;
         for (String step : verificationSteps) {
            out.append(index++).append(". ").append(cell(step)).append('\n');
         }
      }

      out.append('\n').append(SECTION_HISTORY).append("\n\n");
      if (historicalPatterns.isEmpty()) {
         out.append("- 无历史匹配，建议将本案入库\n");
      } else {
         for (HistoricalHypothesis hypothesis : historicalPatterns) {
            out.append("- 假设：").append(cell(hypothesis.hypothesis()))
               .append("（匹配特征：").append(cell(hypothesis.pattern())).append("）\n");
         }
      }

      out.append('\n').append(SECTION_RISK).append("\n\n");
      out.append("- 等级：").append(cell(riskLevel == null ? "待确认" : riskLevel))
         .append('\n');
      out.append("- 理由：").append(cell(riskReason == null ? "证据不足" : riskReason))
         .append('\n');
      out.append("- 该等级是复核/测试优先级，不是发布决定。\n");

      out.append('\n').append(SECTION_MISSING).append("\n\n");
      appendBullets(out, missingInformation, "- 当前无明显缺失\n");

      out.append('\n').append(SECTION_REVIEW).append("\n\n");
      if (humanReviewItems.isEmpty()) {
         out.append("- [ ] 人工复核清单待生成\n");
      } else {
         for (HumanReviewItem item : humanReviewItems) {
            out.append("- [").append(item.checked() ? 'x' : ' ').append("] ")
               .append(cell(item.item())).append('\n');
         }
      }
      out.append("\n本分析不产生发布决定，也不产生 business verdict；执行结果只能由 formal ")
         .append("结果连接填充，不能预先写通过。\n");
      return out.toString();
   }

   private String missingMarkdown() {
      StringBuilder out = new StringBuilder();
      out.append("# 日志排查 — 证据不足\n\n");
      out.append("> 当前证据不足，无法判断根因（missing-evidence-checklist）。")
         .append("禁止输出根因或完整报告。\n\n");
      out.append("## 需要补充的信息\n\n");
      if (missingInformation.isEmpty()) {
         out.append("- [ ] trace ID\n");
      } else {
         for (String item : missingInformation) {
            out.append("- [ ] ").append(cell(item)).append('\n');
         }
      }
      out.append("\n## 补充采集建议\n\n");
      if (collectionSuggestions.isEmpty()) {
         out.append("- 补充 trace ID 后重新分析\n");
      } else {
         for (String suggestion : collectionSuggestions) {
            out.append("- ").append(cell(suggestion)).append('\n');
         }
      }
      return out.toString();
   }

   private static void appendBullets(StringBuilder out, List<String> values,
                                     String fallback) {
      if (values.isEmpty()) {
         if (!fallback.isEmpty()) {
            out.append(fallback);
         }
         return;
      }
      for (String value : values) {
         out.append("- ").append(cell(value)).append('\n');
      }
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

   private static String joinOrNone(List<String> values) {
      return values == null || values.isEmpty() ? "无" : String.join(", ", values);
   }

   private List<Map<String, Object>> moduleMaps() {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (SuspectModule module : suspectedModules) {
         rows.add(module.toMap());
      }
      return rows;
   }

   private List<Map<String, Object>> nodeMaps() {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (CallChainNode node : callChain) {
         rows.add(node.toMap());
      }
      return rows;
   }

   private List<Map<String, Object>> hypothesisMaps() {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (HistoricalHypothesis hypothesis : historicalPatterns) {
         rows.add(hypothesis.toMap());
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

   /** A suspected business/service module with an optional explicit owner. */
   public record SuspectModule(String module, String service, String owner, boolean logBacked) {
      public SuspectModule {
         Objects.requireNonNull(module, "module");
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("module", module);
         value.put("service", service);
         value.put("owner", owner);
         value.put("logBacked", logBacked);
         return value;
      }

      public static SuspectModule fromMap(Map<String, Object> value) {
         return new SuspectModule(string(value.get("module")), string(value.get("service")),
            string(value.get("owner")), Boolean.TRUE.equals(value.get("logBacked")));
      }
   }

   /** One call-chain node. Only log-backed nodes may be marked failure nodes. */
   public record CallChainNode(String service, String role, boolean logBacked,
                               boolean failureNode, String evidence) {
      public CallChainNode {
         Objects.requireNonNull(service, "service");
         Objects.requireNonNull(role, "role");
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("service", service);
         value.put("role", role);
         value.put("logBacked", logBacked);
         value.put("failureNode", failureNode);
         value.put("evidence", evidence);
         return value;
      }

      public static CallChainNode fromMap(Map<String, Object> value) {
         return new CallChainNode(string(value.get("service")), string(value.get("role")),
            Boolean.TRUE.equals(value.get("logBacked")),
            Boolean.TRUE.equals(value.get("failureNode")), string(value.get("evidence")));
      }
   }

   /** A historical log pattern: always a hypothesis, never a current root cause. */
   public record HistoricalHypothesis(String pattern, String hypothesis,
                                      List<String> suggestedChecks) {
      public HistoricalHypothesis {
         Objects.requireNonNull(pattern, "pattern");
         Objects.requireNonNull(hypothesis, "hypothesis");
         suggestedChecks = suggestedChecks == null ? List.of() : List.copyOf(suggestedChecks);
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("pattern", pattern);
         value.put("hypothesis", hypothesis);
         value.put("suggestedChecks", suggestedChecks);
         return value;
      }

      public static HistoricalHypothesis fromMap(Map<String, Object> value) {
         return new HistoricalHypothesis(string(value.get("pattern")),
            string(value.get("hypothesis")), strings(value.get("suggestedChecks")));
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

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static int number(Object value) {
      return value instanceof Number number ? number.intValue() : 0;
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
}
