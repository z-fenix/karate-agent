package io.karatelabs.ext.testflow.execution;

import java.util.ArrayList;
import java.util.List;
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
