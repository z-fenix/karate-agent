package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationFixtures;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.ApprovalFixtures;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.AuditRequest;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import io.karatelabs.ext.testflow.design.CaseAuditService;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Digest-keyed formal execution and confirmation-ledger behavior.
 *
 * <p>All runs use a deterministic in-memory gateway and local workspace evidence. No runner,
 * browser, model, tracker, database or network socket is started. Formal runs are only invoked
 * after the persisted current T approval, selected cases, exact saved source and recomputed static
 * eligibility are revalidated at the trusted boundary.</p>
 */
public class FormalExecutionServiceTest {

   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final String FLOW_ID = DesignFixtures.FLOW_ID;

   @Rule
   public TemporaryFolder temporary = new TemporaryFolder();

   private Workspace workspace;
   private List<CanonicalCase> approvedCases;
   private CanonicalCase caseOne;
   private CanonicalCase caseTwo;
   private LocalGateway gateway;

   @Before
   public void setUp() throws Exception {
      Path project = temporary.newFolder("project").toPath();
      DesignFixtures.installCaseReview(project);
      workspace = DesignFixtures.workspace();
      rewriteFormalCasesToWeb(workspace);
      new CaseAuditService().audit(AuditRequest.of(workspace, true));
      DesignFixtures.approvals().approveCases(FLOW_ID, ApprovalFixtures.validT());
      approvedCases = readCanonicalCases(workspace);
      caseOne = approved(DesignFixtures.generalCases().get(0).caseId());
      caseTwo = approved(DesignFixtures.generalCases().get(1).caseId());
      gateway = new LocalGateway();
   }

   // ---- confirmation ledger ----

   @Test
   public void sameProductRedEligibilityCannotBeRepeatedToFishForGreen() {
      ConfirmationLedger ledger = new ConfirmationLedger(workspace);
      FormalEligibilityKey key = FormalEligibilityKey.of(AutomationFixtures.valid());
      ConfirmationToken token = ledger.tryConsume(key, "authoring-red-1");
      ledger.settle(token, RunFixtures.terminalFormalRed());

      assertThrows(ConfirmationConsumedException.class,
         () -> ledger.tryConsume(key, "authoring-red-1"));

      ConfirmationLedger reopened = new ConfirmationLedger(workspace);
      assertThrows(ConfirmationConsumedException.class,
         () -> reopened.tryConsume(key, "authoring-red-1"));
   }

   @Test
   public void interruptedRunDoesNotConsumeConfirmationAndNewSourceGetsOneNewKey() {
      ConfirmationLedger ledger = new ConfirmationLedger(workspace);
      FormalEligibilityKey key = FormalEligibilityKey.of(AutomationFixtures.valid());
      ConfirmationToken interrupted = ledger.tryConsume(key, "authoring-red-1");
      ledger.settle(interrupted, RunFixtures.unsettledInfrastructureInterruption());

      ConfirmationToken released = new ConfirmationLedger(workspace)
         .tryConsume(key, "authoring-red-1");
      assertNotNull(released);

      assertNotEquals(key, FormalEligibilityKey.of(
         AutomationFixtures.validWithRepairedSource()));
      ConfirmationToken repaired = ledger.tryConsume(
         FormalEligibilityKey.of(AutomationFixtures.validWithRepairedSource()), "authoring-red-1");
      assertNotNull(repaired);
   }

   @Test
   public void settledFormalGreenAlsoConsumesTheSameKey() {
      ConfirmationLedger ledger = new ConfirmationLedger(workspace);
      FormalEligibilityKey key = FormalEligibilityKey.of(AutomationFixtures.valid());
      ConfirmationToken token = ledger.tryConsume(key, "authoring-red-1");
      ledger.settle(token, RunFixtures.terminalFormalGreen());

      assertThrows(ConfirmationConsumedException.class,
         () -> new ConfirmationLedger(workspace).tryConsume(key, "authoring-red-1"));
   }

   @Test
   public void settledNonConfirmationDoesNotReleaseTheKey() {
      ConfirmationLedger ledger = new ConfirmationLedger(workspace);
      FormalEligibilityKey key = FormalEligibilityKey.of(AutomationFixtures.valid());
      ConfirmationToken token = ledger.tryConsume(key, "authoring-red-1");

      ledger.settle(token, RunFixtures.settledStoppedRun());

      assertThrows(ConfirmationConsumedException.class,
         () -> ledger.tryConsume(key, "authoring-red-1"));
   }

   @Test
   public void concurrentConsumptionOfOneKeyIsAtomic() throws Exception {
      final FormalEligibilityKey key = FormalEligibilityKey.of(AutomationFixtures.valid());
      final CountDownLatch start = new CountDownLatch(1);
      ExecutorService executor = Executors.newFixedThreadPool(2);
      try {
         Callable<Boolean> attempt = () -> {
            start.await(10, TimeUnit.SECONDS);
            try {
               new ConfirmationLedger(workspace).tryConsume(key, "authoring-red-1");
               return true;
            } catch (ConfirmationConsumedException expected) {
               return false;
            }
         };
         Future<Boolean> first = executor.submit(attempt);
         Future<Boolean> second = executor.submit(attempt);
         start.countDown();
         int successes = (first.get(30, TimeUnit.SECONDS) ? 1 : 0)
            + (second.get(30, TimeUnit.SECONDS) ? 1 : 0);
         assertEquals(1, successes);
      } finally {
         executor.shutdownNow();
      }
   }

   // ---- formal execution ----

   @Test
   public void onlyStaticEligibleUnitsExecuteAndTheDenominatorIsPreserved() throws Exception {
      AutomationManifest manifest = installEligible(caseOne, true);
      gateway.enqueue(formalGreenFor(manifest, "formal-green-" + caseOne.caseId()));

      FormalRunBatch batch = service().execute(request(List.of(manifest)));

      assertEquals(2, batch.approvedCases());
      assertEquals(1, batch.executed());
      assertTrue(batch.unimplemented() >= 1);
      assertEquals(1, batch.runs().size());
      FormalRunBatch.FormalRun run = batch.runs().get(0);
      assertEquals(caseOne.caseId(), run.caseId());
      assertEquals(RunEvidence.ORIGIN_FORMAL, run.evidence().origin());
      assertTrue(run.observed());
      assertEquals(1, gateway.formalRequests().size());
      SuiteRequest formal = gateway.formalRequests().get(0);
      assertEquals(SuiteRequest.ORIGIN_FORMAL, formal.origin());
      assertEquals(SuiteRequest.MODE_FORMAL, formal.mode());
      assertTrue(formal.formal());
      assertFalse(formal.dryRun());
      assertEquals(manifest.sourceDigest(), formal.sourceDigest());
      assertFalse(gateway.dryRunRequests().isEmpty());

      assertEquals(1, batch.scenarioCount());
      assertEquals(1, batch.stepCount());
      assertEquals(2, batch.uniqueCaseCount());

      assertTrue(Files.isDirectory(workspace.resolve("execution/formal")));
      assertTrue(Files.isDirectory(workspace.resolve("automation/validation/dry-runs")));
      assertTrue(run.evidenceRef().startsWith("execution/formal/"));
      assertTrue(Files.isRegularFile(workspace.resolve(run.evidenceRef())));

      // The production batch is flow-bound: the exact batch identity and bytes are recorded in
      // the source flow data under the execution lock.
      Object rawHistory = new FlowStore(workspace).load().data()
         .get(FormalRunBatch.HISTORY_DATA_KEY);
      assertTrue(rawHistory instanceof List<?>);
      List<?> history = (List<?>) rawHistory;
      assertEquals(1, history.size());
      Map<?, ?> entry = (Map<?, ?>) history.get(0);
      assertEquals(batch.batchId(), entry.get("batchId"));
      assertEquals(FLOW_ID, entry.get("flowId"));
      Path batchFile = workspace.resolve("execution/formal/batches")
         .resolve(batch.batchId() + ".json");
      byte[] batchBytes = Files.readAllBytes(batchFile);
      assertEquals(Sha256.a(batchBytes), entry.get("batchSha256"));
      assertEquals((long) batchBytes.length,
         ((Number) entry.get("batchSize")).longValue());
      assertTrue(entry.get("runs").toString().contains(caseOne.caseId()));
      assertTrue(entry.get("runs").toString().contains(run.runId()));
   }

   @Test
   public void blockedUnitNeverReachesTheFormalGateway() throws Exception {
      CanonicalCase testCase = caseTwo;
      String scriptRef = "automation/checks/" + testCase.caseId() + ".txt";
      String source = webSource(testCase.caseId());
      AutomationManifest manifest = RunFixtures.manifestForSource(testCase, scriptRef, source,
         List.of(testCase.caseId() + "-main"), testCase.metadataStrings("requirementCriteria"),
         List.of(testCase.caseId() + "-A1"), "automation/evidence/blocked.json");
      workspace.replaceAtomic(scriptRef, source.getBytes(StandardCharsets.UTF_8));

      FormalRunBatch batch = service().execute(request(List.of(manifest)));

      assertTrue(batch.runs().isEmpty());
      assertTrue(batch.blocked() >= 1);
      assertTrue(gateway.formalRequests().isEmpty());
      assertTrue(batch.issues().stream().anyMatch(issue -> issue.contains("static")
         || issue.contains("blocked") || issue.contains("source.shape")));
   }

   @Test
   public void exactSourceIsRehashedImmediatelyBeforeTheFormalRun() throws Exception {
      AutomationManifest manifest = installEligible(caseOne, true);
      gateway.enqueue(formalGreenFor(manifest, "formal-green-" + caseOne.caseId()));
      gateway.afterDryRun = request -> workspace.replaceAtomic(manifest.scriptRef(),
         "// @scenario: changed\n".getBytes(StandardCharsets.UTF_8));

      FormalRunBatch batch = service().execute(request(List.of(manifest)));

      assertTrue(batch.runs().isEmpty());
      assertTrue(gateway.formalRequests().isEmpty());
      assertTrue(batch.issues().stream().anyMatch(issue -> issue.contains("source")));
   }

   @Test
   public void productRedConfirmationIsConsumedAndCannotBeRepeated() throws Exception {
      AutomationManifest manifest = installProductRed(caseOne);
      gateway.enqueue(formalProductRedFor(manifest, "formal-red-" + caseOne.caseId()));

      FormalRunBatch first = service().execute(request(List.of(manifest)));
      assertEquals(1, first.runs().size());
      assertTrue(first.runs().get(0).confirmationKeyed());
      assertEquals("consumed", first.runs().get(0).confirmationState());

      FormalRunBatch second = service().execute(request(List.of(manifest)));
      assertTrue(second.runs().isEmpty());
      assertTrue(second.issues().stream().anyMatch(issue -> issue.contains("confirmation")));
      assertEquals(1, gateway.formalRequests().size());
   }

   @Test
   public void linkPersistenceFailureAfterSettlementKeepsTerminalRunAndConsumedKey()
      throws Exception {
      AutomationManifest manifest = installProductRed(caseOne);
      String runId = "formal-red-link-failure";
      gateway.enqueue(formalProductRedFor(manifest, runId));
      Path occupied = workspace.resolve(
         ExecutionEvidenceLinker.DIRECTORY + "/" + runId + ".json");
      Files.createDirectories(occupied);
      Files.writeString(occupied.resolve("keep"), "occupied", StandardCharsets.UTF_8);

      FormalRunBatch first = service().execute(request(List.of(manifest)));

      assertEquals(1, first.executed());
      assertEquals(1, first.runs().size());
      FormalRunBatch.FormalRun run = first.runs().get(0);
      assertEquals(runId, run.runId());
      assertEquals(RunEvidence.STATUS_FAILED, run.terminalStatus());
      assertEquals("consumed", run.confirmationState());
      assertEquals("", run.evidenceRef());
      assertEquals(manifest.sourceDigest(), run.record().sourceDigest());
      assertTrue("a link write failure must be a batch issue: " + first.issues(),
         first.issues().stream().anyMatch(issue -> issue.contains("evidence.link")));
      assertTrue("a link write failure must be a run issue: " + run.issues(),
         run.issues().stream().anyMatch(issue -> issue.contains("evidence.link")));
      assertTrue("the terminal batch must still be persisted",
         Files.isRegularFile(workspace.resolve("execution/formal/batches")
            .resolve(first.batchId() + ".json")));

      FormalRunBatch second = service().execute(request(List.of(manifest)));

      assertEquals(0, second.executed());
      assertTrue(second.issues().stream()
         .anyMatch(issue -> issue.contains("confirmation.consumed")));
      assertEquals(1, gateway.formalRequests().size());
   }

   @Test
   public void interruptedFormalRunReleasesTheConfirmationForOneRetry() throws Exception {
      AutomationManifest manifest = installProductRed(caseOne);
      gateway.enqueue(RunFixtures.formalInterruptedFor(manifest, "formal-interrupted"));
      gateway.enqueue(formalGreenFor(manifest, "formal-green-retry"));

      FormalRunBatch first = service().execute(request(List.of(manifest)));
      assertEquals(1, first.runs().size());
      assertEquals("released", first.runs().get(0).confirmationState());
      assertFalse(first.runs().get(0).settled());

      FormalRunBatch second = service().execute(request(List.of(manifest)));
      assertEquals(1, second.runs().size());
      assertEquals("consumed", second.runs().get(0).confirmationState());
      assertEquals(2, gateway.formalRequests().size());
   }

   @Test
   public void missingCurrentTApprovalFailsClosedWithoutRuns() throws Exception {
      Path project = temporary.newFolder("no-approval").toPath();
      Workspace bare = Workspace.create(project, "flow-1");

      FormalRunBatch batch = service().execute(ExecutionRequest.builder()
         .workspace(bare).manifests(List.of(RunFixtures.manifest())).build());

      assertTrue(batch.runs().isEmpty());
      assertEquals(0, batch.executed());
      assertTrue(batch.issues().stream().anyMatch(issue -> issue.contains("approval")));
   }

   @Test
   public void manifestForCaseNotSelectedByTCannotExecute() throws Exception {
      AutomationManifest manifest = installEligible(caseOne, true);
      gateway.enqueue(formalGreenFor(manifest, "formal-green-" + caseOne.caseId()));
      CanonicalCase candidate = candidateCase();
      AutomationManifest unselected = AutomationManifest.notImplemented(candidate,
         "candidate was not selected by T");

      FormalRunBatch batch = service().execute(request(List.of(manifest, unselected)));

      assertEquals(1, batch.runs().size());
      assertEquals(caseOne.caseId(), batch.runs().get(0).caseId());
      assertTrue(batch.issues().stream()
         .anyMatch(issue -> issue.contains("unselected") || issue.contains(candidate.caseId())));
   }

   @Test
   public void ledgerMissingEntriesFailsClosed() {
      Map<String, Object> root = new LinkedHashMap<>();
      root.put("schema", ConfirmationLedger.SCHEMA);
      root.put("flowId", workspace.flowId());
      workspace.replaceAtomic(ConfirmationLedger.LEDGER,
         (Json.of(root).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8));

      ConfirmationLedger ledger = new ConfirmationLedger(workspace);
      assertThrows(IllegalStateException.class, () -> ledger.tryConsume(
         FormalEligibilityKey.of(AutomationFixtures.valid()), "authoring-red-1"));
   }

   @Test
   public void settleRejectsForeignSourceRecordBeforeAnyTransition() {
      ConfirmationLedger ledger = new ConfirmationLedger(workspace);
      FormalEligibilityKey key = FormalEligibilityKey.of(AutomationFixtures.valid());
      ConfirmationToken token = ledger.tryConsume(key, "authoring-red-1");
      RunRecord foreign = RunFixtures.formalRecord("formal-foreign",
         RunEvidence.STATUS_FAILED, true, "d".repeat(64));

      assertThrows(IllegalArgumentException.class, () -> ledger.settle(token, foreign));
      assertThrows(ConfirmationConsumedException.class,
         () -> new ConfirmationLedger(workspace).tryConsume(key, "authoring-red-1"));
   }

   @Test
   public void linkerCannotObserveBlankOrMismatchedEvidenceDigests() {
      AutomationManifest manifest = AutomationFixtures.valid();
      ExecutionEvidenceLinker linker = new ExecutionEvidenceLinker();
      RunRecord record = RunFixtures.terminalFormalGreen();
      RunEvidence green = RunFixtures.formalGreen();

      RunEvidence blank = new RunEvidence(RunEvidence.SCHEMA, green.runId(), green.origin(),
         green.mode(), green.terminalStatus(), green.settled(), green.dryRun(),
         green.modelInvoked(), green.cleanReset(), green.simulated(), "", "", green.target(),
         green.selectedUnits(), green.executedUnits(), green.assertions(), green.artifacts(),
         green.attributes());
      ExecutionEvidenceLinker.Linked unbound = linker.link(workspace, manifest.caseId(), record,
         blank, manifest.approvedCaseDigest(), manifest.sourceDigest());
      assertFalse(unbound.observed());
      assertTrue(unbound.issues().stream().anyMatch(issue -> issue.contains("sourceDigest")));

      RunEvidence mismatched = new RunEvidence(RunEvidence.SCHEMA, green.runId(),
         green.origin(), green.mode(), green.terminalStatus(), green.settled(), green.dryRun(),
         green.modelInvoked(), green.cleanReset(), green.simulated(), "f".repeat(64),
         "f".repeat(64), green.target(), green.selectedUnits(), green.executedUnits(),
         green.assertions(), green.artifacts(), green.attributes());
      ExecutionEvidenceLinker.Linked wrong = linker.link(workspace, manifest.caseId(), record,
         mismatched, manifest.approvedCaseDigest(), manifest.sourceDigest());
      assertFalse(wrong.observed());
   }

   @Test
   public void linkerCannotObserveBlankEvidenceRunId() {
      AutomationManifest manifest = AutomationFixtures.valid();
      ExecutionEvidenceLinker linker = new ExecutionEvidenceLinker();
      RunRecord record = RunFixtures.terminalFormalGreen();
      RunEvidence green = RunFixtures.formalGreen();
      RunEvidence blank = new RunEvidence(RunEvidence.SCHEMA, "", green.origin(), green.mode(),
         green.terminalStatus(), green.settled(), green.dryRun(), green.modelInvoked(),
         green.cleanReset(), green.simulated(), green.sourceDigest(), green.approvedCaseDigest(),
         green.target(), green.selectedUnits(), green.executedUnits(), green.assertions(),
         green.artifacts(), green.attributes());

      ExecutionEvidenceLinker.Linked linked = linker.link(workspace, manifest.caseId(), record,
         blank, manifest.approvedCaseDigest(), manifest.sourceDigest());

      assertFalse(linked.observed());
      assertTrue(linked.issues().stream().anyMatch(issue -> issue.contains("runId")));
   }

   @Test
   public void unobservedFormalGreenIsLinkedButCannotBecomeBusinessPass() throws Exception {
      AutomationManifest manifest = installEligible(caseOne, true);
      RunEvidence unobserved = RunFixtures.unobservedFormalGreenFor(manifest, "formal-unobserved");
      gateway.enqueue(unobserved);

      FormalRunBatch batch = service().execute(request(List.of(manifest)));

      assertEquals(1, batch.runs().size());
      assertFalse(batch.runs().get(0).observed());
      CaseExecutionHistory history = new CaseExecutionHistory(caseOne.caseId(),
         List.of(unobserved), List.of(), false, false,
         List.of(caseOne.caseId() + "-main"), List.of(caseOne.caseId() + "-A1"), Map.of(),
         manifest.sourceDigest(), manifest.approvedCaseDigest(), 1, 1, 1);
      CaseExecutionResult result = new ExecutionResultJoiner().join(history);
      assertEquals(CaseExecutionResult.PENDING, result.executionResult());
   }

   // ---- setup helpers ----

   private FormalExecutionService service() {
      return new FormalExecutionService(gateway);
   }

   private ExecutionRequest request(List<AutomationManifest> manifests) {
      return ExecutionRequest.builder().workspace(workspace).manifests(manifests)
         .configVersion("cfg-1").build();
   }

   private AutomationManifest installEligible(CanonicalCase testCase, boolean green)
      throws Exception {
      AutomationManifest manifest = installUnit(testCase);
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(),
         green ? RunFixtures.greenFor(manifest) : RunFixtures.productRedFor(manifest));
      gateway.dryRun(manifest.scriptRef(), RunFixtures.dryEvidence(manifest));
      return manifest;
   }

   private AutomationManifest installProductRed(CanonicalCase testCase) throws Exception {
      AutomationManifest manifest = installUnit(testCase);
      RunFixtures.writeEvidence(workspace, manifest.evidenceRef(),
         RunFixtures.productRedFor(manifest));
      gateway.dryRun(manifest.scriptRef(), RunFixtures.dryEvidence(manifest));
      return manifest;
   }

   private AutomationManifest installUnit(CanonicalCase testCase) throws Exception {
      String scriptRef = "automation/checks/" + testCase.caseId() + ".js";
      String source = webSource(testCase.caseId());
      String evidenceRef = "automation/evidence/" + testCase.caseId()
         + "-authoring-evidence.json";
      AutomationManifest manifest = RunFixtures.manifestForSource(testCase, scriptRef, source,
         List.of(testCase.caseId() + "-main"), testCase.metadataStrings("requirementCriteria"),
         List.of(testCase.caseId() + "-A1"), evidenceRef);
      workspace.replaceAtomic(scriptRef, source.getBytes(StandardCharsets.UTF_8));
      return manifest;
   }

   private static String webSource(String caseId) {
      return "// @scenario: " + caseId + "-main\n"
         + "// @assertion: " + caseId + "-A1\n"
         + "// @req: REQ-001/criterion-1\n"
         + "var value = 1;\n";
   }

   private CanonicalCase approved(String caseId) {
      for (CanonicalCase testCase : approvedCases) {
         if (testCase.caseId().equals(caseId)) {
            return testCase;
         }
      }
      throw new IllegalStateException("approved case not found: " + caseId);
   }

   private CanonicalCase candidateCase() {
      for (CanonicalCase testCase : approvedCases) {
         if (testCase.candidate()) {
            return testCase;
         }
      }
      throw new IllegalStateException("no candidate case in the approved design");
   }

   private static void rewriteFormalCasesToWeb(Workspace workspace) throws Exception {
      Path path = workspace.resolve("design/canonical-cases.json");
      Map<String, Object> document = object(Files.readString(path, StandardCharsets.UTF_8));
      Object raw = document.get("cases");
      assertTrue(raw instanceof List);
      for (Object element : (List<?>) raw) {
         assertTrue(element instanceof Map);
         @SuppressWarnings("unchecked")
         Map<String, Object> value = (Map<String, Object>) element;
         if (!"formal".equals(value.get("caseSet"))) {
            continue;
         }
         @SuppressWarnings("unchecked")
         Map<String, Object> metadata = (Map<String, Object>) value.get("metadata");
         metadata.put("protocol", "web");
         metadata.put("surface", "web");
         Map<String, Object> automation = new LinkedHashMap<>();
         Object rawAutomation = metadata.get("automation");
         if (rawAutomation instanceof Map<?, ?> map) {
            map.forEach((key, item) -> automation.put(String.valueOf(key), item));
         }
         automation.put("layer", "ui");
         metadata.put("automation", automation);
      }
      workspace.replaceAtomic("design/canonical-cases.json",
         (Json.of(document).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8));
   }

   private static List<CanonicalCase> readCanonicalCases(Workspace workspace) throws Exception {
      Map<String, Object> document = object(
         Files.readString(workspace.resolve("design/canonical-cases.json"),
            StandardCharsets.UTF_8));
      return new CanonicalCaseValidator().read(MAPPER.valueToTree(document));
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> object(String json) {
      Object parsed = Json.parseStrict(json);
      assertTrue(parsed instanceof Map);
      return (Map<String, Object>) parsed;
   }

   private static RunEvidence formalGreenFor(AutomationManifest manifest, String runId) {
      return RunFixtures.formalGreenFor(manifest, runId);
   }

   private static RunEvidence formalProductRedFor(AutomationManifest manifest, String runId) {
      return RunFixtures.formalProductRedFor(manifest, runId);
   }

   /** Deterministic local gateway: no runner/browser/network; dry and formal evidence are local. */
   private static final class LocalGateway implements RunGateway {

      private final List<SuiteRequest> requests = new ArrayList<>();
      private final Map<String, RunEvidence> dryRunByScript = new LinkedHashMap<>();
      private final Map<String, RunEvidence> evidenceByRunId = new LinkedHashMap<>();
      private final Deque<RunEvidence> formalEvidence = new ArrayDeque<>();
      private int sequence;
      Consumer<SuiteRequest> afterDryRun = request -> {
      };
      Consumer<SuiteRequest> beforeFormal = request -> {
      };

      LocalGateway dryRun(String scriptRef, RunEvidence evidence) {
         dryRunByScript.put(scriptRef, evidence);
         return this;
      }

      LocalGateway enqueue(RunEvidence evidence) {
         formalEvidence.add(evidence);
         return this;
      }

      List<SuiteRequest> formalRequests() {
         List<SuiteRequest> formal = new ArrayList<>();
         for (SuiteRequest request : requests) {
            if (!request.dryRun()) {
               formal.add(request);
            }
         }
         return List.copyOf(formal);
      }

      List<SuiteRequest> dryRunRequests() {
         List<SuiteRequest> dry = new ArrayList<>();
         for (SuiteRequest request : requests) {
            if (request.dryRun()) {
               dry.add(request);
            }
         }
         return List.copyOf(dry);
      }

      @Override
      public RunRecord suite(SuiteRequest request) {
         requests.add(request);
         if (request.dryRun()) {
            RunEvidence evidence = dryFor(request.paths().get(0));
            String runId = "dry-" + request.caseId() + "-" + (++sequence);
            if (evidence != null) {
               evidenceByRunId.put(runId, evidence);
            }
            RunRecord record = new RunRecord(runId, RunRecord.TYPE_SUITE, request.origin(),
               request.mode(), request.target(), request.provider(), request.environment(),
               request.configVersion(), request.mockPolicy(), request.browser(),
               request.protocol(), request.sourceDigest(), true,
               evidence == null ? RunEvidence.STATUS_UNKNOWN : evidence.terminalStatus(), true,
               0, 0, evidence == null ? 0 : evidence.selectedUnits().size(), List.of(),
               Map.of("dryRun", true));
            afterDryRun.accept(request);
            return record;
         }
         beforeFormal.accept(request);
         RunEvidence evidence = formalEvidence.isEmpty() ? null : formalEvidence.poll();
         if (evidence == null) {
            throw new IllegalStateException("no formal evidence queued for " + request.caseId());
         }
         String runId = evidence.runId().isBlank()
            ? "formal-" + (++sequence) : evidence.runId();
         evidenceByRunId.put(runId, evidence);
         return new RunRecord(runId, RunRecord.TYPE_SUITE, request.origin(), request.mode(),
            request.target(), request.provider(), request.environment(), request.configVersion(),
            request.mockPolicy(), request.browser(), request.protocol(),
            request.sourceDigest(), evidence.settled(), evidence.terminalStatus(), false,
            RunEvidence.STATUS_PASSED.equals(evidence.terminalStatus()) ? 1 : 0,
            RunEvidence.STATUS_FAILED.equals(evidence.terminalStatus()) ? 1 : 0,
            evidence.terminalStatus().isBlank() ? 0 : 1, List.of(), Map.of("formal", true));
      }

      @Override
      public RunEvidence readEvidence(String runId) {
         RunEvidence evidence = evidenceByRunId.get(runId);
         if (evidence == null) {
            throw new IllegalArgumentException("no local evidence: " + runId);
         }
         return evidence;
      }

      private RunEvidence dryFor(String path) {
         RunEvidence direct = dryRunByScript.get(path);
         if (direct != null) {
            return direct;
         }
         for (Map.Entry<String, RunEvidence> entry : dryRunByScript.entrySet()) {
            if (path != null && path.endsWith(entry.getKey())) {
               return entry.getValue();
            }
         }
         return null;
      }
   }
}
