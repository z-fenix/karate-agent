package io.karatelabs.ext.testflow.analysis.log;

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
 * Signal-gated log analysis inside the analysis-only workflow.
 *
 * <p>Signals are extracted and counted before any wording. Below three effective categories the
 * workflow produces only the missing-evidence checklist and collection suggestions. A complete
 * report preserves raw values, never asserts a certain failure service without a trace id, keeps
 * only log-backed failure nodes, treats historical patterns as hypotheses and ELK/APM/gateway/SQL
 * queries as read-only suggestions. It performs no SQL, tracker, network, database, automation or
 * model action and writes no business verdict or main-flow state.</p>
 */
public final class LogAnalysisWorkflow {

   private static final LogSignalExtractor EXTRACTOR = new LogSignalExtractor();
   public static final String RAW_LOG_EVIDENCE_REF = "raw-log";

   private static final List<PatternRule> PATTERNS = List.of(
      new PatternRule("connection-refused", "connection refused",
         "连接被拒绝可能来自下游未启动、地址错误或网络不通（历史规律假设）",
         List.of("检查下游服务健康状态与注册中心", "核对目标地址与端口")),
      new PatternRule("duplicate-key", "duplicate key",
         "唯一键冲突可能来自重复提交、幂等缺失或 MQ 重复消费（历史规律假设）",
         List.of("检查订单号生成与幂等键", "检查 MQ 消费位点与重复消费")),
      new PatternRule("lock-wait-timeout", "lock wait timeout",
         "锁等待超时可能来自事务未释放或并发更新同一行（历史规律假设）",
         List.of("检查事务提交/回滚日志", "检查同一行的并发更新")),
      new PatternRule("redis-timeout", "redis",
         "Redis 超时可能来自连接池耗尽、Redis 阻塞或网络抖动（历史规律假设）",
         List.of("检查 Redis 监控与慢命令", "检查连接池 active/max 指标")),
      new PatternRule("socket-timeout", "timed out",
         "读取超时可能来自下游慢、慢 SQL 或超时配置过短（历史规律假设）",
         List.of("对比下游接口耗时", "检查连接池与超时参数")),
      new PatternRule("mq-error", "consumer error",
         "MQ 消费异常可能来自消费逻辑异常或消息堆积（历史规律假设）",
         List.of("检查消费组 lag", "检查死信队列与重试记录")),
      new PatternRule("order-status-failed", "update order status failed",
         "订单状态更新失败可能来自状态机冲突或回调重复（历史规律假设）",
         List.of("检查订单状态流转", "检查支付回调幂等记录")));

   private final AuxiliaryAnalysisService analyses;

   public LogAnalysisWorkflow(Path projectRoot) {
      this.analyses = new AuxiliaryAnalysisService(projectRoot);
   }

   public AnalysisReport analyze(LogInput input) {
      Objects.requireNonNull(input, "input");
      AnalysisRequest request = new AnalysisRequest(input.flowId(), AnalysisKind.LOG,
         input.toInputs(), input.triggerOrigin(), input.formalFailureRef());
      Prepared prepared = prepare(request);
      return analyses.analyze(prepared.request(), prepared.projection()).report();
   }

   /**
    * Deterministically prepares one log request: extracts and counts signals, computes the typed
    * projection, envelope verification status and evidence/library references before the common
    * analysis service persists anything.
    */
   public static Prepared prepare(AnalysisRequest request) {
      Objects.requireNonNull(request, "request");
      if (request.workflowKind() != AnalysisKind.LOG) {
         throw new IllegalArgumentException(
            "log preparation requires the log workflow kind");
      }
      LogInput input = LogInput.from(request);
      Plan plan = plan(input);
      Map<String, Object> inputs = new LinkedHashMap<>(request.inputs());
      inputs.put("verificationStatus", plan.verificationStatus());
      inputs.put("evidenceRefs", plan.evidenceRefs());
      inputs.put("libraryMatches",
         mergeLibraryMatches(request.inputs().get("libraryMatches"), plan.matched()));
      AnalysisRequest prepared = new AnalysisRequest(request.flowId(), AnalysisKind.LOG,
         inputs, request.triggerOrigin(), request.formalFailureRef(), request.limits());
      return new Prepared(prepared, new ProjectionAdapter(plan.projection(), prepared.bindingDigest()));
   }

   private static Plan plan(LogInput input) {
      LogSignals signals = EXTRACTOR.extract(input.rawLog(), input.traceId());
      boolean complete = signals.semanticWordingAllowed();
      boolean hasTrace = signals.hasTrace();
      List<String> levels = redact(signals.levels());
      List<String> services = redact(signals.services());
      List<String> exceptionTerms = redact(signals.exceptionTerms());
      List<String> rawTraceIds = redact(signals.rawTraceIds());
      List<String> paths = redact(signals.paths());
      List<String> timestamps = redact(signals.timestamps());
      String traceId = redactNullable(signals.traceId());
      String exceptionType = redact(signals.exceptionType());
      String businessScene = redactNullable(input.businessScene());
      String errorService = redactNullable(signals.errorService());

      List<PatternRule> matched = complete ? matchedPatterns(input.rawLog(), businessScene) : List.of();
      String rootCauseService = complete
         ? hasTrace && errorService != null ? errorService : "待确认"
         : null;
      List<LogProjection.SuspectModule> modules = complete
         ? modules(services, businessScene, input) : List.of();
      List<LogProjection.CallChainNode> chain = complete
         ? chain(services, errorService, hasTrace) : List.of();
      List<String> collection = collectionSuggestions(signals, input);
      List<String> missing = missingInformation(signals, input);
      List<String> logChecks = complete ? logChecks(traceId, services, exceptionTerms,
         timestamps) : List.of();
      List<String> interfaceChecks = complete ? interfaceChecks(paths) : List.of();
      List<String> sqlChecks = complete ? sqlChecks(matched) : List.of();
      List<String> steps = complete ? verificationSteps(traceId, paths, matched) : List.of();
      List<LogProjection.HistoricalHypothesis> history = new ArrayList<>();
      for (PatternRule rule : matched) {
         history.add(new LogProjection.HistoricalHypothesis(rule.term(),
            rule.hypothesis(), rule.checks()));
      }
      String riskLevel = complete
         ? riskLevel(input, services, businessScene, matched) : null;
      String riskReason = complete
         ? riskReason(riskLevel, input, businessScene, matched) : null;
      List<LogProjection.HumanReviewItem> reviews = complete
         ? humanReviewItems() : List.of();

      LogProjection projection = new LogProjection(
         complete ? LogProjection.REPORT_KIND_FULL : LogProjection.REPORT_KIND_MISSING,
         complete, signals.effectiveCategoryCount(), signals.signalCategories(),
         signals.highestLevel(), levels, services, exceptionTerms, exceptionType, traceId,
         rawTraceIds, paths, timestamps, rootCauseService, modules, chain, collection, missing,
         logChecks, interfaceChecks, sqlChecks, steps, history, riskLevel, riskReason, reviews,
         null, null);
      String verificationStatus = complete
         ? AnalysisEnvelope.VERIFICATION_PENDING : AnalysisEnvelope.VERIFICATION_INSUFFICIENT;
      return new Plan(projection, verificationStatus, evidenceRefs(input), matched);
   }

   private static List<LogProjection.SuspectModule> modules(List<String> services,
                                                            String businessScene,
                                                            LogInput input) {
      Map<String, LogProjection.SuspectModule> modules = new LinkedHashMap<>();
      for (String service : services) {
         modules.put(service, new LogProjection.SuspectModule(service, service,
            owner(input, service), true));
      }
      if (businessScene != null && !businessScene.isBlank()
         && !modules.containsKey(businessScene)) {
         modules.put(businessScene, new LogProjection.SuspectModule(businessScene,
            services.isEmpty() ? null : services.get(0), owner(input, businessScene), false));
      }
      return new ArrayList<>(modules.values());
   }

   private static List<LogProjection.CallChainNode> chain(List<String> services,
                                                           String errorService,
                                                           boolean mayMarkFailure) {
      List<LogProjection.CallChainNode> chain = new ArrayList<>();
      for (String service : services) {
         boolean failure = mayMarkFailure && service.equals(errorService);
         // Appearance order alone is not relationship evidence: only the trace-backed error node
         // gets a failure label; every other node stays explicitly relationship-unconfirmed.
         String role = failure ? "异常节点（日志支持）"
            : "日志中出现（调用关系待确认）";
         chain.add(new LogProjection.CallChainNode(service, role, true, failure,
            "日志原文"));
      }
      return chain;
   }

   private static List<String> collectionSuggestions(LogSignals signals, LogInput input) {
      Set<String> values = new LinkedHashSet<>();
      if (!signals.hasTrace()) {
         values.add("trace ID");
         values.add("补充 trace ID（traceId/requestId/spanId 全链路）");
      }
      if (signals.levels().isEmpty()) {
         values.add("补充日志级别（ERROR/WARN）与完整日志片段");
      }
      if (signals.services().isEmpty()) {
         values.add("补充服务名与上下游调用关系");
      }
      if (signals.exceptionTerms().isEmpty()) {
         values.add("补充异常类名或异常关键词");
      }
      values.add("补充请求参数与接口响应（脱敏）");
      values.add("补充上下游服务日志");
      if (signals.timestamps().isEmpty() && blank(input.occurredAt())) {
         values.add("补充发生时间范围");
      }
      if (blank(input.environment())) {
         values.add("补充环境信息（测试/预发/生产）");
      }
      if (blank(input.version())) {
         values.add("补充版本变更说明");
      }
      return List.copyOf(values);
   }

   private static List<String> missingInformation(LogSignals signals, LogInput input) {
      Set<String> values = new LinkedHashSet<>();
      if (!signals.hasTrace()) {
         values.add("trace ID");
      }
      if (signals.services().isEmpty()) {
         values.add("服务名/调用链");
      }
      if (signals.exceptionTerms().isEmpty()) {
         values.add("异常类名/异常关键词");
      }
      if (signals.levels().isEmpty()) {
         values.add("日志级别");
      }
      values.add("请求参数");
      values.add("接口响应");
      values.add("上下游服务日志");
      if (signals.timestamps().isEmpty() && blank(input.occurredAt())) {
         values.add("发生时间范围");
      }
      if (blank(input.environment())) {
         values.add("环境信息");
      }
      if (blank(input.version())) {
         values.add("版本变更说明");
      }
      return List.copyOf(values);
   }

   private static List<String> logChecks(String traceId, List<String> services,
                                         List<String> exceptionTerms,
                                         List<String> timestamps) {
      List<String> checks = new ArrayList<>();
      checks.add(traceId == null
         ? "建议补充 trace ID 后在 ELK/APM 检索各服务完整调用链（只读，不自动调用）"
         : "建议按 traceId=" + traceId + " 在 ELK/APM 检索各服务完整调用链"
            + "（只读，不自动调用）");
      checks.add("建议按服务 " + joinOrNone(services) + " 与关键词 "
         + joinOrNone(exceptionTerms) + " 检索网关/下游日志（只读）");
      if (!timestamps.isEmpty()) {
         checks.add("建议核对时间窗 " + timestamps.get(0) + " 前后同 trace 的上下游日志");
      }
      return List.copyOf(checks);
   }

   private static List<String> interfaceChecks(List<String> paths) {
      List<String> checks = new ArrayList<>();
      if (paths.isEmpty()) {
         checks.add("建议检查失败接口的网关 access log、请求参数与响应（只读）");
      } else {
         for (String path : paths) {
            checks.add("建议检查接口 " + path + " 的网关 access log、请求参数与响应（只读）");
         }
      }
      return List.copyOf(checks);
   }

   private static List<String> sqlChecks(List<PatternRule> matched) {
      Set<String> checks = new LinkedHashSet<>();
      for (PatternRule rule : matched) {
         if (rule.id().startsWith("lock-wait") || rule.id().equals("duplicate-key")) {
            checks.add("建议由开发/DBA 复核参数化只读 SELECT："
               + "SELECT * FROM orders WHERE id = :orderId（不自动执行）");
         }
         if (rule.id().equals("redis-timeout")) {
            checks.add("建议检查 Redis 慢日志与连接池指标（只读，不自动执行命令）");
         }
      }
      if (checks.isEmpty()) {
         checks.add("建议由开发/DBA 复核相关参数化只读 SELECT 与索引（不自动执行）");
      }
      return List.copyOf(checks);
   }

   private static List<String> verificationSteps(String traceId, List<String> paths,
                                                  List<PatternRule> matched) {
      List<String> steps = new ArrayList<>();
      steps.add(traceId == null
         ? "补齐 trace ID 后按 trace 对齐各服务时间线"
         : "按 traceId=" + traceId + " 对齐各服务时间线与耗时");
      if (!paths.isEmpty()) {
         steps.add("复核接口 " + paths.get(0) + " 的请求参数、响应与耗时");
      } else {
         steps.add("复核失败接口的请求参数、响应与耗时");
      }
      for (PatternRule rule : matched) {
         if (rule.id().equals("lock-wait-timeout") || rule.id().equals("duplicate-key")) {
            steps.add("在只读副本/监控中核对锁等待、慢 SQL 与事务日志");
         }
      }
      steps.add("用相同输入在测试环境复现并对比现象");
      return List.copyOf(steps);
   }

   private static List<LogProjection.HumanReviewItem> humanReviewItems() {
      return List.of(
         new LogProjection.HumanReviewItem("复核异常摘要与日志原文是否一致", false),
         new LogProjection.HumanReviewItem("复核调用链与异常节点是否有日志支持", false),
         new LogProjection.HumanReviewItem("复核疑似模块负责人映射与业务影响", false),
         new LogProjection.HumanReviewItem("复核建议的 ELK/APM/网关/SQL 查询不会自动执行", false));
   }

   private static List<PatternRule> matchedPatterns(String rawLog, String businessScene) {
      String haystack = ((rawLog == null ? "" : rawLog) + "\n"
         + (businessScene == null ? "" : businessScene)).toLowerCase(java.util.Locale.ROOT);
      List<PatternRule> matched = new ArrayList<>();
      for (PatternRule rule : PATTERNS) {
         if (haystack.contains(rule.term())) {
            matched.add(rule);
         }
      }
      return List.copyOf(matched);
   }

   private static String riskLevel(LogInput input, List<String> services,
                                   String businessScene, List<PatternRule> matched) {
      String haystack = ((input.rawLog() == null ? "" : input.rawLog()) + " "
         + (businessScene == null ? "" : businessScene) + " " + String.join(" ", services))
         .toLowerCase(java.util.Locale.ROOT);
      if (haystack.contains("重复扣款") || haystack.contains("资金")
         || haystack.contains("金额不一致") || haystack.contains("重复支付")) {
         return "P0";
      }
      if (haystack.contains("支付") || haystack.contains("退款")
         || haystack.contains("订单") || haystack.contains("结算")
         || haystack.contains("库存") || haystack.contains("交易")
         || haystack.contains("payment") || haystack.contains("order")) {
         return "P1";
      }
      for (PatternRule rule : matched) {
         if (rule.id().equals("lock-wait-timeout") || rule.id().equals("duplicate-key")
            || rule.id().equals("redis-timeout")) {
            return "P1";
         }
      }
      return "P2";
   }

   private static String riskReason(String risk, LogInput input, String businessScene,
                                    List<PatternRule> matched) {
      String scene = businessScene == null || businessScene.isBlank()
         ? "当前业务场景" : businessScene;
      if ("P0".equals(risk)) {
         return scene + "涉及资金/重复支付风险，需优先人工复核（不是发布决定）";
      }
      if ("P1".equals(risk)) {
         return scene + "的业务一致性可能受影响，需重点复核（不是发布决定）";
      }
      return scene + "影响范围待确认，需人工复核业务影响（不是发布决定）";
   }

   private static List<Map<String, Object>> evidenceRefs(LogInput input) {
      List<Map<String, Object>> refs = new ArrayList<>();
      boolean hasRawLog = false;
      for (Map<String, Object> supplied : input.evidenceRefs()) {
         Map<String, Object> copy = new LinkedHashMap<>(supplied);
         if (RAW_LOG_EVIDENCE_REF.equals(copy.get("ref"))) {
            hasRawLog = true;
         }
         refs.add(copy);
      }
      if (!hasRawLog) {
         Map<String, Object> raw = new LinkedHashMap<>();
         raw.put("ref", RAW_LOG_EVIDENCE_REF);
         raw.put("origin", "user_supplied");
         raw.put("sha256",
            Sha256.a(input.rawLog().getBytes(StandardCharsets.UTF_8)));
         refs.add(raw);
      }
      return refs;
   }

   private static List<Map<String, Object>> mergeLibraryMatches(Object supplied,
                                                                List<PatternRule> matched) {
      List<Map<String, Object>> matches = new ArrayList<>();
      Set<String> ids = new LinkedHashSet<>();
      for (Map<String, Object> row : maps(supplied)) {
         Map<String, Object> copy = new LinkedHashMap<>(row);
         matches.add(copy);
         if (copy.get("libraryId") instanceof String id) {
            ids.add(id);
         }
      }
      for (PatternRule rule : matched) {
         String id = "log-pattern/" + rule.id();
         if (ids.add(id)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("libraryId", id);
            row.put("libraryVersion", "1.0.0");
            row.put("matchedEvidenceRef", RAW_LOG_EVIDENCE_REF);
            matches.add(row);
         }
      }
      return matches;
   }

   private static String owner(LogInput input, String module) {
      String owner = redactNullable(input.owner(module));
      return owner == null || owner.isBlank() ? null : owner;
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

   private static List<String> redact(List<String> values) {
      List<String> result = new ArrayList<>();
      for (String value : values) {
         result.add(redact(value));
      }
      return result;
   }

   private static String redact(String value) {
      return value == null ? null : BugDraftService.redact(value);
   }

   private static String redactNullable(String value) {
      return value == null ? null : redact(value);
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }

   private static String joinOrNone(List<String> values) {
      return values.isEmpty() ? "无" : String.join(", ", values);
   }

   private record PatternRule(String id, String term, String hypothesis,
                              List<String> checks) {
   }

   private record Plan(LogProjection projection, String verificationStatus,
                       List<Map<String, Object>> evidenceRefs,
                       List<PatternRule> matched) {
   }

   /** The prepared request plus the typed projection the common service must persist. */
   public record Prepared(AnalysisRequest request,
                          AuxiliaryAnalysisService.Projection projection) {
   }

   private record ProjectionAdapter(LogProjection projection, String requestBinding)
      implements AuxiliaryAnalysisService.Projection {

      @Override
      public Map<String, Object> documentFields() {
         Map<String, Object> fields = new LinkedHashMap<>();
         fields.put("log", projection.toMap());
         return fields;
      }

      @Override
      public void appendMarkdown(StringBuilder out) {
         out.append(projection.markdown());
      }
   }
}
