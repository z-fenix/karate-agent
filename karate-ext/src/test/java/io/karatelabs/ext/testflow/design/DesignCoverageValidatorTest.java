package io.karatelabs.ext.testflow.design;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.util.List;
import java.util.stream.Collectors;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic coverage gate for the Design stage.
 *
 * <p>The gate never judges business correctness. It proves that every evidence-declared minimum
 * (per required parameter, documented error code, credential state, isolation, idempotency,
 * dirty-data, state path and performance target) is represented by an explicit test point on a
 * formal case, and that candidate-only material stays a nonempty gap.</p>
 */
public class DesignCoverageValidatorTest {

   private final DesignCoverageValidator validator = new DesignCoverageValidator();

   @Test
   public void apiDesignMustCoverEveryRequiredParameterAndDocumentedError() {
      DesignEvidence evidence =
         DesignFixtures.apiWithRequiredNameAndErrorCodes("INVALID_NAME", "NAME_TAKEN");
      List<CanonicalCase> cases = DesignFixtures.onlySuccessfulCreateUser();

      List<String> codes = codes(validator.validate(evidence, cases));

      assertTrue(codes.toString(), codes.contains("api.required-parameter.missing:name"));
      assertTrue(codes.toString(), codes.contains("api.error-code.missing:INVALID_NAME"));
      assertTrue(codes.toString(), codes.contains("api.error-code.missing:NAME_TAKEN"));
   }

   @Test
   public void missingPerformanceTargetCannotBecomeFormalCase() {
      DesignEvidence evidence = DesignFixtures.performanceWithoutApprovedP99();
      List<CanonicalCase> cases = DesignFixtures.formalPerformanceWithPlaceholder();

      assertTrue(codes(validator.validate(evidence, cases))
         .contains("performance.measurable-target.required"));
   }

   @Test
   public void candidatePerformanceWithGapIsAllowedWhenTargetIsMissing() {
      DesignEvidence evidence = DesignFixtures.performanceWithoutApprovedP99();
      List<CanonicalCase> cases = DesignFixtures.candidatePerformanceWithGap();

      assertFalse(codes(validator.validate(evidence, cases))
         .contains("performance.measurable-target.required"));
   }

   @Test
   public void approvedMeasurableTargetAllowsTheFormalPerformanceCase() {
      DesignEvidence evidence = DesignFixtures.performanceWithApprovedP99();
      List<CanonicalCase> cases = DesignFixtures.formalPerformanceWithPlaceholder();

      assertFalse(codes(validator.validate(evidence, cases))
         .contains("performance.measurable-target.required"));
   }

   @Test
   public void happyPathOnlyOutputFailsGeneralNegativeAndBoundaryCoverage() {
      DesignEvidence evidence = DesignFixtures.generalEvidence();
      List<CanonicalCase> cases = DesignFixtures.list(
         DesignFixtures.formalCase("GEN-001", "functional", "TP-GEN-MAIN"));

      List<String> codes = codes(validator.validate(evidence, cases));

      assertTrue(codes.toString(), codes.contains("general.negative.required"));
      assertTrue(codes.toString(), codes.contains("general.boundary.required"));
      assertFalse(codes.toString(), codes.contains("general.main-flow.required"));
   }

   @Test
   public void optionalEmptyCredentialIsolationIdempotencyAndDirtyDataAreRequired() {
      DesignEvidence evidence = DesignFixtures.apiWithRequiredNameAndErrorCodes("INVALID_NAME");
      List<CanonicalCase> cases = DesignFixtures.onlySuccessfulCreateUser();

      List<String> codes = codes(validator.validate(evidence, cases));

      assertTrue(codes.toString(), codes.contains("api.optional-parameter.untested:nickname"));
      assertTrue(codes.toString(), codes.contains("api.credential.untested:missing"));
      assertTrue(codes.toString(), codes.contains("api.credential.untested:expired"));
      assertTrue(codes.toString(), codes.contains("api.credential.untested:malformed"));
      assertTrue(codes.toString(), codes.contains("api.tenant-isolation.required"));
      assertTrue(codes.toString(), codes.contains("api.idempotency.required"));
      assertTrue(codes.toString(), codes.contains("data.no-dirty-data.required"));
      assertTrue(codes.toString(), codes.contains("state.interruption.required"));
      assertTrue(codes.toString(), codes.contains("state.backtracking.required"));
   }

   @Test
   public void specialtyCasesDoNotReplaceGeneralMethods() {
      DesignEvidence evidence = DesignFixtures.apiWithRequiredNameAndErrorCodes("INVALID_NAME");
      List<CanonicalCase> cases = DesignFixtures.list(
         DesignFixtures.formalCase("API-001", "api",
            "TP-MODULE-USER", "TP-API-REQ-name", "TP-API-OPT-nickname",
            "TP-API-ERR-INVALID_NAME", "TP-API-CRED-missing", "TP-API-CRED-expired",
            "TP-API-CRED-malformed", "TP-API-TENANT", "TP-API-IDEMP", "TP-API-DIRTY",
            "TP-STATE-INTERRUPT", "TP-STATE-BACKTRACK"));

      List<String> codes = codes(validator.validate(evidence, cases));

      assertTrue(codes.toString(), codes.contains("general.main-flow.required"));
      assertTrue(codes.toString(), codes.contains("general.negative.required"));
      assertTrue(codes.toString(), codes.contains("general.boundary.required"));
   }

   @Test
   public void l0EvidenceCannotProduceFormalCases() {
      DesignEvidence evidence = DesignFixtures.l0Evidence();
      List<CanonicalCase> cases = DesignFixtures.list(
         DesignFixtures.formalCase("GEN-001", "functional", "TP-GEN-MAIN"));

      assertTrue(codes(validator.validate(evidence, cases))
         .contains("evidenceLevel.L0.formal.forbidden"));
   }

   @Test
   public void sourceEffectiveChangeConflictMustStayACandidateGap() {
      DesignEvidence evidence = DesignFixtures.withSourceConflict("CHG-002");
      List<CanonicalCase> candidate = DesignFixtures.list(
         DesignFixtures.candidateCase("ORD-C-001", "current and historical rules disagree",
            "CHG-002"));
      List<CanonicalCase> formal = DesignFixtures.list(
         DesignFixtures.formalCase("ORD-001", "functional", "TP-GEN-MAIN", "CHG-002"));

      List<String> candidateCodes = codes(validator.validate(evidence, candidate));
      assertTrue(candidateCodes.toString(),
         candidateCodes.contains("general.main-flow.required"));
      assertFalse(candidateCodes.toString(),
         candidateCodes.contains("source.effective-change.conflict:CHG-002"));

      assertTrue(codes(validator.validate(evidence, formal))
         .contains("source.effective-change.conflict:CHG-002"));
   }

   @Test
   public void pageMatrixLinksMustReferenceFormalCasesAndCoveredTestPoints() {
      DesignEvidence evidence =
         DesignFixtures.withPageMatrix("PAGE-001", "MISSING-001", "TP-NOT-COVERED");
      List<CanonicalCase> cases = DesignFixtures.list(
         DesignFixtures.formalCase("GEN-001", "functional", "TP-GEN-MAIN"));

      List<String> codes = codes(validator.validate(evidence, cases));

      assertTrue(codes.toString(), codes.contains("page-matrix.case.missing:MISSING-001"));
      assertTrue(codes.toString(),
         codes.contains("page-matrix.test-point.missing:TP-NOT-COVERED"));
   }

   @Test
   public void completeEvidenceCoverageProducesNoIssues() {
      DesignEvidence base = DesignFixtures.apiWithRequiredNameAndErrorCodes("INVALID_NAME");
      DesignEvidence evidence = new DesignEvidence(base.evidenceLevel(), base.requirementsDigest(),
         base.modules(), base.coverageRequirements(), base.performanceTargets(),
         base.sourceConflicts(),
         List.of(new DesignEvidence.PageEvidence("PAGE-001", "用户",
            List.of("TP-GEN-MAIN"), List.of("COVER-001"))));
      List<CanonicalCase> cases = DesignFixtures.list(
         DesignFixtures.formalCase("COVER-001", "api",
            "TP-MODULE-USER", "TP-GEN-MAIN", "TP-GEN-NEG", "TP-GEN-BOUNDARY",
            "TP-API-REQ-name", "TP-API-OPT-nickname", "TP-API-ERR-INVALID_NAME",
            "TP-API-CRED-missing", "TP-API-CRED-expired", "TP-API-CRED-malformed",
            "TP-API-TENANT", "TP-API-IDEMP", "TP-API-DIRTY", "TP-STATE-INTERRUPT",
            "TP-STATE-BACKTRACK"));

      assertEquals(List.of(), validator.validate(evidence, cases));
   }

   public static List<String> codes(List<ValidationIssue> issues) {
      return issues.stream().map(ValidationIssue::code).collect(Collectors.toList());
   }
}
