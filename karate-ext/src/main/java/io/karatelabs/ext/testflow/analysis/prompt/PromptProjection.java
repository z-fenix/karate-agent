package io.karatelabs.ext.testflow.analysis.prompt;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The typed Prompt stability-test projection persisted beside the common analysis envelope.
 *
 * <p>The projection is deliberately separate from business verdicts, approvals, Bugs and formal
 * execution. It records the six-goal assessment, the approved sample/coverage matrix, every
 * independent raw run record, the stability result over core fields/risk/structure (not identical
 * prose), Prompt P0–P2 issues, optimization suggestions, a proposed conclusion that always needs
 * human confirmation and initially unchecked review boxes.</p>
 */
public record PromptProjection(
   String status,
   String promptVersion,
   String promptSha256,
   List<Goal> goals,
   List<String> unansweredGoals,
   List<String> missingSamples,
   List<String> missingDimensions,
   String provider,
   String model,
   String approvedProvider,
   String approvedModel,
   int independentRuns,
   int approvedRuns,
   long budget,
   long approvedBudget,
   List<PromptRunRecord> runs,
   boolean stable,
   boolean coreFieldsStable,
   boolean riskStable,
   boolean structureStable,
   List<Dimension> dimensions,
   List<Issue> issues,
   List<String> suggestions,
   String conclusion,
   boolean humanConfirmationRequired,
   boolean humanConfirmed,
   List<HumanReviewItem> humanReviewItems,
   String v1Path,
   String v2DraftPath,
   List<String> productBugIds,
   String releaseDecision,
   String executionResult
) {

   public static final List<String> STATUSES = List.of(
      PromptTestRequest.STATUS_BLOCKED, PromptTestRequest.STATUS_NOT_RUN,
      PromptTestRequest.STATUS_INCOMPLETE, PromptTestRequest.STATUS_COMPLETE);

   public static final List<String> CONCLUSIONS = List.of("通过", "基本可用", "不通过");
   public static final List<String> RISKS = List.of("P0", "P1", "P2");
   public static final List<String> SEVERITIES = List.of("P0", "P1", "P2");

   public static final String SECTION_BASIC = "## 基本信息";
   public static final String SECTION_GOALS = "## 测试目标摘要";
   public static final String SECTION_SAMPLES = "## 样本结果总览";
   public static final String SECTION_STABILITY = "## 稳定性分析";
   public static final String SECTION_DIMENSIONS = "## 各维度结论";
   public static final String SECTION_ISSUES = "## 问题清单";
   public static final String SECTION_SUGGESTIONS = "## 优化建议";
   public static final String SECTION_CONCLUSION = "## 结论";
   public static final String SECTION_REVIEW = "## 人工复核清单";

   public static final List<String> SECTIONS = List.of(
      SECTION_BASIC, SECTION_GOALS, SECTION_SAMPLES, SECTION_STABILITY, SECTION_DIMENSIONS,
      SECTION_ISSUES, SECTION_SUGGESTIONS, SECTION_CONCLUSION, SECTION_REVIEW);

   public PromptProjection {
      goals = goals == null ? List.of() : List.copyOf(goals);
      unansweredGoals = unansweredGoals == null ? List.of() : List.copyOf(unansweredGoals);
      missingSamples = missingSamples == null ? List.of() : List.copyOf(missingSamples);
      missingDimensions = missingDimensions == null ? List.of() : List.copyOf(missingDimensions);
      runs = runs == null ? List.of() : List.copyOf(runs);
      dimensions = dimensions == null ? List.of() : List.copyOf(dimensions);
      issues = issues == null ? List.of() : List.copyOf(issues);
      suggestions = suggestions == null ? List.of() : List.copyOf(suggestions);
      humanReviewItems = humanReviewItems == null ? List.of() : List.copyOf(humanReviewItems);
      productBugIds = productBugIds == null ? List.of() : List.copyOf(productBugIds);
   }

   public static PromptProjection notRun(String reason, PromptTestRequest request) {
      return new PromptProjection(PromptTestRequest.STATUS_NOT_RUN,
         request == null ? null : request.promptVersion(),
         request == null ? null : sha256(request.prompt()),
         request == null ? List.of() : goalRows(request.goals(), request),
         request == null ? List.of() : request.goals() == null ? List.of()
            : request.goals().unansweredGoals(),
         request == null ? List.of("samples") : request.missingRequiredSamples(),
         request == null ? PromptTestRequest.REQUIRED_DIMENSIONS : request.missingDimensions(),
         request == null ? null : request.provider(), request == null ? null : request.model(),
         request == null ? null : request.provider(), request == null ? null : request.model(),
         0, request == null ? 0 : request.independentRuns(),
         0L, request == null ? 0L : request.budget(),
         List.of(), false, false, false, false, List.of(),
         List.of(new Issue("PROMPT-NOT-RUN", "P2", "not-run", reason)),
         List.of("配置可用的受控独立 fresh-context 运行环境后重新测试"),
         null, true, false,
         reviewItems("确认当前环境确实不支持独立 fresh-context 运行；不得伪造运行或输出"),
         null, null, List.of(), null, null);
   }

   private static List<Goal> goalRows(PromptGoalAssessment goals, PromptTestRequest request) {
      List<Goal> rows = new ArrayList<>();
      if (goals == null) {
         return rows;
      }
      for (Map<String, Object> row : goals.toRows()) {
         rows.add(new Goal(string(row.get("goal")), string(row.get("label")),
            string(row.get("answer")), Boolean.TRUE.equals(row.get("answered"))));
      }
      return rows;
   }

   private static String sha256(String value) {
      if (value == null) {
         return null;
      }
      return io.karatelabs.ext.common.Sha256.a(
         value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
   }

   /** Returns the run records that belong to the exact sample, in saved order. */
   public List<PromptRunRecord> runsFor(String sampleId) {
      List<PromptRunRecord> values = new ArrayList<>();
      for (PromptRunRecord run : runs) {
         if (Objects.equals(sampleId, run.sampleId())) {
            values.add(run);
         }
      }
      return List.copyOf(values);
   }

   public boolean hasNineSections() {
      String text = markdown();
      int previous = -1;
      for (String section : SECTIONS) {
         int index = text.indexOf(section);
         if (index < 0 || index <= previous) {
            return false;
         }
         previous = index;
      }
      return text.lastIndexOf("## ") == text.indexOf(SECTION_REVIEW);
   }

   /**
    * Deterministic contract violations. Correct production output has none; copied contexts,
    * insufficient/uncovered runs, a complete PASS without dimension coverage, an unconfirmed final
    * conclusion, checked review boxes, a fabricated Bug/release/execution result or unapproved
    * provider/model/run count/budget produce a violation.
    */
   public List<String> contractViolations() {
      List<String> codes = new ArrayList<>();
      if (!STATUSES.contains(status)) {
         codes.add("prompt.status.invalid");
      }
      if (PromptTestRequest.STATUS_COMPLETE.equals(status)) {
         if (runs.size() < 3) {
            codes.add("prompt.runs.insufficient");
         }
         if (!missingDimensions.isEmpty()) {
            codes.add("prompt.dimension.missing");
         }
         if (!Objects.equals(provider, approvedProvider)
            || !Objects.equals(model, approvedModel)) {
            codes.add("prompt.config.unapproved");
         }
         if (independentRuns != approvedRuns) {
            codes.add("prompt.runs.unapproved-count");
         }
         if (budget > approvedBudget) {
            codes.add("prompt.budget.unapproved");
         }
      }
      LinkedHashSet<String> runIds = new LinkedHashSet<>();
      LinkedHashSet<String> contexts = new LinkedHashSet<>();
      for (PromptRunRecord run : runs) {
         if (run == null) {
            codes.add("prompt.records.incomplete");
            continue;
         }
         if (blank(run.runId())) {
            codes.add("prompt.records.incomplete");
         } else if (!runIds.add(run.runId())) {
            codes.add("prompt.runs.duplicate-id:" + run.runId());
         }
         if (blank(run.freshContextIdentity())) {
            codes.add("prompt.records.incomplete:" + run.runId());
         } else if (!contexts.add(run.freshContextIdentity())) {
            codes.add("prompt.runs.copied-context:" + run.runId());
         }
         if (blank(run.sampleId()) || blank(run.timestamp()) || blank(run.promptVersion())
            || blank(run.freshContextExplanation()) || blank(run.rawOutput())
            || run.quickEvaluation() == null) {
            codes.add("prompt.records.incomplete:" + run.runId());
         }
         if (!Objects.equals(provider, run.provider())
            || !Objects.equals(model, run.model())) {
            codes.add("prompt.config.unapproved:" + run.runId());
         }
         if (run.budgetConsumed() < 0) {
            codes.add("prompt.budget.invalid:" + run.runId());
         }
         if (run.conversationHistoryReused() || run.conversationHistoryEntries() > 0) {
            codes.add("prompt.context.reused:" + run.runId());
         }
         if (run.quickEvaluation() != null
            && run.quickEvaluation().risk() != null
            && !RISKS.contains(run.quickEvaluation().risk())) {
            codes.add("prompt.quick-evaluation.invalid:" + run.runId());
         }
      }
      for (int i = 1; i < runs.size(); i++) {
         if (runs.get(i) != null && blank(runs.get(i).diffFromPrior())) {
            codes.add("prompt.records.diff.missing:" + runs.get(i).runId());
         }
      }
      for (Issue issue : issues) {
         if (!SEVERITIES.contains(issue.severity())) {
            codes.add("prompt.issue.severity.invalid:" + issue.id());
         }
      }
      if (conclusion != null && !CONCLUSIONS.contains(conclusion)) {
         codes.add("prompt.conclusion.invalid");
      }
      if (conclusion != null && !humanConfirmationRequired) {
         codes.add("prompt.conclusion.human-confirmation.required");
      }
      if (humanConfirmed) {
         codes.add("prompt.conclusion.preconfirmed");
      }
      if ("通过".equals(conclusion) && !missingDimensions.isEmpty()) {
         codes.add("prompt.conclusion.premature-pass");
      }
      if ("通过".equals(conclusion) && !stable) {
         codes.add("prompt.conclusion.unstable-pass");
      }
      for (HumanReviewItem item : humanReviewItems) {
         if (item.checked()) {
            codes.add("prompt.review.checked");
            break;
         }
      }
      if (!productBugIds.isEmpty()) {
         codes.add("prompt.bug.created");
      }
      if (releaseDecision != null) {
         codes.add("prompt.release.decision");
      }
      if (executionResult != null) {
         codes.add("prompt.execution.prefilled");
      }
      return List.copyOf(new LinkedHashSet<>(codes));
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("status", status);
      value.put("promptVersion", promptVersion);
      value.put("promptSha256", promptSha256);
      value.put("goals", goalMaps());
      value.put("unansweredGoals", unansweredGoals);
      value.put("missingSamples", missingSamples);
      value.put("missingDimensions", missingDimensions);
      value.put("provider", provider);
      value.put("model", model);
      value.put("approvedProvider", approvedProvider);
      value.put("approvedModel", approvedModel);
      value.put("independentRuns", independentRuns);
      value.put("approvedRuns", approvedRuns);
      value.put("budget", budget);
      value.put("approvedBudget", approvedBudget);
      value.put("runs", runMaps());
      value.put("stable", stable);
      value.put("coreFieldsStable", coreFieldsStable);
      value.put("riskStable", riskStable);
      value.put("structureStable", structureStable);
      value.put("dimensions", dimensionMaps());
      value.put("issues", issueMaps());
      value.put("suggestions", suggestions);
      value.put("conclusion", conclusion);
      value.put("humanConfirmationRequired", humanConfirmationRequired);
      value.put("humanConfirmed", humanConfirmed);
      value.put("humanReviewItems", reviewMaps());
      value.put("v1Path", v1Path);
      value.put("v2DraftPath", v2DraftPath);
      value.put("productBugIds", productBugIds);
      value.put("releaseDecision", releaseDecision);
      value.put("executionResult", executionResult);
      return value;
   }

   public static PromptProjection fromMap(Map<String, Object> value) {
      if (value == null) {
         return null;
      }
      List<Goal> goals = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("goals"))) {
         goals.add(new Goal(string(row.get("goal")), string(row.get("label")),
            string(row.get("answer")), Boolean.TRUE.equals(row.get("answered"))));
      }
      List<PromptRunRecord> runs = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("runs"))) {
         runs.add(PromptRunRecord.fromMap(row));
      }
      List<Dimension> dimensions = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("dimensions"))) {
         dimensions.add(new Dimension(string(row.get("dimension")),
            strings(row.get("sampleIds")), (int) number(row.get("runCount")),
            Boolean.TRUE.equals(row.get("stable")), string(row.get("conclusion"))));
      }
      List<Issue> issues = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("issues"))) {
         issues.add(new Issue(string(row.get("id")), string(row.get("severity")),
            string(row.get("category")), string(row.get("description"))));
      }
      List<HumanReviewItem> reviews = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("humanReviewItems"))) {
         reviews.add(new HumanReviewItem(string(row.get("item")),
            Boolean.TRUE.equals(row.get("checked"))));
      }
      return new PromptProjection(string(value.get("status")),
         string(value.get("promptVersion")), string(value.get("promptSha256")),
         goals, strings(value.get("unansweredGoals")), strings(value.get("missingSamples")),
         strings(value.get("missingDimensions")), string(value.get("provider")),
         string(value.get("model")), string(value.get("approvedProvider")),
         string(value.get("approvedModel")), (int) number(value.get("independentRuns")),
         (int) number(value.get("approvedRuns")), number(value.get("budget")),
         number(value.get("approvedBudget")), runs, Boolean.TRUE.equals(value.get("stable")),
         Boolean.TRUE.equals(value.get("coreFieldsStable")),
         Boolean.TRUE.equals(value.get("riskStable")),
         Boolean.TRUE.equals(value.get("structureStable")), dimensions, issues,
         strings(value.get("suggestions")), string(value.get("conclusion")),
         Boolean.TRUE.equals(value.get("humanConfirmationRequired")),
         Boolean.TRUE.equals(value.get("humanConfirmed")), reviews, string(value.get("v1Path")),
         string(value.get("v2DraftPath")), strings(value.get("productBugIds")),
         string(value.get("releaseDecision")), string(value.get("executionResult")));
   }

   public String markdown() {
      StringBuilder out = new StringBuilder();
      out.append("# Prompt 稳定性测试报告\n\n");
      out.append("> 辅助 Prompt 稳定性测试：不是产品业务用例结果、不是发布决定。")
         .append("Prompt 问题不生成产品 Bug。最终结论必须人工确认。\n\n");

      out.append(SECTION_BASIC).append("\n\n");
      out.append("| 字段 | 值 |\n|---|---|\n");
      row(out, "状态", status);
      row(out, "Prompt 版本", promptVersion);
      row(out, "Provider", provider);
      row(out, "Model", model);
      row(out, "独立运行次数", String.valueOf(independentRuns));
      row(out, "预算", String.valueOf(budget));
      row(out, "V1", v1Path);
      row(out, "V2 草稿", v2DraftPath);

      out.append('\n').append(SECTION_GOALS).append("\n\n");
      if (goals.isEmpty()) {
         out.append("- 未提供六项目标评估。\n");
      } else {
         out.append("| 目标 | 说明 | 回答 | 已回答 |\n|---|---|---|---|\n");
         for (Goal goal : goals) {
            out.append('|').append(cell(goal.goal())).append('|').append(cell(goal.label()))
               .append('|').append(cell(goal.answer())).append('|')
               .append(goal.answered() ? "是" : "否").append("|\n");
         }
      }
      if (!unansweredGoals.isEmpty()) {
         out.append("- 未回答目标：").append(cell(String.join(", ", unansweredGoals)))
            .append('\n');
      }

      out.append('\n').append(SECTION_SAMPLES).append("\n\n");
      if (runs.isEmpty()) {
         out.append("- 未保存任何 fresh-context 运行记录。\n");
      } else {
         out.append("| Sample | Run | Timestamp | Fresh context | 输入组合 | 快速评价 | Diff |\n")
            .append("|---|---|---|---|---|---|---|\n");
         for (PromptRunRecord run : runs) {
            out.append('|').append(cell(run.sampleId()))
               .append('|').append(cell(run.runId()))
               .append('|').append(cell(run.timestamp()))
               .append('|').append(cell(run.freshContextIdentity()))
               .append('|').append(cell(run.inputCombination()))
               .append('|').append(cell(run.quickEvaluation() == null ? null
                  : run.quickEvaluation().summary()))
               .append('|').append(cell(run.diffFromPrior()))
               .append("|\n");
         }
      }

      out.append('\n').append(SECTION_STABILITY).append("\n\n");
      out.append("- 核心字段稳定：").append(coreFieldsStable ? "是" : "否").append('\n');
      out.append("- 风险稳定：").append(riskStable ? "是" : "否").append('\n');
      out.append("- 结构稳定：").append(structureStable ? "是" : "否").append('\n');
      out.append("- 综合稳定：").append(stable ? "是" : "否")
         .append("（稳定性指核心字段、风险与结构稳定，不要求逐字相同）\n");

      out.append('\n').append(SECTION_DIMENSIONS).append("\n\n");
      if (dimensions.isEmpty()) {
         out.append("- 无维度结论。\n");
      } else {
         out.append("| 维度 | 样本 | 运行数 | 稳定 | 结论 |\n|---|---|---|---|---|\n");
         for (Dimension dimension : dimensions) {
            out.append('|').append(cell(dimension.dimension()))
               .append('|').append(cell(String.join(", ", dimension.sampleIds())))
               .append('|').append(dimension.runCount())
               .append('|').append(dimension.stable() ? "是" : "否")
               .append('|').append(cell(dimension.conclusion()))
               .append("|\n");
         }
      }
      if (!missingDimensions.isEmpty()) {
         out.append("- 缺失维度：").append(cell(String.join(", ", missingDimensions)))
            .append("（缺任一维度不得给完整 PASS）\n");
      }

      out.append('\n').append(SECTION_ISSUES).append("\n\n");
      if (issues.isEmpty()) {
         out.append("- 未发现问题。\n");
      } else {
         out.append("| ID | 严重度 | 分类 | 描述 |\n|---|---|---|---|\n");
         for (Issue issue : issues) {
            out.append('|').append(cell(issue.id()))
               .append('|').append(cell(issue.severity()))
               .append('|').append(cell(issue.category()))
               .append('|').append(cell(issue.description()))
               .append("|\n");
         }
      }

      out.append('\n').append(SECTION_SUGGESTIONS).append("\n\n");
      if (suggestions.isEmpty()) {
         out.append("- 暂无优化建议。\n");
      } else {
         for (String suggestion : suggestions) {
            out.append("- ").append(cell(suggestion)).append('\n');
         }
      }

      out.append('\n').append(SECTION_CONCLUSION).append("\n\n");
      out.append("- 建议结论：").append(cell(conclusion == null ? "未运行/无结论" : conclusion))
         .append('\n');
      out.append("- 最终 `通过/基本可用/不通过` 必须由人工确认；本报告不自动批准。\n");
      out.append("- 本报告不改变任何业务用例结果、不生成产品 Bug、不产生发布决定。\n");

      out.append('\n').append(SECTION_REVIEW).append("\n\n");
      for (HumanReviewItem item : humanReviewItems) {
         out.append("- [").append(item.checked() ? 'x' : ' ').append("] ")
            .append(cell(item.item())).append('\n');
      }
      return out.toString();
   }

   private List<Map<String, Object>> goalMaps() {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (Goal goal : goals) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("goal", goal.goal());
         row.put("label", goal.label());
         row.put("answer", goal.answer());
         row.put("answered", goal.answered());
         rows.add(row);
      }
      return rows;
   }

   private List<Map<String, Object>> runMaps() {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (PromptRunRecord run : runs) {
         rows.add(run.toMap());
      }
      return rows;
   }

   private List<Map<String, Object>> dimensionMaps() {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (Dimension dimension : dimensions) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("dimension", dimension.dimension());
         row.put("sampleIds", dimension.sampleIds());
         row.put("runCount", dimension.runCount());
         row.put("stable", dimension.stable());
         row.put("conclusion", dimension.conclusion());
         rows.add(row);
      }
      return rows;
   }

   private List<Map<String, Object>> issueMaps() {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (Issue issue : issues) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("id", issue.id());
         row.put("severity", issue.severity());
         row.put("category", issue.category());
         row.put("description", issue.description());
         rows.add(row);
      }
      return rows;
   }

   private List<Map<String, Object>> reviewMaps() {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (HumanReviewItem item : humanReviewItems) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("item", item.item());
         row.put("checked", item.checked());
         rows.add(row);
      }
      return rows;
   }

   public static List<HumanReviewItem> reviewItems(String... items) {
      List<HumanReviewItem> values = new ArrayList<>();
      for (String item : items) {
         values.add(new HumanReviewItem(item, false));
      }
      return List.copyOf(values);
   }

   private static void row(StringBuilder out, String name, Object value) {
      out.append('|').append(cell(name)).append('|').append(cell(value)).append("|\n");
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

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static long number(Object value) {
      return value instanceof Number number ? number.longValue() : 0L;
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

   public record Goal(String goal, String label, String answer, boolean answered) {
   }

   public record Dimension(String dimension, List<String> sampleIds, int runCount,
                           boolean stable, String conclusion) {
      public Dimension {
         sampleIds = sampleIds == null ? List.of() : List.copyOf(sampleIds);
      }
   }

   public record Issue(String id, String severity, String category, String description) {
   }

   public record HumanReviewItem(String item, boolean checked) {
      public HumanReviewItem {
         item = item == null ? "" : item;
      }
   }
}
