package io.karatelabs.ext.testflow.execution;

import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Final-source technical validation over real settled run evidence.
 *
 * <p>The approved manifest is the contract: exact final {@code sourceDigest}, approved-case digest,
 * declared scenario units and assertion ids. The evidence must be a real, settled, clean-reset,
 * non-dry, non-simulated, non-model run of exactly those bytes that reached the explicit target.
 * A green result requires every declared unit and every approved assertion to have executed
 * passed expected/actual evidence. A product red is eligible for one formal confirmation only when
 * the failure lands on an approved assertion with expected/actual/failed-step evidence and no
 * script/environment classification. Neither result writes a business execution result.</p>
 *
 * <p><b>Product-red exception (eligibility only):</b> a failed step can abort later assertions in
 * the same scenario. A terminal failed run may therefore omit later approved assertion outcomes
 * in a scenario that contains a reliable failed approved assertion, but every declared scenario
 * unit must still be selected and executed. Missing approved assertions in any other executed
 * scenario are inconclusive. This red is only an eligibility signal for one formal confirmation
 * run: it writes no business failure or Bug, green still requires every approved assertion, and
 * the formal run owns the final classification. Scenario outlines and repeated source ids remain
 * fail-closed under the restricted source binding; outline support is not added here.</p>
 *
 * <p>The context-free public {@link #validate(AutomationManifest, RunEvidence)} never authorizes
 * eligibility; it returns {@code not-validated}. The authorized production route is
 * {@link #validateSaved(Workspace, CanonicalCase, AutomationManifest, RunEvidence)}, which binds
 * the current approved case, exact saved source bytes/digest and exact source mapping for every
 * supported protocol. REST {@code .feature} and desktop Web {@code .js} can acquire eligibility.
 * Conditional protocol sources re-enter exact source review but remain ineligible without a
 * channel-owned observation adapter; caller-supplied target/provider claims cannot replace it.
 * A REST {@code .feature} additionally requires the actual saved passing recomputed
 * technical-review artifact; unknown/mismatched shapes fail closed. No business result is
 * written.</p>
 */
public final class TechnicalValidationService {

   private static final Set<String> REAL_ORIGINS = Set.of(
      RunEvidence.ORIGIN_AUTHORING, RunEvidence.ORIGIN_RECORDING, RunEvidence.ORIGIN_FORMAL);
   private static final Set<String> FAILURE_CLASSIFICATIONS = Set.of(
      AutomationManifest.AUTOMATION_DEFECT, AutomationManifest.ENVIRONMENT_BLOCKER,
      AutomationManifest.REQUIREMENTS_REVIEW_REQUIRED, AutomationManifest.INCONCLUSIVE);
   private static final List<String> CLASSIFICATION_KEYS =
      List.of("failureClass", "failureClassification", "classification");

   /**
    * Context-free classification entry point retained for the required public API. It never
    * authorizes eligibility: without an exact Workspace + current approved case this returns
    * {@code not-validated}. Production validation must use
    * {@link #validateSaved(Workspace, CanonicalCase, AutomationManifest, RunEvidence)}.
    */
   public TechnicalValidation validate(AutomationManifest manifest, RunEvidence evidence) {
      Objects.requireNonNull(manifest, "manifest");
      if (AutomationManifest.NOT_IMPLEMENTED.equals(manifest.automationStatus())) {
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            List.of("manifest.notImplemented"));
      }
      return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
         List.of("context.required"));
   }

   /**
    * Pure evidence classification, package-private and used only after exact source/case
    * binding. It is not a public authorization path.
    */
   TechnicalValidation classify(AutomationManifest manifest, RunEvidence evidence) {
      Objects.requireNonNull(manifest, "manifest");
      if (AutomationManifest.NOT_IMPLEMENTED.equals(manifest.automationStatus())) {
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            List.of("manifest.notImplemented"));
      }
      if (evidence == null || absent(evidence)) {
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            List.of("evidence.empty"));
      }
      if (evidence.runId().isBlank()) {
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            List.of("evidence.runId"));
      }
      if (manifest.sourceDigest().isBlank()) {
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            List.of("source.required"));
      }
      if (!evidence.sourceDigest().equals(manifest.sourceDigest())) {
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            List.of("source.changed"));
      }
      if (!evidence.approvedCaseDigest().equals(manifest.approvedCaseDigest())) {
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            List.of("approved-case.changed"));
      }
      if (evidence.dryRun()) {
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            List.of("evidence.dry-run"));
      }
      if (!evidence.settled()) {
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            List.of("run.unsettled"));
      }
      if (evidence.simulated()) {
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            List.of("evidence.simulated"));
      }
      if (evidence.modelInvoked()) {
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            List.of("evidence.model"));
      }
      if (!evidence.cleanReset()) {
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            List.of("run.clean-reset"));
      }
      if (!REAL_ORIGINS.contains(evidence.origin())) {
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            List.of("evidence.origin"));
      }
      if (!RunEvidence.STATUS_PASSED.equals(evidence.terminalStatus())
         && !RunEvidence.STATUS_FAILED.equals(evidence.terminalStatus())) {
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            List.of("run.nonterminal"));
      }
      String qualifier = qualifier(evidence.attributes());
      if (!qualifier.isBlank()) {
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            List.of("evidence.qualifier." + qualifier));
      }
      if (manifest.assertionIds().isEmpty()) {
         return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
            List.of("assertion.none"));
      }
      if (manifest.scenarioStableIds().isEmpty()) {
         return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
            List.of("scenario.none"));
      }
      String classification = classification(evidence.attributes());
      if (classification != null) {
         if (FAILURE_CLASSIFICATIONS.contains(classification)) {
            return result(manifest, classification, false, evidence,
               List.of("classification." + classification));
         }
         return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
            List.of("classification.unrecognized"));
      }
      if (evidence.target().environment().isBlank()
         || evidence.target().provider().isBlank()) {
         return result(manifest, AutomationManifest.ENVIRONMENT_BLOCKER, false, evidence,
            List.of("environment.unavailable"));
      }
      if (!targetReached(evidence)) {
         return result(manifest, AutomationManifest.AUTOMATION_DEFECT, false, evidence,
            List.of("navigation.notReached"));
      }
      Set<String> selected = selectedScenarios(evidence);
      Set<String> executed = executedScenarios(evidence);
      if (selected.isEmpty() || executed.isEmpty()) {
         return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
            List.of("selection.zero"));
      }
      for (String scenarioId : manifest.scenarioStableIds()) {
         if (!selected.contains(scenarioId)) {
            return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
               List.of("unit.notSelected:" + scenarioId));
         }
         if (!executed.contains(scenarioId)) {
            return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
               List.of("unit.notExecuted:" + scenarioId));
         }
      }

      Set<String> approved = new LinkedHashSet<>(manifest.assertionIds());
      Map<String, List<RunEvidence.AssertionOutcome>> byId = new LinkedHashMap<>();
      for (RunEvidence.AssertionOutcome outcome : evidence.assertions()) {
         if (!outcome.actualAssertion()) {
            continue;
         }
         if (!approved.contains(outcome.assertionId())) {
            return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
               List.of("assertion.unapproved:" + outcome.assertionId()));
         }
         byId.computeIfAbsent(outcome.assertionId(), key -> new ArrayList<>()).add(outcome);
      }

      boolean anyFailed = false;
      for (String assertionId : approved) {
         List<RunEvidence.AssertionOutcome> outcomes =
            byId.getOrDefault(assertionId, List.of());
         if (outcomes.isEmpty()) {
            continue;
         }
         if (outcomes.size() > 1) {
            return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
               List.of("assertion.duplicate:" + assertionId));
         }
         RunEvidence.AssertionOutcome outcome = outcomes.get(0);
         if (!manifest.caseId().equals(outcome.caseId())
            || !manifest.scenarioStableIds().contains(outcome.scenarioStableId())) {
            return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
               List.of("assertion.foreign:" + assertionId));
         }
         if (RunEvidence.STATUS_PASSED.equals(outcome.status())) {
            if (outcome.expected().isBlank() || outcome.actual().isBlank()) {
               return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
                  List.of("assertion.expected:" + assertionId));
            }
            if (!outcome.expected().equals(outcome.actual())) {
               return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
                  List.of("assertion.expected-equals-actual:" + assertionId));
            }
         } else if (RunEvidence.STATUS_FAILED.equals(outcome.status())) {
            if (outcome.expected().isBlank() || outcome.actual().isBlank()) {
               return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
                  List.of("assertion.expected:" + assertionId));
            }
            if (outcome.failedStep().isBlank()) {
               return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
                  List.of("assertion.failed-step:" + assertionId));
            }
            if (outcome.expected().equals(outcome.actual())) {
               return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
                  List.of("assertion.expected-equals-actual:" + assertionId));
            }
            anyFailed = true;
         } else {
            return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
               List.of("assertion.status:" + assertionId));
         }
      }

      if (RunEvidence.STATUS_PASSED.equals(evidence.terminalStatus())) {
         if (anyFailed) {
            return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
               List.of("run.passedWithFailedAssertion"));
         }
         List<String> missing = missing(approved, byId);
         if (!missing.isEmpty()) {
            return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
               List.of("assertion.missing:" + missing.get(0)));
         }
         return result(manifest, AutomationManifest.VERIFIED_GREEN, true, evidence, List.of());
      }
      if (!anyFailed) {
         return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
            List.of("failure.unattributed"));
      }
      Set<String> failedScenarios = failedScenarios(approved, byId);
      for (String assertionId : approved) {
         if (byId.containsKey(assertionId)) {
            continue;
         }
         List<String> declaring = declaringScenarios(evidence, assertionId);
         if (declaring.isEmpty() || !failedScenarios.containsAll(declaring)) {
            return result(manifest, AutomationManifest.INCONCLUSIVE, false, evidence,
               List.of("assertion.missingInUnaffectedScenario:" + assertionId));
         }
      }
      return result(manifest, AutomationManifest.VALIDATED_PRODUCT_RED, true, evidence,
         List.of("approvedAssertion.red"));
   }

   /**
    * Production REST validation route: the exact saved passing technical-review artifact must
    * exist and be byte-identical to a recomputation over the approved case and exact saved source
    * before the pure evidence classification can run. Absent, stale or tampered review artifacts
    * are blocked; no caller-provided review claim is accepted.
    */
   public TechnicalValidation validateSaved(Workspace workspace, CanonicalCase approvedCase,
                                            AutomationManifest manifest, RunEvidence evidence) {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(approvedCase, "approvedCase");
      Objects.requireNonNull(manifest, "manifest");
      SourceBinding.Binding binding = SourceBinding.check(workspace, approvedCase, manifest);
      if (!binding.issues().isEmpty()) {
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            binding.issues());
      }
      if (binding.shape() == SourceBinding.Shape.REST_FEATURE) {
         try {
            SavedTechnicalReview.load(workspace, approvedCase, manifest);
         } catch (SavedTechnicalReview.ReviewUnavailableException e) {
            return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
               List.of(e.code()));
         } catch (RuntimeException e) {
            return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
               List.of("review.error"));
         }
      }
      TechnicalValidation validation = classify(manifest, evidence);
      if (binding.shape() == SourceBinding.Shape.PROTOCOL_FEATURE && validation.formalEligible()) {
         // There is no installed channel-owned observation adapter in the base TestFlow runner.
         // Well-shaped caller/provider claims must not manufacture real-provider conformance.
         return result(manifest, AutomationManifest.NOT_VALIDATED, false, evidence,
            List.of("protocol.observation-adapter-unavailable"));
      }
      return validation;
   }

   private static TechnicalValidation result(AutomationManifest manifest, String status,
                                             boolean formalEligible, RunEvidence evidence,
                                             List<String> issues) {
      Set<String> approved = new LinkedHashSet<>(manifest.assertionIds());
      List<String> executed = new ArrayList<>();
      List<String> missing = new ArrayList<>();
      if (evidence != null) {
         for (RunEvidence.AssertionOutcome outcome : evidence.assertions()) {
            if (outcome.actualAssertion() && approved.contains(outcome.assertionId())
               && !executed.contains(outcome.assertionId())) {
               executed.add(outcome.assertionId());
            }
         }
         for (String assertionId : approved) {
            if (!executed.contains(assertionId)) {
               missing.add(assertionId);
            }
         }
      } else {
         missing.addAll(approved);
      }
      String automationStatus = AutomationManifest.NOT_IMPLEMENTED
         .equals(manifest.automationStatus())
         ? AutomationManifest.NOT_IMPLEMENTED
         : (AutomationManifest.VERIFIED_GREEN.equals(status)
            ? AutomationManifest.VERIFIED : AutomationManifest.IMPLEMENTED);
      return new TechnicalValidation(status, automationStatus, formalEligible, null,
         evidence == null ? "" : evidence.runId(), evidence == null ? "" : evidence.origin(),
         evidence == null ? "" : evidence.sourceDigest(),
         evidence == null ? "" : evidence.approvedCaseDigest(),
         evidence != null && targetReached(evidence), executed, missing, issues);
   }

   private static List<String> missing(Set<String> approved,
                                       Map<String, List<RunEvidence.AssertionOutcome>> byId) {
      List<String> missing = new ArrayList<>();
      for (String assertionId : approved) {
         if (byId.getOrDefault(assertionId, List.of()).isEmpty()) {
            missing.add(assertionId);
         }
      }
      return missing;
   }

   private static Set<String> failedScenarios(Set<String> approved,
                                              Map<String, List<RunEvidence.AssertionOutcome>> byId) {
      Set<String> failed = new LinkedHashSet<>();
      for (List<RunEvidence.AssertionOutcome> outcomes : byId.values()) {
         for (RunEvidence.AssertionOutcome outcome : outcomes) {
            if (approved.contains(outcome.assertionId())
               && RunEvidence.STATUS_FAILED.equals(outcome.status())) {
               failed.add(outcome.scenarioStableId());
            }
         }
      }
      return failed;
   }

   private static List<String> declaringScenarios(RunEvidence evidence, String assertionId) {
      List<String> scenarios = new ArrayList<>();
      for (RunEvidence.Unit unit : evidence.selectedUnits()) {
         if (unit.selected() && unit.assertionIds().contains(assertionId)
            && !scenarios.contains(unit.scenarioStableId())) {
            scenarios.add(unit.scenarioStableId());
         }
      }
      return scenarios;
   }

   private static boolean absent(RunEvidence evidence) {
      return RunEvidence.STATUS_EMPTY.equals(evidence.terminalStatus())
         && evidence.runId().isBlank();
   }

   private static boolean targetReached(RunEvidence evidence) {
      RunEvidence.TargetEvidence target = evidence.target();
      return target.navigationReached() && !target.url().isBlank()
         && target.url().equals(target.reachedUrl());
   }

   private static Set<String> selectedScenarios(RunEvidence evidence) {
      Set<String> selected = new LinkedHashSet<>();
      for (RunEvidence.Unit unit : evidence.selectedUnits()) {
         if (unit.selected() && !unit.scenarioStableId().isBlank()) {
            selected.add(unit.scenarioStableId());
         }
      }
      return selected;
   }

   private static Set<String> executedScenarios(RunEvidence evidence) {
      Set<String> executed = new LinkedHashSet<>();
      for (RunEvidence.Unit unit : evidence.executedUnits()) {
         if (unit.executed() && !unit.scenarioStableId().isBlank()) {
            executed.add(unit.scenarioStableId());
         }
      }
      return executed;
   }

   private static String qualifier(Map<String, Object> attributes) {
      return RunQualifiers.qualifier(attributes);
   }

   private static String classification(Map<String, Object> attributes) {
      for (String key : CLASSIFICATION_KEYS) {
         Object value = attributes.get(key);
         if (value instanceof String text && !text.isBlank()) {
            return text.trim().toLowerCase(Locale.ROOT);
         }
      }
      return null;
   }
}
