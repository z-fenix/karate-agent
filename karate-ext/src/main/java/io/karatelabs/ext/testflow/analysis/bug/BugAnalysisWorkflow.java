package io.karatelabs.ext.testflow.analysis.bug;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.analysis.AnalysisEnvelope;
import io.karatelabs.ext.testflow.analysis.AnalysisKind;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisRequest;
import io.karatelabs.ext.testflow.analysis.AuxiliaryAnalysisService;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.bug.BugDraft;
import io.karatelabs.ext.testflow.bug.BugDraftService;
import io.karatelabs.ext.testflow.bug.BugEvidence;
import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/**
 * Bug analysis inside the isolated analysis-only workflow (§9.10.3, §12.3).
 *
 * <p>Required inputs are title, environment with version/build, reproduction steps, actual result
 * and expected result. When any is missing (or the business expectation contradicts the expected
 * result) the report only extracts supplied facts and clarifications; it never renders the ten
 * fixed sections and never allocates a Bug ID. A complete external analysis also never allocates
 * a TestFlow Bug ID or writes {@code bugs/bugs.json}.</p>
 *
 * <p>Only a genuinely bound formal failure can hand a draft to the existing Plan 03
 * {@link BugDraftService} formal gate. The handoff runs after the common service verified the
 * canonical failure, exact run receipt, approvals and flow-bound batch ownership. Historical
 * root causes only become {@code 待验证假设}; the global P0–P3 risk never becomes Bug
 * severity/priority (both stay {@code UNTRIAGED}); SQL suggestions are parameterized read-only
 * SELECT text for developer/DBA review and are never executed. No database, network, tracker,
 * automation or model action is performed.</p>
 */
public final class BugAnalysisWorkflow {

   private static final HistoricalSimilarityScorer SCORER = new HistoricalSimilarityScorer();
   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
   private static final String OBSERVATION_REF = "bug-observation";
   private static final String LOG_REF = "bug-log";
   private static final String API_REF = "bug-api";
   private static final String SQL_REF = "bug-sql";

   private final AuxiliaryAnalysisService analyses;

   public BugAnalysisWorkflow(Path projectRoot) {
      this.analyses = new AuxiliaryAnalysisService(projectRoot);
   }

   public AnalysisReport analyze(BugAnalysisInput input) {
      Objects.requireNonNull(input, "input");
      AnalysisRequest request = new AnalysisRequest(input.flowId(), AnalysisKind.BUG,
         input.toInputs(), input.triggerOrigin(), input.formalFailureRef());
      Prepared prepared = prepare(request);
      return analyses.analyze(prepared.request(), prepared.projection()).report();
   }

   /**
    * Deterministically prepares one Bug request: applies the required-input gate, computes
    * observed facts, historical similarity, risk, regression buckets and suggestions, and wires
    * the formal-only handoff projection before the common service persists anything.
    */
   public static Prepared prepare(AnalysisRequest request) {
      Objects.requireNonNull(request, "request");
      if (request.workflowKind() != AnalysisKind.BUG) {
         throw new IllegalArgumentException(
            "bug preparation requires the bug workflow kind");
      }
      BugAnalysisInput input = BugAnalysisInput.from(request);
      Plan plan = plan(input);
      Map<String, Object> inputs = new LinkedHashMap<>(request.inputs());
      inputs.put("verificationStatus", plan.verificationStatus());
      inputs.put("evidenceRefs", plan.evidenceRefs());
      inputs.put("libraryMatches", plan.libraryMatches());
      AnalysisRequest prepared = new AnalysisRequest(request.flowId(), AnalysisKind.BUG,
         inputs, request.triggerOrigin(), request.formalFailureRef(), request.limits());
      return new Prepared(prepared, new ProjectionAdapter(plan.projection(), prepared.bindingDigest()));
   }

   private static Plan plan(BugAnalysisInput input) {
      String title = redact(input.title());
      String environment = redact(input.environment());
      String version = redact(input.version());
      String actual = redact(input.actualResult());
      String expected = redact(input.expectedResult());
      String business = redact(input.businessExpectation());
      String log = redact(input.logEvidence());
      String api = redact(input.apiEvidence());
      String sql = redact(input.sqlEvidence());
      String traceId = redact(input.traceId());
      String explicitSignature = redact(input.logSignature());
      List<String> observations = redact(input.observations());
      List<String> modules = distinct(redact(input.modules()));
      List<String> tags = distinct(redact(input.symptomTags()));
      if (tags.isEmpty()) {
         tags = deriveSymptomTags(title, actual, log);
      }
      String logSignature = derivation(log, explicitSignature);
      List<String> missing = input.missingRequiredInputs();
      boolean requiredPresent = input.requiredInputsPresent();
      boolean contradiction = input.contradictoryBusinessExpectation();
      boolean complete = requiredPresent && !contradiction;

      List<String> clarifications = new ArrayList<>();
      for (String field : missing) {
         clarifications.add("请补充必填项 " + field + " 后再生成完整分析");
      }
      if (contradiction) {
         clarifications.add("业务预期「" + business + "」与期望结果「" + expected
            + "」矛盾，需先澄清业务预期");
      } else if (input.businessExpectationParaphrase()) {
         clarifications.add("业务预期与期望结果表述不同，已按兼容理解处理，建议人工确认"
            + "（不影响完整分析）");
      }

      List<BugAnalysisProjection.ObservedFact> observedFacts = new ArrayList<>();
      if (!blank(title)) {
         observedFacts.add(fact("标题：" + title, title == null ? null : OBSERVATION_REF));
      }
      if (!blank(actual)) {
         observedFacts.add(fact("实际结果：" + actual, OBSERVATION_REF));
      }
      if (!blank(expected)) {
         observedFacts.add(fact("期望结果：" + expected, OBSERVATION_REF));
      }
      for (String step : redact(input.reproductionSteps())) {
         if (!step.isBlank()) {
            observedFacts.add(fact("复现步骤：" + step, OBSERVATION_REF));
         }
      }
      for (String observation : observations) {
         if (!observation.isBlank()) {
            observedFacts.add(fact("观察：" + observation, OBSERVATION_REF));
         }
      }
      if (!blank(api)) {
         observedFacts.add(fact("API 证据：" + api, API_REF));
      }
      if (!blank(sql)) {
         observedFacts.add(fact("SQL 证据：" + sql, SQL_REF));
      }

      String inputSummary = inputSummary(title, environment, version,
         input.reproductionSteps().size(), input.triggerOrigin());

      if (!complete) {
         BugAnalysisProjection projection = new BugAnalysisProjection(
            BugAnalysisProjection.REPORT_KIND_INCOMPLETE, false, requiredPresent, missing,
            clarifications, inputSummary, blank(actual) ? "" : "实际结果：" + actual,
            observedFacts, modules, tags, logSignature, List.of(), List.of(), List.of(),
            BugAnalysisProjection.RegressionScope.empty(), null, null, List.of(),
            List.of(), BugAnalysisProjection.ROOT_CAUSE_UNCONFIRMED,
            BugAnalysisProjection.UNTRIAGED, BugAnalysisProjection.UNTRIAGED,
            clarifications.stream().map(item -> new BugAnalysisProjection.HumanReviewItem(
               "复核并解决：" + item, false)).toList(),
            null, BugAnalysisProjection.HANDOFF_NOT_ELIGIBLE, null, null, null);
         return new Plan(projection, AnalysisEnvelope.VERIFICATION_INSUFFICIENT,
            evidenceRefs(input, log, api, sql), List.of());
      }

      String phenomenon = actual;
      if (!observations.isEmpty()) {
         phenomenon = actual + "；" + String.join("；", observations);
      }
      BugObservation observation = new BugObservation(title, tags, modules, logSignature);
      List<BugAnalysisProjection.HistoricalMatch> matches = history(input, observation);
      List<String> hypotheses = hypotheses(matches, log, api, sql);
      List<String> evidenceGaps = evidenceGaps(input, log, api, sql, traceId, modules);
      List<String> logChecks = logChecks(log, logSignature, traceId, api);
      List<String> sqlChecks = sqlChecks(sql, modules);
      String riskLevel = riskLevel(title, actual, expected, observations, log, modules);
      String riskReason = riskReason(riskLevel);
      BugAnalysisProjection.RegressionScope regression =
         regressionScope(modules, matches, riskLevel);
      List<BugAnalysisProjection.HumanReviewItem> reviews = humanReviewItems();

      String handoffStatus = AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(input.triggerOrigin())
         ? BugAnalysisProjection.HANDOFF_FORMAL_GATE_NOT_PASSED
         : BugAnalysisProjection.HANDOFF_NOT_REQUESTED;
      BugAnalysisProjection projection = new BugAnalysisProjection(
         BugAnalysisProjection.REPORT_KIND_COMPLETE, true, requiredPresent, missing,
         clarifications, inputSummary, phenomenon, observedFacts, modules, tags, logSignature,
         logChecks, sqlChecks, matches, regression, riskLevel, riskReason, hypotheses,
         evidenceGaps, BugAnalysisProjection.ROOT_CAUSE_UNCONFIRMED,
         BugAnalysisProjection.UNTRIAGED, BugAnalysisProjection.UNTRIAGED, reviews, null,
         handoffStatus, null, null, null);
      return new Plan(projection, AnalysisEnvelope.VERIFICATION_PENDING,
         evidenceRefs(input, log, api, sql), libraryMatches(matches));
   }

   private static BugAnalysisProjection.ObservedFact fact(String text, String evidenceRef) {
      return new BugAnalysisProjection.ObservedFact(text, EvidenceOrigin.USER_SUPPLIED,
         evidenceRef);
   }

   private static final class EvidenceOrigin {
      static final String USER_SUPPLIED = "user_supplied";
   }

   private static String inputSummary(String title, String environment, String version,
                                      int reproductionSteps, String triggerOrigin) {
      return "Bug「" + orNone(title) + "」；环境 " + orNone(environment) + " / 版本 "
         + orNone(version) + "；复现步骤 " + reproductionSteps + " 步；触发来源 "
         + orNone(triggerOrigin);
   }

   private static List<BugAnalysisProjection.HistoricalMatch> history(
      BugAnalysisInput input, BugObservation observation) {
      List<BugAnalysisProjection.HistoricalMatch> matches = new ArrayList<>();
      for (HistoricalBug historical : input.historicalBugs()) {
         Similarity similarity = SCORER.score(observation, historical);
         if (!similarity.matched()) {
            continue;
         }
         matches.add(new BugAnalysisProjection.HistoricalMatch(
            redact(historical.bugId()), redactNullable(historical.title()),
            similarity.level(), redact(similarity.matchedSymptoms()),
            redact(similarity.matchedModules()), similarity.sameLogSignature(),
            redactNullable(historical.rootCause()), "hypothesis",
            redactNullable(historical.risk())));
      }
      matches.sort(Comparator
         .comparingInt((BugAnalysisProjection.HistoricalMatch match) ->
            levelRank(match.similarity()))
         .thenComparing(BugAnalysisProjection.HistoricalMatch::bugId));
      return List.copyOf(matches);
   }

   private static int levelRank(String level) {
      return switch (level) {
         case Similarity.HIGH -> 0;
         case Similarity.MEDIUM -> 1;
         default -> 2;
      };
   }

   private static List<String> hypotheses(
      List<BugAnalysisProjection.HistoricalMatch> matches, String log, String api, String sql) {
      Set<String> hypotheses = new LinkedHashSet<>();
      for (BugAnalysisProjection.HistoricalMatch match : matches) {
         String rootCause = match.historicalRootCauseHypothesis();
         if (!blank(rootCause)) {
            hypotheses.add("历史 Bug " + match.bugId() + " 的根因「" + rootCause
               + "」仅为待验证假设（相似度 " + match.similarity()
               + "），不是本次故障根因或 actual 事实");
         }
      }
      if (blank(log) || blank(api) || blank(sql)) {
         hypotheses.add("本次根因待验证：缺少日志/API/SQL 证据，需按证据缺口收集后再确认");
      }
      return List.copyOf(hypotheses);
   }

   private static List<String> evidenceGaps(BugAnalysisInput input, String log, String api,
                                            String sql, String traceId, List<String> modules) {
      Set<String> gaps = new LinkedHashSet<>();
      if (blank(log)) {
         gaps.add("缺少日志证据（无法确定根因）");
      }
      if (blank(api)) {
         gaps.add("缺少 API 请求/响应证据");
      }
      if (blank(sql)) {
         gaps.add("缺少 SQL/执行计划证据");
      }
      if (blank(traceId)) {
         gaps.add("缺少 trace ID");
      }
      if (modules.isEmpty()) {
         gaps.add("缺少影响模块映射（不猜测模块）");
      }
      gaps.addAll(redact(input.evidenceGaps()));
      return List.copyOf(gaps);
   }

   private static List<String> logChecks(String log, String logSignature, String traceId,
                                         String api) {
      List<String> checks = new ArrayList<>();
      if (blank(log)) {
         checks.add("缺少日志证据：请收集失败时间窗内的服务日志、异常类型与上下游日志"
            + "（只读，不自动调用 ELK/APM）");
      } else {
         checks.add("建议按日志签名 " + orNone(logSignature)
            + " 在 ELK/APM 检索完整调用链（只读，不自动调用）");
      }
      checks.add(blank(traceId)
         ? "缺少 trace ID：补充后按 trace 对齐各服务时间线（只读）"
         : "按 traceId=" + traceId + " 对齐各服务时间线与耗时（只读）");
      checks.add(blank(api)
         ? "建议检查失败接口的网关 access log、请求参数与响应（只读）"
         : "复核已提供的 API 证据与网关 access log（只读）");
      return List.copyOf(checks);
   }

   private static List<String> sqlChecks(String sql, List<String> modules) {
      String statement = parameterizedSelect(modules);
      List<String> checks = new ArrayList<>();
      checks.add("建议开发/DBA 复核参数化只读 SELECT：" + statement + "（不自动执行）");
      checks.add("缺少 SQL/执行计划证据时仍需开发/DBA 复核参数化只读 SELECT：" + statement
         + "（不自动执行；需补充真实查询与执行计划后再判断）");
      if (!blank(sql)) {
         checks.add("复核已提供的 SQL 证据与参数化只读 SELECT：" + statement
            + "（不自动执行）");
      }
      return List.copyOf(checks);
   }

   private static String parameterizedSelect(List<String> modules) {
      for (String module : modules) {
         String value = module.toLowerCase(java.util.Locale.ROOT);
         if (value.contains("退款") || value.contains("refund")) {
            return "SELECT id, status FROM refunds WHERE refund_no = :refundNo";
         }
         if (value.contains("库存") || value.contains("inventory") || value.contains("stock")) {
            return "SELECT id, available_qty FROM inventory WHERE sku_id = :skuId";
         }
         if (value.contains("支付") || value.contains("payment") || value.contains("订单")
            || value.contains("order")) {
            return "SELECT id, status FROM orders WHERE order_no = :orderNo";
         }
      }
      return "SELECT id FROM <业务表> WHERE id = :id";
   }

   private static BugAnalysisProjection.RegressionScope regressionScope(
      List<String> modules, List<BugAnalysisProjection.HistoricalMatch> matches,
      String riskLevel) {
      Set<String> must = new LinkedHashSet<>();
      Set<String> suggested = new LinkedHashSet<>();
      Set<String> sampled = new LinkedHashSet<>();
      // The global P0–P3 risk is a review/test priority: P0 → 必测, P1 → 建议测,
      // P2/P3 → 抽测. It never becomes Bug severity or a release decision.
      if ("P0".equals(riskLevel)) {
         must.addAll(modules);
      } else if ("P1".equals(riskLevel)) {
         suggested.addAll(modules);
      } else {
         sampled.addAll(modules);
      }
      for (BugAnalysisProjection.HistoricalMatch match : matches) {
         for (String module : match.matchedModules()) {
            if (Similarity.HIGH.equals(match.similarity())) {
               must.add(module);
            } else if (Similarity.MEDIUM.equals(match.similarity())) {
               suggested.add(module);
            } else {
               sampled.add(module);
            }
         }
      }
      List<String> mustTest = new ArrayList<>();
      List<String> suggestedTests = new ArrayList<>();
      List<String> sampledTests = new ArrayList<>();
      Set<String> assigned = new LinkedHashSet<>();
      assign(must, mustTest, assigned);
      assign(suggested, suggestedTests, assigned);
      assign(sampled, sampledTests, assigned);
      return new BugAnalysisProjection.RegressionScope(mustTest, suggestedTests, sampledTests);
   }

   private static void assign(Set<String> values, List<String> target, Set<String> assigned) {
      for (String value : values) {
         if (assigned.add(value)) {
            target.add("验证 " + value + " 的直接改动与相邻业务链行为");
         }
      }
   }

   private static String riskLevel(String title, String actual, String expected,
                                   List<String> observations, String log,
                                   List<String> modules) {
      String haystack = ((title == null ? "" : title) + " " + (actual == null ? "" : actual)
         + " " + (expected == null ? "" : expected) + " " + String.join(" ", observations)
         + " " + (log == null ? "" : log) + " " + String.join(" ", modules))
         .toLowerCase(java.util.Locale.ROOT);
      if (haystack.contains("重复扣款") || haystack.contains("重复支付")
         || haystack.contains("资金") || haystack.contains("金额不一致")
         || haystack.contains("资损")) {
         return "P0";
      }
      if (haystack.contains("支付") || haystack.contains("退款")
         || haystack.contains("订单") || haystack.contains("结算")
         || haystack.contains("库存") || haystack.contains("交易")
         || haystack.contains("payment") || haystack.contains("order")
         || haystack.contains("refund") || haystack.contains("checkout")) {
         return "P1";
      }
      if (haystack.contains("文案") || haystack.contains("错别字")
         || haystack.contains("样式") || haystack.contains("排版")
         || haystack.contains("颜色") || haystack.contains("copy")
         || haystack.contains("style")) {
         return "P3";
      }
      return "P2";
   }

   private static String riskReason(String riskLevel) {
      return switch (riskLevel) {
         case "P0" -> "涉及资金/重复扣款等高风险业务影响，需优先人工复核（不是发布决定）";
         case "P1" -> "支付/订单等核心业务一致性可能受影响，需重点复核（不是发布决定）";
         case "P3" -> "仅影响展示/文案等低风险范围，仍需人工确认（不是发布决定）";
         default -> "业务影响范围待确认，需人工复核（不是发布决定）";
      };
   }

   private static List<BugAnalysisProjection.HumanReviewItem> humanReviewItems() {
      return List.of(
         new BugAnalysisProjection.HumanReviewItem(
            "复核输入摘要、observed facts 与用户提供的事实一致", false),
         new BugAnalysisProjection.HumanReviewItem(
            "复核影响模块；历史 Bug 关联与根因仅为待验证假设", false),
         new BugAnalysisProjection.HumanReviewItem(
            "复核 SQL 建议为参数化只读 SELECT 且由开发/DBA 复核，不自动执行", false),
         new BugAnalysisProjection.HumanReviewItem(
            "复核风险等级的业务影响理由，确认风险不是 Bug severity/priority", false),
         new BugAnalysisProjection.HumanReviewItem(
            "如生成 Bug 草稿，复核正式证据与 Plan 03 正式门禁（复核不授权外发）", false));
   }

   private static String derivation(String log, String explicitSignature) {
      if (!blank(explicitSignature)) {
         return explicitSignature.trim();
      }
      if (blank(log)) {
         return null;
      }
      String lower = log.toLowerCase(java.util.Locale.ROOT);
      for (String signature : List.of("connection refused", "duplicate key",
         "lock wait timeout", "read timed out", "socket timeout", "out of memory",
         "nullpointerexception", "consumer error")) {
         if (lower.contains(signature)) {
            return signature;
         }
      }
      for (String line : log.split("\\R")) {
         if (!line.isBlank()) {
            String normalized = line.trim().replaceAll("\\s+", " ")
               .toLowerCase(java.util.Locale.ROOT);
            return normalized.length() > 120 ? normalized.substring(0, 120) : normalized;
         }
      }
      return null;
   }

   private static List<String> deriveSymptomTags(String title, String actual, String log) {
      String haystack = ((title == null ? "" : title) + " " + (actual == null ? "" : actual)
         + " " + (log == null ? "" : log)).toLowerCase(java.util.Locale.ROOT);
      Set<String> tags = new LinkedHashSet<>();
      if (haystack.contains("超时") || haystack.contains("timeout")
         || haystack.contains("timed out")) {
         tags.add("超时");
      }
      if (haystack.contains("重复扣款") || haystack.contains("duplicate charge")) {
         tags.add("重复扣款");
      }
      if (haystack.contains("重复回调") || haystack.contains("duplicate callback")) {
         tags.add("重复回调");
      }
      if (haystack.contains("500")) {
         tags.add("500");
      }
      if (haystack.contains("状态未更新") || haystack.contains("status not updated")) {
         tags.add("状态未更新");
      }
      if (haystack.contains("异常") || haystack.contains("exception")
         || haystack.contains("error")) {
         tags.add("异常");
      }
      return List.copyOf(tags);
   }

   // ------------------------------------------------------------------
   // Evidence refs / library matches
   // ------------------------------------------------------------------

   private static List<Map<String, Object>> evidenceRefs(BugAnalysisInput input, String log,
                                                         String api, String sql) {
      Map<String, Map<String, Object>> byRef = new LinkedHashMap<>();
      Map<String, Object> observation = new LinkedHashMap<>();
      observation.put("ref", OBSERVATION_REF);
      observation.put("origin", EvidenceOrigin.USER_SUPPLIED);
      observation.put("sha256", Sha256.a(observationContent(input)
         .getBytes(StandardCharsets.UTF_8)));
      byRef.put(OBSERVATION_REF, observation);
      addEvidence(byRef, LOG_REF, log);
      addEvidence(byRef, API_REF, api);
      addEvidence(byRef, SQL_REF, sql);
      for (Map<String, Object> supplied : input.evidenceRefs()) {
         Object ref = supplied.get("ref");
         if (ref instanceof String text && !text.isBlank()) {
            byRef.putIfAbsent(text, supplied);
         } else {
            byRef.put("input-" + byRef.size(), supplied);
         }
      }
      return new ArrayList<>(byRef.values());
   }

   private static void addEvidence(Map<String, Map<String, Object>> byRef, String ref,
                                   String value) {
      if (blank(value)) {
         return;
      }
      Map<String, Object> evidence = new LinkedHashMap<>();
      evidence.put("ref", ref);
      evidence.put("origin", EvidenceOrigin.USER_SUPPLIED);
      evidence.put("sha256", Sha256.a(value.getBytes(StandardCharsets.UTF_8)));
      byRef.put(ref, evidence);
   }

   private static String observationContent(BugAnalysisInput input) {
      Map<String, Object> content = new LinkedHashMap<>();
      content.put("title", orNone(redact(input.title())));
      content.put("environment", orNone(redact(input.environment())));
      content.put("version", orNone(redact(input.version())));
      content.put("reproductionSteps", redact(input.reproductionSteps()));
      content.put("actual", orNone(redact(input.actualResult())));
      content.put("expected", orNone(redact(input.expectedResult())));
      content.put("observations", redact(input.observations()));
      content.put("symptomTags", redact(input.symptomTags()));
      content.put("modules", redact(input.modules()));
      content.put("logSignature", orNone(redact(input.logSignature())));
      return Json.of(content).toString();
   }

   private static List<Map<String, Object>> libraryMatches(
      List<BugAnalysisProjection.HistoricalMatch> matches) {
      List<Map<String, Object>> values = new ArrayList<>();
      for (BugAnalysisProjection.HistoricalMatch match : matches) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("libraryId", "historical-bug/" + match.bugId());
         row.put("libraryVersion", "persisted");
         row.put("matchedEvidenceRef", OBSERVATION_REF);
         values.add(row);
      }
      return values;
   }

   // ------------------------------------------------------------------
   // Formal-only Bug handoff
   // ------------------------------------------------------------------

   private static final class ProjectionAdapter
      implements AuxiliaryAnalysisService.FormalHandoff {

      private volatile BugAnalysisProjection current;
      private final String binding;
      @Override public String requestBinding() { return binding; }

      private ProjectionAdapter(BugAnalysisProjection projection, String binding) {
         this.binding = binding;
         this.current = projection;
      }

      @Override
      public Map<String, Object> documentFields() {
         Map<String, Object> fields = new LinkedHashMap<>();
         fields.put("bug", current.toMap());
         return fields;
      }

      @Override
      public void appendMarkdown(StringBuilder out) {
         out.append(current.markdown());
      }

      @Override
      public boolean allowsMissingTargetFields() {
         return current != null
            && BugAnalysisProjection.REPORT_KIND_INCOMPLETE.equals(current.reportKind());
      }

      @Override
      public void bindFormalFailure(AuxiliaryAnalysisService.FormalContext context) {
         if (!current.hasTenRequiredSections()) {
            current = current.withHandoff(null, BugAnalysisProjection.HANDOFF_NOT_ELIGIBLE,
               "required inputs are incomplete");
            return;
         }
         try {
            Optional<BugDraft> draft = handoff(context, current);
            if (draft.isPresent()) {
               current = current.withHandoff(draft.get().bugId(),
                  BugAnalysisProjection.HANDOFF_DRAFTED, null);
            } else {
               current = current.withHandoff(null,
                  BugAnalysisProjection.HANDOFF_FORMAL_GATE_NOT_PASSED,
                  "the Plan 03 formal Bug gate did not accept this failure");
            }
         } catch (RuntimeException e) {
            current = current.withHandoff(null, BugAnalysisProjection.HANDOFF_FAILED,
               redact(message(e)));
         }
      }
   }

   private static Optional<BugDraft> handoff(AuxiliaryAnalysisService.FormalContext context,
                                             BugAnalysisProjection projection) {
      CanonicalCase approved = context.approvedCase();
      RunEvidence run = context.run();
      if (approved == null || run == null
         || !approved.caseId().equals(context.failure().caseId())) {
         return Optional.empty();
      }
      List<CanonicalCase> canonical = canonicalCases(context.source());
      if (canonical.isEmpty()) {
         canonical = List.of(approved);
      }
      Set<String> selected = Set.of(approved.caseId());
      ApprovedEvidenceIndex index = ApprovedEvidenceIndex.load(context.source(), canonical,
         selected);
      ApprovedEvidenceIndex.CaseExpectation expectation = index.forCase(approved.caseId());
      if (expectation == null || !expectation.available()) {
         return Optional.empty();
      }
      ApprovedEvidenceIndex.UnitExpectation unit = expectation.unitFor("",
         run.sourceDigest());
      if (unit == null) {
         return Optional.empty();
      }
      String evidencePath = "runs/" + run.runId() + "/testflow-run-evidence.json";
      Map<String, Object> recorded = context.receiptArtifacts().get(evidencePath);
      if (recorded == null || !(recorded.get("sha256") instanceof String sha)
         || !DIGEST.matcher(sha).matches()) {
         return Optional.empty();
      }
      AutomationManifest manifest = new AutomationManifest(approved.caseId(),
         context.failure().approvedCaseDigest(), unit.scriptRef(), unit.scenarioStableIds(),
         approved.metadataStrings("requirementCriteria"), unit.assertionIds(),
         unit.sourceDigest(), AutomationManifest.IMPLEMENTED, unit.technicalValidation(),
         evidencePath, List.of(), List.of(), AutomationManifest.RunProjection.empty());
      List<BugEvidence.Evidence> evidence = List.of(
         new BugEvidence.Evidence("EV-EXPECTED", BugEvidence.TYPE_APPROVED_EXPECTATION,
            BugEvidence.ORIGIN_FORMAL_RUN, run.runId(), evidencePath, sha,
            "application/json", "approved expectation from the exact formal run"),
         new BugEvidence.Evidence("EV-ACTUAL", BugEvidence.TYPE_REAL_ACTUAL,
            BugEvidence.ORIGIN_FORMAL_RUN, run.runId(), evidencePath, sha,
            "application/json", "real SUT/provider actual from the exact formal run"),
         new BugEvidence.Evidence("EV-ASSERTION", BugEvidence.TYPE_FAILED_ASSERTION,
            BugEvidence.ORIGIN_FORMAL_RUN, run.runId(), evidencePath, sha,
            "application/json", "failed approved assertion"),
         new BugEvidence.Evidence("EV-RUN", BugEvidence.TYPE_TERMINAL_RUN,
            BugEvidence.ORIGIN_FORMAL_RUN, run.runId(), evidencePath, sha,
            "application/json", "settled terminal formal run"));
      List<String> regressionHistory = new ArrayList<>();
      for (BugAnalysisProjection.HistoricalMatch match : projection.historicalBugs()) {
         regressionHistory.add(match.bugId());
      }
      BugEvidence bundle = new BugEvidence(BugEvidence.SCHEMA, approved, manifest, run,
         context.failure(), evidence, auxiliaryView(projection), "", "", regressionHistory,
         List.of("auxiliary hypotheses are not part of the formal actual/expected facts"),
         unit.scriptRef());
      try {
         return new BugDraftService().handoffFromAnalysis(context.source(), bundle,
            auxiliaryView(projection));
      } catch (ApprovalRequiredException e) {
         return Optional.empty();
      }
   }

   private static BugEvidence.AuxiliaryView auxiliaryView(BugAnalysisProjection projection) {
      Map<String, String> regressionScope = new LinkedHashMap<>();
      regressionScope.put("mustTest", String.join("；", projection.regressionScope().mustTest()));
      regressionScope.put("suggested",
         String.join("；", projection.regressionScope().suggested()));
      regressionScope.put("sampled", String.join("；", projection.regressionScope().sampled()));
      List<String> historical = new ArrayList<>();
      for (BugAnalysisProjection.HistoricalMatch match : projection.historicalBugs()) {
         historical.add(match.bugId() + "（相似度 " + match.similarity() + "）");
      }
      List<String> reviews = new ArrayList<>();
      for (BugAnalysisProjection.HumanReviewItem item : projection.humanReviewItems()) {
         reviews.add(item.item());
      }
      return new BugEvidence.AuxiliaryView(projection.inputSummary(), projection.phenomenon(),
         projection.impactedModules(), projection.logTroubleshooting(),
         projection.sqlTroubleshooting(), historical, regressionScope,
         projection.riskLevel(), projection.hypotheses(), reviews);
   }

   private static List<CanonicalCase> canonicalCases(io.karatelabs.ext.testflow.core.Workspace
                                                       workspace) {
      Path path = workspace.resolve("design/canonical-cases.json");
      if (Files.isSymbolicLink(path)
         || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         return List.of();
      }
      try {
         return new CanonicalCaseValidator().read(MAPPER.readTree(Files.readAllBytes(path)));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read canonical cases", e);
      } catch (RuntimeException e) {
         return List.of();
      }
   }

   // ------------------------------------------------------------------
   // Helpers
   // ------------------------------------------------------------------

   private static List<String> redact(List<String> values) {
      List<String> result = new ArrayList<>();
      for (String value : values) {
         result.add(redact(value));
      }
      return List.copyOf(result);
   }

   private static String redact(String value) {
      return BugDraftService.redact(value);
   }

   private static String redactNullable(String value) {
      return value == null ? null : redact(value);
   }

   private static List<String> distinct(List<String> values) {
      Set<String> distinct = new LinkedHashSet<>();
      for (String value : values) {
         if (value != null && !value.isBlank()) {
            distinct.add(value.trim());
         }
      }
      return List.copyOf(distinct);
   }

   private static String orNone(String value) {
      return value == null || value.isBlank() ? "无" : value;
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }

   private static String message(Throwable throwable) {
      String message = throwable == null ? null : throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable == null ? "unknown error" : throwable.getClass().getSimpleName() : message;
   }

   private record Plan(BugAnalysisProjection projection, String verificationStatus,
                       List<Map<String, Object>> evidenceRefs,
                       List<Map<String, Object>> libraryMatches) {
   }

   /** The prepared request plus the typed projection the common service must persist. */
   public record Prepared(AnalysisRequest request,
                          AuxiliaryAnalysisService.Projection projection) {
   }
}
