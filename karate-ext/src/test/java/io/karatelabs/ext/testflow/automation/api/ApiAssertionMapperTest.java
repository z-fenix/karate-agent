package io.karatelabs.ext.testflow.automation.api;

import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AssertionMapping;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

   @Test
   public void commentsAndNoOpStepsCannotSatisfyApprovedAssertions() {
      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(ApiFixtures.approvedCase(), ApiFixtures.commentsOnlyNoOpFeature());

      assertFalse(result.passed());
      Set<String> codes = codes(result.issues());
      assertTrue(codes.toString(), codes.contains("expectation.status.required")
         || codes.contains("assertion.weak"));
   }

   @Test
   public void wrongApprovedBodyLiteralOrPresenceMarkerCannotPass() {
      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(ApiFixtures.approvedCase(), ApiFixtures.wrongBodyLiteralFeature());

      assertFalse(result.passed());
      Set<String> codes = codes(result.issues());
      assertTrue(codes.toString(), codes.contains("expectation.body.mismatch")
         || codes.contains("expectation.body.unparseable"));
   }

   @Test
   public void stableScenarioAndAssertionIdsMustOccurInTheSource() {
      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(ApiFixtures.approvedCase(), ApiFixtures.featureWithoutStableIds());

      assertFalse(result.passed());
      Set<String> codes = codes(result.issues());
      assertTrue(codes.toString(), codes.contains("scenario.id.required"));
      assertTrue(codes.toString(), codes.contains("assertion.id.required"));
   }

   @Test
   public void allRequestsAreValidatedAndASecondInventedRequestFails() {
      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(ApiFixtures.approvedCase(),
            ApiFixtures.featureWithSecondInventedRequest());

      assertFalse(result.passed());
      Set<String> codes = codes(result.issues());
      assertTrue(codes.toString(), codes.contains("request.method.extra")
         || codes.contains("request.path.extra")
         || codes.contains("request.body.extra")
         || codes.contains("expectation.unapproved"));
   }

   @Test
   public void unparseableApprovedRequestEvidenceIsRejectedNotSkipped() {
      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(ApiFixtures.caseWithUnparseableRequestEvidence(),
            ApiFixtures.featureWithExpectationsOnly());

      assertFalse(result.passed());
      assertTrue(codes(result.issues()).toString(),
         codes(result.issues()).contains("approved.expectation.unparseable"));
   }

   @Test
   public void approvedRequestJsonPreservesNestedObjectsAndStringWhitespace() {
      io.karatelabs.ext.testflow.design.CanonicalCase testCase =
         ApiFixtures.caseWithNestedSpacedRequestBody();
      String generated = new ApiAssertionMapper().renderFeature(testCase);

      assertTrue(generated, generated.contains("\"alice smith\""));
      assertFalse(generated, generated.contains("alicesmith"));
      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(testCase, FeatureSource.of(generated));
      assertTrue(result.issues().toString(), result.passed());

      TechnicalReviewResult changed = new ApiTechnicalReviewGate()
         .review(testCase, FeatureSource.of(generated.replace("alice smith", "alicesmith")));
      assertFalse(changed.passed());
      assertTrue(codes(changed.issues()).toString(),
         codes(changed.issues()).contains("request.body.mismatch"));
   }

   @Test
   public void negativeOrAmbiguousApprovedProseIsRejectedForClarification() {
      TechnicalReviewResult negative = new ApiTechnicalReviewGate()
         .review(ApiFixtures.caseWithNegativeExpectation(), ApiFixtures.approvedFeature());
      assertFalse(negative.passed());
      assertTrue(codes(negative.issues()).toString(),
         codes(negative.issues()).contains("approved.expectation.unparseable"));

      TechnicalReviewResult ambiguous = new ApiTechnicalReviewGate()
         .review(ApiFixtures.caseWithUnparseableRequestEvidence(),
            ApiFixtures.approvedFeature());
      assertFalse(ambiguous.passed());
      assertTrue(codes(ambiguous.issues()).toString(),
         codes(ambiguous.issues()).contains("approved.expectation.unparseable"));
   }

   @Test
   public void approvedBareParentCriterionIsRejectedNotSilentlyDropped() {
      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(ApiFixtures.caseWithBareParentCriterion(), ApiFixtures.approvedFeature());

      assertFalse(result.passed());
      assertTrue(codes(result.issues()).toString(),
         codes(result.issues()).contains("approved.expectation.unparseable"));
      assertThrows(IllegalArgumentException.class, () -> new ApiAssertionMapper()
         .map(ApiFixtures.caseWithBareParentCriterion(), ApiFixtures.approvedFeature()));
   }

   @Test
   public void hostileBusinessCodeMagicReturnsFailClosedIssuesInsteadOfThrowing() {
      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(ApiFixtures.approvedCase(), ApiFixtures.featureWithHugeBusinessCode());

      assertFalse(result.passed());
      assertTrue(result.issues().toString(), result.issues().size() > 0);
   }

   @Test
   public void onlyExactScenarioAssertionAndLeafCriterionSyntaxCounts() {
      TechnicalReviewResult aliases = new ApiTechnicalReviewGate()
         .review(ApiFixtures.approvedCase(), ApiFixtures.featureWithAliasTagsOnly());
      assertFalse(aliases.passed());
      assertTrue(codes(aliases.issues()).toString(),
         codes(aliases.issues()).contains("scenario.id.required"));

      TechnicalReviewResult extra = new ApiTechnicalReviewGate()
         .review(ApiFixtures.approvedCase(), ApiFixtures.featureWithExtraAssertionTag());
      assertFalse(extra.passed());
      assertTrue(codes(extra.issues()).toString(),
         codes(extra.issues()).contains("assertion.id.unapproved"));

      TechnicalReviewResult foreign = new ApiTechnicalReviewGate()
         .review(ApiFixtures.approvedCase(), ApiFixtures.featureWithForeignAssertionTag());
      assertFalse(foreign.passed());
      assertTrue(codes(foreign.issues()).toString(),
         codes(foreign.issues()).contains("assertion.id.unapproved"));
   }

   @Test
   public void nestedApprovedBodyOracleIsRejectedForClarification() {
      io.karatelabs.ext.testflow.design.CanonicalCase testCase = ApiFixtures.withMetadata(
         ApiFixtures.approvedCase(), java.util.Map.of("assertionPlan", List.of(
            "GET /api/users/USR-001", "request body {\"name\":\"alice\"}", "status 200",
            "business.code 0", "body.user.id USR-001",
            ApiFixtures.CRITERION_1, ApiFixtures.CRITERION_2)));

      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(testCase, ApiFixtures.approvedFeature());
      assertFalse(result.passed());
      assertTrue(codes(result.issues()).toString(),
         codes(result.issues()).contains("approved.expectation.unparseable"));
   }

   @Test
   public void chineseNegativeExpectedResultNeverBecomesAnApprovedStatus() {
      io.karatelabs.ext.testflow.design.CanonicalCase testCase =
         ApiFixtures.caseWithChineseNegativeExpectedResult();
      FeatureSource source = FeatureSource.of(ApiFixtures.approvedFeature().text()
         .replace("* status 200", "* status 500"));

      TechnicalReviewResult result = new ApiTechnicalReviewGate().review(testCase, source);
      assertFalse(result.passed());
      assertTrue(codes(result.issues()).toString(),
         codes(result.issues()).contains("approved.expectation.unparseable"));
   }

   @Test
   public void negativeStepsActionNeverBecomesTheApprovedRequest() {
      io.karatelabs.ext.testflow.design.CanonicalCase testCase =
         ApiFixtures.caseWithNegativeStepsAction();
      FeatureSource source = FeatureSource.of(ApiFixtures.approvedFeature().text()
         .replace("/api/users/USR-001", "/api/admin/delete"));

      TechnicalReviewResult result = new ApiTechnicalReviewGate().review(testCase, source);
      assertFalse(result.passed());
      assertTrue(codes(result.issues()).toString(),
         codes(result.issues()).contains("approved.expectation.unparseable"));
   }

   @Test
   public void quotedLiteralContainingNegationWordsRemainsAValidOracle() {
      io.karatelabs.ext.testflow.design.CanonicalCase testCase =
         ApiFixtures.caseWithNotLiteralBodyMessage();
      String generated;
      try {
         generated = new ApiAssertionMapper().renderFeature(testCase);
      } catch (RuntimeException e) {
         throw new AssertionError("an explicit quoted literal must remain a valid oracle: " + e, e);
      }
      assertTrue(generated, generated.contains("\"not found\""));
      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(testCase, FeatureSource.of(generated));
      assertTrue(result.issues().toString(), result.passed());
   }

   @Test
   public void everyFeatureAndUnknownScenarioTagIsRejected() {
      for (String tag : List.of("@ignore", "@fail", "@setup", "@env=ci", "@envnot=ci",
         "@lock", "@custom")) {
         TechnicalReviewResult scenario = new ApiTechnicalReviewGate().review(
            ApiFixtures.approvedCase(), ApiFixtures.featureWithScenarioTag(tag));
         assertFalse("scenario tag must be rejected: " + tag, scenario.passed());
         assertTrue(scenario.issues().toString(),
            codes(scenario.issues()).contains("tag.unapproved"));

         TechnicalReviewResult feature = new ApiTechnicalReviewGate().review(
            ApiFixtures.approvedCase(), ApiFixtures.featureWithFeatureTag(tag));
         assertFalse("feature tag must be rejected: " + tag, feature.passed());
         assertTrue(feature.issues().toString(),
            codes(feature.issues()).contains("feature.tag.unapproved"));
      }
   }

   @Test
   public void duplicateAssertionIdsAcrossScenariosAreRejectedGlobally() {
      TechnicalReviewResult result = new ApiTechnicalReviewGate().review(
         ApiFixtures.approvedCase(), ApiFixtures.featureWithDuplicateAssertionAcrossScenarios());

      assertFalse(result.passed());
      assertTrue(codes(result.issues()).toString(),
         codes(result.issues()).contains("assertion.id.duplicate"));
   }

   @Test
   public void unsupportedExecutableStepsAreRejectedInsteadOfIgnored() {
      for (String step : List.of("call read('admin.feature')",
         "eval karate.callSingle('admin')", "configure headers = {}",
         "header X-Role = 'admin'", "def token = 'value'")) {
         TechnicalReviewResult result = new ApiTechnicalReviewGate().review(
            ApiFixtures.approvedCase(), ApiFixtures.featureWithUnsupportedExecutableStep(step));
         assertFalse("unsupported step must fail closed: " + step, result.passed());
         assertTrue(result.issues().toString(),
            codes(result.issues()).contains("step.unsupported"));
      }
   }

   @Test
   public void expectedResultOnlyActionIsRejectedAsDocumentedFailClosedLimitation() {
      io.karatelabs.ext.testflow.design.CanonicalCase testCase =
         ApiFixtures.caseWithExpectedResultOnlyAction();
      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(testCase, ApiFixtures.approvedFeature());
      assertFalse(result.passed());
      assertTrue(codes(result.issues()).toString(),
         codes(result.issues()).contains("approved.expectation.unparseable"));
   }

   @Test
   public void negativeBodyComparisonClauseIsRejected() {
      io.karatelabs.ext.testflow.design.CanonicalCase testCase = ApiFixtures.withTexts(
         ApiFixtures.approvedCase(),
         "1. 响应状态 200\n2. 业务码 0\n3. 响应体 id 不等于 WRONG",
         ApiFixtures.approvedCase().steps(),
         ApiFixtures.approvedCase().metadataStrings("assertionPlan"));
      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(testCase, ApiFixtures.approvedFeature());
      assertFalse(result.passed());
      assertTrue(codes(result.issues()).toString(),
         codes(result.issues()).contains("approved.expectation.unparseable"));
   }

   @Test
   public void printStepsAreRejectedEntirely() {
      for (String print : List.of("print 'value'", "print read('secret.txt')",
         "print foo()")) {
         TechnicalReviewResult result = new ApiTechnicalReviewGate().review(
            ApiFixtures.approvedCase(),
            ApiFixtures.featureWithUnsupportedExecutableStep(print));
         assertFalse("print must be rejected: " + print, result.passed());
         assertTrue(result.issues().toString(),
            codes(result.issues()).contains("step.unsupported"));
      }
   }

   @Test
   public void stepsApprovedRequestBodyMustBeRenderedAndRequired() {
      io.karatelabs.ext.testflow.design.CanonicalCase testCase =
         ApiFixtures.caseWithStepsOnlyRequestBody();
      String generated = new ApiAssertionMapper().renderFeature(testCase);
      assertTrue(generated, generated.contains("request {\"name\":\"alice\"}"));
      assertTrue(new ApiTechnicalReviewGate().review(testCase, FeatureSource.of(generated))
         .passed());

      String omitted = generated.replace("    * request {\"name\":\"alice\"}\n", "");
      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(testCase, FeatureSource.of(omitted));
      assertFalse(result.passed());
      assertTrue(codes(result.issues()).toString(),
         codes(result.issues()).contains("request.body.required"));
   }

   @Test
   public void combinedBodyClausesProduceSeparateOracles() {
      io.karatelabs.ext.testflow.design.CanonicalCase testCase =
         ApiFixtures.caseWithCombinedBodyClauses();
      String generated = new ApiAssertionMapper().renderFeature(testCase);

      assertTrue(generated, generated.contains("match response.id == \"USR-001\""));
      assertTrue(generated, generated.contains("match response.name == \"alice\""));
      assertFalse(generated, generated.contains("USR-001 且 name"));
      assertTrue(new ApiTechnicalReviewGate().review(testCase, FeatureSource.of(generated))
         .passed());
   }

   @Test
   public void negativeBodyComparisonCannotBeCapturedAsLiteral() {
      TechnicalReviewResult result = new ApiTechnicalReviewGate().review(
         ApiFixtures.caseWithNegativeComparisonBody(), ApiFixtures.approvedFeature());
      assertFalse(result.passed());
      assertTrue(codes(result.issues()).toString(),
         codes(result.issues()).contains("approved.expectation.unparseable"));
   }

   @Test
   public void responseCodeAndStatusAliasesArePositiveClauses() {
      io.karatelabs.ext.testflow.design.CanonicalCase testCase =
         ApiFixtures.caseWithResponseAliases();
      String generated = new ApiAssertionMapper().renderFeature(testCase);
      assertTrue(new ApiTechnicalReviewGate().review(testCase, FeatureSource.of(generated))
         .passed());
      assertTrue(generated, generated.contains("status 200"));
      assertTrue(generated, generated.contains("match response.code == 0"));
   }

   @Test
   public void negativeStepsAlongsideAValidAssertionPlanStillFail() {
      TechnicalReviewResult result = new ApiTechnicalReviewGate().review(
         ApiFixtures.caseWithNegativeStepsAction(), ApiFixtures.approvedFeature());
      assertFalse(result.passed());
      assertTrue(codes(result.issues()).toString(),
         codes(result.issues()).contains("approved.expectation.unparseable"));
   }

   @Test
   public void unsupportedUnquotedCombinedBodyClausesAreRejectedInsteadOfCollapsed() {
      for (String clause : List.of(
         "body.id USR-001 and name 等于 alice",
         "body.id USR-001，name 等于 alice",
         "body.id USR-001 以及 name 等于 alice",
         "body.id USR-001 和 name 等于 alice",
         "body.id USR-001 、 name 等于 alice",
         "body.id USR-001 & name 等于 alice",
         "body.id USR-001 且 name is alice")) {
         io.karatelabs.ext.testflow.design.CanonicalCase testCase =
            ApiFixtures.caseWithAssertionPlanClause(clause);
         TechnicalReviewResult result = new ApiTechnicalReviewGate()
            .review(testCase, ApiFixtures.approvedFeature());
         assertFalse("combined unquoted clause must not collapse: " + clause,
            result.passed());
         assertTrue(clause, codes(result.issues()).toString()
            .contains("approved.expectation.unparseable"));
      }
   }

   @Test
   public void negativeAndComparisonBodyProseIsRejectedForClarification() {
      for (String clause : List.of(
         "body.message is not WRONG",
         "body.message cannot be WRONG",
         "body.message must not be WRONG",
         "body.message 非 WRONG",
         "body.message != WRONG",
         "body.message <> WRONG",
         "body.message < WRONG",
         "body.message > WRONG",
         "body.message <= WRONG",
         "body.message >= WRONG",
         "body.message ≠ WRONG",
         "body.message is WRONG",
         "body.message equals WRONG",
         "body.message should be WRONG",
         "body.message does not equal WRONG")) {
         io.karatelabs.ext.testflow.design.CanonicalCase testCase =
            ApiFixtures.caseWithAssertionPlanClause(clause);
         TechnicalReviewResult result = new ApiTechnicalReviewGate()
            .review(testCase, ApiFixtures.approvedFeature());
         assertFalse("negative/comparison prose must not be a literal: " + clause,
            result.passed());
         assertTrue(clause, codes(result.issues()).toString()
            .contains("approved.expectation.unparseable"));
      }
   }

   @Test
   public void quotedJsonAndQuotedNotBodyValuesRemainValidExactLiterals() {
      io.karatelabs.ext.testflow.design.CanonicalCase quoted =
         ApiFixtures.caseWithAssertionPlanClause(
            "body.message 'not found and is <ok>，以及'");
      String quotedSource = new ApiAssertionMapper().renderFeature(quoted);
      assertTrue(quotedSource, quotedSource.contains(
         "match response.message == \"not found and is <ok>，以及\""));
      assertTrue(quotedSource, new ApiTechnicalReviewGate()
         .review(quoted, FeatureSource.of(quotedSource)).passed());

      io.karatelabs.ext.testflow.design.CanonicalCase json =
         ApiFixtures.caseWithAssertionPlanClause(
            "body.meta {\"note\":\"a and b，以及 not\"}");
      String jsonSource = new ApiAssertionMapper().renderFeature(json);
      assertTrue(jsonSource, jsonSource.contains(
         "\"note\":\"a and b，以及 not\""));
      assertTrue(jsonSource, new ApiTechnicalReviewGate()
         .review(json, FeatureSource.of(jsonSource)).passed());

      io.karatelabs.ext.testflow.design.CanonicalCase plain =
         ApiFixtures.caseWithNotLiteralBodyMessage();
      String plainSource = new ApiAssertionMapper().renderFeature(plain);
      assertTrue(plainSource, plainSource.contains("\"not found\""));
      assertTrue(plainSource, new ApiTechnicalReviewGate()
         .review(plain, FeatureSource.of(plainSource)).passed());
   }

   @Test
   public void samePositiveEqualityOperatorsWorkInFirstAndSubsequentClauses() {
      io.karatelabs.ext.testflow.design.CanonicalCase testCase =
         ApiFixtures.caseWithAssertionPlanClause(
            "body.id 等于 USR-001 且 name 是 alice");
      String generated = new ApiAssertionMapper().renderFeature(testCase);

      assertTrue(generated, generated.contains("match response.id == \"USR-001\""));
      assertTrue(generated, generated.contains("match response.name == \"alice\""));
      assertTrue(generated, new ApiTechnicalReviewGate()
         .review(testCase, FeatureSource.of(generated)).passed());

      io.karatelabs.ext.testflow.design.CanonicalCase equalsOperators =
         ApiFixtures.caseWithAssertionPlanClause(
            "body.id = USR-001 且 name = alice");
      String equalsSource = new ApiAssertionMapper().renderFeature(equalsOperators);
      assertTrue(equalsSource, equalsSource.contains("match response.id == \"USR-001\""));
      assertTrue(equalsSource, equalsSource.contains("match response.name == \"alice\""));
   }

   @Test
   public void unquotedValuesAreOnlyScalarsOrOneAsciiSafeToken() {
      for (String clause : List.of(
         "body.message not found",
         "body.message 用户不存在",
         "body.message less than WRONG",
         "body.message contains WRONG",
         "body.message starts with WRONG",
         "body.message isn't WRONG",
         "body.message doesn't WRONG",
         "body.message never WRONG",
         "body.message 不应为 WRONG",
         "body.message 不得为 WRONG",
         "body.message is WRONG",
         "body.message equals WRONG")) {
         assertUnparseable("unquoted prose must require quotes: " + clause, clause);
      }
   }

   @Test
   public void unsupportedBodyValueFormsFailIdenticallyInFirstAndSubsequentClauses() {
      for (String value : List.of(
         "less than WRONG",
         "contains WRONG",
         "starts with WRONG",
         "isn't WRONG",
         "doesn't WRONG",
         "never WRONG",
         "不应为 WRONG",
         "不得为 WRONG",
         "非 WRONG",
         "not found",
         "用户不存在",
         "is WRONG",
         "equals WRONG")) {
         assertUnparseable("unsupported first clause must fail: " + value,
            "body.message " + value);
         assertUnparseable("unsupported subsequent clause must fail: " + value,
            "body.id USR-001 且 name " + value);
      }
   }

   @Test
   public void duplicateEqualityOperatorsAndMalformedQuotesAreRejectedStructurally() {
      for (String clause : List.of(
         "body.message 等于 等于 USR-001",
         "body.message == == USR-001",
         "body.message = = USR-001",
         "body.id USR-001 且 name 等于 等于 alice",
         "body.id USR-001 且 name 为 = alice",
         "body.message 'not found",
         "body.message \"not found",
         "body.message not found'",
         "body.message USR-001\"",
         "body.message 'not found\"")) {
         assertUnparseable("malformed or duplicate operator clause must fail: " + clause,
            clause);
      }
   }

   @Test
   public void quotedComplexValuesAndAsciiSafeTokensRemainExactOracles() {
      io.karatelabs.ext.testflow.design.CanonicalCase nonAscii =
         ApiFixtures.caseWithAssertionPlanClause("body.message \"用户 不存在\"");
      String nonAsciiSource = new ApiAssertionMapper().renderFeature(nonAscii);
      assertTrue(nonAsciiSource,
         nonAsciiSource.contains("match response.message == \"用户 不存在\""));
      assertTrue(nonAsciiSource, new ApiTechnicalReviewGate()
         .review(nonAscii, FeatureSource.of(nonAsciiSource)).passed());

      io.karatelabs.ext.testflow.design.CanonicalCase fragment =
         ApiFixtures.caseWithAssertionPlanClause(
            "body.url \"https://cdn.example.test/avatar#frag\"");
      String fragmentSource = new ApiAssertionMapper().renderFeature(fragment);
      assertTrue(fragmentSource, fragmentSource.contains(
         "match response.url == \"https://cdn.example.test/avatar#frag\""));
      assertTrue(fragmentSource, new ApiTechnicalReviewGate()
         .review(fragment, FeatureSource.of(fragmentSource)).passed());

      io.karatelabs.ext.testflow.design.CanonicalCase hash =
         ApiFixtures.caseWithAssertionPlanClause("body.message \"# not a comment\"");
      String hashSource = new ApiAssertionMapper().renderFeature(hash);
      assertTrue(hashSource,
         hashSource.contains("match response.message == \"# not a comment\""));
      assertTrue(hashSource, new ApiTechnicalReviewGate()
         .review(hash, FeatureSource.of(hashSource)).passed());

      io.karatelabs.ext.testflow.design.CanonicalCase token =
         ApiFixtures.caseWithAssertionPlanClause("body.template ${user-id}");
      String tokenSource = new ApiAssertionMapper().renderFeature(token);
      assertTrue(tokenSource,
         tokenSource.contains("match response.template == \"${user-id}\""));
      assertTrue(tokenSource, new ApiTechnicalReviewGate()
         .review(token, FeatureSource.of(tokenSource)).passed());
   }

   @Test
   public void scalarAndJsonBooleanValuesRemainExactOracles() {
      Map<String, String> clauses = new LinkedHashMap<>();
      clauses.put("body.flag true", "match response.flag == true");
      clauses.put("body.flag false", "match response.flag == false");
      clauses.put("body.flag null", "match response.flag == null");
      clauses.put("body.count 5.25", "match response.count == 5.25");
      clauses.put("body.meta {\"active\":true,\"count\":5}",
         "match response.meta == {\"active\":true,\"count\":5}");
      clauses.put("body.items [true,false,null,5]",
         "match response.items == [true,false,null,5]");

      clauses.forEach((clause, expectedAssertion) -> {
         io.karatelabs.ext.testflow.design.CanonicalCase testCase =
            ApiFixtures.caseWithAssertionPlanClause(clause);
         String generated = new ApiAssertionMapper().renderFeature(testCase);
         assertTrue(clause + " source=" + generated, generated.contains(expectedAssertion));
         assertTrue(clause, new ApiTechnicalReviewGate()
            .review(testCase, FeatureSource.of(generated)).passed());
      });
   }

   private static void assertUnparseable(String message, String clause) {
      io.karatelabs.ext.testflow.design.CanonicalCase testCase =
         ApiFixtures.caseWithAssertionPlanClause(clause);
      TechnicalReviewResult result = new ApiTechnicalReviewGate()
         .review(testCase, ApiFixtures.approvedFeature());
      assertFalse(message, result.passed());
      assertTrue(message + " issues=" + codes(result.issues()),
         codes(result.issues()).contains("approved.expectation.unparseable"));
   }

   private static Set<String> codes(List<ValidationIssue> issues) {
      Set<String> codes = new TreeSet<>();
      for (ValidationIssue issue : issues) {
         codes.add(issue.code());
      }
      return codes;
   }
}
