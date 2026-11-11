package io.karatelabs.ext.testflow.analysis.regression;

import io.karatelabs.ext.testflow.analysis.AnalysisEnvelope;
import io.karatelabs.ext.testflow.analysis.AnalysisRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Explicit, caller-supplied regression input.
 *
 * <p>At least one concrete change form is required for a substantive analysis: a named direct
 * module, an explicit API path with a change type, or an explicit scenario list. A free-text note
 * alone ("优化支付") never becomes a guessed module; it produces only clarification items. The
 * historical Bug library is inert reference data.</p>
 */
public record RegressionInput(
   String flowId,
   String releaseNote,
   String requirementChange,
   String apiPath,
   String bugFixDescription,
   String changeType,
   List<String> directModules,
   List<String> impactedModules,
   List<RegressionScenario> scenarios,
   List<HistoricalBug> historicalBugs,
   String environment,
   String version,
   String triggerOrigin,
   String formalFailureRef,
   String approvedRequirementRef,
   String approvedRuleRef,
   List<Map<String, Object>> evidenceRefs
) {

   public RegressionInput {
      directModules = clean(directModules);
      impactedModules = clean(impactedModules);
      scenarios = scenarios == null ? List.of() : List.copyOf(scenarios);
      historicalBugs = historicalBugs == null ? List.of() : List.copyOf(historicalBugs);
      evidenceRefs = evidenceRefs == null ? List.of() : List.copyOf(evidenceRefs);
      if (!AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(triggerOrigin)
         && !AnalysisEnvelope.TRIGGER_USER_SUPPLIED.equals(triggerOrigin)) {
         throw new IllegalArgumentException(
            "regression triggerOrigin must be formal_run or user_supplied, not " + triggerOrigin);
      }
      if (AnalysisEnvelope.TRIGGER_USER_SUPPLIED.equals(triggerOrigin)
         && formalFailureRef != null) {
         throw new IllegalArgumentException(
            "a user-supplied regression analysis must not claim a formal failure reference");
      }
      if (AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(triggerOrigin)
         && (formalFailureRef == null || formalFailureRef.isBlank())) {
         throw new IllegalArgumentException(
            "a formal_run regression analysis requires a bound formal failure reference");
      }
   }

   /** The first explicitly supplied change statement, or an empty string. */
   public String changeSummary() {
      for (String value : new String[] {releaseNote, requirementChange,
            bugFixDescription, apiPath}) {
         if (value != null && !value.isBlank()) {
            return value;
         }
      }
      return "";
   }

   public boolean substantive() {
      return !directModules.isEmpty() || !scenarios.isEmpty()
         || (apiPath != null && !apiPath.isBlank()
            && changeType != null && !changeType.isBlank())
         || concreteStatement();
   }

   /**
    * A concrete release/requirement/Bug-fix statement is more than vague prose: it contains a
    * concrete change term and a known module hint. {@code 优化支付} and
    * {@code releaseNote="优化支付", changeType="release"} stay vague; {@code 支付模块 v2 升级} and
    * {@code 支付重复回调修复} are concrete.
    */
   public boolean concreteStatement() {
      String text = text();
      return containsAny(text, MODULE_HINTS) && containsAny(text, CONCRETE_CHANGE_TERMS);
   }

   /** The first known module hint in the explicit change text, or {@code null}. */
   public String moduleHint() {
      String text = text();
      for (String module : MODULE_HINTS) {
         if (text.contains(module)) {
            return module;
         }
      }
      return null;
   }

   private String text() {
      StringBuilder out = new StringBuilder();
      for (String value : new String[] {releaseNote, requirementChange, bugFixDescription,
            apiPath}) {
         if (value != null) {
            out.append(value).append('\n');
         }
      }
      return out.toString();
   }

   private static boolean containsAny(String text, List<String> values) {
      for (String value : values) {
         if (text.contains(value)) {
            return true;
         }
      }
      return false;
   }

   private static final List<String> MODULE_HINTS = List.of(
      "支付", "退款", "订单", "库存", "通知", "报表", "用户", "账户", "交易", "回调",
      "权限", "登录", "结算", "购物车");
   private static final List<String> CONCRETE_CHANGE_TERMS = List.of(
      "修复", "调整", "升级", "变更", "新增", "删除", "改造", "重构", "迁移", "发布",
      "回滚", "放开", "限制", "切换", "下线", "上线");

   /**
    * An explicit caller reference to an approved requirement or naming rule, used only to keep an
    * inferred relation traceable. It is not verified against an R snapshot or rule library in a
    * standalone pre-R analysis; evidence remains derived and the relation stays advisory.
    */
   public String approvedLinkRef() {
      if (approvedRequirementRef != null && !approvedRequirementRef.isBlank()) {
         return "requirement:" + approvedRequirementRef;
      }
      if (approvedRuleRef != null && !approvedRuleRef.isBlank()) {
         return "rule:" + approvedRuleRef;
      }
      return null;
   }

   public Map<String, Object> toInputs() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      put(inputs, "environment", environment);
      put(inputs, "version", version);
      put(inputs, "releaseNote", releaseNote);
      put(inputs, "requirementChange", requirementChange);
      put(inputs, "apiPath", apiPath);
      put(inputs, "bugFixDescription", bugFixDescription);
      put(inputs, "changeType", changeType);
      inputs.put("directModules", directModules);
      inputs.put("impactedModules", impactedModules);
      List<Map<String, Object>> scenarioRows = new ArrayList<>();
      for (RegressionScenario scenario : scenarios) {
         scenarioRows.add(scenario.toMap());
      }
      inputs.put("scenarios", scenarioRows);
      List<Map<String, Object>> bugRows = new ArrayList<>();
      for (HistoricalBug bug : historicalBugs) {
         bugRows.add(bug.toMap());
      }
      inputs.put("historicalBugs", bugRows);
      put(inputs, "approvedRequirementRef", approvedRequirementRef);
      put(inputs, "approvedRuleRef", approvedRuleRef);
      inputs.put("evidenceRefs", evidenceRefs);
      return inputs;
   }

   public static RegressionInput from(AnalysisRequest request) {
      Objects.requireNonNull(request, "request");
      Map<String, Object> inputs = request.inputs();
      List<RegressionScenario> scenarios = new ArrayList<>();
      for (Map<String, Object> row : maps(inputs.get("scenarios"))) {
         scenarios.add(RegressionScenario.fromMap(row));
      }
      List<HistoricalBug> bugs = new ArrayList<>();
      for (Map<String, Object> row : maps(inputs.get("historicalBugs"))) {
         bugs.add(HistoricalBug.fromMap(row));
      }
      return new RegressionInput(request.flowId(),
         string(inputs.get("releaseNote")), string(inputs.get("requirementChange")),
         first(string(inputs.get("apiPath")), string(inputs.get("apiChange"))),
         first(string(inputs.get("bugFixDescription")), string(inputs.get("bugFix"))),
         string(inputs.get("changeType")), strings(inputs.get("directModules")),
         strings(inputs.get("impactedModules")), scenarios, bugs,
         string(inputs.get("environment")), string(inputs.get("version")),
         request.triggerOrigin(), request.formalFailureRef(),
         string(inputs.get("approvedRequirementRef")),
         string(inputs.get("approvedRuleRef")),
         new ArrayList<>(maps(inputs.get("evidenceRefs"))));
   }

   private static void put(Map<String, Object> inputs, String key, String value) {
      if (value != null) {
         inputs.put(key, value);
      }
   }

   private static String first(String first, String second) {
      return first != null ? first : second;
   }

   private static List<String> clean(List<String> values) {
      if (values == null) {
         return List.of();
      }
      List<String> result = new ArrayList<>();
      for (String value : values) {
         if (value != null && !value.isBlank()) {
            result.add(value);
         }
      }
      return List.copyOf(result);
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
         if (element instanceof String text && !text.isBlank()) {
            values.add(text);
         }
      }
      return values;
   }

   private static List<Map<String, Object>> maps(Object value) {
      if (value == null) {
         return List.of();
      }
      if (!(value instanceof List<?> list)) {
         throw new IllegalArgumentException("regression input must be an array");
      }
      List<Map<String, Object>> values = new ArrayList<>();
      for (Object element : list) {
         if (!(element instanceof Map<?, ?> map)) {
            throw new IllegalArgumentException("regression input array must contain objects");
         }
         Map<String, Object> row = new LinkedHashMap<>();
         map.forEach((key, item) -> row.put(String.valueOf(key), item));
         values.add(row);
      }
      return values;
   }
}
