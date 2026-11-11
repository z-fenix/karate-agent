package io.karatelabs.ext.testflow.repair;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.diagnosis.FailureClassification;
import io.karatelabs.ext.testflow.execution.FormalRunBatch;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.ext.testflow.execution.RunRecord;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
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
   public void concurrentRepairsUnderLimitOneConsumeExactlyOnce() throws Exception {
      install();
      RepairContext context = RepairFixtures.contextWithPolicy(1);
      CountDownLatch ready = new CountDownLatch(2);
      CountDownLatch start = new CountDownLatch(1);
      CyclicBarrier overlap = new CyclicBarrier(2);
      Runnable afterReservation = () -> {
         try {
            // The barrier forces both pre-fix callers past the budget scan; the flow lock added
            // by the fix serializes them so only one caller reaches this hook.
            overlap.await(500, TimeUnit.MILLISECONDS);
         } catch (Exception ignored) {
            Thread.currentThread().interrupt();
         }
      };
      BoundedRepairService first = new BoundedRepairService(workspace, new RepairGuard(),
         afterReservation);
      BoundedRepairService second = new BoundedRepairService(workspace, new RepairGuard(),
         afterReservation);
      ExecutorService pool = Executors.newFixedThreadPool(2);
      try {
         Callable<Object> one = () -> {
            ready.countDown();
            start.await(5, TimeUnit.SECONDS);
            try {
               return first.repair(request("race-1", context,
                  RepairFixtures.afterSetupOnlyChange()));
            } catch (RepairBudgetExceededException e) {
               return e;
            }
         };
         Callable<Object> two = () -> {
            ready.countDown();
            start.await(5, TimeUnit.SECONDS);
            try {
               return second.repair(request("race-2", context,
                  RepairFixtures.afterSetupOnlyChange()));
            } catch (RepairBudgetExceededException e) {
               return e;
            }
         };
         Future<Object> firstFuture = pool.submit(one);
         Future<Object> secondFuture = pool.submit(two);
         assertTrue(ready.await(5, TimeUnit.SECONDS));
         start.countDown();
         Object firstResult = firstFuture.get(10, TimeUnit.SECONDS);
         Object secondResult = secondFuture.get(10, TimeUnit.SECONDS);

         int accepted = 0;
         int exceeded = 0;
         for (Object value : List.of(firstResult, secondResult)) {
            if (value instanceof RepairResult repairResult && repairResult.accepted()) {
               accepted++;
            } else if (value instanceof RepairBudgetExceededException) {
               exceeded++;
            }
         }
         assertEquals(1, accepted);
         assertEquals(1, exceeded);
         assertEquals(1, first.usedRepairs(context));
         assertEquals(1, budgetConsumedAttempts(workspace));
         assertEquals(2, attemptFiles(workspace));
      } finally {
         pool.shutdownNow();
      }
   }

   @Test
   public void trustedCompletionSavesSourceRevalidatesAndRunsFormal() throws Exception {
      java.util.concurrent.atomic.AtomicInteger requests =
         new java.util.concurrent.atomic.AtomicInteger();
      com.sun.net.httpserver.HttpServer server = RepairProductionFixtures.server(requests,
         RepairProductionFixtures.greenBody());
      server.start();
      try {
         Path project = folder.newFolder("trusted-completion").toPath();
         RepairProductionFixtures.RestSetup setup = RepairProductionFixtures.installRest(project,
            RepairProductionFixtures.target(server));
         BoundedRepairService service = new BoundedRepairService(setup.workspace());
         RepairContext context = RepairProductionFixtures.context(setup);
         byte[] after = RepairFixtures.text(
            RepairProductionFixtures.afterEnvironmentReference(setup.source()));

         RepairResult accepted = service.repair(request("trusted-1", context,
            RepairFixtures.text(setup.source()), after));
         assertTrue(codes(accepted).toString(), accepted.accepted());
         RepairResult result = service.complete(context, "trusted-1", setup.testCase(),
            List.of(setup.manifest()), "cfg-1", Map.of());

         assertTrue(codes(result).toString(), result.complete());
         assertEquals("verified-green", result.validationStatus());
         assertEquals("passed", result.formalTerminalStatus());
         assertFalse(result.formalRunId().isBlank());
         assertEquals(result.regressionApprovedCases(),
            result.regressionExecuted() + result.regressionBlocked()
               + result.regressionUnimplemented());
         if (result.regressionIncomplete()) {
            assertFalse(result.disclosures().isEmpty());
         }
         assertArrayEquals(after,
            Files.readAllBytes(setup.workspace().resolve(RepairProductionFixtures.SCRIPT_REF)));
         assertTrue("authoring validation and formal run must reach the loopback SUT",
            requests.get() >= 2);
         assertTrue(Files.isRegularFile(setup.workspace()
            .resolve("execution/formal/" + result.formalRunId() + ".json")));
         assertTrue("completion must publish final refreshed inventory, not leave the pre-repair digest",
            Files.isRegularFile(setup.workspace().resolve("automation/manifest.json")));
         Map<?, ?> inventory = (Map<?, ?>) io.karatelabs.common.Json.parseStrict(Files.readString(setup.workspace().resolve("automation/manifest.json")));
         Map<?, ?> published = (Map<?, ?>) ((List<?>) inventory.get("manifests")).getFirst();
         assertEquals(result.afterSourceDigest(), published.get("sourceDigest"));
         assertEquals("verified-green", published.get("technicalValidation"));
         assertFalse(((List<?>) published.get("authoringRunIds")).isEmpty());
         var refreshed = tools.jackson.databind.json.JsonMapper.builder().build().convertValue(published, AutomationManifest.class);
         var request = io.karatelabs.ext.testflow.execution.ExecutionRequest.builder().workspace(setup.workspace())
            .manifests(List.of(refreshed)).configVersion("cfg-1").build();
         var owner = io.karatelabs.ext.testflow.execution.FormalExecutionService.at(project);
         var adopted = owner.bindCompletedRegression(request, "completed-regression", result.regressionBatchId());
         assertEquals(result.formalRunId(), adopted.runs().getFirst().runId());
         assertEquals(result.regressionBatchId(), owner.reconcile(request, "completed-regression").batchId());
         assertEquals(2, requests.get());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void staleApprovedCaseCannotCompleteOrDriveFormal() throws Exception {
      java.util.concurrent.atomic.AtomicInteger requests =
         new java.util.concurrent.atomic.AtomicInteger();
      com.sun.net.httpserver.HttpServer server = RepairProductionFixtures.server(requests,
         RepairProductionFixtures.greenBody());
      server.start();
      try {
         Path project = folder.newFolder("stale-completion").toPath();
         RepairProductionFixtures.RestSetup setup = RepairProductionFixtures.installRest(project,
            RepairProductionFixtures.target(server));
         BoundedRepairService service = new BoundedRepairService(setup.workspace());
         RepairContext context = RepairProductionFixtures.context(setup);
         byte[] after = RepairFixtures.text(
            RepairProductionFixtures.afterEnvironmentReference(setup.source()));
         service.repair(request("stale-1", context,
            RepairFixtures.text(setup.source()), after));

         RepairContext stale = new RepairContext(context.caseId(), context.scriptRef(),
            context.channelId(), context.phase(), context.diagnosis(),
            context.approvedScenarioIds(), context.approvedAssertionIds(),
            context.approvedRequirementCriteria(), "f".repeat(64), context.sourceDigest(),
            context.executionPolicy());
         RepairResult result = service.complete(stale, "stale-1", setup.testCase(),
            List.of(setup.manifest()), "cfg-1", Map.of());

         assertFalse(result.complete());
         assertTrue(codes(result).contains("approved-case.mismatch"));
         assertEquals(0, requests.get());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void fabricatedVerifiedClaimIsIgnoredWhileRealProductRedQualifiesFormalConfirmation()
      throws Exception {
      java.util.concurrent.atomic.AtomicInteger requests =
         new java.util.concurrent.atomic.AtomicInteger();
      com.sun.net.httpserver.HttpServer server = RepairProductionFixtures.server(requests,
         RepairProductionFixtures.redBody());
      server.start();
      try {
         Path project = folder.newFolder("forged-completion").toPath();
         RepairProductionFixtures.RestSetup setup = RepairProductionFixtures.installRest(project,
            RepairProductionFixtures.target(server));
         BoundedRepairService service = new BoundedRepairService(setup.workspace());
         RepairContext context = RepairProductionFixtures.context(setup);
         byte[] after = RepairFixtures.text(
            RepairProductionFixtures.afterEnvironmentReference(setup.source()));
         service.repair(request("forged-1", context,
            RepairFixtures.text(setup.source()), after));

         AutomationManifest forged = setup.manifest()
            .withTechnicalValidation(AutomationManifest.VERIFIED_GREEN)
            .withEvidenceRef("automation/evidence/fake-verified.json");
         setup.workspace().replaceAtomic(forged.evidenceRef(),
            io.karatelabs.ext.testflow.execution.RunFixtures.evidenceBytes(
               io.karatelabs.ext.testflow.execution.RunFixtures.greenFor(setup.manifest())));

         RepairResult result = service.complete(context, "forged-1", setup.testCase(),
            List.of(forged), "cfg-1", Map.of());

         assertFalse("a forged verified-green claim must not become Task 4 green",
            AutomationManifest.VERIFIED_GREEN.equals(result.validationStatus()));
         assertEquals(AutomationManifest.VALIDATED_PRODUCT_RED, result.validationStatus());
         assertTrue(codes(result).toString(), result.complete());
         assertFalse("only the new real authoring proof, not the forged claim, may qualify this formal run", result.formalRunId().isBlank());
         assertEquals("failed", result.formalTerminalStatus());
         assertEquals("real authoring plus independent product-red confirmation", 2, requests.get());
         String afterDigest = Sha256.a(after);
         Path evidence = setup.workspace().resolve("automation/evidence/USR-001-repair-"
            + afterDigest.substring(0, 12) + "-authoring-evidence.json");
         assertTrue("the service re-ran validation into a fresh evidence file",
            Files.isRegularFile(evidence));
         assertFalse(evidence.equals(setup.workspace().resolve(forged.evidenceRef())));
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void laterCallerCannotRaiseDurableCeiling() {
      install();
      RepairContext approved = RepairFixtures.contextWithPolicy(2);
      assertTrue(repairs.repair(request("ceiling-1", approved, repairSetup("setup-a"))).accepted());
      assertTrue(repairs.repair(request("ceiling-2", approved, repairSetup("setup-b"))).accepted());

      BoundedRepairService restarted = new BoundedRepairService(workspace);
      RepairContext raised = RepairFixtures.contextWithPolicy(3);
      RepairResult rejected = restarted.repair(request("ceiling-3", raised,
         repairSetup("setup-c")));
      assertFalse(rejected.accepted());
      assertTrue(codes(rejected).contains("budget.ceiling.mismatch"));
      assertEquals(2, rejected.repairsLimit());
      assertEquals(2, rejected.repairsUsed());
      assertEquals(2, restarted.usedRepairs(approved));
      assertTrue(Files.exists(workspace.resolve(rejected.attemptRef())));
      assertThrows(RepairBudgetExceededException.class,
         () -> restarted.repair(request("ceiling-4", approved, repairSetup("setup-d"))));
   }

   @Test
   public void formalEvidenceMustBeTerminalReachedAndUnqualified() {
      String sourceDigest = "a".repeat(64);
      String caseDigest = "b".repeat(64);
      assertTrue(issueCodes(BoundedRepairService.formalEvidenceIssues(
         formalRun("empty", Map.of(), target(true), List.of()), sourceDigest, caseDigest,
         false, "")).contains("formal-evidence.nonterminal"));

      List<String> unreached = issueCodes(BoundedRepairService.formalEvidenceIssues(
         formalRun("passed", Map.of(), target(false), List.of()), sourceDigest, caseDigest,
         false, ""));
      assertTrue(unreached.contains("formal-evidence.navigation"));
      assertTrue(unreached.contains("formal-evidence.reached-url"));

      assertTrue(issueCodes(BoundedRepairService.formalEvidenceIssues(
         formalRun("passed", Map.of("mockOnly", "true"), target(true), List.of()),
         sourceDigest, caseDigest, false, ""))
         .contains("formal-evidence.qualifier.mockOnly"));
      assertTrue(issueCodes(BoundedRepairService.formalEvidenceIssues(
         formalRun("passed", Map.of("evidenceQualifier", "modelOnly"), target(true), List.of()),
         sourceDigest, caseDigest, false, ""))
         .contains("formal-evidence.qualifier.modelOnly"));
   }

   @Test
   public void unreadableAndPerRunRegressionIssuesAreDisclosed() {
      FormalRunBatch batch = new FormalRunBatch(FormalRunBatch.SCHEMA, "batch-1",
         FormalRunBatch.RUN_TYPE, List.of(runWithId("run-a", true), runWithId("run-b", true)),
         2, 2, 0, 0, 2, 2, 2,
         List.of("evidence.unreadable:run-a", "evidence.unreadable:run-b"), true);
      List<String> disclosures = BoundedRepairService.incompleteDisclosures(batch);
      assertTrue(disclosures.contains("INCOMPLETE: evidence.unreadable:run-a"));
      assertTrue(disclosures.contains("INCOMPLETE: evidence.unreadable:run-b"));
      assertEquals("two legitimate run ids must stay distinct", 2,
         disclosures.stream().filter(value -> value.contains("evidence.unreadable")).count());

      FormalRunBatch.FormalRun run = formalRun("passed", Map.of(), target(true),
         List.of("evidence.link:AKIAIOSFODNN7EXAMPLE"), true);
      FormalRunBatch withRun = new FormalRunBatch(FormalRunBatch.SCHEMA, "batch-2",
         FormalRunBatch.RUN_TYPE, List.of(run), 1, 1, 0, 0, 1, 1, 1,
         List.of("approval.unavailable:AKIAIOSFODNN7EXAMPLE"), true);
      List<String> runDisclosures = BoundedRepairService.incompleteDisclosures(withRun);
      assertTrue(runDisclosures.contains("INCOMPLETE: evidence.link"));
      assertTrue(runDisclosures.contains("INCOMPLETE: approval.unavailable"));
      assertFalse(runDisclosures.toString().contains("AKIAIOSFODNN7EXAMPLE"));
   }

   @Test
   public void completionPersistenceRedactsTokenShapedDisclosureDetails() throws Exception {
      install();
      FormalRunBatch batch = new FormalRunBatch(FormalRunBatch.SCHEMA, "batch-token",
         FormalRunBatch.RUN_TYPE, List.of(runWithId("run-a", true), runWithId("run-b", true)),
         5, 2, 2, 1, 2, 2, 2,
         List.of("evidence.unreadable:run-a", "evidence.unreadable:run-b",
            "evidence.unreadable:unknown-run", "run.not-formal:run-nonformal",
            "run.not-formal:AKIAIOSFODNN7EXAMPLE",
            "evidence.link:AKIAIOSFODNN7EXAMPLE",
            "evidence.mirror:AKIAIOSFODNN7EXAMPLE",
            "approval.unavailable:AKIAIOSFODNN7EXAMPLE",
            "canonical.invalid:AKIAIOSFODNN7EXAMPLE",
            "static.failed:AKIAIOSFODNN7EXAMPLE",
            "run.failed:AKIAIOSFODNN7EXAMPLE", "AKIAIOSFODNN7EXAMPLE"), true);
      List<String> crafted = List.of(
         "INCOMPLETE: formal.run.incomplete:AKIAIOSFODNN7EXAMPLE",
         "INCOMPLETE: evidence.unreadable:AKIAIOSFODNN7EXAMPLE",
         "INCOMPLETE: run.not-formal:AKIAIOSFODNN7EXAMPLE",
         "INCOMPLETE: AKIAIOSFODNN7EXAMPLE");
      persistCompletion("redact-token", crafted, batch);

      String json = completionDocument(workspace, "redact-token").toString();
      assertTrue(json.contains("INCOMPLETE: evidence.unreadable:run-a"));
      assertTrue(json.contains("INCOMPLETE: evidence.unreadable:run-b"));
      assertTrue(json.contains("INCOMPLETE: run.not-formal"));
      assertFalse("non-formal issue text is not an identity proof",
         json.contains("run.not-formal:run-nonformal"));
      for (String code : List.of("evidence.link", "evidence.mirror", "approval.unavailable",
         "canonical.invalid", "static.failed", "run.failed")) {
         assertTrue("fixed known code must remain: " + code,
            json.contains("INCOMPLETE: " + code));
      }
      assertTrue(json.contains("INCOMPLETE: 2 approved case(s) blocked "
         + "in the eligible-suite regression"));
      assertTrue(json.contains("INCOMPLETE: 1 approved case(s) unimplemented "
         + "in the eligible-suite regression"));
      assertFalse(json.contains("AKIAIOSFODNN7EXAMPLE"));
      assertFalse("unknown shape-safe identities are omitted", json.contains("unknown-run"));
   }

   @Test
   public void completionPersistenceWithoutTrustedBatchPersistsOnlyFixedLabels() throws Exception {
      install();
      persistCompletion("crafted-labels", List.of(
         "INCOMPLETE: formal.run.incomplete:AKIAIOSFODNN7EXAMPLE",
         "INCOMPLETE: evidence.unreadable:AKIAIOSFODNN7EXAMPLE",
         "INCOMPLETE: run.not-formal:AKIAIOSFODNN7EXAMPLE",
         "INCOMPLETE: AKIAIOSFODNN7EXAMPLE",
         "INCOMPLETE: evidence.unreadable:run-a",
         "INCOMPLETE: evidence.link:AKIAIOSFODNN7EXAMPLE",
         "INCOMPLETE: 1 approved case(s) blocked in the eligible-suite regression"), null);

      String json = completionDocument(workspace, "crafted-labels").toString();
      assertFalse("crafted disclosure text must never be persisted",
         json.contains("AKIAIOSFODNN7EXAMPLE"));
      assertFalse("no identity is persisted without a trusted batch", json.contains("run-a"));
      assertTrue(json.contains("INCOMPLETE: evidence.link"));
      assertTrue(json.contains("INCOMPLETE: 1 approved case(s) blocked "
         + "in the eligible-suite regression"));
   }

   @Test
   public void runNotFormalDisclosureIsCodeOnlyWithoutTrustedRunRecord() throws Exception {
      install();
      FormalRunBatch batch = new FormalRunBatch(FormalRunBatch.SCHEMA, "batch-nonformal",
         FormalRunBatch.RUN_TYPE, List.of(), 0, 0, 1, 0, 0, 0, 0,
         List.of("run.not-formal:run-nonformal", "run.not-formal:AKIAIOSFODNN7EXAMPLE",
            "evidence.unreadable:run-nonformal"), true);
      List<String> disclosures = BoundedRepairService.incompleteDisclosures(batch);
      assertTrue("non-formal issues retain their fixed code",
         disclosures.contains("INCOMPLETE: run.not-formal"));
      assertFalse("issue text is not trusted as a non-formal identity",
         disclosures.contains("INCOMPLETE: run.not-formal:run-nonformal"));
      assertFalse(disclosures.toString().contains("AKIAIOSFODNN7EXAMPLE"));
      assertTrue(disclosures.contains("INCOMPLETE: evidence.unreadable"));
      assertFalse("the run.not-formal rule must not widen evidence.unreadable",
         disclosures.contains("INCOMPLETE: evidence.unreadable:run-nonformal"));

      persistCompletion("nonformal", List.of(), batch);
      String json = completionDocument(workspace, "nonformal").toString();
      assertTrue(json.contains("INCOMPLETE: run.not-formal"));
      assertFalse(json.contains("run-nonformal"));
      assertFalse(json.contains("AKIAIOSFODNN7EXAMPLE"));
   }

   @Test
   public void incompleteRunWithoutIssuesPersistsStructuredDisclosure() throws Exception {
      install();
      FormalRunBatch batch = new FormalRunBatch(FormalRunBatch.SCHEMA, "batch-incomplete",
         FormalRunBatch.RUN_TYPE, List.of(runWithId("run-a", true)), 1, 1, 0, 0, 1, 1, 1,
         List.of(), true);
      List<String> disclosures = BoundedRepairService.incompleteDisclosures(batch);
      assertTrue(disclosures.contains("INCOMPLETE: formal.run.incomplete:run-a"));
      assertFalse(disclosures.toString().contains("formal run run-a evidence incomplete"));

      persistCompletion("persist-incomplete", List.of(
         "INCOMPLETE: formal run run-a evidence incomplete",
         "INCOMPLETE: formal.run.incomplete:raw secret value",
         "INCOMPLETE: formal.run.incomplete:AKIAIOSFODNN7EXAMPLE"), batch);

      String json = completionDocument(workspace, "persist-incomplete").toString();
      assertTrue(json.contains("INCOMPLETE: formal.run.incomplete:run-a"));
      assertFalse(json.contains("formal run run-a evidence incomplete"));
      assertFalse(json.contains("raw secret"));
      assertFalse(json.contains("AKIAIOSFODNN7EXAMPLE"));
   }

   @Test
   public void disclosureProjectionDropsUnknownCodesAndKeepsNonFormalCodeOnly() {
      FormalRunBatch batch = new FormalRunBatch(FormalRunBatch.SCHEMA, "batch-known",
         FormalRunBatch.RUN_TYPE, List.of(runWithId("run-a", true)), 1, 1, 0, 0, 1, 1, 1,
         List.of("run.not-formal:run-nonformal", "AKIAIOSFODNN7EXAMPLE",
            "evidence.unreadable:AKIAIOSFODNN7EXAMPLE"), true);
      List<String> disclosures = BoundedRepairService.incompleteDisclosures(batch);
      assertTrue(disclosures.contains("INCOMPLETE: run.not-formal"));
      assertFalse(disclosures.contains("INCOMPLETE: run.not-formal:run-nonformal"));
      assertFalse("unknown bare codes are not persisted as fixed issue codes",
         disclosures.toString().contains("AKIAIOSFODNN7EXAMPLE"));
      assertTrue(disclosures.contains("INCOMPLETE: evidence.unreadable"));
      assertFalse(disclosures.contains("INCOMPLETE: evidence.unreadable:AKIAIOSFODNN7EXAMPLE"));
   }

   @Test
   public void publicRepairApisCannotAcceptControlledProviders() {
      for (java.lang.reflect.Constructor<?> constructor
         : BoundedRepairService.class.getConstructors()) {
         for (Class<?> parameter : constructor.getParameterTypes()) {
            assertFalse("public constructor exposes a controlled driver provider",
               io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider.class
                  .isAssignableFrom(parameter));
         }
      }
      for (java.lang.reflect.Method method : io.karatelabs.ext.testflow.execution
         .RepairExecutionBridge.class.getMethods()) {
         for (Class<?> parameter : method.getParameterTypes()) {
            assertFalse("public bridge exposes a controlled driver provider",
               io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider.class
                  .isAssignableFrom(parameter));
         }
      }
      assertTrue("the production guard must not be widened for tests",
         java.lang.reflect.Modifier.isFinal(RepairGuard.class.getModifiers()));
   }

   @Test
   public void persistedAttemptOmitsSourceFragments() {
      install();
      RepairResult rejected = repairs.repair(request("redact-1", RepairFixtures.context(),
         RepairFixtures.afterWeakeningAssertionAndReq()));
      String json = new String(read(workspace.resolve(rejected.attemptRef())),
         java.nio.charset.StandardCharsets.UTF_8);
      assertTrue(json.contains("approved-expectation.changed"));
      assertFalse(json.contains("match response"));
      assertFalse(json.contains("the check"));
   }

   @Test
   public void outOfOrderCompletionCannotRevertNewerSource() throws Exception {
      java.util.concurrent.atomic.AtomicInteger requests =
         new java.util.concurrent.atomic.AtomicInteger();
      com.sun.net.httpserver.HttpServer server = RepairProductionFixtures.server(requests,
         RepairProductionFixtures.greenBody());
      server.start();
      try {
         Path project = folder.newFolder("ordering").toPath();
         RepairProductionFixtures.RestSetup setup = RepairProductionFixtures.installRest(project,
            RepairProductionFixtures.target(server));
         BoundedRepairService service = new BoundedRepairService(setup.workspace());
         String aSource = RepairProductionFixtures.afterEnvironmentReference(setup.source());
         String bSource = aSource + "# second environment reference\n";
         byte[] afterA = RepairFixtures.text(aSource);
         byte[] afterB = RepairFixtures.text(bSource);
         RepairContext contextA = RepairProductionFixtures.context(setup);
         RepairContext contextB = RepairProductionFixtures.context(setup, aSource);

         assertTrue(service.repair(request("order-A", contextA,
            RepairFixtures.text(setup.source()), afterA)).accepted());
         assertTrue(service.repair(request("order-B", contextB,
            RepairFixtures.text(aSource), afterB)).accepted());

         RepairResult bFirst = service.complete(contextB, "order-B", setup.testCase(),
            List.of(setup.manifest()), "cfg-1", Map.of());
         assertFalse(bFirst.complete());
         assertTrue(codes(bFirst).contains("source.current.changed"));

         RepairResult aDone = service.complete(contextA, "order-A", setup.testCase(),
            List.of(setup.manifest()), "cfg-1", Map.of());
         assertTrue(codes(aDone).toString(), aDone.complete());
         assertArrayEquals(afterA,
            Files.readAllBytes(setup.workspace().resolve(RepairProductionFixtures.SCRIPT_REF)));
         String aRunId = aDone.formalRunId();

         RepairResult bDone = service.complete(contextB, "order-B", setup.testCase(),
            List.of(setup.manifest()), "cfg-1", Map.of());
         assertTrue(codes(bDone).toString(), bDone.complete());
         assertArrayEquals(afterB,
            Files.readAllBytes(setup.workspace().resolve(RepairProductionFixtures.SCRIPT_REF)));

         RepairResult staleCached = service.complete(contextA, "order-A", setup.testCase(),
            List.of(setup.manifest()), "cfg-1", Map.of());
         assertFalse(staleCached.complete());
         assertTrue(codes(staleCached).contains("source.current.changed"));
         assertCompletedRecordPreserved(setup.workspace(), "order-A", aRunId);

         RepairContext staleCase = new RepairContext(contextA.caseId(), contextA.scriptRef(),
            contextA.channelId(), contextA.phase(), contextA.diagnosis(),
            contextA.approvedScenarioIds(), contextA.approvedAssertionIds(),
            contextA.approvedRequirementCriteria(), "f".repeat(64), contextA.sourceDigest(),
            contextA.executionPolicy());
         RepairResult staleCaseResult = service.complete(staleCase, "order-A",
            setup.testCase(), List.of(setup.manifest()), "cfg-1", Map.of());
         assertFalse(staleCaseResult.complete());
         assertTrue(codes(staleCaseResult).contains("approved-case.mismatch"));
         assertCompletedRecordPreserved(setup.workspace(), "order-A", aRunId);
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void postSaveFailureRetrySucceedsWithoutExtraBudget() throws Exception {
      java.util.concurrent.atomic.AtomicInteger requests =
         new java.util.concurrent.atomic.AtomicInteger();
      java.util.concurrent.atomic.AtomicReference<String> body =
         new java.util.concurrent.atomic.AtomicReference<>("not-json");
      com.sun.net.httpserver.HttpServer server = RepairProductionFixtures.server(requests, body);
      server.start();
      try {
         Path project = folder.newFolder("retry-after-save").toPath();
         RepairProductionFixtures.RestSetup setup = RepairProductionFixtures.installRest(project,
            RepairProductionFixtures.target(server));
         BoundedRepairService service = new BoundedRepairService(setup.workspace());
         RepairContext context = RepairProductionFixtures.context(setup);
         byte[] after = RepairFixtures.text(
            RepairProductionFixtures.afterEnvironmentReference(setup.source()));
         assertTrue(service.repair(request("retry-1", context,
            RepairFixtures.text(setup.source()), after)).accepted());

         RepairResult failed = service.complete(context, "retry-1", setup.testCase(),
            List.of(setup.manifest()), "cfg-1", Map.of());
         assertFalse(failed.complete());
         assertTrue(codes(failed).contains("validation.not-eligible"));
         assertArrayEquals(after,
            Files.readAllBytes(setup.workspace().resolve(RepairProductionFixtures.SCRIPT_REF)));
         assertEquals(1, service.usedRepairs(context));

         body.set(RepairProductionFixtures.greenBody());
         RepairResult retried = service.complete(context, "retry-1", setup.testCase(),
            List.of(setup.manifest()), "cfg-1", Map.of());
         assertTrue(codes(retried).toString(), retried.complete());
         assertEquals("verified-green", retried.validationStatus());
         assertEquals(1, service.usedRepairs(context));
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void preSavedAfterSourceCompletes() throws Exception {
      java.util.concurrent.atomic.AtomicInteger requests =
         new java.util.concurrent.atomic.AtomicInteger();
      com.sun.net.httpserver.HttpServer server = RepairProductionFixtures.server(requests,
         RepairProductionFixtures.greenBody());
      server.start();
      try {
         Path project = folder.newFolder("pre-saved-after").toPath();
         RepairProductionFixtures.RestSetup setup = RepairProductionFixtures.installRest(project,
            RepairProductionFixtures.target(server));
         BoundedRepairService service = new BoundedRepairService(setup.workspace());
         RepairContext context = RepairProductionFixtures.context(setup);
         byte[] after = RepairFixtures.text(
            RepairProductionFixtures.afterEnvironmentReference(setup.source()));
         assertTrue(service.repair(request("pre-saved-1", context,
            RepairFixtures.text(setup.source()), after)).accepted());
         setup.workspace().replaceAtomic(RepairProductionFixtures.SCRIPT_REF, after);

         RepairResult result = service.complete(context, "pre-saved-1", setup.testCase(),
            List.of(setup.manifest()), "cfg-1", Map.of());
         assertTrue(codes(result).toString(), result.complete());
         assertEquals("verified-green", result.validationStatus());
      } finally {
         server.stop(0);
      }
   }

   @Test
   public void completionRejectedPersistenceOmitsFragmentsAndSecrets() throws Exception {
      install();
      RepairContext context = RepairFixtures.context();
      io.karatelabs.ext.testflow.core.ValidationIssue fragment =
         io.karatelabs.ext.testflow.core.ValidationIssue.of("source.fragment",
            "match response.secret == 'AIzaSySECRET'");
      RepairResult rejected = new RepairResult(RepairResult.SCHEMA, "redact-completion",
         context.caseId(), context.scriptRef(), context.phase(),
         RepairResult.DECISION_COMPLETION_REJECTED, true, false, context.diagnosis(),
         List.of(fragment), Sha256.a(RepairFixtures.before()),
         Sha256.a(RepairFixtures.afterSetupOnlyChange()), "analyses/repairs/x.json", 0, 2, 2,
         List.of(), List.of("INCOMPLETE: raw secret value"), "", "", "", "", 0, 0, 0, 0, false);
      java.lang.reflect.Method persist = BoundedRepairService.class.getDeclaredMethod(
         "persistCompletion", RepairContext.class, String.class, RepairResult.class,
         FormalRunBatch.class);
      persist.setAccessible(true);
      persist.invoke(repairs, context, "redact-completion", rejected, null);

      Map<?, ?> document = completionDocument(workspace, "redact-completion");
      String json = document.toString();
      assertTrue(json.contains("source.fragment"));
      assertFalse(json.contains("match response"));
      assertFalse(json.contains("AIza"));
      assertFalse(json.contains("raw secret"));
   }

   // ---- helpers ----
   private void persistCompletion(String attemptId, List<String> disclosures,
                                  FormalRunBatch batch) throws Exception {
      RepairContext context = RepairFixtures.context();
      RepairResult rejected = new RepairResult(RepairResult.SCHEMA, attemptId,
         context.caseId(), context.scriptRef(), context.phase(),
         RepairResult.DECISION_COMPLETION_REJECTED, true, false, context.diagnosis(),
         List.of(), Sha256.a(RepairFixtures.before()),
         Sha256.a(RepairFixtures.afterSetupOnlyChange()), "analyses/repairs/x.json", 0, 2, 2,
         List.of(), disclosures, "", "", "", "", 0, 0, 0, 0, false);
      java.lang.reflect.Method persist = BoundedRepairService.class.getDeclaredMethod(
         "persistCompletion", RepairContext.class, String.class, RepairResult.class,
         FormalRunBatch.class);
      persist.setAccessible(true);
      persist.invoke(repairs, context, attemptId, rejected, batch);
   }

   private RepairRequest request(String attemptId, RepairContext context, byte[] after) {
      return request(attemptId, context, RepairFixtures.before(), after);
   }

   private RepairRequest request(String attemptId, RepairContext context, byte[] before,
                                 byte[] after) {
      return new RepairRequest(attemptId, context, "repair-run-1", before, after,
         List.of("repair-run-1"));
   }

   private byte[] repairSetup(String variable) {
      String name = variable.replace('-', '_');
      return RepairFixtures.text(ApiFixtures.approvedFeature().text().replace(
         "    * method get\n", "    * def " + name + " = 'ready'\n    * method get\n"));
   }

   private static int budgetConsumedAttempts(Workspace workspace) {
      return attemptDocuments(workspace).stream()
         .filter(map -> Boolean.TRUE.equals(map.get("budgetConsumed"))).toList().size();
   }

   private static int attemptFiles(Workspace workspace) {
      return attemptDocuments(workspace).size();
   }

   private static List<Map<?, ?>> attemptDocuments(Workspace workspace) {
      Path root = workspace.resolve("analyses/repairs");
      if (!Files.isDirectory(root)) {
         return List.of();
      }
      try (java.util.stream.Stream<Path> walk = Files.walk(root)) {
         return walk.filter(Files::isRegularFile)
            .filter(path -> path.getFileName().toString().endsWith(".json"))
            .filter(path -> !path.getFileName().toString().endsWith(".completion.json"))
            .map(BoundedRepairServiceTest::attemptDocument)
            .toList();
      } catch (java.io.IOException e) {
         throw new java.io.UncheckedIOException(e);
      }
   }

   private static Map<?, ?> attemptDocument(Path path) {
      try {
         return (Map<?, ?>) io.karatelabs.common.Json.parseStrict(Files.readString(path));
      } catch (java.io.IOException e) {
         throw new java.io.UncheckedIOException(e);
      }
   }

   private static byte[] read(Path path) {
      try {
         return Files.readAllBytes(path);
      } catch (java.io.IOException e) {
         throw new java.io.UncheckedIOException(e);
      }
   }

   private static void assertCompletedRecordPreserved(Workspace workspace, String attemptId,
                                                      String expectedRunId) {
      Map<?, ?> document = completionDocument(workspace, attemptId);
      assertEquals(true, document.get("complete"));
      assertEquals(expectedRunId, document.get("formalRunId"));
   }

   private static Map<?, ?> completionDocument(Workspace workspace, String attemptId) {
      Path root = workspace.resolve("analyses/repairs");
      if (!Files.isDirectory(root)) {
         throw new AssertionError("no repair directory");
      }
      try (java.util.stream.Stream<Path> walk = Files.walk(root)) {
         for (Path path : walk.filter(Files::isRegularFile).toList()) {
            if (!path.getFileName().toString().endsWith(".completion.json")) {
               continue;
            }
            Map<?, ?> map = (Map<?, ?>) io.karatelabs.common.Json.parseStrict(
               Files.readString(path));
            if (attemptId.equals(map.get("attemptId"))) {
               return map;
            }
         }
      } catch (java.io.IOException e) {
         throw new java.io.UncheckedIOException(e);
      }
      throw new AssertionError("no completion document for " + attemptId);
   }

   private static FormalRunBatch.FormalRun runWithId(String runId, boolean incomplete) {
      String sourceDigest = "a".repeat(64);
      String caseDigest = "b".repeat(64);
      RunRecord record = new RunRecord(runId, RunRecord.TYPE_SUITE, "formal", "formal", "",
         "", "", "", "", "", "", sourceDigest, true, "passed", false, 1, 0, 1, List.of(),
         Map.of());
      RunEvidence evidence = new RunEvidence(RunEvidence.SCHEMA, runId,
         RunEvidence.ORIGIN_FORMAL, "formal", "passed", true, false, false, true, false,
         sourceDigest, caseDigest, target(true), List.of(), List.of(), List.of(), List.of(),
         Map.of());
      return new FormalRunBatch.FormalRun("USR-001", RepairProductionFixtures.SCRIPT_REF,
         "formal-eligible-green", record, evidence, "", true, false, "consumed", List.of(),
         incomplete);
   }

   private static FormalRunBatch.FormalRun formalRun(String terminal,
                                                     Map<String, Object> attributes,
                                                     RunEvidence.TargetEvidence target,
                                                     List<String> issues) {
      return formalRun(terminal, attributes, target, issues, false);
   }

   private static FormalRunBatch.FormalRun formalRun(String terminal,
                                                     Map<String, Object> attributes,
                                                     RunEvidence.TargetEvidence target,
                                                     List<String> issues, boolean incomplete) {
      String sourceDigest = "a".repeat(64);
      String caseDigest = "b".repeat(64);
      RunRecord record = new RunRecord("run-x", RunRecord.TYPE_SUITE, "formal", "formal", "",
         "", "", "", "", "", "", sourceDigest, true, terminal, false, 1, 0, 1, List.of(),
         Map.of());
      RunEvidence evidence = new RunEvidence(RunEvidence.SCHEMA, "run-x",
         RunEvidence.ORIGIN_FORMAL, "formal", terminal, true, false, false, true, false,
         sourceDigest, caseDigest, target, List.of(), List.of(), List.of(), List.of(),
         attributes);
      return new FormalRunBatch.FormalRun("USR-001", RepairProductionFixtures.SCRIPT_REF,
         "formal-eligible-green", record, evidence, "", true, false, "consumed", issues,
         incomplete);
   }

   private static RunEvidence.TargetEvidence target(boolean reached) {
      String url = "https://api.example.test/users/USR-001";
      return new RunEvidence.TargetEvidence("staging", url, "rest", reached,
         reached ? url : "", "");
   }

   private static List<String> issueCodes(List<ValidationIssue> issues) {
      return issues.stream().map(ValidationIssue::code).toList();
   }

   private static List<String> codes(RepairResult result) {
      return result.issues().stream()
         .map(io.karatelabs.ext.testflow.core.ValidationIssue::code).toList();
   }
}
