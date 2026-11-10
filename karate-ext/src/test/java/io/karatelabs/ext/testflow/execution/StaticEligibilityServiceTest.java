package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.automation.AutomationFixtures;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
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
      AutomationManifest green = RunFixtures.greenManifest();
      AutomationManifest red = webManifest();
      install(green, RunFixtures.greenFor(green), RunFixtures.dryEvidence(green));
      install(red, RunFixtures.productRedFor(red), RunFixtures.dryEvidence(red));

      StaticEligibility result = service().account(
         List.of(AutomationFixtures.formalApiCase(), AutomationFixtures.webCase()),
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
      AutomationManifest green = RunFixtures.greenManifest();
      AutomationManifest red = webManifest();
      AutomationManifest blocked = grpcManifest();
      AutomationManifest unimplemented = AutomationManifest.notImplemented(
         AutomationFixtures.nativeMobileCase(), "no native mobile channel");
      install(green, RunFixtures.greenFor(green), RunFixtures.dryEvidence(green));
      install(red, RunFixtures.productRedFor(red), RunFixtures.dryEvidence(red));
      install(blocked, RunFixtures.classifiedFor(blocked,
         AutomationManifest.AUTOMATION_DEFECT), RunFixtures.dryEvidence(blocked));

      StaticEligibility result = service().account(
         List.of(AutomationFixtures.formalApiCase(), AutomationFixtures.webCase(),
            AutomationFixtures.grpcCase(), AutomationFixtures.nativeMobileCase()),
         List.of(green, red, blocked, unimplemented));

      assertEquals(4, result.approvedCases());
      assertEquals(1, result.formalEligibleGreen());
      assertEquals(1, result.formalEligibleProductRed());
      assertEquals(1, result.blocked());
      assertEquals(1, result.unimplemented());
      assertEquals("blocked", result.caseResult("GRPC-001").eligibility());
      assertEquals(AutomationManifest.AUTOMATION_DEFECT,
         result.caseResult("GRPC-001").units().get(0).technicalStatus());
      assertEquals("unimplemented", result.caseResult("MOB-001").eligibility());
      assertEquals(2, result.notRun().size());
      assertTrue(result.notRun().stream()
         .anyMatch(item -> item.caseId().equals("GRPC-001")));
      assertTrue(result.notRun().stream()
         .anyMatch(item -> item.caseId().equals("MOB-001")));
   }

   @Test
   public void declaredGreenIsNotTrustedWithoutCurrentEvidence() {
      AutomationManifest claimed = AutomationFixtures.valid();
      install(claimed, RunFixtures.classifiedFor(claimed,
         AutomationManifest.AUTOMATION_DEFECT), RunFixtures.dryEvidence(claimed));

      StaticEligibility result = service().account(
         List.of(AutomationFixtures.formalApiCase()), List.of(claimed));

      assertEquals(1, result.approvedCases());
      assertEquals(0, result.formalEligibleGreen());
      assertEquals(1, result.blocked());
      assertEquals("blocked", result.caseResult("USR-001").eligibility());
      assertEquals(AutomationManifest.AUTOMATION_DEFECT,
         result.caseResult("USR-001").units().get(0).technicalStatus());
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
      AutomationManifest green = RunFixtures.greenManifest();
      AutomationManifest unimplementedUnit = AutomationManifest.notImplemented(
         AutomationFixtures.formalApiCase(), "second unit was never authored");
      install(green, RunFixtures.greenFor(green), RunFixtures.dryEvidence(green));

      StaticEligibility result = service().account(
         List.of(AutomationFixtures.formalApiCase()), List.of(green, unimplementedUnit));

      assertEquals(1, result.approvedCases());
      assertEquals(0, result.formalEligibleGreen());
      assertEquals(1, result.blocked());
      assertEquals(0, result.unimplemented());
      assertEquals("blocked", result.caseResult("USR-001").eligibility());
      assertEquals(2, result.caseResult("USR-001").units().size());
      assertEquals(1, gateway.requests().size());
   }

   @Test
   public void approvedCaseWithoutManifestStaysUnimplementedInTheDenominator() {
      StaticEligibility result = service().account(
         List.of(AutomationFixtures.formalApiCase()), List.of());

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
      AutomationManifest green = RunFixtures.greenManifest();
      AutomationManifest red = webManifest();
      install(green, RunFixtures.greenFor(green), RunFixtures.dryEvidence(green));
      install(red, RunFixtures.productRedFor(red), RunFixtures.dryEvidence(red));

      StaticEligibility result = service().account(
         List.of(AutomationFixtures.formalApiCase(), AutomationFixtures.webCase()),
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

   private StaticEligibilityService service() {
      return new StaticEligibilityService(gateway, workspace);
   }

   private void install(AutomationManifest manifest, RunEvidence authoring, RunEvidence dryRun) {
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(), authoring);
      gateway.dryRun(manifest.scriptRef(), dryRun);
   }

   private void assertBlocked(AutomationManifest manifest, RunEvidence dryRun,
                              String reasonFragment) {
      gateway = new RunFixtures.FakeRunGateway();
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(), RunFixtures.greenFor(manifest));
      gateway.dryRun(manifest.scriptRef(), dryRun);

      StaticEligibility result = service().account(
         List.of(AutomationFixtures.formalApiCase()), List.of(manifest));

      assertEquals(1, result.approvedCases());
      assertEquals(1, result.blocked());
      assertEquals("blocked", result.caseResult("USR-001").eligibility());
      assertTrue("expected an issue containing " + reasonFragment + " in "
            + result.caseResult("USR-001").issues(),
         result.caseResult("USR-001").issues().stream()
            .anyMatch(issue -> issue.contains(reasonFragment)));
   }

   private AutomationManifest greenManifest(String scriptRef, List<String> criteria,
                                            List<String> scenarioIds,
                                            List<String> assertionIds) {
      return new AutomationManifest(RunFixtures.CASE_ID,
         RunFixtures.greenManifest().approvedCaseDigest(), scriptRef, scenarioIds, criteria,
         assertionIds, RunFixtures.greenManifest().sourceDigest(),
         AutomationManifest.IMPLEMENTED, AutomationManifest.NOT_VALIDATED,
         "runs/authoring/" + RunFixtures.CASE_ID + ".json", List.of("run-authoring-1"),
         List.of(), AutomationManifest.RunProjection.empty());
   }

   private AutomationManifest webManifest() {
      return RunFixtures.implementedManifest(AutomationFixtures.webCase(),
         "automation/checks/WEB-001.js", "d".repeat(64),
         "runs/authoring/WEB-001.json", List.of("WEB-001-main"), List.of("WEB-001-A1"));
   }

   private AutomationManifest grpcManifest() {
      return RunFixtures.implementedManifest(AutomationFixtures.grpcCase(),
         "automation/features/GRPC-001.feature", "e".repeat(64),
         "runs/authoring/GRPC-001.json", List.of("GRPC-001-main"),
         List.of("GRPC-001-A1"));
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
