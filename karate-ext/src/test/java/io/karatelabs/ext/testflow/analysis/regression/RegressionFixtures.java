package io.karatelabs.ext.testflow.analysis.regression;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalFixtures;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.TestFlowStateMachine;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCaseFixtures;
import io.karatelabs.ext.testflow.design.DesignBinding;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Deterministic regression fixtures.
 *
 * <p>Every value is explicit test data. The main-flow fixture uses a real R approval from
 * {@link ApprovalFixtures} so the import path exercises the production requirements snapshot and
 * design binding. No fixture supplies a model, network, database or tracker capability.</p>
 */
public final class RegressionFixtures {

   public static final String ANALYSIS_FLOW = "regression-analysis-1";
   public static final String ZERO_DIGEST =
      "0000000000000000000000000000000000000000000000000000000000000000";

   private static final TestFlowStateMachine MACHINE = new TestFlowStateMachine();

   private static Path projectRoot;
   private static RegressionWorkflow regression;

   private RegressionFixtures() {
   }

   public static void install(Path root) {
      projectRoot = root.toAbsolutePath().normalize();
      regression = new RegressionWorkflow(projectRoot);
   }

   public static Path projectRoot() {
      return projectRoot;
   }

   public static RegressionWorkflow regression() {
      return regression;
   }

   /** A free-text note with no explicit module/change type/scenario: vague, never guessed. */
   public static RegressionInput onlyText(String text) {
      return new RegressionInput(ANALYSIS_FLOW, text, null, null, null, null,
         List.of(), List.of(), List.of(), List.of(), "staging", "1.0.0",
         "user_supplied", null, List.of());
   }

   public static RegressionInput repeatCallbackWithHistoricalP0() {
      return repeatCallbackWithHistoricalP0(ANALYSIS_FLOW);
   }

   public static RegressionInput repeatCallbackWithHistoricalP0(String flowId) {
      List<RegressionScenario> scenarios = List.of(
         new RegressionScenario("支付", "重复回调", "修复重复回调导致重复扣款",
            RegressionScenario.DIRECT, "重复提交同一回调并验证仅处理一次", null),
         new RegressionScenario("退款", "退款状态", "退款状态机变更",
            RegressionScenario.DIRECT, "重复退款请求只产生一次退款", null),
         new RegressionScenario("订单", "订单状态", "退款后订单状态联动",
            RegressionScenario.IMPACTED, "验证退款后订单状态", null));
      List<HistoricalBug> bugs = List.of(
         new HistoricalBug("BUG-P0-1", "重复回调导致重复扣款", "支付", "P0",
            List.of("重复回调"), List.of("回调", "扣款")),
         new HistoricalBug("BUG-P0-2", "退款状态不同步", "退款", "P0",
            List.of("退款状态"), List.of("退款", "状态")));
      return new RegressionInput(flowId, null, null, null,
         "修复重复回调导致重复扣款", "bug_fix", List.of("支付", "退款"), List.of("订单"),
         scenarios, bugs, "staging", "1.0.0", "user_supplied", null, List.of());
   }

   /** A substantive change whose historical library has no matching entry. */
   public static RegressionInput noMatchHistory() {
      return noMatchHistory("regression-analysis-nomatch");
   }

   public static RegressionInput noMatchHistory(String flowId) {
      List<RegressionScenario> scenarios = List.of(
         new RegressionScenario("支付", "支付超时", "调整支付超时阈值",
            RegressionScenario.DIRECT, "验证超时重试与最终状态", null));
      return new RegressionInput(flowId, null, null, null,
         "调整支付超时阈值", "bug_fix", List.of("支付"), List.of(),
         scenarios, List.of(), "staging", "1.0.0", "user_supplied", null, List.of());
   }

   /** Explicit direct/impacted/inferred/unconfirmed relations and their evidence. */
   public static RegressionInput directImpactedInferred() {
      List<RegressionScenario> scenarios = List.of(
         new RegressionScenario("支付", "支付扣款", "支付通道升级",
            RegressionScenario.DIRECT, "验证扣款成功与幂等", null),
         new RegressionScenario("退款", "退款入账", "依赖支付扣款结果",
            RegressionScenario.IMPACTED, "验证退款入账", null),
         new RegressionScenario("通知", "回调通知", "按业务链推断",
            RegressionScenario.INFERRED, "验证通知只发送一次", null),
         new RegressionScenario("报表", "日报统计", "无模块映射，待确认",
            RegressionScenario.UNCONFIRMED, "验证日报金额", null));
      return new RegressionInput(ANALYSIS_FLOW, null, null, null,
         "支付通道升级", "release", List.of("支付"), List.of("退款"),
         scenarios, List.of(), "staging", "1.0.0", "user_supplied", null, List.of());
   }

   /** A naive no-skill projection used to record real deterministic contract violations. */
   public static RegressionProjection naiveRegressionProjection() {
      List<RegressionProjection.Row> rows = List.of(
         new RegressionProjection.Row("支付", "重复回调", "优化支付", "BUG-SHARED",
            "P0", "必须", "全部回归", RegressionScenario.DIRECT, "全部 P0", List.of()),
         new RegressionProjection.Row("退款", "退款状态", "优化支付", "BUG-SHARED",
            "P0", "必须", "全部回归", RegressionScenario.DIRECT, "全部 P0", List.of()));
      return new RegressionProjection("优化支付", null, List.of(), List.of(), ZERO_DIGEST,
         List.of(), HistoricalSearchResult.notPerformed(), rows, List.of(),
         List.of(new RegressionProjection.HumanReviewItem("复核", true)),
         "可以上线", "PASS");
   }

   // ------------------------------------------------------------------
   // Main-flow import fixture
   // ------------------------------------------------------------------

   public record MainFlow(String flowId, ApprovalRecord approval, Workspace workspace) {
      public FlowStore store() {
         return new FlowStore(workspace);
      }

      public TestFlowState state() {
         return store().load().state();
      }

      public Map<String, Object> data() {
         return store().load().data();
      }
   }

   /** A main flow with a real current R approval, an initial Design and an AUDITING state. */
   public static MainFlow installMainFlowWithInitialDesign(Path root) {
      ApprovalFixtures.install(root);
      try {
         ApprovalRecord approval = ApprovalFixtures.approvals()
            .approveRequirements(ApprovalFixtures.FLOW_ID, ApprovalFixtures.validR());
         Workspace workspace = ApprovalFixtures.workspace();
         FlowStore store = new FlowStore(workspace);
         store.update(flow -> MACHINE.transition(flow, TestFlowState.DESIGNING));
         byte[] canonical = canonicalBytes();
         workspace.replaceAtomic("design/canonical-cases.json", canonical);
         DesignBinding binding = DesignBinding.create(workspace, approval, "design-initial",
            canonical);
         binding.write(workspace);
         store.update(flow -> {
            Map<String, Object> data = new LinkedHashMap<>(flow.data());
            data.put("designBinding", binding.toMap());
            return flow.withData(data);
         });
         store.update(flow -> MACHINE.transition(flow, TestFlowState.AUDITING));
         return new MainFlow(ApprovalFixtures.FLOW_ID, approval, workspace);
      } catch (Exception e) {
         throw new IllegalStateException("cannot install the main-flow fixture", e);
      }
   }

   public static byte[] canonicalBytes() {
      return (CanonicalCaseFixtures.oneFormalCase().toString() + "\n")
         .getBytes(StandardCharsets.UTF_8);
   }

   public static AnalysisReport analyze(RegressionInput input) {
      return regression().analyze(input);
   }

   public static void recordAssociation(MainFlow main, AnalysisReport report) {
      recordAssociation(main, report.analysisId(), report.reportDigest(),
         report.regression().changeDigest());
   }

   public static void recordAssociation(MainFlow main, String analysisId, String reportDigest,
                                        String changeDigest) {
      Map<String, Object> association = new LinkedHashMap<>();
      association.put("analysisId", analysisId);
      association.put("reportDigest", reportDigest);
      association.put("changeDigest", changeDigest);
      association.put("requirementsApprovalId", main.approval().approvalId());
      association.put("requirementsDigest", main.approval().digest());
      updateData(main, data -> data.put(RegressionScopeImporter.ASSOCIATION_KEY, association));
   }

   public static void updateAssociation(MainFlow main, AnalysisReport report) {
      Map<String, Object> association = new LinkedHashMap<>();
      association.put("analysisId", report.analysisId());
      association.put("reportDigest", report.reportDigest());
      association.put("changeDigest", report.regression().changeDigest());
      association.put("requirementsApprovalId", main.approval().approvalId());
      association.put("requirementsDigest", main.approval().digest());
      updateData(main, data -> data.put(RegressionScopeImporter.ASSOCIATION_KEY, association));
   }

   public static void moveState(MainFlow main, TestFlowState target) {
      main.store().update(flow -> MACHINE.transition(flow, target));
   }

   public static void setCasesApprovalMarker(MainFlow main) {
      updateData(main, data -> data.put("casesApproval", Map.of(
         "approvalId", "case-marker", "kind", "cases", "digest", ZERO_DIGEST)));
   }

   public static void updateData(MainFlow main, Consumer<Map<String, Object>> mutation) {
      main.store().update(flow -> {
         Map<String, Object> data = new LinkedHashMap<>(flow.data());
         mutation.accept(data);
         return flow.withData(data);
      });
   }

   public static Map<String, Object> readJson(Path path) {
      try {
         Object parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalStateException(path + " is not a JSON object");
         }
         Map<String, Object> values = new LinkedHashMap<>();
         map.forEach((key, value) -> values.put(String.valueOf(key), value));
         return values;
      } catch (java.io.IOException e) {
         throw new java.io.UncheckedIOException(e);
      }
   }

   public static byte[] readBytes(Path path) {
      try {
         return Files.readAllBytes(path);
      } catch (java.io.IOException e) {
         throw new java.io.UncheckedIOException(e);
      }
   }

   public static String readString(Path path) {
      try {
         return Files.readString(path, StandardCharsets.UTF_8);
      } catch (java.io.IOException e) {
         throw new java.io.UncheckedIOException(e);
      }
   }

   @SuppressWarnings("unchecked")
   public static List<Map<String, Object>> cases(Map<String, Object> canonical) {
      Object raw = canonical.get("cases");
      List<Map<String, Object>> cases = new ArrayList<>();
      if (raw instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof Map<?, ?> map) {
               Map<String, Object> row = new LinkedHashMap<>();
               map.forEach((key, value) -> row.put(String.valueOf(key), value));
               cases.add(row);
            }
         }
      }
      return cases;
   }
}
