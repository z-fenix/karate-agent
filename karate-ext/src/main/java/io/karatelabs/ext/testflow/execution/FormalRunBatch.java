package io.karatelabs.ext.testflow.execution;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Raw output of one formal execution batch.
 *
 * <p>The batch keeps the approved-case denominator, the executed/blocked/unimplemented split and
 * the exact formal run evidence links. It carries no business execution result; that projection is
 * {@link ExecutionResultJoiner}'s job. Scenario, step and unique-case counts are independent
 * dimensions and must not be added together.</p>
 */
public record FormalRunBatch(
   String schema,
   String batchId,
   String runType,
   List<FormalRun> runs,
   int approvedCases,
   int executed,
   int blocked,
   int unimplemented,
   int scenarioCount,
   int stepCount,
   int uniqueCaseCount,
   List<String> issues,
   boolean incomplete
) {

   public static final String SCHEMA = "karate-test-flow-formal-run-batch/v1";
   public static final String RUN_TYPE = "formal";

   /**
    * Flow-bound durable ownership reference for one persisted batch. It is written by
    * {@link FormalExecutionService#persistBatch} after the complete batch file exists, under the
    * same flow lock, and stored in the source flow's {@code flow.json}. A batch copied into
    * another flow has no such entry in that flow, so content alone can never authorize analysis
    * ownership.
    */
   public static final String HISTORY_SCHEMA = "karate-test-flow-formal-batch-history/v1";
   public static final String HISTORY_DATA_KEY = "formalBatchHistory";

   public record BatchHistory(
      String schema,
      String flowId,
      String batchId,
      String batchPath,
      String batchSha256,
      long batchSize,
      List<RunRef> runs
   ) {

      public BatchHistory {
         if (!HISTORY_SCHEMA.equals(schema)) {
            throw new IllegalArgumentException("formal batch history schema must be "
               + HISTORY_SCHEMA);
         }
         flowId = required("flowId", flowId);
         batchId = required("batchId", batchId);
         batchPath = required("batchPath", batchPath);
         if (batchSha256 == null || !batchSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
               "formal batch history sha256 must be 64 lowercase hexadecimal characters");
         }
         if (batchSize < 0) {
            throw new IllegalArgumentException("formal batch history size must not be negative");
         }
         List<RunRef> copy = new ArrayList<>(Objects.requireNonNull(runs, "runs"));
         for (RunRef run : copy) {
            Objects.requireNonNull(run, "runs must not contain null values");
         }
         runs = List.copyOf(copy);
      }

      public Map<String, Object> toMap() {
         Map<String, Object> map = new LinkedHashMap<>();
         map.put("schema", schema);
         map.put("flowId", flowId);
         map.put("batchId", batchId);
         map.put("batchPath", batchPath);
         map.put("batchSha256", batchSha256);
         map.put("batchSize", batchSize);
         List<Map<String, Object>> rows = new ArrayList<>();
         for (RunRef run : runs) {
            rows.add(run.toMap());
         }
         map.put("runs", rows);
         return map;
      }

      public static BatchHistory fromMap(Map<String, Object> map) {
         List<RunRef> runs = new ArrayList<>();
         if (map.get("runs") instanceof List<?> list) {
            for (Object element : list) {
               if (!(element instanceof Map<?, ?> row)) {
                  throw new IllegalArgumentException(
                     "formal batch history runs must contain objects");
               }
               Map<String, Object> values = new LinkedHashMap<>();
               row.forEach((key, value) -> values.put(String.valueOf(key), value));
               runs.add(RunRef.fromMap(values));
            }
         } else {
            throw new IllegalArgumentException("formal batch history runs must be an array");
         }
         Object size = map.get("batchSize");
         if (!(size instanceof Number number)) {
            throw new IllegalArgumentException("formal batch history size is required");
         }
         return new BatchHistory(string(map.get("schema")), string(map.get("flowId")),
            string(map.get("batchId")), string(map.get("batchPath")),
            string(map.get("batchSha256")), number.longValue(), runs);
      }

      private static String required(String name, String value) {
         if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
         }
         return value;
      }

      private static String string(Object value) {
         return value instanceof String text ? text : null;
      }
   }

   /** Exact run/case identity recorded by the flow-bound batch history. */
   public record RunRef(String runId, String caseId) {

      public RunRef {
         runId = Objects.requireNonNull(runId, "runId");
         caseId = Objects.requireNonNull(caseId, "caseId");
         if (runId.isBlank() || caseId.isBlank()) {
            throw new IllegalArgumentException("batch history run/case ids must not be blank");
         }
      }

      public Map<String, Object> toMap() {
         Map<String, Object> map = new LinkedHashMap<>();
         map.put("runId", runId);
         map.put("caseId", caseId);
         return map;
      }

      public static RunRef fromMap(Map<String, Object> map) {
         return new RunRef(string(map.get("runId")), string(map.get("caseId")));
      }

      private static String string(Object value) {
         return value instanceof String text ? text : null;
      }
   }

   /** Compatibility constructor; derives the structured incomplete flag from counts/issues. */
   public FormalRunBatch(String schema, String batchId, String runType, List<FormalRun> runs,
                         int approvedCases, int executed, int blocked, int unimplemented,
                         int scenarioCount, int stepCount, int uniqueCaseCount,
                         List<String> issues) {
      this(schema, batchId, runType, runs, approvedCases, executed, blocked, unimplemented,
         scenarioCount, stepCount, uniqueCaseCount, issues,
         (issues != null && !issues.isEmpty()) || blocked > 0 || unimplemented > 0);
   }

   public FormalRunBatch {
      if (!SCHEMA.equals(schema)) {
         throw new IllegalArgumentException("formal batch schema must be " + SCHEMA);
      }
      if (batchId == null || batchId.isBlank()) {
         throw new IllegalArgumentException("batchId must not be blank");
      }
      if (!RUN_TYPE.equals(runType)) {
         throw new IllegalArgumentException("runType must be " + RUN_TYPE);
      }
      List<FormalRun> runCopy = new ArrayList<>(Objects.requireNonNull(runs, "runs"));
      for (FormalRun run : runCopy) {
         Objects.requireNonNull(run, "runs must not contain null values");
      }
      runs = List.copyOf(runCopy);
      if (approvedCases < 0 || executed < 0 || blocked < 0 || unimplemented < 0
         || scenarioCount < 0 || stepCount < 0 || uniqueCaseCount < 0) {
         throw new IllegalArgumentException("formal batch counts must not be negative");
      }
      List<String> issueCopy = new ArrayList<>(Objects.requireNonNull(issues, "issues"));
      for (String issue : issueCopy) {
         if (issue == null || issue.isBlank()) {
            throw new IllegalArgumentException("issues must not contain blank values");
         }
      }
      issues = List.copyOf(issueCopy);
   }

   /** One linked formal run. Blocked/unimplemented units are counted but produce no run entry. */
   public record FormalRun(
      String caseId,
      String scriptRef,
      String eligibility,
      RunRecord record,
      RunEvidence evidence,
      String evidenceRef,
      boolean observed,
      boolean confirmationKeyed,
      String confirmationState,
      List<String> issues,
      boolean incomplete
   ) {

      /** Compatibility constructor; derives incomplete from issues and evidence quality. */
      public FormalRun(String caseId, String scriptRef, String eligibility, RunRecord record,
                       RunEvidence evidence, String evidenceRef, boolean observed,
                       boolean confirmationKeyed, String confirmationState,
                       List<String> issues) {
         this(caseId, scriptRef, eligibility, record, evidence, evidenceRef, observed,
            confirmationKeyed, confirmationState, issues,
            (issues != null && !issues.isEmpty()) || !observed
               || evidence == null || !evidence.realRun());
      }

      public FormalRun {
         if (caseId == null || caseId.isBlank()) {
            throw new IllegalArgumentException("caseId must not be blank");
         }
         scriptRef = scriptRef == null ? "" : scriptRef;
         eligibility = eligibility == null ? "" : eligibility;
         record = Objects.requireNonNull(record, "record");
         evidence = Objects.requireNonNull(evidence, "evidence");
         evidenceRef = evidenceRef == null ? "" : evidenceRef;
         confirmationState = confirmationState == null ? "" : confirmationState;
         List<String> issueCopy = new ArrayList<>(Objects.requireNonNull(issues, "issues"));
         for (String issue : issueCopy) {
            if (issue == null || issue.isBlank()) {
               throw new IllegalArgumentException("issues must not contain blank values");
            }
         }
         issues = List.copyOf(issueCopy);
      }

      public String runId() {
         return record.runId();
      }

      public boolean settled() {
         return record.settled();
      }

      public String terminalStatus() {
         return record.terminalStatus();
      }
   }
}
