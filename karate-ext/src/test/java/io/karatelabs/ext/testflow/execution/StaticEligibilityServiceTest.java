package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationFixtures;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.web.WebFixtures;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Static formal accounting: every T-approved case stays in the denominator, every implemented
 * mapping gets a separate dry run, all units of a case must be eligible, and no claimed manifest
 * status is trusted without current evidence.
 */
public class StaticEligibilityServiceTest {

   @Rule
   public TemporaryFolder temporary = new TemporaryFolder();

   private Workspace workspace;
   private RunFixtures.FakeRunGateway gateway;

   @Before
   public void setUp() throws Exception {
      Path project = temporary.newFolder("project").toPath();
      workspace = Workspace.create(project, "flow-1");
      gateway = new RunFixtures.FakeRunGateway();
   }

   @Test
   public void eligibleMappingsRunDryAndDryEvidenceStaysSeparate() {
      AutomationManifest green = RunFixtures.restManifest();
      AutomationManifest red = webManifest();
      installRest(green, true);
      RunFixtures.writeSource(workspace, red.scriptRef(), RunFixtures.webCheckSource());
      install(red, RunFixtures.productRedFor(red), RunFixtures.dryEvidence(red));

      StaticEligibility result = service().account(
         List.of(RunFixtures.restCase(), AutomationFixtures.webCase()),
         List.of(green, red));

      assertEquals(2, gateway.requests().size());
      for (SuiteRequest request : gateway.requests()) {
         assertTrue(request.dryRun());
         assertEquals(SuiteRequest.ORIGIN_DRY_RUN, request.origin());
         assertEquals(SuiteRequest.MODE_STATIC, request.mode());
         assertTrue(request.sourceDigest().matches("[0-9a-f]{64}"));
      }
      assertEquals(2, result.approvedCases());
      assertEquals(1, result.formalEligibleGreen());
      assertEquals(1, result.formalEligibleProductRed());
      assertEquals(0, result.blocked());
      assertEquals(0, result.unimplemented());
      assertEquals("formal-eligible-green", result.caseResult("USR-001").eligibility());
      assertEquals("formal-eligible-product-red", result.caseResult("WEB-001").eligibility());
      assertNotNull(result.caseResult("USR-001").dryRunRunId());
      assertFalse(result.caseResult("USR-001").dryRunRunId()
         .equals("authoring-run-USR-001"));
      assertTrue(result.artifacts().stream()
         .anyMatch(artifact -> artifact.path().startsWith("automation/validation/dry-runs/")));
   }

   @Test
   public void blockedAndUnimplementedCasesRemainInTheDenominator() {
      AutomationManifest green = RunFixtures.restManifest();
      AutomationManifest red = webManifest();
      AutomationManifest blocked = grpcManifest();
      AutomationManifest unimplemented = AutomationManifest.notImplemented(
         AutomationFixtures.nativeMobileCase(), "no native mobile channel");
      installRest(green, true);
      RunFixtures.writeSource(workspace, red.scriptRef(), RunFixtures.webCheckSource());
      install(red, RunFixtures.productRedFor(red), RunFixtures.dryEvidence(red));
      install(blocked, RunFixtures.classifiedFor(blocked,
         AutomationManifest.AUTOMATION_DEFECT), RunFixtures.dryEvidence(blocked));

      StaticEligibility result = service().account(
         List.of(RunFixtures.restCase(), AutomationFixtures.webCase(),
            AutomationFixtures.grpcCase(), AutomationFixtures.nativeMobileCase()),
         List.of(green, red, blocked, unimplemented));

      assertEquals(4, result.approvedCases());
      assertEquals(1, result.formalEligibleGreen());
      assertEquals(1, result.formalEligibleProductRed());
      assertEquals(1, result.blocked());
      assertEquals(1, result.unimplemented());
      assertEquals("blocked", result.caseResult("GRPC-001").eligibility());
      assertEquals(AutomationManifest.NOT_VALIDATED,
         result.caseResult("GRPC-001").units().get(0).technicalStatus());
      assertTrue(issue(result, "GRPC-001", "channel.mismatch"));
      assertEquals("unimplemented", result.caseResult("MOB-001").eligibility());
      assertEquals(2, result.notRun().size());
      assertTrue(result.notRun().stream()
         .anyMatch(item -> item.caseId().equals("GRPC-001")));
      assertTrue(result.notRun().stream()
         .anyMatch(item -> item.caseId().equals("MOB-001")));
   }

   @Test
   public void declaredGreenIsNotTrustedWithoutCurrentEvidence() {
      AutomationManifest claimed = RunFixtures.webJsManifest();
      RunFixtures.installWebCheck(workspace, claimed);
      install(claimed, RunFixtures.classifiedFor(claimed,
         AutomationManifest.AUTOMATION_DEFECT), RunFixtures.dryEvidence(claimed));

      StaticEligibility result = service().account(
         List.of(WebFixtures.approvedCase()), List.of(claimed));

      assertEquals(1, result.approvedCases());
      assertEquals(0, result.formalEligibleGreen());
      assertEquals(1, result.blocked());
      assertEquals("blocked", result.caseResult(WebFixtures.CASE_ID).eligibility());
      assertEquals(AutomationManifest.AUTOMATION_DEFECT,
         result.caseResult(WebFixtures.CASE_ID).units().get(0).technicalStatus());
   }

   @Test
   public void bareParentMissingScenarioMissingAssertionAndNotCoveredBlock() {
      assertBlocked(greenManifest("automation/features/bare.feature",
            List.of("REQ-001"), List.of(RunFixtures.SCENARIO_MAIN),
            List.of(RunFixtures.ASSERTION_1)),
         RunFixtures.dryEvidenceFor(greenManifest("automation/features/bare.feature",
            List.of("REQ-001"), List.of(RunFixtures.SCENARIO_MAIN),
            List.of(RunFixtures.ASSERTION_1)), List.of(RunFixtures.SCENARIO_MAIN),
            List.of(RunFixtures.ASSERTION_1)), "bareParent");

      AutomationManifest missingScenario = greenManifest("automation/features/missing.feature",
         List.of("REQ-001/criterion-1"),
         List.of(RunFixtures.SCENARIO_MAIN, "USR-001-extra"),
         List.of(RunFixtures.ASSERTION_1));
      assertBlocked(missingScenario,
         RunFixtures.dryEvidenceFor(missingScenario, List.of(RunFixtures.SCENARIO_MAIN),
            List.of(RunFixtures.ASSERTION_1)), "notFound");

      AutomationManifest missingAssertion = greenManifest("automation/features/assert.feature",
         List.of("REQ-001/criterion-1"), List.of(RunFixtures.SCENARIO_MAIN),
         List.of(RunFixtures.ASSERTION_1, RunFixtures.ASSERTION_2));
      assertBlocked(missingAssertion,
         RunFixtures.dryEvidenceFor(missingAssertion, List.of(RunFixtures.SCENARIO_MAIN),
            List.of(RunFixtures.ASSERTION_1)), "notAsserted");

      AutomationManifest notCovered = greenManifest("automation/features/covered.feature",
         List.of("REQ-001/criterion-1", "REQ-001/criterion-2"),
         List.of(RunFixtures.SCENARIO_MAIN), List.of(RunFixtures.ASSERTION_1));
      assertBlocked(notCovered,
         RunFixtures.dryEvidenceFor(notCovered, List.of(RunFixtures.SCENARIO_MAIN),
            List.of(RunFixtures.ASSERTION_1)), "notCovered");
   }

   @Test
   public void zeroSelectionAndMissingUnitsBlock() {
      AutomationManifest manifest = greenManifest("automation/features/zero.feature",
         List.of("REQ-001/criterion-1"), List.of(RunFixtures.SCENARIO_MAIN),
         List.of(RunFixtures.ASSERTION_1));
      assertBlocked(manifest,
         RunFixtures.dryEvidenceFor(manifest, List.of(), List.of()), "selection");

      AutomationManifest twoUnits = greenManifest("automation/features/two.feature",
         List.of("REQ-001/criterion-1"),
         List.of(RunFixtures.SCENARIO_MAIN, RunFixtures.SCENARIO_VALIDATION),
         List.of(RunFixtures.ASSERTION_1, RunFixtures.ASSERTION_2));
      assertBlocked(twoUnits,
         RunFixtures.dryEvidenceFor(twoUnits, List.of(RunFixtures.SCENARIO_MAIN),
            List.of(RunFixtures.ASSERTION_1, RunFixtures.ASSERTION_2)), "notFound");
   }

   @Test
   public void oneUnimplementedUnitBlocksTheWholeCaseButKeepsItCounted() {
      AutomationManifest green = webManifest();
      AutomationManifest unimplementedUnit = AutomationManifest.notImplemented(
         AutomationFixtures.webCase(), "second unit was never authored");
      RunFixtures.writeSource(workspace, green.scriptRef(), RunFixtures.webCheckSource());
      install(green, RunFixtures.greenFor(green), RunFixtures.dryEvidence(green));

      StaticEligibility result = service().account(
         List.of(AutomationFixtures.webCase()), List.of(green, unimplementedUnit));

      assertEquals(1, result.approvedCases());
      assertEquals(0, result.formalEligibleGreen());
      assertEquals(1, result.blocked());
      assertEquals(0, result.unimplemented());
      assertEquals("blocked", result.caseResult("WEB-001").eligibility());
      assertEquals(2, result.caseResult("WEB-001").units().size());
      assertEquals(1, gateway.requests().size());
   }

   @Test
   public void approvedCaseWithoutManifestStaysUnimplementedInTheDenominator() {
      StaticEligibility result = service().account(
         List.of(RunFixtures.restCase()), List.of());

      assertEquals(1, result.approvedCases());
      assertEquals(0, result.formalEligibleGreen());
      assertEquals(0, result.formalEligibleProductRed());
      assertEquals(0, result.blocked());
      assertEquals(1, result.unimplemented());
      assertEquals("unimplemented", result.caseResult("USR-001").eligibility());
      assertTrue(gateway.requests().isEmpty());
   }

   @Test
   public void completeChecklistAndValidationArtifactsAreWritten() throws Exception {
      AutomationManifest green = RunFixtures.restManifest();
      AutomationManifest red = webManifest();
      installRest(green, true);
      RunFixtures.writeSource(workspace, red.scriptRef(), RunFixtures.webCheckSource());
      install(red, RunFixtures.productRedFor(red), RunFixtures.dryEvidence(red));

      StaticEligibility result = service().account(
         List.of(RunFixtures.restCase(), AutomationFixtures.webCase()),
         List.of(green, red));

      Path checklist = workspace.resolve("automation/validation/static-checklist.json");
      assertTrue(Files.isRegularFile(checklist));
      assertTrue(Files.isRegularFile(
         workspace.resolve("automation/validation/USR-001-technical-validation.json")));
      assertTrue(Files.isRegularFile(
         workspace.resolve("automation/validation/WEB-001-technical-validation.json")));
      assertTrue(result.artifacts().stream()
         .anyMatch(artifact -> artifact.path().equals(
            "automation/validation/static-checklist.json")));

      Map<String, Object> json = object(Files.readString(checklist, StandardCharsets.UTF_8));
      assertEquals(2, ((Number) json.get("approvedCases")).intValue());
      assertEquals(1, ((Number) json.get("formalEligibleGreen")).intValue());
      assertEquals(1, ((Number) json.get("formalEligibleProductRed")).intValue());
      assertEquals(0, ((Number) json.get("blocked")).intValue());
      assertEquals(0, ((Number) json.get("unimplemented")).intValue());
      assertFalse(json.containsKey("executionResult"));
      String text = Files.readString(checklist, StandardCharsets.UTF_8);
      assertTrue(text.contains("USR-001"));
      assertTrue(text.contains("WEB-001"));
      assertTrue(text.contains("formal-eligible-green"));
      assertTrue(text.contains("formal-eligible-product-red"));
      assertFalse(text.contains("executionResult"));

      List<String> dryRuns = names(
         workspace.resolve("automation/validation/dry-runs"));
      assertEquals(2, dryRuns.size());
      for (String name : dryRuns) {
         RunEvidence evidence = RunFixtures.readEvidence(Files.readAllBytes(
            workspace.resolve("automation/validation/dry-runs/" + name)));
         assertTrue(evidence.dryRun());
         assertTrue(evidence.executedUnits().isEmpty());
      }
   }

   @Test
   public void restRequiresSavedPassingReviewArtifact() {
      AutomationManifest manifest = RunFixtures.restManifest();
      installRest(manifest, false);

      StaticEligibility result = service().account(
         List.of(RunFixtures.restCase()), List.of(manifest));

      assertEquals(1, result.approvedCases());
      assertEquals(1, result.blocked());
      assertEquals("blocked", result.caseResult(RunFixtures.REST_CASE_ID).eligibility());
      assertTrue(issue(result, RunFixtures.REST_CASE_ID, "review.required"));
   }

   @Test
   public void restSavedReviewPlusRealEvidenceIsEligible() {
      AutomationManifest manifest = RunFixtures.restManifest();
      installRest(manifest, true);

      StaticEligibility result = service().account(
         List.of(RunFixtures.restCase()), List.of(manifest));

      assertEquals("formal-eligible-green",
         result.caseResult(RunFixtures.REST_CASE_ID).eligibility());
      assertEquals(1, result.formalEligibleGreen());
   }

   @Test
   public void tamperedRestReviewBlocks() {
      AutomationManifest manifest = RunFixtures.restManifest();
      installRest(manifest, true);
      workspace.replaceAtomic("automation/reviews/USR-001-technical-review.json",
         "tampered".getBytes(StandardCharsets.UTF_8));

      StaticEligibility result = service().account(
         List.of(RunFixtures.restCase()), List.of(manifest));

      assertEquals(1, result.blocked());
      assertTrue(issue(result, RunFixtures.REST_CASE_ID, "review.artifact"));
   }

   @Test
   public void restEvidenceMissingBlocksEvenWithSavedReview() {
      AutomationManifest manifest = RunFixtures.restManifest();
      RunFixtures.installRestSource(workspace, manifest);
      RunFixtures.installPassingRestReview(workspace);
      gateway.dryRun(manifest.scriptRef(), RunFixtures.dryEvidence(manifest));

      StaticEligibility result = service().account(
         List.of(RunFixtures.restCase()), List.of(manifest));

      assertEquals(1, result.blocked());
      assertTrue(issue(result, RunFixtures.REST_CASE_ID, "evidence.empty"));
   }

   @Test
   public void conventionalRestEvidencePathMakesTheRouteReachable() {
      AutomationManifest manifest = RunFixtures.restManifest("");
      RunFixtures.installRestSource(workspace, manifest);
      RunFixtures.installPassingRestReview(workspace);
      RunFixtures.writeEvidence(workspace, RunFixtures.REST_EVIDENCE,
         RunFixtures.greenFor(manifest));
      gateway.dryRun(manifest.scriptRef(), RunFixtures.dryEvidence(manifest));

      StaticEligibility result = service().account(
         List.of(RunFixtures.restCase()), List.of(manifest));

      assertEquals("formal-eligible-green",
         result.caseResult(RunFixtures.REST_CASE_ID).eligibility());
   }

   @Test
   public void duplicateApprovedCaseIdsAreRejected() {
      assertThrows(IllegalArgumentException.class, () -> service().account(
         List.of(RunFixtures.restCase(), RunFixtures.restCase()), List.of()));
   }

   @Test
   public void manifestApprovedCaseDigestMustMatchTheCurrentCase() {
      AutomationManifest manifest = RunFixtures.webJsManifest()
         .withApprovedCaseDigest("a".repeat(64));
      RunFixtures.installWebCheck(workspace, manifest);
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(),
         RunFixtures.greenFor(manifest));
      gateway.dryRun(manifest.scriptRef(), RunFixtures.dryEvidence(manifest));

      StaticEligibility result = service().account(
         List.of(AutomationFixtures.webCase()), List.of(manifest));

      assertEquals(1, result.blocked());
      assertTrue(issue(result, "WEB-001", "approvedCase.digest"));
   }

   @Test
   public void exactSourceScenarioAssertionAndCriterionMappingIsRequired() {
      CanonicalCase testCase = RunFixtures.restCase();
      String source = RunFixtures.taggedFeature("USR-001-other",
         List.of("USR-001-A9"), List.of("REQ-001/criterion-1"));
      AutomationManifest manifest = RunFixtures.manifestForSource(testCase,
         "automation/features/USR-001-mismatch.feature", source, List.of("USR-001-main"),
         List.of("REQ-001/criterion-1"), List.of("USR-001-A1"),
         RunFixtures.REST_EVIDENCE);
      RunFixtures.writeSource(workspace, manifest.scriptRef(), source);
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(),
         RunFixtures.greenFor(manifest));
      gateway.dryRun(manifest.scriptRef(), RunFixtures.dryEvidence(manifest));

      StaticEligibility result = service().account(List.of(testCase), List.of(manifest));

      assertEquals(1, result.blocked());
      assertTrue(issue(result, "USR-001", "mapping"));
   }

   @Test
   public void ambiguousUnequalCriterionToAssertionMappingFailsClosed() {
      CanonicalCase testCase = RunFixtures.restCase();
      String source = RunFixtures.taggedFeature("USR-001-main",
         List.of("USR-001-A1", "USR-001-A2", "USR-001-A3"),
         List.of("REQ-001/criterion-1", "REQ-001/criterion-2"));
      AutomationManifest manifest = RunFixtures.manifestForSource(testCase,
         "automation/features/USR-001-ambiguous.feature", source, List.of("USR-001-main"),
         List.of("REQ-001/criterion-1", "REQ-001/criterion-2"),
         List.of("USR-001-A1", "USR-001-A2", "USR-001-A3"), RunFixtures.REST_EVIDENCE);
      RunFixtures.writeSource(workspace, manifest.scriptRef(), source);
      gateway.dryRun(manifest.scriptRef(), RunFixtures.dryEvidence(manifest));

      StaticEligibility result = service().account(List.of(testCase), List.of(manifest));

      assertEquals(1, result.blocked());
      assertTrue(issue(result, "USR-001", "notCovered"));
   }

   @Test
   public void oneCriterionMayExplicitlyCoverManyAssertions() {
      AutomationManifest manifest = RunFixtures.restManifest();
      installRest(manifest, true);

      StaticEligibility result = service().account(
         List.of(RunFixtures.restCase()), List.of(manifest));

      assertEquals("formal-eligible-green", result.caseResult("USR-001").eligibility());
      assertEquals(1, manifest.requirementCriteria().size());
      assertEquals(4, manifest.assertionIds().size());
   }

   @Test
   public void realWebJsDryRunSuppliesSelectionWithoutExecutedProof() throws Exception {
      AutomationManifest manifest = RunFixtures.webJsManifest();
      RunFixtures.installWebCheck(workspace, manifest);
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(),
         RunFixtures.greenFor(manifest));
      KarateRunGateway real = new KarateRunGateway(workspace.projectRoot());

      StaticEligibility result = new StaticEligibilityService(real, workspace)
         .account(List.of(WebFixtures.approvedCase()), List.of(manifest));

      assertEquals("formal-eligible-green",
         result.caseResult(WebFixtures.CASE_ID).eligibility());
      List<String> dryRuns = names(workspace.resolve("automation/validation/dry-runs"));
      assertEquals(1, dryRuns.size());
      RunEvidence dry = RunFixtures.readEvidence(Files.readAllBytes(
         workspace.resolve("automation/validation/dry-runs/" + dryRuns.get(0))));
      assertTrue(dry.dryRun());
      assertTrue(dry.executedUnits().isEmpty());
      assertTrue(dry.assertions().isEmpty());
      assertTrue(dry.selectedScenarioStableIds().contains(WebFixtures.SCENARIO_ID));
      RunEvidence.Unit selected = dry.selectedUnits().stream()
         .filter(unit -> unit.scenarioStableId().equals(WebFixtures.SCENARIO_ID))
         .findFirst().orElseThrow();
      assertTrue(selected.assertionIds()
         .containsAll(List.of(WebFixtures.ASSERTION_1, WebFixtures.ASSERTION_2)));
   }

   @Test
   public void blankAndDuplicateSourceScenarioIdsBlock() {
      String blank = """
         Feature: fixture

           @assertion=USR-001-A1
           @req=REQ-001/criterion-1
           Scenario: untagged
             * match 1 == 1
         """;
      AutomationManifest blankManifest = RunFixtures.manifestForSource(
         RunFixtures.restCase(), "automation/features/blank-scenario.feature", blank,
         List.of("USR-001-main"), List.of("REQ-001/criterion-1"),
         List.of("USR-001-A1"), RunFixtures.REST_EVIDENCE);
      assertSourceBlocked(blankManifest, blank, "scenario.blank");

      String duplicate = """
         Feature: fixture

           @scenario=USR-001-main @assertion=USR-001-A1 @req=REQ-001/criterion-1
           Scenario: first
             * match 1 == 1

           @scenario=USR-001-main @assertion=USR-001-A1 @req=REQ-001/criterion-1
           Scenario: second
             * match 1 == 1
         """;
      AutomationManifest duplicateManifest = RunFixtures.manifestForSource(
         RunFixtures.restCase(), "automation/features/duplicate-scenario.feature", duplicate,
         List.of("USR-001-main"), List.of("REQ-001/criterion-1"),
         List.of("USR-001-A1"), RunFixtures.REST_EVIDENCE);
      assertSourceBlocked(duplicateManifest, duplicate, "scenario.duplicate");
   }

   @Test
   public void nonSupportedFeatureChannelIsBlocked() {
      CanonicalCase testCase = AutomationFixtures.grpcCase();
      String source = RunFixtures.taggedFeature("GRPC-001-main",
         List.of("GRPC-001-A1"), List.of("REQ-001/criterion-1"));
      AutomationManifest manifest = RunFixtures.manifestForSource(testCase,
         "automation/features/GRPC-001.feature", source, List.of("GRPC-001-main"),
         List.of("REQ-001/criterion-1"), List.of("GRPC-001-A1"),
         "automation/evidence/GRPC-001-authoring-evidence.json");
      RunFixtures.writeSource(workspace, manifest.scriptRef(), source);
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(),
         RunFixtures.greenFor(manifest));
      gateway.dryRun(manifest.scriptRef(), RunFixtures.dryEvidence(manifest));

      StaticEligibility result = service().account(List.of(testCase), List.of(manifest));

      assertEquals(1, result.blocked());
      assertTrue(issue(result, "GRPC-001", "channel.mismatch"));
   }

   @Test
   public void workspaceFreeAccountingNeverMakesAnImplementedUnitEligible() {
      AutomationManifest manifest = webManifest();
      gateway.dryRun(manifest.scriptRef(), RunFixtures.dryEvidence(manifest));

      StaticEligibility result = new StaticEligibilityService(gateway).account(
         List.of(AutomationFixtures.webCase()), List.of(manifest));

      assertEquals(1, result.approvedCases());
      assertEquals(1, result.blocked());
      assertEquals("blocked", result.caseResult("WEB-001").eligibility());
      assertTrue(issue(result, "WEB-001", "context.required"));
      assertTrue(gateway.requests().isEmpty());
   }

   @Test
   public void performanceCandidateYesRemainsBlockedByLayerNotCandidate() {
      CanonicalCase performance = RunFixtures.performanceCaseCandidateYes();
      String source = RunFixtures.taggedFeature("PERF-001-main",
         List.of("PERF-001-A1"), List.of("REQ-001/criterion-1"));
      AutomationManifest manifest = RunFixtures.manifestForSource(performance,
         "automation/features/PERF-001.feature", source, List.of("PERF-001-main"),
         List.of("REQ-001/criterion-1"), List.of("PERF-001-A1"),
         "automation/evidence/PERF-001-authoring-evidence.json");
      RunFixtures.writeSource(workspace, manifest.scriptRef(), source);
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(),
         RunFixtures.greenFor(manifest));
      gateway.dryRun(manifest.scriptRef(), RunFixtures.dryEvidence(manifest));

      StaticEligibility result = service().account(
         List.of(performance), List.of(manifest));

      assertEquals(1, result.blocked());
      assertEquals("blocked", result.caseResult("PERF-001").eligibility());
      assertTrue(issue(result, "PERF-001", "performance.blocked"));
   }

   private void assertSourceBlocked(AutomationManifest manifest, String source,
                                    String reasonFragment) {
      RunFixtures.writeSource(workspace, manifest.scriptRef(), source);
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(),
         RunFixtures.greenFor(manifest));
      gateway.dryRun(manifest.scriptRef(), RunFixtures.dryEvidence(manifest));

      StaticEligibility result = service().account(
         List.of(RunFixtures.restCase()), List.of(manifest));

      assertEquals(1, result.blocked());
      assertTrue(issue(result, RunFixtures.REST_CASE_ID, reasonFragment));
   }

   private void installRest(AutomationManifest manifest, boolean review) {
      RunFixtures.installRestSource(workspace, manifest);
      if (review) {
         RunFixtures.installPassingRestReview(workspace);
      }
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(),
         RunFixtures.greenFor(manifest));
      gateway.dryRun(manifest.scriptRef(), RunFixtures.dryEvidence(manifest));
   }

   private static boolean issue(StaticEligibility result, String caseId, String fragment) {
      return result.caseResult(caseId).issues().stream()
         .anyMatch(issue -> issue.contains(fragment));
   }

   private StaticEligibilityService service() {
      return new StaticEligibilityService(gateway, workspace);
   }

   private void install(AutomationManifest manifest, RunEvidence authoring, RunEvidence dryRun) {
      ensureSource(manifest);
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(), authoring);
      gateway.dryRun(manifest.scriptRef(), dryRun);
   }

   private void assertBlocked(AutomationManifest manifest, RunEvidence dryRun,
                              String reasonFragment) {
      gateway = new RunFixtures.FakeRunGateway();
      ensureSource(manifest);
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(), RunFixtures.greenFor(manifest));
      gateway.dryRun(manifest.scriptRef(), dryRun);

      StaticEligibility result = service().account(
         List.of(RunFixtures.restCase()), List.of(manifest));

      assertEquals(1, result.approvedCases());
      assertEquals(1, result.blocked());
      assertEquals("blocked", result.caseResult("USR-001").eligibility());
      assertTrue("expected an issue containing " + reasonFragment + " in "
            + result.caseResult("USR-001").issues(),
         result.caseResult("USR-001").issues().stream()
            .anyMatch(issue -> issue.contains(reasonFragment)));
   }

   private void ensureSource(AutomationManifest manifest) {
      if (manifest.scriptRef().isBlank() || manifest.scenarioStableIds().isEmpty()) {
         return;
      }
      try {
         if (Files.isRegularFile(workspace.resolve(manifest.scriptRef()))) {
            return;
         }
      } catch (RuntimeException e) {
         return;
      }
      RunFixtures.writeSource(workspace, manifest.scriptRef(), sourceFor(manifest));
   }

   private static String sourceFor(AutomationManifest manifest) {
      return RunFixtures.taggedFeature(manifest.scenarioStableIds(),
         manifest.assertionIds(), manifest.requirementCriteria());
   }

   private AutomationManifest greenManifest(String scriptRef, List<String> criteria,
                                            List<String> scenarioIds,
                                            List<String> assertionIds) {
      String source = RunFixtures.taggedFeature(scenarioIds, assertionIds, criteria);
      return new AutomationManifest(RunFixtures.CASE_ID,
         AutomationManifest.caseDigest(RunFixtures.restCase()), scriptRef, scenarioIds, criteria,
         assertionIds, Sha256.a(source.getBytes(StandardCharsets.UTF_8)),
         AutomationManifest.IMPLEMENTED, AutomationManifest.NOT_VALIDATED,
         "runs/authoring/" + RunFixtures.CASE_ID + ".json", List.of("run-authoring-1"),
         List.of(), AutomationManifest.RunProjection.empty());
   }

   private AutomationManifest webManifest() {
      List<String> scenarios = List.of("WEB-001-main");
      List<String> assertions = List.of("WEB-001-A1");
      List<String> criteria = AutomationFixtures.webCase()
         .metadataStrings("requirementCriteria");
      return RunFixtures.manifestForSource(AutomationFixtures.webCase(),
         "automation/checks/WEB-001.js", RunFixtures.webCheckSource(), scenarios, criteria,
         assertions, "runs/authoring/WEB-001.json");
   }

   private AutomationManifest grpcManifest() {
      List<String> scenarios = List.of("GRPC-001-main");
      List<String> assertions = List.of("GRPC-001-A1");
      List<String> criteria = AutomationFixtures.grpcCase()
         .metadataStrings("requirementCriteria");
      String source = RunFixtures.taggedFeature(scenarios, assertions, criteria);
      return RunFixtures.manifestForSource(AutomationFixtures.grpcCase(),
         "automation/features/GRPC-001.feature", source, scenarios, criteria, assertions,
         "runs/authoring/GRPC-001.json");
   }

   private static Map<String, Object> object(String json) {
      Object parsed = Json.of(json).value();
      assertTrue(parsed instanceof Map);
      @SuppressWarnings("unchecked")
      Map<String, Object> map = (Map<String, Object>) parsed;
      return map;
   }

   private static List<String> names(Path directory) throws Exception {
      try (var stream = Files.list(directory)) {
         return stream.map(path -> path.getFileName().toString()).sorted().toList();
      }
   }
}
