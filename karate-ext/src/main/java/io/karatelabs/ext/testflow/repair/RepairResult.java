package io.karatelabs.ext.testflow.repair;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.diagnosis.FailureClassification;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Result of one bounded repair attempt or of its post-repair evidence completion.
 *
 * <p>An accepted repair is not the end of the flow. It carries the exact follow-ups that must
 * still happen before the repaired script can count: exact-saved-source Task 4 validation, new
 * Task 5 formal evidence, the complete formal-eligible suite regression, and disclosure of any
 * flaky or incomplete outcome. An authoring green alone can never complete these obligations, and
 * a repaired source digest creates a new formal confirmation key but never a fresh repair
 * budget.</p>
 */
public record RepairResult(
   String schema,
   String attemptId,
   String caseId,
   String scriptRef,
   String phase,
   String decision,
   boolean accepted,
   boolean complete,
   FailureClassification classification,
   List<ValidationIssue> issues,
   String beforeSourceDigest,
   String afterSourceDigest,
   String attemptRef,
   int repairsUsed,
   int repairsLimit,
   int repairsRemaining,
   List<String> followUps,
   List<String> disclosures,
   String validationStatus,
   String formalRunId,
   String formalTerminalStatus,
   String regressionBatchId,
   int regressionApprovedCases,
   int regressionExecuted,
   int regressionBlocked,
   int regressionUnimplemented,
   boolean regressionIncomplete
) {

   public static final String SCHEMA = "karate-test-flow-repair-result/v1";

   public static final String DECISION_ACCEPTED = "accepted";
   public static final String DECISION_REJECTED = "rejected";
   public static final String DECISION_BUDGET_EXCEEDED = "budget-exceeded";
   public static final String DECISION_COMPLETED = "completed";
   public static final String DECISION_COMPLETION_REJECTED = "completion-rejected";
   public static final Set<String> DECISIONS = Set.of(DECISION_ACCEPTED, DECISION_REJECTED,
      DECISION_BUDGET_EXCEEDED, DECISION_COMPLETED, DECISION_COMPLETION_REJECTED);

   public static final String FOLLOW_UP_VALIDATION = "task4.final-source-validation";
   public static final String FOLLOW_UP_FORMAL = "task5.new-formal-evidence";
   public static final String FOLLOW_UP_REGRESSION = "eligible-suite.regression";
   public static final String FOLLOW_UP_DISCLOSURE = "flaky-incomplete.disclosure";
   public static final List<String> ACCEPTED_FOLLOW_UPS = List.of(FOLLOW_UP_VALIDATION,
      FOLLOW_UP_FORMAL, FOLLOW_UP_REGRESSION, FOLLOW_UP_DISCLOSURE);

   private static final String DIGEST = "[0-9a-f]{64}";

   public RepairResult {
      if (!SCHEMA.equals(schema)) {
         throw new IllegalArgumentException("repair result schema must be " + SCHEMA);
      }
      attemptId = required("attemptId", attemptId);
      caseId = required("caseId", caseId);
      scriptRef = required("scriptRef", scriptRef);
      phase = required("phase", phase);
      if (decision == null || !DECISIONS.contains(decision)) {
         throw new IllegalArgumentException("decision must be one of " + DECISIONS);
      }
      classification = Objects.requireNonNull(classification, "classification");
      issues = copyIssues(issues);
      beforeSourceDigest = digest("beforeSourceDigest", beforeSourceDigest);
      afterSourceDigest = digest("afterSourceDigest", afterSourceDigest);
      attemptRef = text(attemptRef);
      if (repairsUsed < 0 || repairsLimit < 0 || repairsRemaining < 0) {
         throw new IllegalArgumentException("repair counts must not be negative");
      }
      followUps = copyStrings("followUps", followUps);
      disclosures = copyStrings("disclosures", disclosures);
      validationStatus = text(validationStatus);
      formalRunId = text(formalRunId);
      formalTerminalStatus = text(formalTerminalStatus);
      regressionBatchId = text(regressionBatchId);
      if (regressionApprovedCases < 0 || regressionExecuted < 0 || regressionBlocked < 0
         || regressionUnimplemented < 0) {
         throw new IllegalArgumentException("regression counts must not be negative");
      }
   }

   public List<String> codes() {
      return issues.stream().map(ValidationIssue::code).toList();
   }

   private static String required(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
      return value;
   }

   private static String text(String value) {
      return value == null ? "" : value;
   }

   private static String digest(String name, String value) {
      String text = text(value);
      if (!text.isEmpty() && !text.matches(DIGEST)) {
         throw new IllegalArgumentException(name + " must be 64 lowercase hexadecimal characters");
      }
      return text;
   }

   private static List<ValidationIssue> copyIssues(List<ValidationIssue> values) {
      List<ValidationIssue> copy = new ArrayList<>(Objects.requireNonNull(values, "issues"));
      for (ValidationIssue issue : copy) {
         Objects.requireNonNull(issue, "issues must not contain null values");
      }
      return List.copyOf(copy);
   }

   private static List<String> copyStrings(String name, List<String> values) {
      List<String> copy = new ArrayList<>(Objects.requireNonNull(values, name));
      for (String value : copy) {
         if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not contain blank values");
         }
      }
      return List.copyOf(copy);
   }
}
