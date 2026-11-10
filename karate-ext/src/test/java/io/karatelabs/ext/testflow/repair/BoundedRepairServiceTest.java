package io.karatelabs.ext.testflow.repair;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.diagnosis.FailureClassification;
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
      RepairGuard blocking = new RepairGuard() {
         @Override
         public List<io.karatelabs.ext.testflow.core.ValidationIssue> validate(
            RepairContext value, byte[] before, byte[] after) {
            try {
               // The barrier forces both pre-fix callers past the budget scan; the flow lock
               // added by the fix serializes them so only one reaches this method.
               overlap.await(500, TimeUnit.MILLISECONDS);
            } catch (Exception ignored) {
               Thread.currentThread().interrupt();
            }
            return super.validate(value, before, after);
         }
      };
      BoundedRepairService first = new BoundedRepairService(workspace, blocking);
      BoundedRepairService second = new BoundedRepairService(workspace, blocking);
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
   public void fabricatedVerifiedClaimIsIgnoredAndCannotDriveFormalExecution()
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
         assertEquals(AutomationManifest.INCONCLUSIVE, result.validationStatus());
         assertTrue(codes(result).contains("validation.not-eligible"));
         assertFalse(result.complete());
         assertTrue("fabricated records must not drive formal execution",
            result.formalRunId().isBlank());
         assertEquals("", result.formalTerminalStatus());
         assertEquals("only the real authoring validation may call the SUT", 1, requests.get());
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

   // ---- helpers ----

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

   private static List<String> codes(RepairResult result) {
      return result.issues().stream()
         .map(io.karatelabs.ext.testflow.core.ValidationIssue::code).toList();
   }
}
