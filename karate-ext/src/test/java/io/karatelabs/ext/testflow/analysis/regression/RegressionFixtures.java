package io.karatelabs.ext.testflow.analysis.regression;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisReviewService;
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
         "user_supplied", null, null, null, List.of());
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
         scenarios, bugs, "staging", "1.0.0", "user_supplied", null, null, null, List.of());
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
         scenarios, List.of(), "staging", "1.0.0", "user_supplied", null, null, null,
         List.of());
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
         scenarios, List.of(), "staging", "1.0.0", "user_supplied", null, null,
         "ORDER-RULES", List.of());
   }

   /** Inferred relation without an approved requirement/rule link: must become unconfirmed. */
   public static RegressionInput inferredWithoutApprovedLink() {
      List<RegressionScenario> scenarios = List.of(
         new RegressionScenario("通知", "回调通知", "按业务链推断",
            RegressionScenario.INFERRED, "验证通知只发送一次", null));
      return new RegressionInput(ANALYSIS_FLOW, null, null, null,
         "支付通道升级", "release", List.of("支付"), List.of(),
         scenarios, List.of(), "staging", "1.0.0", "user_supplied", null, null, null,
         List.of());
   }

   /** Concrete release note without explicit modules/scenarios. */
   public static RegressionInput releaseNoteOnly() {
      return new RegressionInput("regression-release", "支付模块 v2 升级", null, null, null,
         "release", List.of(), List.of(), List.of(), List.of(), "staging", "1.0.0",
         "user_supplied", null, null, null, List.of());
   }

   /** Concrete requirement change without explicit modules/scenarios. */
   public static RegressionInput requirementChangeOnly() {
      return new RegressionInput("regression-requirement", null,
         "退款状态机需求变更", null, null, "requirement", List.of(), List.of(),
         List.of(), List.of(), "staging", "1.0.0", "user_supplied", null, null, null,
         List.of());
   }

   /** Concrete Bug-fix description without explicit modules/scenarios or change type. */
   public static RegressionInput bugFixDescriptionOnly() {
      return new RegressionInput("regression-bugfix", null, null, null,
         "支付重复回调修复", null, List.of(), List.of(), List.of(), List.of(),
         "staging", "1.0.0", "user_supplied", null, null, null, List.of());
   }

   /** Two direct modules but only one explicit scenario: the other must still appear. */
   public static RegressionInput directModuleOmittedByScenarios() {
      List<RegressionScenario> scenarios = List.of(
         new RegressionScenario("支付", "重复回调", "修复重复回调",
            RegressionScenario.DIRECT, "验证重复回调只处理一次", null));
      return new RegressionInput(ANALYSIS_FLOW, null, null, null,
         "支付与退款幂等修复", "bug_fix", List.of("支付", "退款"), List.of(),
         scenarios, List.of(), "staging", "1.0.0", "user_supplied", null, null, null,
         List.of());
   }

   /** A non-payment scenario whose only risk-floor driver is a historical P0 match. */
   public static RegressionInput historicalP0NonPayment() {
      List<RegressionScenario> scenarios = List.of(
         new RegressionScenario("库存", "库存同步", "库存同步修复",
            RegressionScenario.DIRECT, "验证库存同步结果", null));
      List<HistoricalBug> bugs = List.of(
         new HistoricalBug("BUG-STOCK-P0", "库存同步丢失", "库存", "P0",
            List.of("库存同步"), List.of("库存")));
      return new RegressionInput("regression-history-floor", null, null, null,
         "库存同步修复", "bug_fix", List.of("库存"), List.of(), scenarios, bugs,
         "staging", "1.0.0", "user_supplied", null, null, null, List.of());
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
      link(main, report.analysisId(), report.reportDigest());
   }

   public static void recordAssociation(MainFlow main, String analysisId,
                                        String reportDigest) {
      link(main, analysisId, reportDigest);
   }

   public static void updateAssociation(MainFlow main, AnalysisReport report) {
      link(main, report.analysisId(), report.reportDigest());
   }

   private static void link(MainFlow main, String analysisId, String reportDigest) {
      try {
         new TestFlowService(projectRoot).linkRegression(main.flowId(), analysisId,
            reportDigest, "tester", "cli");
      } catch (io.karatelabs.ext.testflow.core.ApprovalRequiredException e) {
         throw new IllegalStateException(e.getMessage(), e);
      }
   }

   /**
    * Replaces the report document's own {@code analysisId} and rewrites the committed analysis
    * pointer digest consistently, simulating a schema-valid report at the canonical path whose
    * internal identity does not match the requested analysis id.
    */
   public static String rewriteReportAnalysisId(String analysisId, String forgedAnalysisId) {
      Workspace workspace = AnalysisReviewService.workspaceFor(projectRoot, analysisId);
      Path report = workspace.resolve("analyses/" + analysisId + "/report.json");
      Map<String, Object> document = readJson(report);
      document.put("analysisId", forgedAnalysisId);
      byte[] bytes = (Json.of(document).toStringPretty() + "\n")
         .getBytes(StandardCharsets.UTF_8);
      try {
         Files.write(report, bytes);
      } catch (java.io.IOException e) {
         throw new java.io.UncheckedIOException(e);
      }
      String digest = Sha256.a(bytes);
      new FlowStore(workspace).update(flow -> {
         Map<String, Object> data = new LinkedHashMap<>(flow.data());
         Map<String, Object> pointer = new LinkedHashMap<>();
         pointer.put("analysisId", analysisId);
         pointer.put("reportDigest", digest);
         pointer.put("jsonPath", "analyses/" + analysisId + "/report.json");
         pointer.put("markdownPath", "analyses/" + analysisId + "/report.md");
         data.put("analysis", pointer);
         return flow.withData(data);
      });
      return digest;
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

   /**
    * Replaces the persisted report JSON with a different schema-valid document while leaving the
    * analysis flow pointer untouched. Returns the new file digest.
    */
   public static String rewriteReportJson(String analysisId) {
      Path report = AnalysisReviewService.reportPath(projectRoot, analysisId);
      Map<String, Object> document = readJson(report);
      Map<String, Object> envelope = new LinkedHashMap<>(
         (Map<String, Object>) document.get("envelope"));
      envelope.put("version", "9.9.9-replaced");
      document.put("envelope", envelope);
      byte[] bytes = (Json.of(document).toStringPretty() + "\n")
         .getBytes(StandardCharsets.UTF_8);
      try {
         Files.write(report, bytes);
      } catch (java.io.IOException e) {
         throw new java.io.UncheckedIOException(e);
      }
      return Sha256.a(bytes);
   }

   /**
    * Simulates a crash after the pending marker and canonical/binding artifacts were written but
    * before the flow pointer commit: the durable binding is old, flow data is old, canonical is
    * new, and the marker records the original old binding digest.
    */
   public static void simulateStaleBindingWithPendingMarker(MainFlow main,
                                                            DesignBinding oldBinding,
                                                            String analysisId,
                                                            String reportDigest,
                                                            String newCanonicalSha) {
      oldBinding.write(main.workspace());
      updateData(main, data -> data.put("designBinding", oldBinding.toMap()));
      writePendingMarker(main, analysisId, reportDigest, oldBinding.canonicalSha256(),
         newCanonicalSha);
   }

   /**
    * Simulates a crash after the durable new binding was written but before the flow pointer was
    * committed: canonical and durable binding are new, flow data still names the old binding, and
    * the marker records the original old binding digest.
    */
   public static DesignBinding stageBindingWriteWithoutFlowCommit(MainFlow main,
                                                                   AnalysisReport report,
                                                                   String caseId) {
      DesignBinding oldBinding = DesignBinding.read(main.workspace());
      byte[] canonical = addCanonicalCandidateBytes(main, caseId);
      DesignBinding newBinding = DesignBinding.create(main.workspace(), main.approval(),
         "design-durable-" + caseId, canonical);
      newBinding.write(main.workspace());
      updateData(main, data -> data.put("designBinding", oldBinding.toMap()));
      writePendingMarker(main, report.analysisId(), report.reportDigest(),
         oldBinding.canonicalSha256(), Sha256.a(canonical));
      return newBinding;
   }

   /** Adds one valid candidate case to canonical and returns the new canonical bytes. */
   public static byte[] addCanonicalCandidateBytes(MainFlow main, String caseId) {
      Map<String, Object> canonical = readJson(
         main.workspace().resolve("design/canonical-cases.json"));
      List<Map<String, Object>> cases = new ArrayList<>(cases(canonical));
      cases.add(jsonMap(io.karatelabs.ext.testflow.design.CanonicalCaseFixtures
         .candidateCase(caseId)));
      canonical.put("cases", cases);
      byte[] bytes = (Json.of(canonical).toStringPretty() + "\n")
         .getBytes(StandardCharsets.UTF_8);
      main.workspace().replaceAtomic("design/canonical-cases.json", bytes);
      return bytes;
   }

   /** Adds a candidate and advances the durable binding + flow data to the new canonical. */
   public static DesignBinding addCanonicalCandidate(MainFlow main, String caseId) {
      byte[] canonical = addCanonicalCandidateBytes(main, caseId);
      DesignBinding binding = DesignBinding.create(main.workspace(), main.approval(),
         "design-" + caseId, canonical);
      binding.write(main.workspace());
      updateData(main, data -> data.put("designBinding", binding.toMap()));
      return binding;
   }

   public static void writePendingMarker(MainFlow main, String analysisId, String reportDigest,
                                         String oldCanonicalSha, String newCanonicalSha) {
      Map<String, Object> pending = new LinkedHashMap<>();
      pending.put("schema", RegressionScopeImporter.PENDING_SCHEMA);
      pending.put("analysisId", analysisId);
      pending.put("reportDigest", reportDigest);
      pending.put("requirementsApprovalId", main.approval().approvalId());
      pending.put("requirementsDigest", main.approval().digest());
      pending.put("oldCanonicalSha", oldCanonicalSha);
      pending.put("newCanonicalSha", newCanonicalSha);
      main.workspace().replaceAtomic(RegressionScopeImporter.PENDING_JSON,
         (Json.of(pending).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8));
   }

   public static Map<String, Object> readPendingMarker(MainFlow main) {
      return readJson(main.workspace().resolve(RegressionScopeImporter.PENDING_JSON));
   }

   @SuppressWarnings("unchecked")
   public static Map<String, Object> jsonMap(Object node) {
      return new LinkedHashMap<>(
         (Map<String, Object>) io.karatelabs.common.Json.parseStrict(node.toString()));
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
