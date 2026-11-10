package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AssertionMapping;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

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
      boolean sourceBound,
      boolean dryRun,
      boolean targetReached,
      List<AssertionMapping> assertionMappings,
      List<String> missingAssertionIds,
      List<String> executedAssertionIds
   ) {

      public Mapping {
         scenarioStableId = scenarioStableId == null ? "" : scenarioStableId;
         assertionMappings = List.copyOf(assertionMappings);
         missingAssertionIds = List.copyOf(missingAssertionIds);
         executedAssertionIds = List.copyOf(executedAssertionIds);
      }

      /** The first executed assertion mapping, or {@code null} when nothing executed. */
      public AssertionMapping primaryAssertionMapping() {
         return assertionMappings.isEmpty() ? null : assertionMappings.get(0);
      }

      public boolean complete() {
         return sourceBound && !dryRun && missingAssertionIds.isEmpty()
            && !assertionMappings.isEmpty();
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

      boolean sourceBound = bytes != null
         && evidence.sourceBoundTo(Sha256.a(bytes));
      boolean executable = sourceBound && !evidence.dryRun();
      List<AssertionMapping> mappings = new ArrayList<>();
      List<String> missing = new ArrayList<>();
      Set<String> executedIds = new LinkedHashSet<>(evidence.executedAssertionIds());

      for (int index = 0; index < approved.size(); index++) {
         WebBrowserChannel.Assertion assertion = approved.get(index);
         RunEvidence.AssertionOutcome outcome = executable
            ? executedOutcome(evidence, assertion.assertionId(), facts.scenarioStableId()) : null;
         if (outcome == null) {
            missing.add(assertion.assertionId());
            continue;
         }
         String criterion = criteria.get(Math.min(index, criteria.size() - 1));
         mappings.add(new AssertionMapping(assertion.assertionId(), facts.scenarioStableId(),
            criterion));
      }

      return new Mapping(facts.scenarioStableId(), sourceBound, evidence.dryRun(),
         evidence.target().navigationReached(), mappings, missing,
         new ArrayList<>(executedIds));
   }

   private static RunEvidence.AssertionOutcome executedOutcome(RunEvidence evidence,
                                                               String assertionId,
                                                               String scenarioStableId) {
      for (RunEvidence.AssertionOutcome outcome : evidence.assertions()) {
         if (!outcome.actualAssertion() || !outcome.assertionId().equals(assertionId)) {
            continue;
         }
         if (!outcome.scenarioStableId().isEmpty() && !scenarioStableId.isEmpty()
            && !outcome.scenarioStableId().equals(scenarioStableId)) {
            continue;
         }
         return outcome;
      }
      return null;
   }

   private static byte[] read(Path check) {
      try {
         return Files.readAllBytes(check);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the saved Web check: " + check, e);
      }
   }
}
