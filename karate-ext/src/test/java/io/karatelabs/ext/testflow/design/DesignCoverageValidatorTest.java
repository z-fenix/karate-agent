package io.karatelabs.ext.testflow.design;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic coverage gate for the Design stage.
 *
 * <p>Evidence now comes only from the approved R snapshot. The gate checks explicit minima,
 * per-module disposition, performance candidate/gap or notMeasured disposition, source-conflict
 * isolation and page-matrix links. It never judges business correctness.</p>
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
   public void incompletePerformanceTargetWithZeroCasesStillRequiresCandidateGap() {
      DesignEvidence evidence = DesignFixtures.performanceWithoutApprovedP99();

      List<String> codes = codes(validator.validate(evidence, List.of()));

      assertTrue(codes.toString(), codes.contains("design.cases.required"));
      assertTrue(codes.toString(), codes.contains("performance.measurable-target.required"));
   }

   @Test
   public void candidatePerformanceWithGapOrNotMeasuredIsAllowedWhenTargetIsMissing() {
      DesignEvidence evidence = DesignFixtures.performanceWithoutApprovedP99();
      List<CanonicalCase> cases = DesignFixtures.list(
         DesignFixtures.formalCase("GEN-001", DesignFixtures.MODULE_LOGIN, "functional",
            "TP-MODULE-" + DesignFixtures.MODULE_LOGIN, "TP-GEN-MAIN", "TP-GEN-NEG",
            "TP-GEN-BOUNDARY"),
         DesignFixtures.candidateCase("PERF-C-001", DesignFixtures.MODULE_LOGIN,
            "P99 阈值未批准；notMeasured", "TP-PERF-LOGIN"));

      List<String> codes = codes(validator.validate(evidence, cases));

      assertFalse(codes.toString(), codes.contains("performance.measurable-target.required"));
   }

   @Test
   public void approvedMeasurableTargetAllowsTheFormalPerformanceCase() {
      DesignEvidence evidence = DesignFixtures.performanceWithApprovedP99();
      List<CanonicalCase> cases = DesignFixtures.list(
         DesignFixtures.formalCase("GEN-001", DesignFixtures.MODULE_LOGIN, "functional",
            "TP-MODULE-" + DesignFixtures.MODULE_LOGIN, "TP-GEN-MAIN", "TP-GEN-NEG",
            "TP-GEN-BOUNDARY"),
         DesignFixtures.formalCase("PERF-001", DesignFixtures.MODULE_LOGIN, "performance",
            "TP-PERF-LOGIN"));

      assertFalse(codes(validator.validate(evidence, cases))
         .contains("performance.measurable-target.required"));
   }

   @Test
   public void measurableTargetCannotSatisfyFormalPerformanceCaseWithoutTestPoint() {
      DesignEvidence evidence = DesignFixtures.performanceWithApprovedP99();
      CanonicalCase noPoint = new CanonicalCase("PERF-001", DesignFixtures.MODULE_LOGIN,
         "登录接口 P99 基线", "已登录", "1. 执行基线", "1. P99 <= 200ms", "P1", "未执行",
         CanonicalCase.FORMAL, null,
         java.util.Map.of("caseType", "performance", "testPointIds", List.of()));

      assertTrue(codes(validator.validate(evidence, List.of(noPoint)))
         .contains("performance.measurable-target.required"));
   }

   @Test
   public void happyPathOnlyOutputFailsGeneralNegativeAndBoundaryCoverage() {
      DesignEvidence evidence = DesignFixtures.generalEvidence();
      List<CanonicalCase> cases = DesignFixtures.list(
         DesignFixtures.formalCase("GEN-001", DesignFixtures.MODULE_ORDER, "functional",
            "TP-GEN-MAIN"));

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
         DesignFixtures.formalCase("API-001", DesignFixtures.MODULE_USER, "api",
            "TP-MODULE-" + DesignFixtures.MODULE_USER, "TP-API-REQ-name",
            "TP-API-OPT-nickname", "TP-API-ERR-INVALID_NAME", "TP-API-CRED-missing",
            "TP-API-CRED-expired", "TP-API-CRED-malformed", "TP-API-TENANT",
            "TP-API-IDEMP", "TP-API-DIRTY", "TP-STATE-INTERRUPT", "TP-STATE-BACKTRACK"));

      List<String> codes = codes(validator.validate(evidence, cases));

      assertTrue(codes.toString(), codes.contains("general.main-flow.required"));
      assertTrue(codes.toString(), codes.contains("general.negative.required"));
      assertTrue(codes.toString(), codes.contains("general.boundary.required"));
   }

   @Test
   public void everyApprovedModuleNeedsFormalOrCandidateDisposition() {
      DesignEvidence evidence = DesignFixtures.evidence(DesignFixtures.designEvidence("L2",
         List.of(DesignFixtures.MODULE_ORDER, DesignFixtures.MODULE_USER),
         combined(DesignFixtures.coverageGeneral(DesignFixtures.MODULE_ORDER),
            List.of(DesignFixtures.coverageModuleOnly(DesignFixtures.MODULE_USER))),
         List.of(), List.of(), List.of()));
      List<CanonicalCase> cases = DesignFixtures.generalFormalCases(
         DesignFixtures.MODULE_ORDER);

      List<String> codes = codes(validator.validate(evidence, cases));

      assertTrue(codes.toString(),
         codes.contains("module.disposition.missing:" + DesignFixtures.MODULE_USER));
   }

   @Test
   public void emptyCasesCannotBypassApprovedModulesOrMinima() {
      DesignEvidence evidence = DesignFixtures.generalEvidence();

      List<String> codes = codes(validator.validate(evidence, List.of()));

      assertTrue(codes.toString(), codes.contains("design.cases.required"));
      for (String code : List.of("general.main-flow.required", "general.negative.required",
         "general.boundary.required")) {
         assertTrue(codes.toString(), codes.contains(code));
      }
   }

   @Test
   public void l0EvidenceCannotProduceFormalCases() {
      DesignEvidence evidence = DesignFixtures.l0Evidence();
      List<CanonicalCase> cases = DesignFixtures.generalFormalCases(DesignFixtures.MODULE_ORDER);

      assertTrue(codes(validator.validate(evidence, cases))
         .contains("evidenceLevel.L0.formal.forbidden"));
   }

   @Test
   public void sourceConflictMustStayACandidateGapEvenWhenOnlySourceConflictsListIt() {
      DesignEvidence evidence = DesignFixtures.withSourceConflict("CHG-002");
      List<CanonicalCase> candidate = DesignFixtures.list(
         DesignFixtures.candidateCase("ORD-C-001", DesignFixtures.MODULE_ORDER,
            "current and historical rules disagree", "CHG-002"),
         DesignFixtures.formalCase("ORD-001", DesignFixtures.MODULE_ORDER, "functional",
            "TP-MODULE-" + DesignFixtures.MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG",
            "TP-GEN-BOUNDARY"));
      List<CanonicalCase> formal = DesignFixtures.list(
         DesignFixtures.formalCase("ORD-001", DesignFixtures.MODULE_ORDER, "functional",
            "TP-MODULE-" + DesignFixtures.MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG",
            "TP-GEN-BOUNDARY", "CHG-002"));

      assertFalse(codes(validator.validate(evidence, candidate)).toString(),
         codes(validator.validate(evidence, candidate))
            .contains("source.effective-change.conflict:CHG-002"));
      assertTrue(codes(validator.validate(evidence, formal))
         .contains("source.effective-change.conflict:CHG-002"));
   }

   @Test
   public void pageMatrixLinksMustReferenceFormalCasesAndCoveredTestPoints() {
      DesignEvidence evidence =
         DesignFixtures.withPageMatrix("PAGE-001", "MISSING-001", "TP-NOT-COVERED");
      List<CanonicalCase> cases = DesignFixtures.generalFormalCases(
         DesignFixtures.MODULE_ORDER);

      List<String> codes = codes(validator.validate(evidence, cases));

      assertTrue(codes.toString(), codes.contains("page-matrix.case.missing:MISSING-001"));
      assertTrue(codes.toString(),
         codes.contains("page-matrix.test-point.missing:TP-NOT-COVERED"));
   }

   @Test
   public void completeEvidenceCoverageProducesNoIssues() {
      DesignEvidence evidence = DesignFixtures.apiWithRequiredNameAndErrorCodes("INVALID_NAME");
      List<CanonicalCase> cases = DesignFixtures.list(
         DesignFixtures.formalCase("COVER-001", DesignFixtures.MODULE_USER, "api",
            "TP-MODULE-" + DesignFixtures.MODULE_USER, "TP-GEN-MAIN", "TP-GEN-NEG",
            "TP-GEN-BOUNDARY", "TP-API-REQ-name", "TP-API-OPT-nickname",
            "TP-API-ERR-INVALID_NAME", "TP-API-CRED-missing", "TP-API-CRED-expired",
            "TP-API-CRED-malformed", "TP-API-TENANT", "TP-API-IDEMP", "TP-API-DIRTY",
            "TP-STATE-INTERRUPT", "TP-STATE-BACKTRACK"));

      assertEquals(List.of(), validator.validate(evidence, cases));
   }

   public static List<String> codes(List<ValidationIssue> issues) {
      return issues.stream().map(ValidationIssue::code).collect(Collectors.toList());
   }

   private static List<Map<String, Object>> combined(List<Map<String, Object>> left,
                                                      List<Map<String, Object>> right) {
      List<Map<String, Object>> merged = new java.util.ArrayList<>(left);
      merged.addAll(right);
      return merged;
   }
}
