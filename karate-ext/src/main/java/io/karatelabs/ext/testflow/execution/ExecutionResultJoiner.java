package io.karatelabs.ext.testflow.execution;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Joins formal execution history to the QA business execution result.
 *
 * <p>Only the latest complete settled terminal formal evidence controls. Authoring, dry-run and
 * diagnosis evidence is ignored for the business result. A real SUT/provider formal green with
 * every required scenario and assertion executed may become {@code 通过}; mockOnly/oracleOnly/
 * modelOnly green, missing provider proof and incomplete 1:N coverage stay {@code 待定}. A formal
 * red never writes a Bug: it becomes {@code 不通过} only with a fresh diagnosis classification
 * bound to that exact run, otherwise it stays {@code 待定} and marks that diagnosis is required.</p>
 */
public final class ExecutionResultJoiner {

   public static final String CLASSIFICATION_PRODUCT_DEFECT = "product-defect-candidate";
   public static final String CLASSIFICATION_AUTOMATION_DEFECT = "automation-defect";
   public static final String CLASSIFICATION_ENVIRONMENT = "environment-blocker";
   public static final String CLASSIFICATION_REQUIREMENTS = "requirements-review-required";
   public static final String CLASSIFICATION_INCONCLUSIVE = "inconclusive";

   public static final String QUALIFIER_MOCK = "mockOnly";
   public static final String QUALIFIER_ORACLE = "oracleOnly";
   public static final String QUALIFIER_MODEL = "modelOnly";

   private static final Set<String> CLASSIFICATIONS = Set.of(
      CLASSIFICATION_PRODUCT_DEFECT, CLASSIFICATION_AUTOMATION_DEFECT,
      CLASSIFICATION_ENVIRONMENT, CLASSIFICATION_REQUIREMENTS, CLASSIFICATION_INCONCLUSIVE);
   private static final Set<String> QUALIFIERS = Set.of(
      QUALIFIER_MOCK, QUALIFIER_ORACLE, QUALIFIER_MODEL);
   private static final List<String> QUALIFIER_KEYS = List.of(
      QUALIFIER_MOCK, QUALIFIER_ORACLE, QUALIFIER_MODEL);

   public CaseExecutionResult join(CaseExecutionHistory history) {
      Objects.requireNonNull(history, "history");

      RunEvidence latest = null;
      for (RunEvidence evidence : history.formalRuns()) {
         if (terminal(evidence)) {
            latest = evidence;
         }
      }
      if (latest == null) {
         return withoutCompleteFormal(history);
      }

      String qualifier = qualifier(latest);
      boolean real = realProvider(latest);
      List<String> issues = new ArrayList<>();
      if (!real) {
         issues.add(reasonNotReal(latest));
      }
      int scenarios = history.scenarioCount() > 0
         ? history.scenarioCount() : latest.selectedScenarioStableIds().size();
      int steps = history.stepCount() > 0
         ? history.stepCount() : executedAssertionCount(latest);
      int uniqueCases = history.uniqueCaseCount() > 0 ? history.uniqueCaseCount() : 1;

      if (RunEvidence.STATUS_PASSED.equals(latest.terminalStatus())) {
         List<String> verification = verification(latest, history);
         List<String> incomplete = incomplete(latest, history);
         issues.addAll(verification);
         issues.addAll(incomplete);
         if (!qualifier.isEmpty()) {
            return result(history, CaseExecutionResult.PENDING, RunEvidence.STATUS_PASSED,
               qualifier, latest, "", false, scenarios, steps, uniqueCases, issues);
         }
         if (!real) {
            return result(history, CaseExecutionResult.PENDING, RunEvidence.STATUS_PASSED, "",
               latest, "", false, scenarios, steps, uniqueCases, issues);
         }
         if (!verification.isEmpty() || !incomplete.isEmpty()) {
            return result(history, CaseExecutionResult.PENDING, RunEvidence.STATUS_PASSED, "",
               latest, "", false, scenarios, steps, uniqueCases, issues);
         }
         return result(history, CaseExecutionResult.PASS, RunEvidence.STATUS_PASSED, "", latest,
            "", false, scenarios, steps, uniqueCases, issues);
      }

      // latest.terminalStatus() is failed because terminal() accepted only passed/failed.
      String classification = history.formalFailureClassifications().get(latest.runId());
      List<String> verification = verification(latest, history);
      issues.addAll(verification);
      if (history.requiredAssertionIds().isEmpty()) {
         issues.add("required.assertion.mapping");
      }
      if (!qualifier.isEmpty()) {
         return result(history, CaseExecutionResult.PENDING, RunEvidence.STATUS_FAILED, qualifier,
            latest, classification == null ? "" : classification, false, scenarios, steps,
            uniqueCases, issues);
      }
      if (!real || !verification.isEmpty()) {
         return result(history, CaseExecutionResult.PENDING, RunEvidence.STATUS_FAILED, "",
            latest, classification == null ? "" : classification, false, scenarios, steps,
            uniqueCases, issues);
      }
      if (classification == null || classification.isBlank()) {
         issues.add("diagnosis.required:" + latest.runId());
         return result(history, CaseExecutionResult.PENDING, RunEvidence.STATUS_FAILED, "",
            latest, "", true, scenarios, steps, uniqueCases, issues);
      }
      String normalized = classification.trim().toLowerCase(Locale.ROOT);
      if (!CLASSIFICATIONS.contains(normalized)) {
         issues.add("diagnosis.unrecognized:" + classification);
         return result(history, CaseExecutionResult.PENDING, RunEvidence.STATUS_FAILED, "",
            latest, "", false, scenarios, steps, uniqueCases, issues);
      }
      if (CLASSIFICATION_PRODUCT_DEFECT.equals(normalized)) {
         if (!hasFailedApprovedAssertion(latest, history.requiredAssertionIds())) {
            issues.add("product-red.assertion-evidence");
            return result(history, CaseExecutionResult.PENDING, RunEvidence.STATUS_FAILED, "",
               latest, normalized, false, scenarios, steps, uniqueCases, issues);
         }
         return result(history, CaseExecutionResult.FAIL, RunEvidence.STATUS_FAILED, "", latest,
            normalized, false, scenarios, steps, uniqueCases, issues);
      }
      return result(history, CaseExecutionResult.PENDING, RunEvidence.STATUS_FAILED, "", latest,
         normalized, false, scenarios, steps, uniqueCases, issues);
   }

   private CaseExecutionResult withoutCompleteFormal(CaseExecutionHistory history) {
      RunEvidence last = history.formalRuns().isEmpty()
         ? null : history.formalRuns().get(history.formalRuns().size() - 1);
      int scenarios = history.scenarioCount() > 0 ? history.scenarioCount()
         : (last == null ? 0 : last.selectedScenarioStableIds().size());
      int steps = history.stepCount() > 0 ? history.stepCount()
         : (last == null ? 0 : executedAssertionCount(last));
      int uniqueCases = history.uniqueCaseCount() > 0 ? history.uniqueCaseCount()
         : (history.neverSelected() || history.dependencySkipped() ? 0 : 1);
      List<String> issues = new ArrayList<>();
      for (RunEvidence evidence : history.formalRuns()) {
         if (evidence.runId().isBlank()) {
            issues.add("runId.missing");
            break;
         }
      }
      String execution;
      String raw;
      if (history.dependencySkipped()) {
         execution = CaseExecutionResult.PENDING;
         raw = "skipped";
         issues.add("dependency.skipped");
      } else if (!history.formalRuns().isEmpty()) {
         execution = CaseExecutionResult.PENDING;
         raw = last == null || last.terminalStatus().isBlank()
            ? "unknown" : last.terminalStatus();
         issues.add("formal.incomplete:" + raw);
      } else {
         execution = CaseExecutionResult.NOT_RUN;
         raw = "not-run";
         issues.add(history.neverSelected() ? "case.never-selected" : "case.not-executed");
      }
      return new CaseExecutionResult(history.caseId(), execution, raw,
         last == null ? "" : qualifier(last), last == null ? "" : last.runId(),
         history.formalRuns().isEmpty() ? "" : "formal",
         last == null ? "" : last.sourceDigest(), "", false, scenarios, steps, uniqueCases,
         issues);
   }

   private CaseExecutionResult result(CaseExecutionHistory history, String execution,
                                      String raw, String qualifier, RunEvidence evidence,
                                      String classification, boolean diagnosisRequired,
                                      int scenarios, int steps, int uniqueCases,
                                      List<String> issues) {
      return new CaseExecutionResult(history.caseId(), execution, raw, qualifier,
         evidence == null ? "" : evidence.runId(), "formal",
         evidence == null ? "" : evidence.sourceDigest(), classification, diagnosisRequired,
         scenarios, steps, uniqueCases, issues);
   }

   private static boolean terminal(RunEvidence evidence) {
      return !evidence.runId().isBlank()
         && evidence.settled() && !evidence.dryRun() && !evidence.simulated()
         && (RunEvidence.STATUS_PASSED.equals(evidence.terminalStatus())
            || RunEvidence.STATUS_FAILED.equals(evidence.terminalStatus()));
   }

   private static boolean realProvider(RunEvidence evidence) {
      if (!RunEvidence.ORIGIN_FORMAL.equals(evidence.origin())) {
         return false;
      }
      if (!evidence.realRun() || evidence.modelInvoked()) {
         return false;
      }
      RunEvidence.TargetEvidence target = evidence.target();
      if (target.environment().isBlank() || target.provider().isBlank()
         || mockProvider(target.provider())) {
         return false;
      }
      return target.navigationReached() && !target.url().isBlank()
         && target.url().equals(target.reachedUrl());
   }

   private static String reasonNotReal(RunEvidence evidence) {
      if (!RunEvidence.ORIGIN_FORMAL.equals(evidence.origin())) {
         return "provider.origin:" + evidence.origin();
      }
      if (!evidence.realRun()) {
         return "provider.run-not-real";
      }
      if (evidence.modelInvoked()) {
         return "provider.model-invoked";
      }
      RunEvidence.TargetEvidence target = evidence.target();
      if (target.environment().isBlank()) {
         return "provider.environment-missing";
      }
      if (target.provider().isBlank() || mockProvider(target.provider())) {
         return "provider.provider-missing:" + target.provider();
      }
      if (!target.navigationReached() || target.url().isBlank()
         || !target.url().equals(target.reachedUrl())) {
         return "provider.target-not-reached";
      }
      return "provider.unverified";
   }

   private static String qualifier(RunEvidence evidence) {
      for (String key : QUALIFIER_KEYS) {
         if (truthy(evidence.attributes().get(key))) {
            return key;
         }
      }
      String declared = text(evidence.attributes().get("evidenceQualifier"));
      for (String key : QUALIFIERS) {
         if (key.equalsIgnoreCase(declared.trim())) {
            return key;
         }
      }
      String provider = lower(evidence.target().provider());
      String attributed = lower(text(evidence.attributes().get("provider")));
      String mock = mockQualifier(provider);
      if (!mock.isEmpty()) {
         return mock;
      }
      mock = mockQualifier(attributed);
      if (!mock.isEmpty()) {
         return mock;
      }
      if (evidence.modelInvoked()) {
         return QUALIFIER_MODEL;
      }
      return "";
   }

   private static String mockQualifier(String provider) {
      if (provider.contains("mock")) {
         return QUALIFIER_MOCK;
      }
      if (provider.contains("oracle")) {
         return QUALIFIER_ORACLE;
      }
      if (provider.contains("model")) {
         return QUALIFIER_MODEL;
      }
      return "";
   }

   private static boolean mockProvider(String provider) {
      return !mockQualifier(lower(provider)).isEmpty();
   }

   private static List<String> verification(RunEvidence evidence,
                                            CaseExecutionHistory history) {
      List<String> issues = new ArrayList<>();
      if (history.expectedSourceDigest().isBlank()) {
         issues.add("verification.source.missing");
      } else if (!history.expectedSourceDigest().equals(evidence.sourceDigest())) {
         issues.add("verification.source.mismatch");
      }
      if (history.expectedApprovedCaseDigest().isBlank()) {
         issues.add("verification.case.missing");
      } else if (!history.expectedApprovedCaseDigest().equals(
         evidence.approvedCaseDigest())) {
         issues.add("verification.case.mismatch");
      }
      return issues;
   }

   private static List<String> incomplete(RunEvidence evidence, CaseExecutionHistory history) {
      List<String> issues = new ArrayList<>();
      Set<String> selected = evidence.selectedScenarioStableIds();
      Set<String> executed = evidence.executedScenarioStableIds();
      if (history.requiredScenarioIds().isEmpty()) {
         issues.add("required.scenario.mapping");
         if (selected.isEmpty()) {
            issues.add("selection.zero");
         }
      } else {
         for (String scenarioId : history.requiredScenarioIds()) {
            if (!selected.contains(scenarioId)) {
               issues.add("scenario.missing:" + scenarioId);
            } else if (!executed.contains(scenarioId)) {
               issues.add("scenario.notExecuted:" + scenarioId);
            }
         }
      }
      for (RunEvidence.Unit unit : evidence.selectedUnits()) {
         if (unit.selected() && !unit.executed()) {
            issues.add("scenario.notExecuted:" + unit.scenarioStableId());
         }
      }

      Set<String> required = new LinkedHashSet<>(history.requiredAssertionIds());
      if (required.isEmpty()) {
         issues.add("required.assertion.mapping");
      }
      Map<String, List<RunEvidence.AssertionOutcome>> byId = byAssertion(evidence);
      for (String assertionId : required) {
         List<RunEvidence.AssertionOutcome> outcomes =
            byId.getOrDefault(assertionId, List.of());
         if (outcomes.isEmpty()) {
            issues.add("assertion.missing:" + assertionId);
            continue;
         }
         if (outcomes.size() > 1) {
            issues.add("assertion.duplicate:" + assertionId);
            continue;
         }
         RunEvidence.AssertionOutcome outcome = outcomes.get(0);
         if (!RunEvidence.STATUS_PASSED.equals(outcome.status())) {
            issues.add("assertion.notPassed:" + assertionId);
         } else if (outcome.expected().isBlank() || outcome.actual().isBlank()) {
            issues.add("assertion.expected:" + assertionId);
         } else if (!outcome.expected().equals(outcome.actual())) {
            issues.add("assertion.expected-equals-actual:" + assertionId);
         }
      }
      if (RunEvidence.STATUS_PASSED.equals(evidence.terminalStatus())) {
         for (RunEvidence.AssertionOutcome outcome : evidence.assertions()) {
            if (outcome.actualAssertion()
               && RunEvidence.STATUS_FAILED.equals(outcome.status())) {
               issues.add("passedWithFailedAssertion:" + outcome.assertionId());
            }
         }
      }
      return issues;
   }

   private static boolean hasFailedApprovedAssertion(RunEvidence evidence,
                                                      List<String> requiredAssertionIds) {
      Set<String> required = new LinkedHashSet<>(requiredAssertionIds);
      if (required.isEmpty()) {
         return false;
      }
      for (RunEvidence.AssertionOutcome outcome : evidence.assertions()) {
         if (!outcome.actualAssertion()
            || !RunEvidence.STATUS_FAILED.equals(outcome.status())) {
            continue;
         }
         if (outcome.expected().isBlank() || outcome.actual().isBlank()
            || outcome.failedStep().isBlank()) {
            continue;
         }
         if (outcome.expected().equals(outcome.actual())) {
            continue;
         }
         if (required.contains(outcome.assertionId())) {
            return true;
         }
      }
      return false;
   }
   private static Map<String, List<RunEvidence.AssertionOutcome>> byAssertion(
      RunEvidence evidence) {
      Map<String, List<RunEvidence.AssertionOutcome>> byId = new LinkedHashMap<>();
      for (RunEvidence.AssertionOutcome outcome : evidence.assertions()) {
         if (outcome.actualAssertion()) {
            byId.computeIfAbsent(outcome.assertionId(), key -> new ArrayList<>()).add(outcome);
         }
      }
      return byId;
   }

   private static int executedAssertionCount(RunEvidence evidence) {
      int count = 0;
      for (RunEvidence.AssertionOutcome outcome : evidence.assertions()) {
         if (outcome.actualAssertion()) {
            count++;
         }
      }
      return count;
   }

   private static boolean truthy(Object value) {
      return Boolean.TRUE.equals(value)
         || (value instanceof String text && "true".equalsIgnoreCase(text.trim()));
   }

   private static String text(Object value) {
      return value instanceof String text ? text : "";
   }

   private static String lower(String value) {
      return value == null ? "" : value.toLowerCase(Locale.ROOT);
   }
}
