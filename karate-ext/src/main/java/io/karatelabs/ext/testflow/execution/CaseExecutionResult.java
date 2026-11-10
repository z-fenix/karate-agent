package io.karatelabs.ext.testflow.execution;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Business execution result for one approved case.
 *
 * <p>{@code executionResult} is one of the four QA contract values. {@code rawStatus} keeps the
 * runner-level status separate, and {@code evidenceQualifier} discloses mockOnly/oracleOnly/
 * modelOnly green or red that cannot become a real business pass/failure. Formal red does not
 * create a Bug here; it only reports the fresh Task 6 classification when one is available and
 * otherwise marks {@code diagnosisRequired}. Scenario, step and unique-case counts are separate
 * dimensions.</p>
 */
public record CaseExecutionResult(
   String caseId,
   String executionResult,
   String rawStatus,
   String evidenceQualifier,
   String runId,
   String runType,
   String sourceDigest,
   String failureClassification,
   boolean diagnosisRequired,
   int scenarioCount,
   int stepCount,
   int uniqueCaseCount,
   List<String> issues
) {

   public static final String PASS = "通过";
   public static final String FAIL = "不通过";
   public static final String PENDING = "待定";
   public static final String NOT_RUN = "未执行";

   public static final Set<String> RESULTS = Set.of(PASS, FAIL, PENDING, NOT_RUN);

   public CaseExecutionResult {
      if (caseId == null || caseId.isBlank()) {
         throw new IllegalArgumentException("caseId must not be blank");
      }
      if (!RESULTS.contains(executionResult)) {
         throw new IllegalArgumentException("executionResult must be one of " + RESULTS);
      }
      if (rawStatus == null || rawStatus.isBlank()) {
         throw new IllegalArgumentException("rawStatus must not be blank");
      }
      evidenceQualifier = evidenceQualifier == null ? "" : evidenceQualifier;
      runId = runId == null ? "" : runId;
      runType = runType == null ? "" : runType;
      sourceDigest = sourceDigest == null ? "" : sourceDigest;
      failureClassification = failureClassification == null ? "" : failureClassification;
      if (scenarioCount < 0 || stepCount < 0 || uniqueCaseCount < 0) {
         throw new IllegalArgumentException("result counts must not be negative");
      }
      List<String> issueCopy = new ArrayList<>(Objects.requireNonNull(issues, "issues"));
      for (String issue : issueCopy) {
         if (issue == null || issue.isBlank()) {
            throw new IllegalArgumentException("issues must not contain blank values");
         }
      }
      issues = List.copyOf(issueCopy);
   }
}
