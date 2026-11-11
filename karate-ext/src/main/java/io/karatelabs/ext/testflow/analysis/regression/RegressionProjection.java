package io.karatelabs.ext.testflow.analysis.regression;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * The typed regression projection persisted beside the common analysis envelope.
 *
 * <p>The Markdown form keeps the reference package's fixed sections and exact seven columns.
 * Historical hits remain references/hypotheses, never current-defect facts. The projection is
 * deliberately constructible for test/baseline comparison; {@link #contractViolations()} reports
 * deterministic violations rather than silently accepting a pre-filled execution result or a
 * release decision.</p>
 */
public record RegressionProjection(
   String changeSummary,
   String changeType,
   List<String> directModules,
   List<String> impactedModules,
   String changeDigest,
   List<ModuleRelation> moduleRelations,
   HistoricalSearchResult historySearch,
   List<Row> rows,
   List<String> clarificationItems,
   List<HumanReviewItem> humanReviewItems,
   String releaseDecision,
   String executionResult
) {

   public static final String SCHEMA = "karate-test-flow-regression-scope/v1";

   public static final String SECTION_CHANGE_SUMMARY = "## 改动摘要";
   public static final String SECTION_REGRESSION_LIST = "## 回归测试清单";
   public static final String SECTION_HUMAN_REVIEW = "## 人工复核清单";
   public static final List<String> COLUMNS = List.of(
      "回归模块", "回归场景", "触发原因", "关联历史Bug", "风险", "优先级", "测试建议");
   public static final String TABLE_HEADER =
      "| 回归模块 | 回归场景 | 触发原因 | 关联历史Bug | 风险 | 优先级 | 测试建议 |";

   public RegressionProjection {
      directModules = directModules == null ? List.of() : List.copyOf(directModules);
      impactedModules = impactedModules == null ? List.of() : List.copyOf(impactedModules);
      moduleRelations = moduleRelations == null ? List.of() : List.copyOf(moduleRelations);
      historySearch = historySearch == null
         ? HistoricalSearchResult.notPerformed() : historySearch;
      rows = rows == null ? List.of() : List.copyOf(rows);
      clarificationItems = clarificationItems == null
         ? List.of() : List.copyOf(clarificationItems);
      humanReviewItems = humanReviewItems == null
         ? List.of() : List.copyOf(humanReviewItems);
   }

   /** Stable digest over the deterministic scope content; used to detect changed scope. */
   public String scopeDigest() {
      Map<String, Object> content = new LinkedHashMap<>();
      content.put("changeDigest", changeDigest);
      content.put("directModules", directModules);
      content.put("impactedModules", impactedModules);
      content.put("moduleRelations", mapList(moduleRelations));
      content.put("rows", rowMaps());
      return Sha256.a(Json.of(content).toString());
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("changeSummary", changeSummary);
      value.put("changeType", changeType);
      value.put("directModules", directModules);
      value.put("impactedModules", impactedModules);
      value.put("changeDigest", changeDigest);
      List<Map<String, Object>> relations = mapList(moduleRelations);
      value.put("moduleRelations", relations);
      value.put("historySearch", historySearch.toMap());
      value.put("rows", rowMaps());
      value.put("clarificationItems", clarificationItems);
      List<Map<String, Object>> reviews = new ArrayList<>();
      for (HumanReviewItem item : humanReviewItems) {
         reviews.add(item.toMap());
      }
      value.put("humanReviewItems", reviews);
      value.put("releaseDecision", releaseDecision);
      value.put("executionResult", executionResult);
      return value;
   }

   public static RegressionProjection fromMap(Map<String, Object> value) {
      if (value == null) {
         return null;
      }
      List<ModuleRelation> relations = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("moduleRelations"))) {
         relations.add(ModuleRelation.fromMap(row));
      }
      List<Row> rows = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("rows"))) {
         rows.add(Row.fromMap(row));
      }
      List<HumanReviewItem> reviews = new ArrayList<>();
      for (Map<String, Object> row : maps(value.get("humanReviewItems"))) {
         reviews.add(HumanReviewItem.fromMap(row));
      }
      Map<String, Object> search = map(value.get("historySearch"));
      return new RegressionProjection(string(value.get("changeSummary")),
         string(value.get("changeType")), strings(value.get("directModules")),
         strings(value.get("impactedModules")), string(value.get("changeDigest")),
         relations, HistoricalSearchResult.fromMap(search), rows,
         strings(value.get("clarificationItems")), reviews,
         string(value.get("releaseDecision")), string(value.get("executionResult")));
   }

   /**
    * Deterministic contract violations, used by the behaviour baseline. Correct production output
    * has no violations; a naive report that guesses modules, flattens risk, pre-fills execution or
    * claims a release decision does.
    */
   public List<String> contractViolations() {
      List<String> codes = new ArrayList<>();
      if (!historySearch.performed()) {
         codes.add("regression.history.not-performed");
      }
      if (rows.isEmpty() && clarificationItems.isEmpty()) {
         codes.add("regression.evidence.missing");
      }
      if (rows.size() > 1) {
         boolean sameRisk = true;
         boolean samePriority = true;
         for (Row row : rows) {
            sameRisk &= Objects.equals(rows.get(0).risk(), row.risk());
            samePriority &= Objects.equals(rows.get(0).priority(), row.priority());
         }
         if (sameRisk && samePriority) {
            codes.add("regression.risk.flattened");
         }
      }
      for (Row row : rows) {
         if (!RegressionScenario.RISKS.contains(row.risk())) {
            codes.add("regression.risk.invalid:" + row.scenario());
         }
         if (!row.priority().equals(safePriority(row.risk()))) {
            codes.add("regression.priority.mismatch:" + row.scenario());
         }
         if (row.evidenceRefs().isEmpty()) {
            codes.add("regression.evidence.unlinked:" + row.scenario());
         }
         if (!HistoricalSearchResult.NO_MATCH.equals(row.relatedHistoricalBug())
            && (historySearch.matches() == null || historySearch.matches().isEmpty())) {
            codes.add("regression.history.fabricated:" + row.scenario());
         }
      }
      if (releaseDecision != null) {
         codes.add("regression.release.decision");
      }
      if (executionResult != null) {
         codes.add("regression.execution.prefilled");
      }
      for (HumanReviewItem item : humanReviewItems) {
         if (item.checked()) {
            codes.add("regression.review.checked");
            break;
         }
      }
      return codes;
   }

   /** The fixed Markdown sections: change summary, seven-column list, unchecked review list. */
   public String markdown() {
      StringBuilder out = new StringBuilder();
      out.append(SECTION_CHANGE_SUMMARY).append("\n\n");
      out.append("- 改动摘要：").append(cell(textOrNone(changeSummary))).append('\n');
      out.append("- Change type：").append(cell(textOrNone(changeType))).append('\n');
      out.append("- 直接改动模块：").append(cell(joinOrNone(directModules))).append('\n');
      out.append("- 影响模块：").append(cell(joinOrNone(impactedModules))).append('\n');
      out.append("- 历史Bug搜索：已执行；搜索词：")
         .append(cell(joinOrNone(historySearch.queryTerms())))
         .append("；结果：");
      if (historySearch.matches().isEmpty()) {
         out.append(HistoricalSearchResult.NO_MATCH);
      } else {
         List<String> ids = new ArrayList<>();
         for (HistoricalSearchResult.Match match : historySearch.matches()) {
            ids.add(match.bugId());
         }
         out.append(cell(String.join(", ", ids)));
      }
      out.append('\n');
      if (!clarificationItems.isEmpty()) {
         out.append("- 澄清项：").append(cell(String.join("；", clarificationItems)))
            .append('\n');
      }
      out.append('\n').append(SECTION_REGRESSION_LIST).append("\n\n");
      out.append(TABLE_HEADER).append('\n');
      out.append("|---|---|---|---|---|---|---|\n");
      for (Row row : rows) {
         out.append('|').append(cell(row.module()))
            .append('|').append(cell(row.scenario()))
            .append('|').append(cell(row.triggerReason()))
            .append('|').append(cell(row.relatedHistoricalBug()))
            .append('|').append(cell(row.risk()))
            .append('|').append(cell(row.priority()))
            .append('|').append(cell(row.testSuggestion()))
            .append("|\n");
      }
      out.append('\n').append(SECTION_HUMAN_REVIEW).append("\n\n");
      if (humanReviewItems.isEmpty()) {
         out.append("- [ ] 人工复核清单待生成\n");
      } else {
         for (HumanReviewItem item : humanReviewItems) {
            out.append("- [").append(item.checked() ? 'x' : ' ').append("] ")
               .append(cell(item.item())).append('\n');
         }
      }
      out.append("\n- 本分析不产生发布决定，也不产生业务测试判定；P0 仅表示必须测试/升级复核，")
         .append("执行结果只能由 formal 结果连接填充，不能预先写通过。\n");
      return out.toString();
   }

   private static String safePriority(String risk) {
      try {
         return RegressionRiskPolicy.priority(risk);
      } catch (RuntimeException e) {
         return "";
      }
   }

   private static String textOrNone(String value) {
      return value == null || value.isBlank() ? "无" : value;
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

   private List<Map<String, Object>> rowMaps() {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (Row row : this.rows) {
         rows.add(row.toMap());
      }
      return rows;
   }

   private static List<Map<String, Object>> mapList(List<ModuleRelation> relations) {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (ModuleRelation relation : relations) {
         rows.add(relation.toMap());
      }
      return rows;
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

   /** One fixed-column regression row plus its deterministic reason/evidence. */
   public record Row(
      String module,
      String scenario,
      String triggerReason,
      String relatedHistoricalBug,
      String risk,
      String priority,
      String testSuggestion,
      String relation,
      String riskReason,
      List<String> evidenceRefs
   ) {
      public Row {
         Objects.requireNonNull(module, "module");
         Objects.requireNonNull(scenario, "scenario");
         Objects.requireNonNull(risk, "risk");
         Objects.requireNonNull(priority, "priority");
         relation = relation == null ? RegressionScenario.UNCONFIRMED : relation;
         evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("module", module);
         value.put("scenario", scenario);
         value.put("triggerReason", triggerReason);
         value.put("relatedHistoricalBug", relatedHistoricalBug);
         value.put("risk", risk);
         value.put("priority", priority);
         value.put("testSuggestion", testSuggestion);
         value.put("relation", relation);
         value.put("riskReason", riskReason);
         value.put("evidenceRefs", evidenceRefs);
         return value;
      }

      public static Row fromMap(Map<String, Object> value) {
         return new Row(string(value.get("module")), string(value.get("scenario")),
            string(value.get("triggerReason")), string(value.get("relatedHistoricalBug")),
            string(value.get("risk")), string(value.get("priority")),
            string(value.get("testSuggestion")), string(value.get("relation")),
            string(value.get("riskReason")), strings(value.get("evidenceRefs")));
      }
   }

   /** Direct/impacted/inferred/unconfirmed relation with its evidence link. */
   public record ModuleRelation(String module, String relation, String evidenceRef) {
      public ModuleRelation {
         Objects.requireNonNull(module, "module");
         if (!RegressionScenario.RELATIONS.contains(relation)) {
            throw new IllegalArgumentException(
               "module relation must be one of " + RegressionScenario.RELATIONS);
         }
         Objects.requireNonNull(evidenceRef, "evidenceRef");
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("module", module);
         value.put("relation", relation);
         value.put("evidenceRef", evidenceRef);
         return value;
      }

      public static ModuleRelation fromMap(Map<String, Object> value) {
         return new ModuleRelation(string(value.get("module")), string(value.get("relation")),
            string(value.get("evidenceRef")));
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
