package io.karatelabs.ext.testflow.automation.api;

import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AssertionMapping;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic RED/GREEN evidence for the REST authoring guard, mapper and technical review.
 */
public class ApiAssertionMapperTest {

   @Test
   public void everyApprovedCriterionHasAnAssertionAndLeafRequirementAnchor() {
      FeatureSource source = ApiFixtures.featureWithBareParentAnchor();
      AssertionMapping mapping = new ApiAssertionMapper().map(ApiFixtures.approvedCase(), source);
      assertTrue(new ApprovedExpectationGuard().validate(ApiFixtures.approvedCase(), source, mapping)
         .stream().anyMatch(issue -> issue.code().equals("requirement.criterion.anchor.required")));
   }

   @Test
   public void reverseEngineeredContractCannotCreateApprovedExpectation() {
      ApiAssertionMapper mapper = new ApiAssertionMapper();
      assertThrows(UnapprovedExpectationException.class,
         () -> mapper.map(ApiFixtures.caseWithout500Expectation(),
            ApiFixtures.featureAssertingInvented500()));
   }

   @Test
   public void importedPostmanCurlAndHarBytesNeverBecomeApprovedExpectations() {
      ApiAssertionMapper mapper = new ApiAssertionMapper();
      for (String imported : List.of(
         ApiFixtures.importedContractWithInvented500(),
         "Postman collection: GET /api/users/USR-001 -> status 500",
         "curl -X GET https://api.example.test/api/users/USR-001 # observed status=500",
         "{\"log\":{\"request\":{\"url\":\"/api/users/USR-001\"},\"response\":{\"status\":500}}}")) {
         assertThrows("imported evidence must never create approval: " + imported,
            UnapprovedExpectationException.class,
            () -> mapper.map(ApiFixtures.approvedCase(), FeatureSource.of(imported)));
      }
   }

   @Test
   public void approvedSourceMapsToStableScenarioAssertionAndLeafCriterionIds() {
      FeatureSource source = ApiFixtures.approvedFeature();
      AssertionMapping mapping = new ApiAssertionMapper().map(ApiFixtures.approvedCase(), source);

      assertEquals("USR-001-main", mapping.scenarioStableId());
      assertEquals("USR-001-A1", mapping.assertionId());
      assertTrue(mapping.requirementCriterion().matches("REQ-[A-Za-z0-9._-]*/[A-Za-z0-9._:-]+"));
      assertTrue("the fully approved source must satisfy every guard rule",
         new ApprovedExpectationGuard().validate(ApiFixtures.approvedCase(), source, mapping)
            .isEmpty());
   }

   @Test
   public void approvedSourceProducesASourceBoundPassingTechnicalReviewArtifact() {
      FeatureSource source = ApiFixtures.approvedFeature();
      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(ApiFixtures.approvedCase(), source);

      assertTrue(result.passed());
      assertEquals(source.version(), result.sourceDigest());
      assertEquals(io.karatelabs.ext.testflow.automation.AutomationManifest
         .caseDigest(ApiFixtures.approvedCase()), result.approvedCaseDigest());
      assertTrue(result.covers(source.version()));
      String artifact = new String(result.artifactBytes(), StandardCharsets.UTF_8);
      assertTrue(artifact.contains(TechnicalReviewResult.SCHEMA));
      assertTrue(artifact.contains(source.version()));
      assertTrue(artifact.contains(ApiFixtures.CASE_ID));
   }

   @Test
   public void weakAssertionsCannotProduceAPassingTechnicalReview() {
      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(ApiFixtures.approvedCase(), ApiFixtures.weakFeature());

      assertFalse(result.passed());
      Set<String> codes = codes(result.issues());
      assertTrue(codes.toString(), codes.contains("expectation.businessCode.required"));
      assertTrue(codes.toString(), codes.contains("expectation.body.required"));
      assertTrue(codes.toString(), codes.contains("assertion.weak"));
   }

   @Test
   public void missingRequestEvidenceCannotProduceAPassingTechnicalReview() {
      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(ApiFixtures.approvedCase(), ApiFixtures.featureWithoutRequestEvidence());

      assertFalse(result.passed());
      Set<String> codes = codes(result.issues());
      assertTrue(codes.toString(), codes.contains("request.method.required")
         || codes.toString().contains("request.path.required"));
   }

   @Test
   public void changedFinalBytesInvalidateAnEarlierReview() {
      FeatureSource approved = ApiFixtures.approvedFeature();
      TechnicalReviewResult review = new ApiTechnicalReviewGate()
         .review(ApiFixtures.approvedCase(), approved);

      FeatureSource changed = FeatureSource.of(approved.text()
         .replace("* status 200", "* status 201"));
      TechnicalReviewResult reReview = new ApiTechnicalReviewGate()
         .review(ApiFixtures.approvedCase(), changed);

      assertNotEquals(approved.version(), changed.version());
      assertFalse(reReview.covers(approved.version()));
      assertFalse(reReview.passed());
      assertFalse(review.covers(changed.version()));
   }

   @Test
   public void bareParentAnchorCannotCoverAnyCriterion() {
      FeatureSource source = ApiFixtures.featureWithBareParentAnchor();
      AssertionMapping mapping = new ApiAssertionMapper().map(ApiFixtures.approvedCase(), source);
      List<ValidationIssue> issues = new ApprovedExpectationGuard()
         .validate(ApiFixtures.approvedCase(), source, mapping);

      assertTrue(codes(issues).contains("requirement.criterion.anchor.required"));
      assertFalse(new ApiTechnicalReviewGate()
         .review(ApiFixtures.approvedCase(), source).passed());
   }

   private static Set<String> codes(List<ValidationIssue> issues) {
      Set<String> codes = new TreeSet<>();
      for (ValidationIssue issue : issues) {
         codes.add(issue.code());
      }
      return codes;
   }
}
