package io.karatelabs.ext.testflow.analysis.linkage;

import io.karatelabs.ext.testflow.analysis.AnalysisFixtures;
import io.karatelabs.ext.testflow.analysis.regression.RegressionFixtures;
import io.karatelabs.ext.testflow.analysis.regression.RegressionScenario;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Deterministic linkage fixtures.
 *
 * <p>Every value is explicit test data. The formal failure chain comes from the real canonical
 * main-flow fixture; the regression main flow uses the production R approval, initial Design and
 * design binding fixtures. No fixture supplies a model, network, database or tracker capability,
 * and hostile SQL text is inert data only.</p>
 */
public final class LinkageFixtures {

   public static final String LINKAGE_FLOW = "linkage-flow-1";
   public static final String MAIN_FLOW = AnalysisFixtures.MAIN_FLOW_ID;

   private static Path projectRoot;

   private LinkageFixtures() {
   }

   public static void install(Path root) {
      projectRoot = root.toAbsolutePath().normalize();
      AnalysisFixtures.install(projectRoot);
      RegressionFixtures.install(projectRoot);
      AnalysisFixtures.installMainFlowWithFormalFailure();
   }

   public static Path projectRoot() {
      return projectRoot;
   }

   public static String formalFailureRef() {
      return MAIN_FLOW + ":" + AnalysisFixtures.FAILURE_PATH;
   }

   public static RegressionFixtures.MainFlow installRegressionMainFlow() {
      return RegressionFixtures.installMainFlowWithInitialDesign(projectRoot);
   }

   /** One genuinely related formal failure with all four mandatory child inputs. */
   public static LinkageInput completeFormalFailure() {
      return completeFormalFailure(LINKAGE_FLOW);
   }

   public static LinkageInput completeFormalFailure(String flowId) {
      return new LinkageInput(flowId, "staging", "2.1.0", "formal_run", formalFailureRef(),
         bugInputs(), logInputs(), sqlInputs(), regressionInputs(), null);
   }

   /** Missing SQL input: the SQL child gate must block while the other children still run. */
   public static LinkageInput missingSql() {
      return new LinkageInput(LINKAGE_FLOW, "staging", "2.1.0", "formal_run", formalFailureRef(),
         bugInputs(), logInputs(), null, regressionInputs(), null);
   }

   /** Missing Bug input: the Bug gate must block without skipping the downstream children. */
   public static LinkageInput missingBug() {
      return new LinkageInput(LINKAGE_FLOW, "staging", "2.1.0", "formal_run", formalFailureRef(),
         null, logInputs(), sqlInputs(), regressionInputs(), null);
   }

   /** All four mandatory children plus the optional Bug-analysis-prompt branch. */
   public static LinkageInput withOptionalPromptBranch() {
      return withOptionalPromptBranch(LINKAGE_FLOW);
   }

   public static LinkageInput withOptionalPromptBranch(String flowId) {
      return new LinkageInput(flowId, "staging", "2.1.0", "formal_run", formalFailureRef(),
         bugInputs(), logInputs(), sqlInputs(), regressionInputs(), promptInputs());
   }

   /** Missing SQL plus an optional Prompt: the optional branch can never make linkage complete. */
   public static LinkageInput missingSqlWithPrompt() {
      return missingSqlWithPrompt("linkage-missing-sql-prompt");
   }

   public static LinkageInput missingSqlWithPrompt(String flowId) {
      return new LinkageInput(flowId, "staging", "2.1.0", "formal_run", formalFailureRef(),
         bugInputs(), logInputs(), null, regressionInputs(), promptInputs());
   }

   /** A present but invalid SQL child input: its own gate must block it, not skip it. */
   public static LinkageInput invalidSql() {
      return invalidSql("linkage-invalid-sql");
   }

   public static LinkageInput invalidSql(String flowId) {
      Map<String, Object> sql = sqlInputs();
      sql.put("sql", "   ");
      return new LinkageInput(flowId, "staging", "2.1.0", "formal_run", formalFailureRef(),
         bugInputs(), logInputs(), sql, regressionInputs(), null);
   }

   /** Missing regression child: no scope can be imported. */
   public static LinkageInput missingRegression() {
      return missingRegression("linkage-missing-regression");
   }

   public static LinkageInput missingRegression(String flowId) {
      return new LinkageInput(flowId, "staging", "2.1.0", "formal_run", formalFailureRef(),
         bugInputs(), logInputs(), sqlInputs(), null, null);
   }

   /** Regression child with no substantive rows: an INCOMPLETE regression report. */
   public static LinkageInput vagueRegression() {
      return vagueRegression("linkage-vague-regression");
   }

   public static LinkageInput vagueRegression(String flowId) {
      return new LinkageInput(flowId, "staging", "2.1.0", "formal_run", formalFailureRef(),
         bugInputs(), logInputs(), sqlInputs(), vagueRegressionInputs(), null);
   }

   /** Prompt branch with a purpose other than the Bug-analysis prompt. */
   public static LinkageInput withForeignPromptBranch() {
      return withForeignPromptBranch("linkage-foreign-prompt");
   }

   public static LinkageInput withForeignPromptBranch(String flowId) {
      return new LinkageInput(flowId, "staging", "2.1.0", "formal_run", formalFailureRef(),
         bugInputs(), logInputs(), sqlInputs(), regressionInputs(),
         promptInputs("stability"));
   }

   /**
    * A naive no-skill linkage projection: one aggregate narrative instead of child reports,
    * non-derived references, a mandatory Prompt branch, a fabricated complete status and a
    * release/execution claim. Every {@code contractViolations()} code below is a real deterministic
    * violation of the linkage contract.
    */
   public static LinkageProjection naiveLinkageProjection() {
      LinkageProjection.ChildReport aggregate = new LinkageProjection.ChildReport(
         "bug", LinkageProjection.CHILD_COMPLETE, "aggregate-flow", null, null, null, null,
         false, null, "P0", List.of("支付", "退款"), List.of(), "single aggregate narrative");
      LinkageProjection.PromptBranch prompt = new LinkageProjection.PromptBranch(
         null, null, "COMPLETE", true, "stability", "prompt replaced the mandatory children");
      return new LinkageProjection(LinkageProjection.SCHEMA,
         List.of("bug", "log", "sql", "regression"), List.of(aggregate), prompt, List.of(),
         List.of(), LinkageProjection.STATUS_COMPLETE, List.of(), null, null,
         "可以上线", "PASS");
   }

   // ------------------------------------------------------------------
   // Child inputs (explicit, inert data)
   // ------------------------------------------------------------------

   public static Map<String, Object> bugInputs() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("title", "支付回调返回 500 且订单状态未更新");
      inputs.put("environment", "staging");
      inputs.put("version", "2.1.0");
      inputs.put("reproduction_steps", List.of("1. 创建订单", "2. 触发支付回调"));
      inputs.put("actual_result", "回调返回 500 INTERNAL_ERROR，订单仍为待支付");
      inputs.put("expected_result", "回调返回 200，订单状态更新为已支付");
      inputs.put("observations", List.of("formal run 的真实失败现象"));
      inputs.put("symptom_tags", List.of("超时", "500"));
      inputs.put("modules", List.of("支付", "退款"));
      inputs.put("log_evidence", "2026-11-11T10:00:00Z ERROR payment-service "
         + "java.sql.SQLException: Lock wait timeout exceeded traceId=TRACE-L");
      inputs.put("trace_id", "TRACE-L");
      inputs.put("log_signature", "lock wait timeout");
      inputs.put("evidence_gaps", List.of());
      inputs.put("historical_bugs", List.of());
      inputs.put("evidenceRefs", List.of());
      return inputs;
   }

   public static Map<String, Object> logInputs() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("raw_log", "2026-11-11T10:00:00Z ERROR payment-service "
         + "java.sql.SQLException: Lock wait timeout exceeded traceId=TRACE-L");
      inputs.put("trace_id", "TRACE-L");
      inputs.put("occurred_at", "2026-11-11T10:00:00Z");
      inputs.put("environment", "staging");
      inputs.put("version", "2.1.0");
      inputs.put("business_scene", "支付");
      inputs.put("owner_map", Map.of());
      inputs.put("evidenceRefs", List.of());
      return inputs;
   }

   public static Map<String, Object> sqlInputs() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("sql", "SELECT * FROM orders WHERE status = 'PAID' ORDER BY created_at");
      inputs.put("tables", List.of("orders"));
      inputs.put("business_scene", "支付");
      inputs.put("data_volume", "1000000");
      inputs.put("api_name", "/orders");
      inputs.put("symptom", "慢查询");
      inputs.put("environment", "staging");
      inputs.put("version", "2.1.0");
      inputs.put("has_explain", false);
      inputs.put("evidenceRefs", List.of());
      return inputs;
   }

   public static Map<String, Object> regressionInputs() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("bugFixDescription", "修复重复回调导致重复扣款");
      inputs.put("changeType", "bug_fix");
      inputs.put("directModules", List.of("支付", "退款"));
      inputs.put("impactedModules", List.of("订单"));
      List<Map<String, Object>> scenarios = new ArrayList<>();
      scenarios.add(new RegressionScenario("支付", "重复回调", "修复重复回调导致重复扣款",
         RegressionScenario.DIRECT, "重复提交同一回调并验证仅处理一次", null).toMap());
      scenarios.add(new RegressionScenario("退款", "退款状态", "退款状态机变更",
         RegressionScenario.DIRECT, "重复退款请求只产生一次退款", null).toMap());
      inputs.put("scenarios", scenarios);
      List<Map<String, Object>> bugs = new ArrayList<>();
      bugs.add(new io.karatelabs.ext.testflow.analysis.regression.HistoricalBug(
         "BUG-P0-1", "重复回调导致重复扣款", "支付", "P0",
         List.of("重复回调"), List.of("回调", "扣款")).toMap());
      inputs.put("historicalBugs", bugs);
      inputs.put("environment", "staging");
      inputs.put("version", "2.1.0");
      inputs.put("evidenceRefs", List.of());
      return inputs;
   }

   public static Map<String, Object> promptInputs() {
      return promptInputs("bug-analysis-prompt");
   }

   public static Map<String, Object> promptInputs(String purpose) {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("purpose", purpose);
      inputs.put("prompt", "You are the Bug-analysis auxiliary workflow.");
      inputs.put("promptVersion", "bug-analysis-v1");
      inputs.put("provider", "test-provider");
      inputs.put("model", "test-model");
      inputs.put("independentRuns", 3);
      inputs.put("budget", 10);
      inputs.put("sampleMatrix", List.of("S1"));
      inputs.put("evidenceRefs", List.of());
      return inputs;
   }

   public static Map<String, Object> vagueRegressionInputs() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("releaseNote", "优化支付");
      inputs.put("changeType", "release");
      inputs.put("directModules", List.of());
      inputs.put("impactedModules", List.of());
      inputs.put("scenarios", List.of());
      inputs.put("historicalBugs", List.of());
      inputs.put("environment", "staging");
      inputs.put("version", "2.1.0");
      inputs.put("evidenceRefs", List.of());
      return inputs;
   }
}
