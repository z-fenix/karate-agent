package io.karatelabs.ext.testflow.automation.web;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Web assertion mapping requires actually executed assertion evidence bound to the exact saved
 * source. A step, click or locator is never an assertion, and a dry run is not execution evidence.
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
}
