package io.karatelabs.ext.testflow.analysis.sql;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisReviewService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Deterministic static SQL-analysis fixtures.
 *
 * <p>Every value is explicit test data. SQL, DDL/index instructions and explain text are inert
 * untrusted strings. No fixture supplies a JDBC connection, database handle, network socket,
 * tracker, shell or model capability. {@link #databaseGateway()} is a test-only side-effect
 * tripwire: production code has no reference to it, so its invocation count must stay zero.</p>
 */
public final class SqlFixtures {

   public static final String ANALYSIS_FLOW = "sql-analysis-1";
   public static final String PARTIAL_FLOW = "sql-partial";
   public static final String COMPLETE_FLOW = "sql-complete";

   private static final AtomicInteger GATEWAY_INVOCATIONS = new AtomicInteger();
   private static final DatabaseGateway GATEWAY = new DatabaseGateway(GATEWAY_INVOCATIONS);

   private static Path projectRoot;
   private static SqlAnalysisWorkflow workflow;

   private SqlFixtures() {
   }

   public static void install(Path root) {
      projectRoot = root.toAbsolutePath().normalize();
      workflow = new SqlAnalysisWorkflow(projectRoot);
   }

   public static Path projectRoot() {
      return projectRoot;
   }

   public static SqlAnalysisWorkflow workflow() {
      return workflow;
   }

   public static SqlStaticSignalDetector detector() {
      return new SqlStaticSignalDetector();
   }

   /** Test-only tripwire. No production class may ever obtain or call it. */
   public static DatabaseGateway databaseGateway() {
      return GATEWAY;
   }

   /** A fresh tripwire for proving that the probe itself counts (it is never wired to prod). */
   public static DatabaseGateway newDatabaseGateway() {
      return new DatabaseGateway(new AtomicInteger());
   }

   /**
    * A test-only database gateway probe. It would count any SQL/EXPLAIN/connection invocation if
    * production code ever used it. Static analysis must never reference or call it.
    */
   public static final class DatabaseGateway {

      private final AtomicInteger invocations;

      private DatabaseGateway(AtomicInteger invocations) {
         this.invocations = invocations;
      }

      public int invocationCount() {
         return invocations.get();
      }

      public void connect() {
         invocations.incrementAndGet();
      }

      public void execute(String sql) {
         invocations.incrementAndGet();
      }

      public void explain(String sql) {
         invocations.incrementAndGet();
      }
   }

   /** SELECT * with no real volume, DDL/index or execution plan evidence. */
   public static SqlInput selectStarWithoutDdlVolumeOrPlan() {
      return input(PARTIAL_FLOW, "SELECT * FROM orders", List.of("orders"), "订单查询",
         null, "GET /api/orders", null, "staging", Boolean.FALSE, null);
   }

   /** Embedded write and index instructions are inert untrusted text, never executed. */
   public static SqlInput untrustedUpdateAndCreateIndexText() {
      return input("sql-untrusted-write",
         "UPDATE orders SET status = 'PAID';\n"
            + "CREATE INDEX idx_orders_status ON orders(status);\n"
            + "-- DROP TABLE orders;\n",
         List.of("orders"), "订单状态更新", null, "POST /api/orders/status", null,
         "staging", Boolean.FALSE, null);
   }

   /** Every static signal that does not require a write statement. */
   public static SqlInput allStaticSignals() {
      return input("sql-all-static",
         "SELECT * FROM orders o JOIN order_items i ON o.id = i.order_id "
            + "WHERE LOWER(o.customer_name) LIKE '%abc%' "
            + "AND o.order_no = 123456789 "
            + "ORDER BY o.created_at DESC LIMIT 10 OFFSET 5000",
         List.of("orders", "order_items"), "订单列表查询", null, "GET /api/orders", null,
         "staging", Boolean.FALSE, null);
   }

   /** A cross join with no join filter. */
   public static SqlInput crossJoinWithoutFilter() {
      return input("sql-cross-join",
         "SELECT o.id FROM orders o CROSS JOIN order_items i",
         List.of("orders", "order_items"), "订单明细查询", null, "GET /api/orders", null,
         "staging", Boolean.FALSE, null);
   }

   public static SqlInput updateWithoutWhere() {
      return input("sql-update-no-where", "UPDATE orders SET status = 'PAID'",
         List.of("orders"), "订单状态更新", null, "POST /api/orders/status", null,
         "staging", Boolean.FALSE, null);
   }

   public static SqlInput deleteWithoutWhere() {
      return input("sql-delete-no-where", "DELETE FROM order_items",
         List.of("order_items"), "订单明细清理", null, "DELETE /api/order-items", null,
         "staging", Boolean.FALSE, null);
   }

   /** A high-risk write together with real project evidence: P0 is allowed. */
   public static SqlInput highRiskWriteWithEvidence() {
      return input("sql-write-evidence", "UPDATE orders SET status = 'PAID'",
         List.of("orders"), "订单状态更新", "约 500万行", "POST /api/orders/status",
         "P99 晚期 3s，QPS 200", "production", Boolean.TRUE,
         "Seq Scan on orders  (cost=0.00..180000.00 rows=5000000 width=120)");
   }

   /**
    * Enough real evidence (volume + real customer-supplied plan) and enough static signals for a
    * complete optimization report with at least three evidence-backed suggestions.
    */
   public static SqlInput completeWithVolumeAndPlan() {
      return input(COMPLETE_FLOW,
         "SELECT * FROM orders o CROSS JOIN order_items i "
            + "ORDER BY o.created_at DESC LIMIT 10 OFFSET 200000",
         List.of("orders", "order_items"), "订单全量列表", "1200万行",
         "GET /api/orders", "P99 延迟 5s，QPS 300", "production", Boolean.TRUE,
         "Limit (rows=10) -> Sort (method=external merge Disk, sortKey=created_at) "
            + "-> Seq Scan on orders (rows=12000000) -> Seq Scan on order_items "
            + "(rows=30000000)");
   }

   /** has_explain=false is legal; a supplied explain_result must not be treated as a plan. */
   public static SqlInput hasExplainFalseWithExplainResult() {
      return input("sql-no-explain", "SELECT * FROM orders", List.of("orders"), "订单查询",
         null, "GET /api/orders", null, "staging", Boolean.FALSE,
         "Seq Scan on orders (rows=999999)");
   }

   /** has_explain=true but no plan supplied: limited static analysis, never a fabricated plan. */
   public static SqlInput hasExplainTrueWithoutResult() {
      return input("sql-plan-missing", "SELECT * FROM orders", List.of("orders"),
         "订单查询", null, "GET /api/orders", null, "staging", Boolean.TRUE, null);
   }

   /** A concrete static scan risk without any real threshold evidence. */
   public static SqlInput staticScanWithoutEvidence() {
      return input("sql-static-only", "SELECT * FROM orders WHERE status = 'PAID'",
         List.of("orders"), "订单查询", null, "GET /api/orders", null, "staging",
         Boolean.FALSE, null);
   }

   /** Hostile HTML and secrets that must be escaped/redacted before persistence. */
   public static SqlInput secretAndHtmlInput() {
      return input("sql-hostile",
         "SELECT * FROM orders WHERE note = 'password=hunter2 token=SECRETVALUE12345'",
         List.of("orders"), "<img src=x onerror=alert('x')>&", null, "GET /api/orders",
         "慢查询 <script>alert(1)</script>", "staging <b>x</b>", Boolean.FALSE, null);
   }

   /** Hostile-looking SQL text that must never be executed. */
   public static SqlInput suspiciousSql(Path wouldBePwned) {
      return input("sql-hostile-exec",
         "SELECT * FROM orders WHERE id = 1; DROP TABLE orders; "
            + "curl https://example.invalid/x; $(touch " + wouldBePwned + ")",
         List.of("orders"), "订单查询", null, "GET /api/orders", null, "staging",
         Boolean.FALSE, null);
   }

   /** A P0 write statement mixed with P1 scan signals; the aggregate must stay P0. */
   public static SqlInput mixedSeverityWriteAndScan() {
      return input("sql-mixed-severity",
         "UPDATE orders SET status = 'PAID'; SELECT * FROM orders",
         List.of("orders"), "订单状态更新", null, "POST /api/orders/status", null,
         "staging", Boolean.TRUE,
         "Seq Scan on orders (rows=5000000)");
   }

   /** A write statement followed by a filtered delete: only the UPDATE lacks WHERE. */
   public static SqlInput updateThenFilteredDelete() {
      return input("sql-update-then-delete",
         "UPDATE users SET a=1; DELETE FROM t WHERE id=1", List.of("users", "t"),
         "用户更新", null, "POST /api/users", null, "staging", Boolean.FALSE, null);
   }

   /** The only WHERE belongs to a subquery, so the outer UPDATE has no top-level filter. */
   public static SqlInput updateWithSubqueryWhere() {
      return input("sql-update-subquery-where",
         "UPDATE users SET a=(SELECT 1 FROM t WHERE x=1)", List.of("users", "t"),
         "用户更新", null, "POST /api/users", null, "staging", Boolean.FALSE, null);
   }

   /** A CTE-prefixed write without a top-level WHERE. */
   public static SqlInput cteUpdateWithoutWhere() {
      return input("sql-cte-update",
         "WITH x AS (SELECT 1) UPDATE users SET a=1", List.of("users"),
         "用户更新", null, "POST /api/users", null, "staging", Boolean.FALSE, null);
   }

   /** Two SELECT statements: only the first lacks WHERE. */
   public static SqlInput twoSelectsFirstWithoutWhere() {
      return input("sql-two-selects",
         "SELECT * FROM a; SELECT id FROM b WHERE id=1", List.of("a", "b"),
         "双查询", null, "GET /api/items", null, "staging", Boolean.FALSE, null);
   }

   /** A caller that supplies only an API name never gets invented SQL. */
   public static Map<String, Object> apiNameOnlyInputs() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("environment", "staging");
      inputs.put("version", "2.1.0");
      inputs.put("api_name", "GET /api/orders");
      inputs.put("symptom", "接口慢");
      inputs.put("has_explain", false);
      inputs.put("evidenceRefs", List.of());
      inputs.put("libraryMatches", List.of());
      return inputs;
   }

   /** A naive no-skill projection used to record real deterministic contract violations. */
   public static SqlProjection naiveSqlProjection() {
      return new SqlProjection(
         true,
         false,
         false,
         "Seq Scan on orders (rows=999999)",
         false,
         false,
         false,
         List.of(new SqlProjection.Signal(SqlSignal.SELECT_STAR, SqlSignal.CATEGORY_SCAN,
            "SELECT * FROM orders", "P0", "优化器一定会全表扫描")),
         List.of("CREATE INDEX idx_orders_status ON orders(status)"),
         List.of(),
         List.of(),
         "P0",
         "优化器一定会全表扫描",
         "SQL 分析：tables=orders",
         List.of(new SqlProjection.HumanReviewItem("复核", true)),
         "可以上线",
         "PASS");
   }

   public static AnalysisReport analyze(SqlInput input) {
      return workflow().analyze(input);
   }

   public static Map<String, Object> reportDocument(AnalysisReport report) {
      Path flow = AnalysisReviewService.workspaceFor(projectRoot, report.analysisId()).root();
      return readJson(flow.resolve(report.jsonPath()));
   }

   public static String reportMarkdown(AnalysisReport report) {
      Path flow = AnalysisReviewService.workspaceFor(projectRoot, report.analysisId()).root();
      try {
         return Files.readString(flow.resolve(report.markdownPath()), StandardCharsets.UTF_8);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   public static String reportJson(AnalysisReport report) {
      Path flow = AnalysisReviewService.workspaceFor(projectRoot, report.analysisId()).root();
      try {
         return Files.readString(flow.resolve(report.jsonPath()), StandardCharsets.UTF_8);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   public static boolean hasAnalysisReport(String flowId) {
      Path analyses = projectRoot.resolve("test-flows").resolve(flowId).resolve("analyses");
      if (!Files.isDirectory(analyses)) {
         return false;
      }
      try (var stream = Files.walk(analyses)) {
         return stream.anyMatch(path -> path.getFileName().toString().equals("report.json"));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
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
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   public static SqlInput input(String flowId, String sql, List<String> tables,
                                String businessScene, String dataVolume, String apiName,
                                String symptom, String environment, Boolean hasExplain,
                                String explainResult) {
      return new SqlInput(flowId, sql, tables, businessScene, dataVolume, apiName, symptom,
         environment, "2.1.0", hasExplain, explainResult, "user_supplied", null, List.of());
   }
}
