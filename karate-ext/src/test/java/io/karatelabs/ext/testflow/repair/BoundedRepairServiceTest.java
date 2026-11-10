package io.karatelabs.ext.testflow.repair;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.diagnosis.FailureClassification;
import io.karatelabs.ext.testflow.execution.FormalRunBatch;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.ext.testflow.execution.TechnicalValidation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Bounded repair tests: a separate explicit operation only for {@code automation-defect}, with one
 * durable total budget across authoring/formal phases, source digests, service instances and
 * process restarts. Every attempt is persisted with before/after digests and evidence references.
 */
public class BoundedRepairServiceTest {

   @Rule
   public TemporaryFolder folder = new TemporaryFolder();

   private Workspace workspace;
   private BoundedRepairService repairs;

   private void install() {
      try {
         workspace = Workspace.create(folder.newFolder().toPath(), "flow-1");
         repairs = new BoundedRepairService(workspace);
      } catch (java.io.IOException e) {
         throw new java.io.UncheckedIOException(e);
      }
   }

   @Test
   public void budgetIsSharedAcrossAuthoringAndFormalRepair() {
      RepairBudget budget = RepairBudget.of(2);
      budget.consume("script", "authoring-1");
      budget.consume("script", "formal-1");
      assertThrows(RepairBudgetExceededException.class,
         () -> budget.consume("script", "formal-2"));
   }

   @Test
   public void budgetDefaultsToTwoAndIsIdempotentPerAttempt() {
      assertEquals(2, RepairBudget.DEFAULT_MAX_REPAIRS);
      RepairBudget budget = RepairBudget.of(RepairBudget.DEFAULT_MAX_REPAIRS);
      budget.consume("script", "attempt-1");
      assertEquals(1, budget.used("script"));
      budget.consume("script", "attempt-1");
      assertEquals(1, budget.used("script"));
      assertEquals(1, budget.remaining("script"));
   }

   @Test
   public void productEnvironmentRequirementsAndInconclusiveFailuresAreNotRepaired() {
      install();
      for (FailureClassification classification : List.of(
         FailureClassification.PRODUCT_DEFECT_CANDIDATE,
         FailureClassification.ENVIRONMENT_BLOCKER,
         FailureClassification.REQUIREMENTS_REVIEW_REQUIRED,
         FailureClassification.INCONCLUSIVE)) {
         RepairResult result = repairs.repair(request("attempt-" + classification,
            RepairFixtures.context(classification), RepairFixtures.afterSetupOnlyChange()));
         assertFalse(result.accepted());
         assertFalse(result.complete());
         assertEquals(0, result.repairsUsed());
         assertTrue(codes(result).contains("diagnosis.not-repairable"));
         assertTrue(Files.exists(workspace.resolve(result.attemptRef())));
      }
      // A non-repairable rejection never spends the shared budget.
      RepairResult accepted = repairs.repair(request("attempt-automation",
         RepairFixtures.context(), RepairFixtures.afterSetupOnlyChange()));
      assertTrue(accepted.accepted());
      assertEquals(1, accepted.repairsUsed());
   }

   @Test
   public void acceptedAutomationRepairConsumesBudgetAndRequiresFreshEvidenceChain() {
      install();
      RepairResult result = repairs.repair(request("attempt-1", RepairFixtures.context(),
         RepairFixtures.afterSetupOnlyChange()));
      assertTrue(result.accepted());
      assertFalse(result.complete());
      assertEquals("accepted", result.decision());
      assertEquals(1, result.repairsUsed());
      assertEquals(RepairBudget.DEFAULT_MAX_REPAIRS, result.repairsLimit());
      assertEquals(1, result.repairsRemaining());
      assertTrue(result.followUps().contains(RepairResult.FOLLOW_UP_VALIDATION));
      assertTrue(result.followUps().contains(RepairResult.FOLLOW_UP_FORMAL));
      assertTrue(result.followUps().contains(RepairResult.FOLLOW_UP_REGRESSION));
      assertTrue(result.followUps().contains(RepairResult.FOLLOW_UP_DISCLOSURE));
      assertTrue(Files.exists(workspace.resolve(result.attemptRef())));
   }

   @Test
   public void protectedSemanticsChangeIsRejectedPersistedAndStrictlyBounded() {
      install();
      RepairResult rejected = repairs.repair(request("attempt-1", RepairFixtures.context(),
         RepairFixtures.afterWeakeningAssertionAndReq()));
      assertFalse(rejected.accepted());
      assertEquals("rejected", rejected.decision());
      assertTrue(codes(rejected).contains("approved-expectation.changed"));
      assertTrue(codes(rejected).contains("requirement-anchor.changed"));
      assertTrue(codes(rejected).contains("assertion-identity.changed"));
      assertEquals(1, rejected.repairsUsed());
      assertTrue(Files.exists(workspace.resolve(rejected.attemptRef())));
   }

   @Test
   public void durableBudgetSurvivesServiceInstancesPhasesAndSourceDigestChanges() {
      install();
      BoundedRepairService firstInstance = repairs;
      RepairResult first = firstInstance.repair(request("authoring-1",
         RepairFixtures.contextWithPhase(FailureClassification.AUTOMATION_DEFECT, "authoring"),
         repairSetup("setup-a")));
      assertTrue(first.codes().toString(), first.accepted());
      RepairResult second = firstInstance.repair(request("formal-1",
         RepairFixtures.contextWithPhase(FailureClassification.AUTOMATION_DEFECT, "formal"),
         repairSetup("setup-b")));
      assertTrue(second.codes().toString(), second.accepted());

      // A new service instance over the same workspace is not a fresh budget.
      BoundedRepairService secondInstance = new BoundedRepairService(workspace);
      assertThrows(RepairBudgetExceededException.class,
         () -> secondInstance.repair(request("formal-2",
            RepairFixtures.contextWithPhase(FailureClassification.AUTOMATION_DEFECT, "formal"),
            repairSetup("setup-c"))));
   }

   @Test
   public void everyAttemptPersistsDigestsEvidenceAndDecision() {
      install();
      RepairResult result = repairs.repair(request("attempt-1", RepairFixtures.context(),
         RepairFixtures.afterSetupOnlyChange()));
      byte[] persisted = read(workspace.resolve(result.attemptRef()));
      Map<?, ?> document = (Map<?, ?>) RepairFixtures.json(persisted);
      assertEquals("karate-test-flow-repair-attempt/v1", document.get("schema"));
      assertEquals("attempt-1", document.get("attemptId"));
      assertEquals(Sha256.a(RepairFixtures.before()), document.get("beforeSourceDigest"));
      assertEquals(Sha256.a(RepairFixtures.afterSetupOnlyChange()),
         document.get("afterSourceDigest"));
      assertEquals(true, document.get("accepted"));
      assertEquals(true, document.get("budgetConsumed"));
      assertEquals(List.of("repair-run-1"), document.get("evidenceRefs"));
   }

   @Test
   public void noChangeOrCustomDerivedAttemptStillCountsAsAnAttempt() {
      install();
      RepairResult noChange = repairs.repair(request("attempt-1", RepairFixtures.context(),
         RepairFixtures.before()));
      assertFalse(noChange.accepted());
      assertTrue(codes(noChange).contains("repair.no-change"));
      assertEquals(1, noChange.repairsUsed());
   }

   @Test
   public void completeRequiresExactSavedSourceValidationNewFormalEvidenceAndFullRegression() {
      install();
      RepairResult accepted = repairs.repair(request("attempt-1", RepairFixtures.context(),
         RepairFixtures.afterSetupOnlyChange()));
      String afterDigest = accepted.afterSourceDigest();

      RepairResult missing = repairs.complete(RepairFixtures.context(), "attempt-1", null,
         null, null, List.of());
      assertFalse(missing.complete());
      assertTrue(codes(missing).contains("validation.required"));
      assertTrue(codes(missing).contains("formal-evidence.required"));
      assertTrue(codes(missing).contains("regression.required"));

      TechnicalValidation validation = validation(afterDigest,
         AutomationManifest.VERIFIED_GREEN);
      RunEvidence formal = formalEvidence(RunEvidence.STATUS_PASSED, afterDigest,
         RunEvidence.ORIGIN_FORMAL);
      FormalRunBatch regression = regression(0, 0, List.of());

      RepairResult completed = repairs.complete(RepairFixtures.context(), "attempt-1",
         validation, formal, regression, List.of());
      assertTrue(completed.complete());
      assertEquals("completed", completed.decision());
      assertEquals(formal.runId(), completed.formalRunId());
      assertEquals(AutomationManifest.VERIFIED_GREEN, completed.validationStatus());
      assertTrue(completed.followUps().isEmpty());
   }

   @Test
   public void authoringGreenOrWrongSourceCannotStandInForFreshFormalEvidence() {
      install();
      repairs.repair(request("attempt-1", RepairFixtures.context(),
         RepairFixtures.afterSetupOnlyChange()));
      String afterDigest = Sha256.a(RepairFixtures.afterSetupOnlyChange());

      RepairResult authoring = repairs.complete(RepairFixtures.context(), "attempt-1",
         validation(afterDigest, AutomationManifest.VERIFIED_GREEN),
         formalEvidence(RunEvidence.STATUS_PASSED, afterDigest, RunEvidence.ORIGIN_AUTHORING),
         regression(0, 0, List.of()), List.of());
      assertFalse(authoring.complete());
      assertTrue(codes(authoring).contains("formal-evidence.origin"));

      RepairResult stale = repairs.complete(RepairFixtures.context(), "attempt-1",
         validation("f".repeat(64), AutomationManifest.VERIFIED_GREEN),
         formalEvidence(RunEvidence.STATUS_PASSED, afterDigest, RunEvidence.ORIGIN_FORMAL),
         regression(0, 0, List.of()), List.of());
      assertFalse(stale.complete());
      assertTrue(codes(stale).contains("validation.source-digest"));
   }

   @Test
   public void blockedOrFlakyRegressionMustBeDisclosedAndStillCountsAsIncomplete() {
      install();
      repairs.repair(request("attempt-1", RepairFixtures.context(),
         RepairFixtures.afterSetupOnlyChange()));
      String afterDigest = Sha256.a(RepairFixtures.afterSetupOnlyChange());

      RepairResult undisclosed = repairs.complete(RepairFixtures.context(), "attempt-1",
         validation(afterDigest, AutomationManifest.VALIDATED_PRODUCT_RED),
         formalEvidence(RunEvidence.STATUS_FAILED, afterDigest, RunEvidence.ORIGIN_FORMAL),
         regression(1, 0, List.of("blocked: USR-002")), List.of());
      assertFalse(undisclosed.complete());
      assertTrue(codes(undisclosed).contains("flaky-incomplete.undisclosed"));

      RepairResult disclosed = repairs.complete(RepairFixtures.context(), "attempt-1",
         validation(afterDigest, AutomationManifest.VALIDATED_PRODUCT_RED),
         formalEvidence(RunEvidence.STATUS_FAILED, afterDigest, RunEvidence.ORIGIN_FORMAL),
         regression(1, 0, List.of("blocked: USR-002")),
         List.of("INCOMPLETE: USR-002 blocked by dependency"));
      assertTrue(disclosed.complete());
      assertTrue(disclosed.disclosures().stream().anyMatch(v -> v.contains("INCOMPLETE")));
   }

   // ---- helpers ----

   private RepairRequest request(String attemptId, RepairContext context, byte[] after) {
      return new RepairRequest(attemptId, context, "repair-run-1", RepairFixtures.before(),
         after, List.of("repair-run-1"));
   }

   private byte[] repairSetup(String variable) {
      String name = variable.replace('-', '_');
      return RepairFixtures.text(ApiFixtures.approvedFeature().text().replace(
         "    * method get\n", "    * def " + name + " = 'ready'\n    * method get\n"));
   }

   private TechnicalValidation validation(String sourceDigest, String status) {
      return new TechnicalValidation(status, AutomationManifest.IMPLEMENTED,
         AutomationManifest.VERIFIED_GREEN.equals(status)
            || AutomationManifest.VALIDATED_PRODUCT_RED.equals(status),
         null, "validation-run-1",
         RunEvidence.ORIGIN_AUTHORING, sourceDigest,
         RepairFixtures.context().approvedCaseDigest(), true,
         RepairFixtures.REST_ASSERTIONS, List.of(), List.of());
   }

   private RunEvidence formalEvidence(String terminalStatus, String sourceDigest, String origin) {
      RunEvidence base = formalEvidenceInternal(terminalStatus, sourceDigest);
      if (RunEvidence.ORIGIN_FORMAL.equals(origin)) {
         return base;
      }
      return new RunEvidence(base.schema(), base.runId(), origin, base.mode(),
         base.terminalStatus(), base.settled(), base.dryRun(), base.modelInvoked(),
         base.cleanReset(), base.simulated(), base.sourceDigest(), base.approvedCaseDigest(),
         base.target(), base.selectedUnits(), base.executedUnits(), base.assertions(),
         base.artifacts(), base.attributes());
   }

   private RunEvidence formalEvidence(String terminalStatus, String sourceDigest) {
      return formalEvidence(terminalStatus, sourceDigest, RunEvidence.ORIGIN_FORMAL);
   }

   private RunEvidence formalEvidenceInternal(String terminalStatus, String sourceDigest) {
      RunEvidence.Unit unit = new RunEvidence.Unit(RepairFixtures.REST_CASE_ID,
         RepairFixtures.REST_SCENARIO, true, true, RepairFixtures.REST_ASSERTIONS,
         terminalStatus);
      List<RunEvidence.AssertionOutcome> outcomes = RepairFixtures.REST_ASSERTIONS.stream()
         .map(id -> new RunEvidence.AssertionOutcome(id, RepairFixtures.REST_CASE_ID,
            RepairFixtures.REST_SCENARIO, RunEvidence.KIND_ASSERTION, terminalStatus, true,
            "expected", RunEvidence.STATUS_PASSED.equals(terminalStatus) ? "expected" : "actual",
            "", ""))
         .toList();
      return new RunEvidence(RunEvidence.SCHEMA, "formal-run-1", RunEvidence.ORIGIN_FORMAL,
         "formal", terminalStatus, true, false, false, true, false, sourceDigest,
         RepairFixtures.context().approvedCaseDigest(),
         new RunEvidence.TargetEvidence("staging", "https://api.example.test/users/USR-001",
            "rest", true, "https://api.example.test/users/USR-001", "User USR-001"),
         List.of(unit), List.of(unit),
         outcomes, List.of(), Map.of("channel", "fixture"));
   }

   private FormalRunBatch regression(int blocked, int unimplemented, List<String> issues) {
      int executed = 2 - blocked - unimplemented;
      return new FormalRunBatch(FormalRunBatch.SCHEMA, "batch-1", FormalRunBatch.RUN_TYPE,
         List.of(), 2, executed, blocked, unimplemented, 2, 4, 2, issues);
   }

   private static byte[] read(Path path) {
      try {
         return Files.readAllBytes(path);
      } catch (java.io.IOException e) {
         throw new java.io.UncheckedIOException(e);
      }
   }

   private static List<String> codes(RepairResult result) {
      return result.issues().stream()
         .map(io.karatelabs.ext.testflow.core.ValidationIssue::code).toList();
   }
}
