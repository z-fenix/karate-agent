package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AssertionMapping;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.TraceLink;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * Maps approved canonical assertions to actual executed Web run evidence.
 *
 * <p>The approved case remains the oracle: the saved check must carry the exact stable
 * {@code @scenario=}/{@code @assertion=}/{@code @req=} ids and the run evidence must be bound to
 * the exact saved source bytes. An assertion is satisfied only by an executed
 * {@code kind=assertion} outcome with expected/actual evidence. Steps, clicks and locator actions
 * (even when labelled with an assertion id) are not assertions; a dry run, a digest mismatch or an
 * unfinished run leaves the approved ids missing.</p>
 */
public final class RobotEvidenceMapper {

   /** Evidence-backed mapping result. */
   public record Mapping(
      String scenarioStableId,
      String origin,
      boolean sourceBound,
      boolean dryRun,
      boolean targetReached,
      List<AssertionMapping> assertionMappings,
      List<String> missingAssertionIds,
      List<String> missingCriteria,
      List<String> executedAssertionIds
   ) {

      public Mapping {
         scenarioStableId = scenarioStableId == null ? "" : scenarioStableId;
         origin = origin == null ? "" : origin;
         assertionMappings = List.copyOf(assertionMappings);
         missingAssertionIds = List.copyOf(missingAssertionIds);
         missingCriteria = List.copyOf(missingCriteria);
         executedAssertionIds = List.copyOf(executedAssertionIds);
      }

      /** The first executed assertion mapping, or {@code null} when nothing executed. */
      public AssertionMapping primaryAssertionMapping() {
         return assertionMappings.isEmpty() ? null : assertionMappings.get(0);
      }

      /**
       * Technical mapping coverage only: every approved assertion and criterion has an executed,
       * source-bound outcome. It is not formal-run authorization; Task 4 must independently require
       * {@code origin=formal}, settled terminal evidence and complete selected units, so authoring
       * or recording evidence is never relabelled as formal.
       */
      public boolean complete() {
         return sourceBound && !dryRun && missingAssertionIds.isEmpty()
            && missingCriteria.isEmpty() && !assertionMappings.isEmpty();
      }
   }

   public Mapping map(CanonicalCase testCase, Path check, RunEvidence evidence) {
      Objects.requireNonNull(testCase, "testCase");
      Objects.requireNonNull(evidence, "evidence");

      List<WebBrowserChannel.Assertion> approved;
      List<String> criteria;
      try {
         approved = WebBrowserChannel.approvedAssertions(testCase);
         criteria = WebBrowserChannel.approvedCriteria(testCase);
      } catch (WebBrowserChannel.WebBlocked blocked) {
         throw new IllegalArgumentException(blocked.getMessage(), blocked);
      }

      byte[] bytes = check != null && Files.isRegularFile(check) ? read(check) : null;
      String source = bytes == null ? "" : new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
      WebBrowserChannel.SourceFacts facts;
      try {
         facts = WebBrowserChannel.inspectSource(source);
      } catch (WebBrowserChannel.WebBlocked blocked) {
         facts = new WebBrowserChannel.SourceFacts("", List.of(), List.of());
      }

      List<TraceLink> links = testCase.metadata().containsKey("traceLinks") ? TraceLink.forCase(testCase) : List.of();
      Map<String, Set<String>> criteriaByPlan = criteriaByPlanEntry(links, approved, criteria);
      boolean provenance = !criteriaByPlan.isEmpty() && provenanceValid(testCase, evidence, approved);
      boolean factsMatch = tagsMatch(facts.assertionIds(), WebBrowserChannel.assertionIds(approved), !links.isEmpty())
         && tagsMatch(facts.requirementCriteria(), criteria, !links.isEmpty());
      boolean sourceBound = bytes != null && evidence.sourceBoundTo(Sha256.a(bytes))
         && provenance && factsMatch
         && facts.scenarioStableId().equals(WebBrowserChannel.scenarioId(testCase));
      boolean executable = sourceBound && !evidence.dryRun();
      List<AssertionMapping> mappings = new ArrayList<>();
      List<String> missing = new ArrayList<>();
      Set<String> executedIds = new LinkedHashSet<>(evidence.executedAssertionIds());

      for (WebBrowserChannel.Assertion assertion : approved) {
         if (!executable || executedOutcome(evidence, assertion, facts.scenarioStableId()) == null) {
            missing.add(assertion.assertionId());
            continue;
         }
         for (String criterion : criteriaByPlan.get(assertion.planEntry())) {
            mappings.add(new AssertionMapping(assertion.assertionId(), facts.scenarioStableId(), criterion));
         }
      }
      Set<String> covered = new LinkedHashSet<>();
      for (AssertionMapping mapping : mappings) {
         covered.add(mapping.requirementCriterion());
      }
      List<String> missingCriteria = new ArrayList<>();
      for (String criterion : criteria) {
         if (!covered.contains(criterion)) {
            missingCriteria.add(criterion);
         }
      }

      return new Mapping(facts.scenarioStableId(), evidence.origin(), sourceBound,
         evidence.dryRun(), provenance && evidence.target().navigationReached(), mappings, missing,
         missingCriteria, new ArrayList<>(executedIds));
   }

   private static Map<String, Set<String>> criteriaByPlanEntry(List<TraceLink> links,
         List<WebBrowserChannel.Assertion> approved, List<String> criteria) {
      Map<String, Set<String>> result = new HashMap<>();
      if (!links.isEmpty()) {
         for (TraceLink link : links) {
            for (String entry : link.plannedAssertions()) {
               result.computeIfAbsent(entry, key -> new TreeSet<>()).add(link.requirementCriterion());
            }
         }
      } else if (criteria.size() == 1 || criteria.size() == approved.size()) {
         for (int i = 0; i < approved.size(); i++) {
            String criterion = criteria.size() == 1 ? criteria.getFirst() : criteria.get(i);
            result.put(approved.get(i).planEntry(), Set.of(criterion));
         }
      }
      return result;
   }

   private static boolean tagsMatch(List<String> saved, List<String> approved, boolean explicit) {
      return explicit ? Set.copyOf(saved).equals(Set.copyOf(approved)) : saved.equals(approved);
   }

   /**
    * Approved-case digest, exact target/provider, real settled clean-reset terminal state and
    * selected/executed unit coverage. A captured or simulated evaluation is not execution proof.
    */
   private static boolean provenanceValid(CanonicalCase testCase, RunEvidence evidence,
                                          List<WebBrowserChannel.Assertion> approved) {
      if (!AutomationManifest.caseDigest(testCase).equals(evidence.approvedCaseDigest())) {
         return false;
      }
      if (!testCase.metadataText("target").equals(evidence.target().url())
         || !evidence.target().url().equals(evidence.target().reachedUrl())) {
         return false;
      }
      String provider = evidence.target().provider().toLowerCase(java.util.Locale.ROOT);
      if (!java.util.Set.of("cdp", "w3c").contains(provider)
         || !evidence.target().navigationReached()) {
         return false;
      }
      if (!evidence.settled() || evidence.dryRun() || evidence.simulated()
         || evidence.modelInvoked() || !evidence.cleanReset()) {
         return false;
      }
      if (!RunEvidence.STATUS_PASSED.equals(evidence.terminalStatus())
         && !RunEvidence.STATUS_FAILED.equals(evidence.terminalStatus())) {
         return false;
      }
      if (evidence.selectedUnits().isEmpty() || evidence.executedUnits().isEmpty()) {
         return false;
      }
      String scenario = WebBrowserChannel.scenarioId(testCase);
      java.util.Set<String> selectedAssertions = new java.util.LinkedHashSet<>();
      for (RunEvidence.Unit unit : evidence.selectedUnits()) {
         if (!unit.selected() || !unit.caseId().equals(testCase.caseId())
            || !unit.scenarioStableId().equals(scenario)) {
            return false;
         }
         selectedAssertions.addAll(unit.assertionIds());
      }
      for (WebBrowserChannel.Assertion assertion : approved) {
         if (!selectedAssertions.contains(assertion.assertionId())) {
            return false;
         }
      }
      for (RunEvidence.Unit unit : evidence.executedUnits()) {
         if (!unit.executed() || !unit.caseId().equals(testCase.caseId())
            || !unit.scenarioStableId().equals(scenario)) {
            return false;
         }
      }
      return true;
   }

   private static RunEvidence.AssertionOutcome executedOutcome(RunEvidence evidence,
                                                               WebBrowserChannel.Assertion assertion,
                                                               String scenarioStableId) {
      String assertionId = assertion.assertionId();
      if (!coveredByExecutedUnit(evidence, assertionId)) {
         return null;
      }
      for (RunEvidence.AssertionOutcome outcome : evidence.assertions()) {
         if (!outcome.actualAssertion() || !outcome.assertionId().equals(assertionId)) {
            continue;
         }
         if (!outcome.caseId().equals(assertionCaseId(evidence))) {
            continue;
         }
         if (!outcome.scenarioStableId().equals(scenarioStableId)) {
            continue;
         }
         if (outcome.actual().isEmpty() || !assertion.expected().equals(outcome.expected())) {
            continue;
         }
         if (!consistentOutcome(outcome)) {
            continue;
         }
         if (RunEvidence.STATUS_PASSED.equals(evidence.terminalStatus())
            && !RunEvidence.STATUS_PASSED.equals(outcome.status())) {
            continue;
         }
         return outcome;
      }
      return null;
   }

   /**
    * An outcome's status must agree with its expected/actual evidence: a passed assertion has
    * expected == actual, a failed assertion does not, and a terminal passed run cannot carry a
    * failed executed assertion. The origin is retained on the mapping for Task 4.
    */
   private static boolean consistentOutcome(RunEvidence.AssertionOutcome outcome) {
      boolean equal = outcome.expected().equals(outcome.actual());
      if (RunEvidence.STATUS_PASSED.equals(outcome.status())) {
         return equal;
      }
      if (RunEvidence.STATUS_FAILED.equals(outcome.status())) {
         return !equal;
      }
      return false;
   }

   private static String assertionCaseId(RunEvidence evidence) {
      return evidence.selectedUnits().isEmpty() ? ""
         : evidence.selectedUnits().get(0).caseId();
   }

   private static boolean coveredByExecutedUnit(RunEvidence evidence, String assertionId) {
      for (RunEvidence.Unit unit : evidence.executedUnits()) {
         if (unit.executed() && unit.assertionIds().contains(assertionId)) {
            return true;
         }
      }
      return false;
   }

   private static byte[] read(Path check) {
      try {
         return Files.readAllBytes(check);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the saved Web check: " + check, e);
      }
   }
}
