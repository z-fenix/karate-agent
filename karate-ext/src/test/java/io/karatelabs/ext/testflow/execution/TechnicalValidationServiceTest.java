package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationFixtures;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Final-source technical validation: only real, settled, clean-reset execution of the exact saved
 * source with complete approved assertion evidence can be verified green; a reliable approved
 * business-assertion red is only eligible for one formal confirmation. Neither writes a canonical
 * business execution result.
 */
public class TechnicalValidationServiceTest {

   @Rule
   public TemporaryFolder temporary = new TemporaryFolder();

   private final TechnicalValidationService validator = new TechnicalValidationService();

   @Test
   public void greenWithoutExecutedAssertionIsNotVerified() {
      TechnicalValidation result = validator.validate(AutomationFixtures.valid(),
         RunFixtures.greenWithNoAssertions());

      assertEquals("inconclusive", result.status());
      assertEquals("implemented", result.automationStatus());
      assertFalse(result.formalEligible());
   }

   @Test
   public void reliableApprovedAssertionRedIsEligibleButNotVerifiedOrBusinessFailure() {
      TechnicalValidation result = validator.validate(AutomationFixtures.valid(),
         RunFixtures.productRedWithExpectedActual());

      assertEquals("validated-product-red", result.status());
      assertEquals("implemented", result.automationStatus());
      assertTrue(result.formalEligible());
      assertNull(result.businessExecutionResult());
   }

   @Test
   public void verifiedGreenRequiresRealSettledExactSourceRun() {
      TechnicalValidation green = validator.validate(AutomationFixtures.valid(),
         RunFixtures.green());
      assertEquals("verified-green", green.status());
      assertEquals("verified", green.automationStatus());
      assertTrue(green.formalEligible());
      assertTrue(green.targetReached());
      assertTrue(green.missingAssertionIds().isEmpty());

      assertNotValidated(validator.validate(AutomationFixtures.valid(),
         RunFixtures.sourceChanged()), "source");
      assertNotValidated(validator.validate(AutomationFixtures.valid(),
         RunFixtures.approvedCaseChanged()), "case");
      assertNotValidated(validator.validate(AutomationFixtures.valid(),
         RunFixtures.unsettled()), "settled");
      assertNotValidated(validator.validate(AutomationFixtures.valid(),
         RunFixtures.uncleanReset()), "reset");
      assertNotValidated(validator.validate(AutomationFixtures.valid(),
         RunFixtures.dryRun()), "dry");
      assertNotValidated(validator.validate(AutomationFixtures.valid(),
         RunFixtures.simulated()), "simulated");
      assertNotValidated(validator.validate(AutomationFixtures.valid(),
         RunFixtures.modelInvoked()), "model");
      assertNotValidated(validator.validate(AutomationFixtures.valid(),
         RunFixtures.mockOnlyGreen()), "mock");
      assertNotValidated(validator.validate(AutomationFixtures.valid(),
         RunEvidence.empty()), "empty");
   }

   @Test
   public void zeroSelectionMissingUnitsAndMissingAssertionsAreInconclusive() {
      assertInconclusive(RunFixtures.zeroSelection());
      assertInconclusive(RunFixtures.missingUnit());
      assertInconclusive(RunFixtures.missingAssertion());
      assertInconclusive(RunFixtures.passedRunWithFailedOutcome());
      assertInconclusive(RunFixtures.unapprovedAssertion());
   }

   @Test
   public void productRedNeedsExpectedActualAndFailedStepEvidence() {
      assertInconclusive(RunFixtures.productRedBlankActual());
      assertInconclusive(RunFixtures.productRedBlankFailedStep());
      assertInconclusive(RunFixtures.inconsistentFailedOutcome());
      assertInconclusive(RunFixtures.failedWithoutApprovedAssertion());
   }

   @Test
   public void navigationAndEnvironmentProblemsNeverBecomeProductRed() {
      TechnicalValidation navigation = validator.validate(AutomationFixtures.valid(),
         RunFixtures.navigationMiss());
      assertEquals("automation-defect", navigation.status());
      assertEquals("implemented", navigation.automationStatus());
      assertFalse(navigation.formalEligible());
      assertNull(navigation.businessExecutionResult());

      TechnicalValidation environment = validator.validate(AutomationFixtures.valid(),
         RunFixtures.environmentUnavailable());
      assertEquals("environment-blocker", environment.status());
      assertFalse(environment.formalEligible());
   }

   @Test
   public void explicitFailureClassificationsAreNeverProductRed() {
      assertEquals("automation-defect", status(RunFixtures.automationDefect()));
      assertEquals("environment-blocker", status(RunFixtures.environmentBlocker()));
      assertEquals("requirements-review-required", status(RunFixtures.requirementsReviewRequired()));
      assertEquals("inconclusive", status(RunFixtures.classifiedInconclusive()));
   }

   @Test
   public void zeroAssertionManifestCannotBecomeVerified() {
      AutomationManifest noAssertions = AutomationFixtures.valid()
         .withAssertionIds(List.of());
      TechnicalValidation result = validator.validate(noAssertions, RunFixtures.green());

      assertEquals("inconclusive", result.status());
      assertEquals("implemented", result.automationStatus());
      assertFalse(result.formalEligible());
   }

   @Test
   public void notImplementedManifestNeverValidates() {
      AutomationManifest unimplemented = AutomationManifest.notImplemented(
         AutomationFixtures.formalApiCase(), "no script");

      TechnicalValidation result = validator.validate(unimplemented, RunFixtures.green());
      assertEquals("not-validated", result.status());
      assertEquals("not_implemented", result.automationStatus());
      assertFalse(result.formalEligible());
      assertNull(result.businessExecutionResult());
   }

   @Test
   public void formalEligibilityKeyBindsExactCaseSourceAndAssertionDigests() {
      AutomationManifest manifest = AutomationFixtures.valid();
      FormalEligibilityKey key = FormalEligibilityKey.of(manifest);

      assertEquals(manifest.caseId(), key.caseId());
      assertEquals(manifest.approvedCaseDigest(), key.approvedCaseDigest());
      assertEquals(manifest.sourceDigest(), key.sourceDigest());
      assertTrue(key.assertionIdsDigest().matches("[0-9a-f]{64}"));
      assertEquals(key, FormalEligibilityKey.of(manifest));

      assertNotEquals(key, FormalEligibilityKey.of(manifest.withSourceDigest("a".repeat(64))));
      assertNotEquals(key,
         FormalEligibilityKey.of(manifest.withApprovedCaseDigest("a".repeat(64))));
      assertNotEquals(key,
         FormalEligibilityKey.of(manifest.withAssertionIds(List.of(RunFixtures.ASSERTION_1))));
      assertEquals(key, FormalEligibilityKey.of(manifest.withAssertionIds(
         List.of(RunFixtures.ASSERTION_2, RunFixtures.ASSERTION_1))));

      AutomationManifest otherCase = new AutomationManifest("USR-999",
         manifest.approvedCaseDigest(), manifest.scriptRef(), manifest.scenarioStableIds(),
         manifest.requirementCriteria(), manifest.assertionIds(), manifest.sourceDigest(),
         manifest.automationStatus(), manifest.technicalValidation(), manifest.evidenceRef(),
         manifest.authoringRunIds(), manifest.limitations(), manifest.runProjection());
      assertNotEquals(key, FormalEligibilityKey.of(otherCase));
   }

   @Test
   public void gatewayRunsLocalFeatureAndReadsPersistedEvidence() throws Exception {
      Path project = temporary.newFolder("local-project").toPath();
      Path feature = project.resolve("check.feature");
      Files.writeString(feature, """
         Feature: local deterministic check

           @scenario=LOCAL-001-main @assertion=LOCAL-001-A1
           Scenario: literal assertion
             * match 1 == 1
         """, StandardCharsets.UTF_8);
      String digest = Sha256.a(Files.readAllBytes(feature));
      KarateRunGateway gateway = new KarateRunGateway(project);

      RunRecord record = gateway.suite(SuiteRequest.builder()
         .paths("check.feature").origin(SuiteRequest.ORIGIN_FORMAL)
         .mode(SuiteRequest.MODE_FORMAL).caseId("LOCAL-001").sourceDigest(digest)
         .environment("local").target("local://check").provider("local")
         .build());

      assertEquals(RunEvidence.STATUS_PASSED, record.terminalStatus());
      assertTrue(record.terminal());
      assertEquals(digest, record.sourceDigest());
      RunEvidence evidence = gateway.readEvidence(record.runId());
      assertFalse(evidence.dryRun());
      assertTrue(evidence.settled());
      assertEquals(digest, evidence.sourceDigest());
      assertEquals("unsupported", evidence.origin());
      assertTrue(evidence.target().provider().isEmpty());
      assertTrue(evidence.executedAssertionIds().contains("LOCAL-001-A1"));
      assertEquals("1", evidence.assertions().get(0).expected());
      assertEquals("1", evidence.assertions().get(0).actual());

      Files.delete(project.resolve("runs").resolve(record.runId())
         .resolve("testflow-run-evidence.json"));
      RunEvidence rederived = gateway.readEvidence(record.runId());
      assertEquals(RunEvidence.STATUS_PASSED, rederived.terminalStatus());
      assertEquals(digest, rederived.sourceDigest());
      assertTrue(rederived.executedAssertionIds().contains("LOCAL-001-A1"));
   }

   @Test
   public void gatewayRejectsChangedFinalSourceBeforeExecution() throws Exception {
      Path project = temporary.newFolder("changed-source-project").toPath();
      Files.writeString(project.resolve("check.feature"), """
         Feature: local deterministic check

           @scenario=LOCAL-001-main @assertion=LOCAL-001-A1
           Scenario: literal assertion
             * match 1 == 1
         """, StandardCharsets.UTF_8);
      KarateRunGateway gateway = new KarateRunGateway(project);
      SuiteRequest request = SuiteRequest.builder()
         .paths("check.feature").origin(SuiteRequest.ORIGIN_FORMAL)
         .mode(SuiteRequest.MODE_FORMAL).caseId("LOCAL-001")
         .sourceDigest("f".repeat(64))
         .build();
      try {
         gateway.suite(request);
         throw new AssertionError("expected the changed final source to be rejected");
      } catch (IllegalStateException expected) {
         assertTrue(expected.getMessage().contains("source bytes changed"));
      }
   }

   @Test
   public void productRedExceptionAllowsOnlyAbortedLaterAssertionsInTheSameScenario() {
      TechnicalValidation aborted = validator.validate(RunFixtures.abortedScenarioManifest(),
         RunFixtures.productRedAbortedWithinScenario());
      assertEquals("validated-product-red", aborted.status());
      assertTrue(aborted.formalEligible());

      TechnicalValidation missingUnit = validator.validate(AutomationFixtures.valid(),
         RunFixtures.productRedMissingScenarioUnit());
      assertEquals("inconclusive", missingUnit.status());
      assertFalse(missingUnit.formalEligible());
   }

   @Test
   public void formalMetadataAloneNeverManufacturesValidation() throws Exception {
      Path project = temporary.newFolder("formal-metadata-project").toPath();
      writeManifestFeature(project);
      String digest = Sha256.a(Files.readAllBytes(project.resolve("check.feature")));
      AutomationManifest manifest = RunFixtures.greenManifest().withSourceDigest(digest);
      KarateRunGateway gateway = new KarateRunGateway(project);

      RunRecord record = gateway.suite(SuiteRequest.builder()
         .paths("check.feature").formal(true).origin(SuiteRequest.ORIGIN_FORMAL)
         .mode(SuiteRequest.MODE_FORMAL).caseId(RunFixtures.CASE_ID)
         .sourceDigest(digest).target("config://only").build());

      assertTrue(Boolean.TRUE.equals(record.attributes().get("formal")));
      assertEquals("config://only", record.target());
      Map<String, Object> meta = object(project.resolve("runs").resolve(record.runId())
         .resolve("meta.json"));
      assertEquals(Boolean.TRUE, meta.get("formal"));

      RunEvidence evidence = gateway.readEvidence(record.runId());
      assertEquals("unsupported", evidence.origin());
      assertTrue(evidence.approvedCaseDigest().isEmpty());
      assertFalse(evidence.cleanReset());
      TechnicalValidation validation = validator.validate(manifest, evidence);
      assertEquals("not-validated", validation.status());
      assertFalse(validation.formalEligible());
   }

   @Test
   public void channelOwnedObservationSuppliesProofAndSeparatesConfiguration() throws Exception {
      Path project = temporary.newFolder("observed-project").toPath();
      writeManifestFeature(project);
      String digest = Sha256.a(Files.readAllBytes(project.resolve("check.feature")));
      AutomationManifest manifest = RunFixtures.greenManifest().withSourceDigest(digest);
      KarateRunGateway gateway = new KarateRunGateway(project,
         RunFixtures.observation(manifest, SuiteRequest.ORIGIN_FORMAL, "observed://check",
            "local", "local", true, "observed://check", true));

      RunRecord record = gateway.suite(SuiteRequest.builder()
         .paths("check.feature").formal(true).origin(SuiteRequest.ORIGIN_FORMAL)
         .mode(SuiteRequest.MODE_FORMAL).caseId(RunFixtures.CASE_ID)
         .sourceDigest(digest).target("config://only").build());

      assertEquals("config://only", record.target());
      RunEvidence evidence = gateway.readEvidence(record.runId());
      assertEquals(SuiteRequest.ORIGIN_FORMAL, evidence.origin());
      assertEquals(manifest.approvedCaseDigest(), evidence.approvedCaseDigest());
      assertEquals("observed://check", evidence.target().url());
      assertTrue(evidence.cleanReset());
      assertEquals("verified-green", validator.validate(manifest, evidence).status());
   }

   private void writeManifestFeature(Path project) throws Exception {
      Files.writeString(project.resolve("check.feature"), """
         Feature: local deterministic check

           @scenario=USR-001-main @assertion=USR-001-A1
           Scenario: main
             * match 1 == 1

           @scenario=USR-001-validation @assertion=USR-001-A2
           Scenario: validation
             * match 1 == 1
         """, StandardCharsets.UTF_8);
   }

   private static Map<String, Object> object(Path file) throws Exception {
      Object parsed = Json.of(Files.readString(file, StandardCharsets.UTF_8)).value();
      assertTrue(parsed instanceof Map);
      @SuppressWarnings("unchecked")
      Map<String, Object> map = (Map<String, Object>) parsed;
      return map;
   }

   @Test
   public void declaredSourceDigestRequiresExactlyOneConfinedRegularFile() throws Exception {
      Path project = temporary.newFolder("source-paths-project").toPath();
      Files.createDirectories(project.resolve("sources"));
      Files.writeString(project.resolve("one.feature"), "Feature: one\n");
      Files.writeString(project.resolve("two.feature"), "Feature: two\n");
      String digest = Sha256.a(Files.readAllBytes(project.resolve("one.feature")));
      KarateRunGateway gateway = new KarateRunGateway(project);

      assertRejected(gateway, digest, "sources");
      assertRejected(gateway, digest, "one.feature", "two.feature");
      assertRejected(gateway, digest, "classpath:one.feature");
      assertRejected(gateway, digest, "missing.feature");
      assertRejected(gateway, digest, "../outside.feature");
   }

   private static void assertRejected(RunGateway gateway, String digest, String... paths) {
      SuiteRequest request = SuiteRequest.builder()
         .paths(paths).origin(SuiteRequest.ORIGIN_FORMAL).mode(SuiteRequest.MODE_FORMAL)
         .caseId("LOCAL-001").sourceDigest(digest).build();
      assertThrows(IllegalArgumentException.class, () -> gateway.suite(request));
   }

   private String status(RunEvidence evidence) {
      TechnicalValidation result = validator.validate(AutomationFixtures.valid(), evidence);
      assertEquals("implemented", result.automationStatus());
      assertFalse(result.formalEligible());
      assertNull(result.businessExecutionResult());
      return result.status();
   }

   private void assertNotValidated(TechnicalValidation result, String reasonFragment) {
      assertEquals("not-validated", result.status());
      assertFalse(result.formalEligible());
      assertNull(result.businessExecutionResult());
      assertTrue("expected a reason containing " + reasonFragment + " in " + result.issues(),
         result.issues().stream().anyMatch(issue -> issue.contains(reasonFragment)));
   }

   private void assertInconclusive(RunEvidence evidence) {
      TechnicalValidation result = validator.validate(AutomationFixtures.valid(), evidence);
      assertEquals("inconclusive", result.status());
      assertEquals("implemented", result.automationStatus());
      assertFalse(result.formalEligible());
      assertNull(result.businessExecutionResult());
   }
}
