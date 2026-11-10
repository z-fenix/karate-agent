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
