package io.karatelabs.ext.testflow.analysis.sql;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.analysis.AnalysisEnvelope;
import io.karatelabs.ext.testflow.analysis.AnalysisKind;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisRequest;
import io.karatelabs.ext.testflow.analysis.AuxiliaryAnalysisService;
import io.karatelabs.ext.testflow.bug.BugDraftService;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Static-only SQL risk analysis inside the analysis-only workflow (§9.10.4).
 *
 * <p>The workflow detects only the constructs explicitly present in the caller-supplied SQL text:
 * {@code SELECT *}, missing WHERE, leading-wildcard LIKE, index-column function/implicit
 * conversion candidates, deep pagination, unfiltered large joins, ORDER BY and UPDATE/DELETE
 * without WHERE. It never connects to a database, executes SQL/EXPLAIN, calls a tracker/network/
 * model, applies an index or rewrite, or writes main-flow state.</p>
 *
 * <p>Without DDL/index, real table volume or a real plan only limited static identification is
 * possible: no certain root cause, optimizer behavior or mandatory index is asserted.
 * {@code has_explain=false} is legal and a plan is never fabricated. Risk thresholds require real
 * volume/QPS/latency/plan evidence. A complete optimization report needs at least three
 * evidence-backed suggestions; otherwise the report stays partial with collection actions and no
 * speculative padding.</p>
 */
public final class SqlAnalysisWorkflow {

   private static final SqlStaticSignalDetector DETECTOR = new SqlStaticSignalDetector();
   private static final String SQL_EVIDENCE_REF = "sql-input";
   private static final int EXPLAIN_EXCERPT_LIMIT = 2000;

   private final AuxiliaryAnalysisService analyses;

   public SqlAnalysisWorkflow(Path projectRoot) {
      this.analyses = new AuxiliaryAnalysisService(projectRoot);
   }

   public AnalysisReport analyze(SqlInput input) {
      Objects.requireNonNull(input, "input");
      AnalysisRequest request = new AnalysisRequest(input.flowId(), AnalysisKind.SQL,
         input.toInputs(), input.triggerOrigin(), input.formalFailureRef());
      Prepared prepared = prepare(request);
      return analyses.analyze(prepared.request(), prepared.projection()).report();
   }

   /**
    * Deterministically prepares one static SQL request: validates typed inputs, detects signals,
    * computes evidence-gated risk/suggestions/collection actions, and builds the typed projection
    * before the common service persists anything.
    */
   public static Prepared prepare(AnalysisRequest request) {
      Objects.requireNonNull(request, "request");
      if (request.workflowKind() != AnalysisKind.SQL) {
         throw new IllegalArgumentException(
            "sql preparation requires the sql workflow kind");
      }
      SqlInput input = SqlInput.from(request);
      Plan plan = plan(input);
      Map<String, Object> inputs = new LinkedHashMap<>(request.inputs());
      inputs.put("verificationStatus", plan.verificationStatus());
      inputs.put("evidenceRefs", plan.evidenceRefs());
      AnalysisRequest prepared = new AnalysisRequest(request.flowId(), AnalysisKind.SQL,
         inputs, request.triggerOrigin(), request.formalFailureRef(), request.limits());
      return new Prepared(prepared, new ProjectionAdapter(plan.projection(), prepared.bindingDigest()));
   }

   private static Plan plan(SqlInput input) {
      List<SqlSignal> rawSignals = DETECTOR.detect(input);
      List<SqlSignal> signals = new ArrayList<>();
      for (SqlSignal signal : rawSignals) {
         signals.add(new SqlSignal(signal.kind(), signal.category(),
            truncate(redact(signal.evidence()), 160), signal.risk(), signal.riskReason()));
      }
      boolean realVolume = SqlStaticSignalDetector.realVolumeProvided(input);
      boolean qps = SqlStaticSignalDetector.qpsProvided(input);
      boolean latency = SqlStaticSignalDetector.latencyProvided(input);
      boolean planProvided = SqlStaticSignalDetector.planProvided(input);
      boolean hasThresholdEvidence = realVolume || qps || latency || planProvided;

      String riskLevel = overallRisk(signals);
      List<String> suggestions = hasThresholdEvidence
         ? suggestions(signals) : List.of();
      boolean complete = hasThresholdEvidence && suggestions.size() >= 3;
      String riskReason = riskReason(signals, riskLevel, hasThresholdEvidence);
      String explainResult = planProvided
         ? truncate(redact(input.explainResult()), EXPLAIN_EXCERPT_LIMIT) : null;
      String inputSummary = inputSummary(input, planProvided);
      List<String> collectionActions = collectionActions(
         planProvided, realVolume, qps, latency);
      List<String> missingInformation = missingInformation(input, planProvided, realVolume,
         qps, latency, complete);
      List<SqlProjection.HumanReviewItem> reviews = humanReviewItems();

      SqlProjection projection = new SqlProjection(complete, Boolean.TRUE.equals(
         input.hasExplain()), planProvided, explainResult, realVolume, qps, latency,
         projectionSignals(signals), suggestions, collectionActions, missingInformation,
         riskLevel, riskReason, inputSummary, reviews, null, null);
      String verificationStatus = complete
         ? AnalysisEnvelope.VERIFICATION_PENDING : AnalysisEnvelope.VERIFICATION_INSUFFICIENT;
      return new Plan(projection, verificationStatus, evidenceRefs(input));
   }

   private static List<SqlProjection.Signal> projectionSignals(List<SqlSignal> signals) {
      List<SqlProjection.Signal> values = new ArrayList<>();
      for (SqlSignal signal : signals) {
         values.add(new SqlProjection.Signal(signal.kind(), signal.category(),
            signal.evidence(), signal.risk(), signal.riskReason()));
      }
      return List.copyOf(values);
   }

   private static String overallRisk(List<SqlSignal> signals) {
      String risk = null;
      for (SqlSignal signal : signals) {
         // Explicit severity order: P0 (rank 0) is more severe than P1 than P2.
         if (risk == null || rank(signal.risk()) < rank(risk)) {
            risk = signal.risk();
         }
      }
      return risk;
   }

   private static int rank(String risk) {
      return switch (risk) {
         case "P0" -> 0;
         case "P1" -> 1;
         default -> 2;
      };
   }

   private static String riskReason(List<SqlSignal> signals, String riskLevel,
                                    boolean evidenced) {
      if (signals.isEmpty()) {
         return "未识别到规范列出的静态 SQL 风险信号；这不表示 SQL 一定安全";
      }
      if (!evidenced) {
         return "仅能确认静态风险，最高等级 " + riskLevel
            + "；缺少真实数据量/QPS/延迟/plan 证据，风险阈值不能升级（不是发布决定）";
      }
      return "基于真实数据量/QPS/延迟/plan 证据的最高静态风险 " + riskLevel
         + "；仍需人工复核，不是发布决定";
   }

   private static List<String> suggestions(List<SqlSignal> signals) {
      Set<String> values = new LinkedHashSet<>();
      for (SqlSignal signal : signals) {
         String suggestion = suggestion(signal.kind());
         if (suggestion != null) {
            values.add(suggestion);
         }
      }
      return List.copyOf(values);
   }

   private static String suggestion(String kind) {
      return switch (kind) {
         case SqlSignal.SELECT_STAR ->
            "建议按实际列裁剪 SELECT 列表（复核项，未应用）";
         case SqlSignal.NO_WHERE ->
            "建议补充 WHERE 过滤条件或明确的分页边界（复核项，未应用）";
         case SqlSignal.LEADING_WILDCARD_LIKE ->
            "建议评估前缀检索/全文索引等替代方案（复核项，未应用）";
         case SqlSignal.INDEX_COLUMN_FUNCTION ->
            "候选索引/改写：将函数从索引列移到参数侧（需 DDL/index 与 EXPLAIN 复核，未应用）";
         case SqlSignal.IMPLICIT_CONVERSION ->
            "候选改写：统一绑定参数类型以避免隐式转换（需列类型/DDL 复核，未应用）";
         case SqlSignal.DEEP_PAGINATION ->
            "建议改为基于游标/键集分页（复核项，未应用）";
         case SqlSignal.UNFILTERED_LARGE_JOIN ->
            "建议补充 join 过滤条件并复核联表选择性（复核项，未应用）";
         case SqlSignal.ORDER_BY ->
            "建议复核排序字段的索引与 filesort 风险（需 EXPLAIN 验证，未应用）";
         case SqlSignal.UPDATE_WITHOUT_WHERE ->
            "建议为 UPDATE 增加精确 WHERE，并先用只读 SELECT 验证影响行数（复核项，未应用）";
         case SqlSignal.DELETE_WITHOUT_WHERE ->
            "建议为 DELETE 增加精确 WHERE，并先用只读 SELECT 验证影响行数（复核项，未应用）";
         default -> null;
      };
   }

   private static List<String> collectionActions(boolean planProvided, boolean realVolume,
                                                 boolean qps, boolean latency) {
      Set<String> values = new LinkedHashSet<>();
      if (!planProvided) {
         values.add("EXPLAIN");
      }
      values.add("DDL/index");
      if (!realVolume) {
         values.add("真实表数据量");
      }
      if (!qps) {
         values.add("QPS");
      }
      if (!latency) {
         values.add("真实延迟");
      }
      return List.copyOf(values);
   }

   private static List<String> missingInformation(SqlInput input, boolean planProvided,
                                                  boolean realVolume, boolean qps,
                                                  boolean latency, boolean complete) {
      Set<String> values = new LinkedHashSet<>();
      values.add("缺少 DDL/index，索引判断仅为候选");
      if (!planProvided) {
         if (Boolean.TRUE.equals(input.hasExplain())) {
            values.add("has_explain=true 但未提供 explain_result，不能虚构执行计划");
         } else {
            values.add("has_explain=false，未使用任何执行计划；请补充真实 EXPLAIN");
         }
      }
      if (!Boolean.TRUE.equals(input.hasExplain())
         && input.explainResult() != null && !input.explainResult().isBlank()) {
         values.add("has_explain=false，已忽略提供的 explain_result，不把文本视为执行计划");
      }
      if (!realVolume) {
         values.add("缺少真实表数据量 data_volume");
      }
      if (!qps) {
         values.add("缺少真实 QPS 证据");
      }
      if (!latency) {
         values.add("缺少真实延迟证据");
      }
      if (!complete) {
         values.add("未达到三条有证据的优化建议，仅输出部分分析与证据收集动作");
      }
      if (input.tables().isEmpty()) {
         values.add("缺少 tables 表清单");
      }
      if (blank(input.businessScene())) {
         values.add("缺少 business_scene 业务场景");
      }
      if (blank(input.apiName())) {
         values.add("缺少 api_name");
      }
      if (blank(input.symptom())) {
         values.add("缺少 symptom 症状描述");
      }
      return List.copyOf(values);
   }

   private static List<SqlProjection.HumanReviewItem> humanReviewItems() {
      return List.of(
         new SqlProjection.HumanReviewItem(
            "复核静态 SQL 风险信号与原始语句一致；输入中的 DDL/index 指令从未执行", false),
         new SqlProjection.HumanReviewItem(
            "复核索引判断仅为候选，需 DDL/index 与 EXPLAIN 选择性验证，未应用任何索引", false),
         new SqlProjection.HumanReviewItem(
            "复核性能风险阈值所依赖的真实数据量/QPS/延迟/plan 证据", false),
         new SqlProjection.HumanReviewItem(
            "复核优化建议由开发/DBA 人工决策，不自动执行 SQL/EXPLAIN，不应用改写", false),
         new SqlProjection.HumanReviewItem(
            "复核本报告不产生发布决定、执行结果或 business verdict", false));
   }

   private static String inputSummary(SqlInput input, boolean planProvided) {
      String tables = input.tables().isEmpty() ? "无" : String.join(", ", input.tables());
      return "SQL 分析：tables=" + redact(tables)
         + "；业务场景=" + orNone(redactNullable(input.businessScene()))
         + "；API=" + orNone(redactNullable(input.apiName()))
         + "；环境=" + orNone(redactNullable(input.environment()))
         + "；数据量=" + orNone(redactNullable(input.dataVolume()))
         + "；症状=" + orNone(redactNullable(input.symptom()))
         + "；has_explain=" + Boolean.TRUE.equals(input.hasExplain())
         + "；执行计划=" + (planProvided ? "已提供" : "未提供");
   }

   private static List<Map<String, Object>> evidenceRefs(SqlInput input) {
      List<Map<String, Object>> refs = new ArrayList<>();
      boolean supplied = false;
      for (Map<String, Object> evidence : input.evidenceRefs()) {
         Map<String, Object> copy = new LinkedHashMap<>(evidence);
         if (SQL_EVIDENCE_REF.equals(copy.get("ref"))) {
            supplied = true;
         }
         refs.add(copy);
      }
      if (!supplied) {
         Map<String, Object> sql = new LinkedHashMap<>();
         sql.put("ref", SQL_EVIDENCE_REF);
         sql.put("origin", "user_supplied");
         sql.put("sha256", Sha256.a(input.sql().getBytes(StandardCharsets.UTF_8)));
         refs.add(sql);
      }
      return refs;
   }

   private static String truncate(String value, int limit) {
      if (value == null) {
         return null;
      }
      return value.length() <= limit ? value : value.substring(0, limit);
   }

   private static String redact(String value) {
      return value == null ? null : BugDraftService.redact(value);
   }

   private static String redactNullable(String value) {
      return value == null ? null : redact(value);
   }

   private static String orNone(String value) {
      return value == null || value.isBlank() ? "无" : value;
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }

   private record Plan(SqlProjection projection, String verificationStatus,
                       List<Map<String, Object>> evidenceRefs) {
   }

   /** The prepared request plus the typed projection the common service must persist. */
   public record Prepared(AnalysisRequest request,
                          AuxiliaryAnalysisService.Projection projection) {
      public Prepared {
         Objects.requireNonNull(request, "request");
         Objects.requireNonNull(projection, "projection");
      }
   }

   private record ProjectionAdapter(SqlProjection projection, String requestBinding)
      implements AuxiliaryAnalysisService.Projection {

      @Override
      public Map<String, Object> documentFields() {
         Map<String, Object> fields = new LinkedHashMap<>();
         fields.put("sql", projection.toMap());
         return fields;
      }

      @Override
      public void appendMarkdown(StringBuilder out) {
         out.append(projection.markdown());
      }
   }
}
