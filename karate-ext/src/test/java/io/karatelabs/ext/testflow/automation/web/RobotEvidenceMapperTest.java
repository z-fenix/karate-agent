package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.ext.testflow.execution.RunEvidence;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Web assertion mapping requires actually executed assertion evidence bound to the exact saved
 * source, approved case digest, target/provider and selected/executed units.
 */
public class RobotEvidenceMapperTest {

   private final RobotEvidenceMapper mapper = new RobotEvidenceMapper();

   @Test
   public void stepOnlyLocatorEvidenceLeavesEveryApprovedAssertionMissing() {
      RobotEvidenceMapper.Mapping mapping = mapper.map(WebFixtures.approvedCase(),
         WebFixtures.stepOnlyCheck(), WebFixtures.greenRun());

      assertTrue(mapping.missingAssertionIds().contains(WebFixtures.ASSERTION_1));
      assertTrue(mapping.missingAssertionIds().contains(WebFixtures.ASSERTION_2));
      assertTrue(mapping.assertionMappings().isEmpty());
      assertTrue(mapping.targetReached());
   }

   @Test
   public void executedAssertionsMapToTheApprovedCaseAndCriteria() {
      RobotEvidenceMapper.Mapping mapping = mapper.map(WebFixtures.approvedCase(),
         WebFixtures.realCheck(), WebFixtures.executedGreenRun());

      assertTrue(mapping.missingAssertionIds().isEmpty());
      assertTrue(mapping.sourceBound());
      assertTrue(mapping.targetReached());
      assertTrue(mapping.complete());
      assertEquals(2, mapping.assertionMappings().size());
      assertEquals(WebFixtures.SCENARIO_ID, mapping.scenarioStableId());
      assertEquals(WebFixtures.ASSERTION_1, mapping.assertionMappings().get(0).assertionId());
      assertEquals(WebFixtures.CRITERION_1,
         mapping.assertionMappings().get(0).requirementCriterion());
      assertEquals(WebFixtures.ASSERTION_2, mapping.assertionMappings().get(1).assertionId());
      assertEquals(WebFixtures.CRITERION_2,
         mapping.assertionMappings().get(1).requirementCriterion());
   }

   @Test
   public void dryRunNeverSatisfiesAnAssertion() {
      RobotEvidenceMapper.Mapping mapping = mapper.map(WebFixtures.approvedCase(),
         WebFixtures.realCheck(), WebFixtures.dryRun());

      assertTrue(mapping.dryRun());
      assertTrue(mapping.missingAssertionIds().contains(WebFixtures.ASSERTION_1));
      assertTrue(mapping.missingAssertionIds().contains(WebFixtures.ASSERTION_2));
   }

   @Test
   public void evidenceForDifferentBytesIsNotSourceBound() {
      RobotEvidenceMapper.Mapping mapping = mapper.map(WebFixtures.approvedCase(),
         WebFixtures.realCheck(), WebFixtures.digestMismatchRun());

      assertFalse(mapping.sourceBound());
      assertTrue(mapping.missingAssertionIds().contains(WebFixtures.ASSERTION_1));
      assertTrue(mapping.missingAssertionIds().contains(WebFixtures.ASSERTION_2));
   }

   @Test
   public void anExecutedLocatorStepIsStillNotAnAssertion() {
      RobotEvidenceMapper.Mapping mapping = mapper.map(WebFixtures.approvedCase(),
         WebFixtures.realCheck(), WebFixtures.locatorOnlyRun());

      assertTrue(mapping.missingAssertionIds().contains(WebFixtures.ASSERTION_1));
      assertTrue(mapping.missingAssertionIds().contains(WebFixtures.ASSERTION_2));
   }

   @Test
   public void failedExecutedAssertionStillMapsWithExpectedAndActualEvidence() {
      RobotEvidenceMapper.Mapping mapping = mapper.map(WebFixtures.approvedCase(),
         WebFixtures.realCheck(), WebFixtures.productRedRun());

      assertTrue(mapping.sourceBound());
      assertTrue(mapping.assertionMappings().stream().anyMatch(value ->
         value.assertionId().equals(WebFixtures.ASSERTION_1)));
      assertTrue(mapping.missingAssertionIds().contains(WebFixtures.ASSERTION_2));
   }

   @Test
   public void wrongApprovedCaseDigestTargetProviderOrUnitsIsNeverComplete() {
      RunEvidence base = WebFixtures.executedGreenRun();
      RobotEvidenceMapper.Mapping wrongDigest = mapper.map(WebFixtures.approvedCase(),
         WebFixtures.realCheck(), copy(base, base.origin(), base.terminalStatus(), base.settled(),
            base.cleanReset(), base.simulated(), "a".repeat(64), base.target(),
            base.selectedUnits(), base.executedUnits()));
      assertFalse(wrongDigest.complete());

      RobotEvidenceMapper.Mapping wrongTarget = mapper.map(WebFixtures.approvedCase(),
         WebFixtures.realCheck(), copy(base, base.origin(), base.terminalStatus(), base.settled(),
            base.cleanReset(), base.simulated(), base.approvedCaseDigest(),
            new RunEvidence.TargetEvidence("staging", "https://evil.example.test/x", "appium",
               false, "", ""), base.selectedUnits(), base.executedUnits()));
      assertFalse(wrongTarget.complete());
      assertFalse(wrongTarget.targetReached());

      RobotEvidenceMapper.Mapping noUnits = mapper.map(WebFixtures.approvedCase(),
         WebFixtures.realCheck(), copy(base, base.origin(), base.terminalStatus(), base.settled(),
            base.cleanReset(), base.simulated(), base.approvedCaseDigest(), base.target(),
            List.of(), List.of()));
      assertFalse(noUnits.complete());
   }

   @Test
   public void unfinishedOrSimulatedRunsAreNotSourceBound() {
      RunEvidence base = WebFixtures.executedGreenRun();
      for (String terminal : List.of(RunEvidence.STATUS_STOPPED, RunEvidence.STATUS_INTERRUPTED,
         RunEvidence.STATUS_UNKNOWN, RunEvidence.STATUS_BLOCKED, RunEvidence.STATUS_CAPTURED)) {
         RunEvidence evidence = copy(base, RunEvidence.ORIGIN_AUTHORING, terminal, true, true,
            false, base.approvedCaseDigest(), base.target(), base.selectedUnits(),
            base.executedUnits());
         assertFalse("terminal " + terminal, mapper.map(WebFixtures.approvedCase(),
            WebFixtures.realCheck(), evidence).complete());
      }
      RunEvidence simulated = copy(base, RunEvidence.ORIGIN_CAPTURED, base.terminalStatus(),
         false, false, true, base.approvedCaseDigest(), base.target(), base.selectedUnits(),
         base.executedUnits());
      assertFalse(mapper.map(WebFixtures.approvedCase(), WebFixtures.realCheck(), simulated)
         .sourceBound());
   }

   @Test
   public void primaryMappingContractIsNullWhenNothingExecuted() {
      RobotEvidenceMapper.Mapping mapping = mapper.map(WebFixtures.approvedCase(),
         WebFixtures.stepOnlyCheck(), WebFixtures.greenRun());
      assertNull(mapping.primaryAssertionMapping());
      assertFalse(mapping.complete());
   }

   @Test
   public void foreignUnitsModelInvocationOrWrongReachedUrlIsNotComplete() {
      RunEvidence base = WebFixtures.executedGreenRun();
      RunEvidence foreignUnit = copyWithUnits(base,
         List.of(unit("OTHER-CASE", "OTHER-main")),
         List.of(unit("OTHER-CASE", "OTHER-main")));
      assertFalse(mapper.map(WebFixtures.approvedCase(), WebFixtures.realCheck(), foreignUnit)
         .complete());

      RunEvidence modeled = new RunEvidence(base.schema(), base.runId(), base.origin(),
         base.mode(), base.terminalStatus(), base.settled(), base.dryRun(), true,
         base.cleanReset(), base.simulated(), base.sourceDigest(), base.approvedCaseDigest(),
         base.target(), base.selectedUnits(), base.executedUnits(), base.assertions(),
         base.artifacts(), base.attributes());
      assertFalse(mapper.map(WebFixtures.approvedCase(), WebFixtures.realCheck(), modeled)
         .complete());

      RunEvidence wrongReached = copy(base, base.origin(), base.terminalStatus(), base.settled(),
         base.cleanReset(), base.simulated(), base.approvedCaseDigest(),
         new RunEvidence.TargetEvidence("staging", WebFixtures.PAGE_URL, "cdp", true,
            "https://evil.example.test/x", "Evil"),
         base.selectedUnits(), base.executedUnits());
      assertFalse(mapper.map(WebFixtures.approvedCase(), WebFixtures.realCheck(), wrongReached)
         .complete());
   }

   @Test
   public void outcomeExpectedMustEqualTheApprovedOracle() {
      RunEvidence base = WebFixtures.executedGreenRun();
      RunEvidence wrongExpected = new RunEvidence(base.schema(), base.runId(), base.origin(),
         base.mode(), base.terminalStatus(), base.settled(), base.dryRun(),
         base.modelInvoked(), base.cleanReset(), base.simulated(), base.sourceDigest(),
         base.approvedCaseDigest(), base.target(), base.selectedUnits(),
         base.executedUnits(), List.of(
            new RunEvidence.AssertionOutcome(WebFixtures.ASSERTION_1, WebFixtures.CASE_ID,
               WebFixtures.SCENARIO_ID, RunEvidence.KIND_ASSERTION, RunEvidence.STATUS_PASSED,
               true, "Wrong", "Wrong", "", ""),
            new RunEvidence.AssertionOutcome(WebFixtures.ASSERTION_2, WebFixtures.CASE_ID,
               WebFixtures.SCENARIO_ID, RunEvidence.KIND_ASSERTION, RunEvidence.STATUS_PASSED,
               true, WebFixtures.EXPECTED_2, WebFixtures.EXPECTED_2, "", "")),
         base.artifacts(), base.attributes());

      RobotEvidenceMapper.Mapping mapping = mapper.map(WebFixtures.approvedCase(),
         WebFixtures.realCheck(), wrongExpected);

      assertFalse(mapping.complete());
      assertTrue(mapping.missingAssertionIds().contains(WebFixtures.ASSERTION_1));
   }

   @Test
   public void oneCriterionCanCoverTwoAssertions() {
      io.karatelabs.ext.testflow.design.CanonicalCase oneCriterion =
         WebFixtures.withMetadata(WebFixtures.approvedCase(),
            java.util.Map.of("requirementCriteria", List.of(WebFixtures.CRITERION_1)));
      RunEvidence base = WebFixtures.executedGreenRun();
      RunEvidence evidence = copy(base, base.origin(), base.terminalStatus(), base.settled(),
         base.cleanReset(), base.simulated(),
         io.karatelabs.ext.testflow.automation.AutomationManifest.caseDigest(oneCriterion),
         base.target(), base.selectedUnits(), base.executedUnits());
      try {
         evidence = new RunEvidence(evidence.schema(), evidence.runId(), evidence.origin(),
            evidence.mode(), evidence.terminalStatus(), evidence.settled(), evidence.dryRun(),
            evidence.modelInvoked(), evidence.cleanReset(), evidence.simulated(),
            io.karatelabs.ext.common.Sha256.a(
               java.nio.file.Files.readAllBytes(WebFixtures.oneCriterionCheck())),
            evidence.approvedCaseDigest(), evidence.target(), evidence.selectedUnits(),
            evidence.executedUnits(), evidence.assertions(), evidence.artifacts(),
            evidence.attributes());
      } catch (java.io.IOException e) {
         throw new IllegalStateException(e);
      }

      RobotEvidenceMapper.Mapping mapping = mapper.map(oneCriterion,
         WebFixtures.oneCriterionCheck(), evidence);

      assertTrue(mapping.complete());
      assertEquals(2, mapping.assertionMappings().size());
      assertEquals(WebFixtures.CRITERION_1,
         mapping.assertionMappings().get(0).requirementCriterion());
      assertEquals(WebFixtures.CRITERION_1,
         mapping.assertionMappings().get(1).requirementCriterion());
      assertTrue(mapping.missingCriteria().isEmpty());
   }

   @Test
   public void outcomeCaseAndActualMustMatchTheApprovedEvidence() {
      RunEvidence base = WebFixtures.executedGreenRun();
      RunEvidence foreignCase = new RunEvidence(base.schema(), base.runId(), base.origin(),
         base.mode(), base.terminalStatus(), base.settled(), base.dryRun(),
         base.modelInvoked(), base.cleanReset(), base.simulated(), base.sourceDigest(),
         base.approvedCaseDigest(), base.target(), base.selectedUnits(), base.executedUnits(),
         List.of(
            new RunEvidence.AssertionOutcome(WebFixtures.ASSERTION_1, "OTHER-CASE",
               WebFixtures.SCENARIO_ID, RunEvidence.KIND_ASSERTION,
               RunEvidence.STATUS_PASSED, true, WebFixtures.EXPECTED_1,
               WebFixtures.EXPECTED_1, "", ""),
            new RunEvidence.AssertionOutcome(WebFixtures.ASSERTION_2, WebFixtures.CASE_ID,
               WebFixtures.SCENARIO_ID, RunEvidence.KIND_ASSERTION,
               RunEvidence.STATUS_PASSED, true, WebFixtures.EXPECTED_2,
               WebFixtures.EXPECTED_2, "", "")),
         base.artifacts(), base.attributes());
      assertFalse(mapper.map(WebFixtures.approvedCase(), WebFixtures.realCheck(), foreignCase)
         .complete());

      RunEvidence emptyActual = new RunEvidence(base.schema(), base.runId(), base.origin(),
         base.mode(), base.terminalStatus(), base.settled(), base.dryRun(),
         base.modelInvoked(), base.cleanReset(), base.simulated(), base.sourceDigest(),
         base.approvedCaseDigest(), base.target(), base.selectedUnits(), base.executedUnits(),
         List.of(
            new RunEvidence.AssertionOutcome(WebFixtures.ASSERTION_1, WebFixtures.CASE_ID,
               WebFixtures.SCENARIO_ID, RunEvidence.KIND_ASSERTION,
               RunEvidence.STATUS_PASSED, true, WebFixtures.EXPECTED_1, "", "", ""),
            new RunEvidence.AssertionOutcome(WebFixtures.ASSERTION_2, WebFixtures.CASE_ID,
               WebFixtures.SCENARIO_ID, RunEvidence.KIND_ASSERTION,
               RunEvidence.STATUS_PASSED, true, WebFixtures.EXPECTED_2,
               WebFixtures.EXPECTED_2, "", "")),
         base.artifacts(), base.attributes());
      assertFalse(mapper.map(WebFixtures.approvedCase(), WebFixtures.realCheck(), emptyActual)
         .complete());
   }

   @Test
   public void moreCriteriaThanAssertionsFailsClosed() {
      io.karatelabs.ext.testflow.design.CanonicalCase twoCriteria =
         WebFixtures.withMetadata(WebFixtures.approvedCase(),
            java.util.Map.of("requirementCriteria",
               List.of(WebFixtures.CRITERION_1, WebFixtures.CRITERION_2)));
      RunEvidence base = WebFixtures.executedGreenRun();
      // One approved assertion, two criteria: no explicit relation, so it must not be complete.
      io.karatelabs.ext.testflow.design.CanonicalCase oneAssertion =
         WebFixtures.withMetadata(WebFixtures.approvedCase(),
            java.util.Map.of("assertionPlan",
               List.of(WebFixtures.ASSERTION_1 + " text \"Paid\""),
               "requirementCriteria",
               List.of(WebFixtures.CRITERION_1, WebFixtures.CRITERION_2)));
      RunEvidence evidence = copy(base, base.origin(), base.terminalStatus(), base.settled(),
         base.cleanReset(), base.simulated(),
         io.karatelabs.ext.testflow.automation.AutomationManifest.caseDigest(oneAssertion),
         base.target(), base.selectedUnits(), base.executedUnits());
      assertFalse(mapper.map(oneAssertion, WebFixtures.realCheck(), evidence).complete());
   }

   @Test
   public void mappingRetainsTheEvidenceOrigin() {
      RobotEvidenceMapper.Mapping mapping = mapper.map(WebFixtures.approvedCase(),
         WebFixtures.realCheck(), WebFixtures.executedGreenRun());
      assertEquals(RunEvidence.ORIGIN_AUTHORING, mapping.origin());
   }

   @Test
   public void outcomeStatusMustAgreeWithExpectedAndActualEvidence() {
      RunEvidence base = WebFixtures.executedGreenRun();
      RunEvidence passedButDifferent = new RunEvidence(base.schema(), base.runId(), base.origin(),
         base.mode(), RunEvidence.STATUS_PASSED, base.settled(), base.dryRun(),
         base.modelInvoked(), base.cleanReset(), base.simulated(), base.sourceDigest(),
         base.approvedCaseDigest(), base.target(), base.selectedUnits(), base.executedUnits(),
         List.of(
            new RunEvidence.AssertionOutcome(WebFixtures.ASSERTION_1, WebFixtures.CASE_ID,
               WebFixtures.SCENARIO_ID, RunEvidence.KIND_ASSERTION,
               RunEvidence.STATUS_PASSED, true, WebFixtures.EXPECTED_1, "Refunded", "", ""),
            new RunEvidence.AssertionOutcome(WebFixtures.ASSERTION_2, WebFixtures.CASE_ID,
               WebFixtures.SCENARIO_ID, RunEvidence.KIND_ASSERTION,
               RunEvidence.STATUS_PASSED, true, WebFixtures.EXPECTED_2,
               WebFixtures.EXPECTED_2, "", "")),
         base.artifacts(), base.attributes());
      assertFalse(mapper.map(WebFixtures.approvedCase(), WebFixtures.realCheck(),
         passedButDifferent).complete());

      RunEvidence failedButEqual = new RunEvidence(base.schema(), base.runId(), base.origin(),
         base.mode(), RunEvidence.STATUS_FAILED, base.settled(), base.dryRun(),
         base.modelInvoked(), base.cleanReset(), base.simulated(), base.sourceDigest(),
         base.approvedCaseDigest(), base.target(), base.selectedUnits(), base.executedUnits(),
         List.of(
            new RunEvidence.AssertionOutcome(WebFixtures.ASSERTION_1, WebFixtures.CASE_ID,
               WebFixtures.SCENARIO_ID, RunEvidence.KIND_ASSERTION,
               RunEvidence.STATUS_FAILED, true, WebFixtures.EXPECTED_1, WebFixtures.EXPECTED_1,
               "", ""),
            new RunEvidence.AssertionOutcome(WebFixtures.ASSERTION_2, WebFixtures.CASE_ID,
               WebFixtures.SCENARIO_ID, RunEvidence.KIND_ASSERTION,
               RunEvidence.STATUS_PASSED, true, WebFixtures.EXPECTED_2,
               WebFixtures.EXPECTED_2, "", "")),
         base.artifacts(), base.attributes());
      assertFalse(mapper.map(WebFixtures.approvedCase(), WebFixtures.realCheck(), failedButEqual)
         .complete());
   }

   private static RunEvidence copyWithUnits(RunEvidence base,
                                            List<RunEvidence.Unit> selected,
                                            List<RunEvidence.Unit> executed) {
      return copy(base, base.origin(), base.terminalStatus(), base.settled(), base.cleanReset(),
         base.simulated(), base.approvedCaseDigest(), base.target(), selected, executed);
   }

   private static RunEvidence.Unit unit(String caseId, String scenario) {
      return new RunEvidence.Unit(caseId, scenario, true, true,
         List.of(WebFixtures.ASSERTION_1, WebFixtures.ASSERTION_2), "passed");
   }

   private static RunEvidence copy(RunEvidence base, String origin, String terminal,
                                   boolean settled, boolean cleanReset, boolean simulated,
                                   String approvedDigest, RunEvidence.TargetEvidence target,
                                   List<RunEvidence.Unit> selected,
                                   List<RunEvidence.Unit> executed) {
      return new RunEvidence(base.schema(), base.runId(), origin, base.mode(), terminal, settled,
         base.dryRun(), base.modelInvoked(), cleanReset, simulated, base.sourceDigest(),
         approvedDigest, target, selected, executed, base.assertions(), base.artifacts(),
         base.attributes());
   }
}
