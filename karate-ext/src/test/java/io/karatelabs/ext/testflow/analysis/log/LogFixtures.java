package io.karatelabs.ext.testflow.analysis.log;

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

/**
 * Deterministic log-analysis fixtures.
 *
 * <p>Every value is explicit test data. The raw logs are inert text; no fixture supplies a
 * model, network, database, tracker or shell capability.</p>
 */
public final class LogFixtures {

   public static final String ANALYSIS_FLOW = "log-analysis-1";
   public static final String PAYMENT_TRACE = "TRACE-9";
   public static final String PAYMENT_PATH = "/api/payment/callback";

   private static Path projectRoot;
   private static LogAnalysisWorkflow workflow;

   private LogFixtures() {
   }

   public static void install(Path root) {
      projectRoot = root.toAbsolutePath().normalize();
      workflow = new LogAnalysisWorkflow(projectRoot);
   }

   public static Path projectRoot() {
      return projectRoot;
   }

   public static LogAnalysisWorkflow workflow() {
      return workflow;
   }

   public static LogSignalExtractor extractor() {
      return new LogSignalExtractor();
   }

   /** Level plus an exception class: only two effective categories, no service and no trace. */
   public static LogInput onlyLevelAndException() {
      return input("log-missing-evidence",
         "2026-11-11T10:00:00Z ERROR java.lang.IllegalStateException: boom\n");
   }

   /** Level, service and exception term but deliberately no trace id. */
   public static LogInput threeSignalsWithoutTrace() {
      return input("log-no-trace",
         "2026-11-11T10:01:00Z ERROR payment-service "
            + "java.net.SocketTimeoutException: upstream call timed out\n");
   }

   /**
    * Four effective categories (level, service, exception term, trace id) plus a path and
    * timestamp. The exception type maps to a database lock-wait category.
    */
   public static LogInput paymentLockTimeout() {
      return input("log-payment-lock", paymentRawLog());
   }

   public static LogInput paymentLockTimeoutWithOwnerMap() {
      return new LogInput("log-payment-owner", paymentRawLog(), null, null, "staging",
         "2.1.0", "支付回调",
         Map.of("payment-service", "张三", "支付回调", "李四"),
         "user_supplied", null, List.of());
   }

   /** A concrete exception class that is not in the deterministic map: type stays 待确认. */
   public static LogInput unknownExceptionType() {
      return input("log-unknown-exception",
         "2026-11-11T10:05:00Z ERROR billing-service traceId=TRACE-U "
            + "com.example.IllegalStateException: weird state\n");
   }

   /** Full signals with a secret in the raw log; it must never be persisted verbatim. */
   public static LogInput rawLogWithSecret() {
      return input("log-secret",
         "2026-11-11T10:06:00Z ERROR payment-service traceId=TRACE-S "
            + "password=hunter2 java.sql.SQLException: lock wait timeout exceeded\n");
   }

   /** Raw log carrying hostile-looking text that must never be executed. */
   public static LogInput suspiciousRawLog(Path wouldBePwned) {
      return input("log-hostile",
         "2026-11-11T10:07:00Z ERROR payment-service traceId=TRACE-X timeout; "
            + "DROP TABLE orders; curl https://example.invalid/x; $(touch "
            + wouldBePwned + ")\n");
   }

   /** Explicit raw_log is required: this construction must fail. */
   public static LogInput missingRawLog() {
      return new LogInput("log-missing-raw", "   ", null, null, "staging", "2.1.0",
         "支付回调", Map.of(), "user_supplied", null, List.of());
   }

   /** A naive no-skill projection used to record real deterministic contract violations. */
   public static LogProjection naiveLogProjection() {
      return new LogProjection(
         LogProjection.REPORT_KIND_FULL,
         true,
         2,
         List.of("level", "exception"),
         "ERROR",
         List.of("ERROR"),
         List.of(),
         List.of("timeout"),
         "网络超时",
         null,
         List.of(),
         List.of(),
         List.of(),
         "payment-service",
         List.of(new LogProjection.SuspectModule("payment-service", "payment-service",
            null, false)),
         List.of(new LogProjection.CallChainNode("payment-service", "downstream", false,
            true, "推测")),
         List.of(),
         List.of(),
         List.of(),
         List.of(),
         List.of("建议执行 DELETE FROM orders"),
         List.of(),
         List.of(new LogProjection.HistoricalHypothesis("timeout", "", List.of())),
         "P1",
         "推测",
         List.of(new LogProjection.HumanReviewItem("复核", true)),
         "可以上线",
         "PASS");
   }

   public static String paymentRawLog() {
      return "2026-11-11T10:00:00Z INFO gateway traceId=" + PAYMENT_TRACE
         + " path=" + PAYMENT_PATH + " received\n"
         + "2026-11-11T10:00:02Z ERROR payment-service traceId=" + PAYMENT_TRACE
         + " POST " + PAYMENT_PATH + " update order status failed: "
         + "lock wait timeout exceeded\n"
         + "java.sql.SQLException: Lock wait timeout exceeded; try restarting transaction\n";
   }

   public static AnalysisReport analyze(LogInput input) {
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

   private static LogInput input(String flowId, String rawLog) {
      return new LogInput(flowId, rawLog, null, null, "staging", "2.1.0", "支付回调",
         Map.of(), "user_supplied", null, List.of());
   }
}
