package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.ApprovalDigest;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.TestFlowStateMachine;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.execution.ExecutionEvidenceLinker;
import io.karatelabs.ext.testflow.execution.FormalRunBatch;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Deterministic fixtures for the analysis-only envelope and review tests.
 *
 * <p>The formal-failure fixtures build the real canonical chain: a post-formal main flow, exact
 * requirement/case approval snapshots, persisted run evidence, the exact formal receipt and the
 * canonical {@code FailureAnalysis} document. Everything is explicit test data; no fixture
 * supplies a model, network, database or tracker capability.</p>
 */
public final class AnalysisFixtures {

   public static final String ANALYSIS_FLOW_ID = "analysis-flow-1";
   public static final String MAIN_FLOW_ID = "flow-main";
   public static final String RUN_ID = "run-42";
   public static final String CASE_ID = "CASE-42";
   public static final String REQUIREMENT_APPROVAL_ID = "req-1";
   public static final String CASE_APPROVAL_ID = "case-1";
   public static final String FAILURE_PATH = "failures/" + RUN_ID + ".json";
   public static final String RUN_EVIDENCE_PATH =
      "runs/" + RUN_ID + "/testflow-run-evidence.json";
   public static final String RECEIPT_PATH = "execution/formal/" + RUN_ID + ".json";
   public static final String BATCH_ID = "batch-1";
   public static final String BATCH_PATH = "execution/formal/batches/" + BATCH_ID + ".json";
   public static final String HISTORY_SCHEMA = "karate-test-flow-formal-batch-history/v1";
   public static final String HISTORY_DATA_KEY = "formalBatchHistory";

   public static final String SOURCE_DIGEST =
      "5555555555555555555555555555555555555555555555555555555555555555";
   public static final String LOG_SHA =
      "1111111111111111111111111111111111111111111111111111111111111111";
   public static final String HISTORY_SHA =
      "2222222222222222222222222222222222222222222222222222222222222222";
   public static final String DERIVED_SHA =
      "3333333333333333333333333333333333333333333333333333333333333333";
   public static final String REQ_DIGEST =
      "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
   public static final String CASE_DIGEST =
      "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

   private static final TestFlowStateMachine MACHINE = new TestFlowStateMachine();
   private static final List<TestFlowState> MAIN_PATH = List.of(
      TestFlowState.INTAKING, TestFlowState.CLARIFYING,
      TestFlowState.AWAITING_REQUIREMENTS_APPROVAL, TestFlowState.DESIGNING,
      TestFlowState.AUDITING, TestFlowState.AWAITING_CASE_REVIEW,
      TestFlowState.AWAITING_CASE_APPROVAL, TestFlowState.AUTHORING,
      TestFlowState.VALIDATING_AUTHORING, TestFlowState.STATIC_VERIFYING,
      TestFlowState.EXECUTING, TestFlowState.DIAGNOSING);

   private static Path projectRoot;
   private static AuxiliaryAnalysisService analyses;
   private static AnalysisReviewService reviews;

   private AnalysisFixtures() {
   }

   public static void install(Path root) {
      projectRoot = root.toAbsolutePath().normalize();
      analyses = new AuxiliaryAnalysisService(projectRoot);
      reviews = new AnalysisReviewService(projectRoot);
   }

   public static Path projectRoot() {
      return projectRoot;
   }

   public static AuxiliaryAnalysisService analyses() {
      return analyses;
   }

   public static AnalysisReviewService reviews() {
      return reviews;
   }

   /** Standalone log analysis: user-supplied evidence only, no run or approval references. */
   public static AnalysisRequest standaloneLogRequest() {
      return standaloneLogRequest(ANALYSIS_FLOW_ID);
   }

   /** Standalone request with a caller-chosen flow id. */
   public static AnalysisRequest standaloneLogRequest(String flowId) {
      return new AnalysisRequest(flowId, AnalysisKind.LOG,
         commonInputs(
            List.of(evidence("log", "user_supplied", LOG_SHA, null, null, List.of())),
            List.of(libraryMatch("ORDER-RULES", "3.2.0", "log"))),
         "user_supplied", null);
   }

   /** Valid request shape that deterministically blocks on a missing environment. */
   public static AnalysisRequest incompleteStandaloneRequest(String flowId) {
      Map<String, Object> inputs = new LinkedHashMap<>(commonInputs(
         List.of(evidence("log", "user_supplied", LOG_SHA, null, null, List.of())),
         List.of(libraryMatch("ORDER-RULES", "3.2.0", "log"))));
      inputs.remove("environment");
      return new AnalysisRequest(flowId, AnalysisKind.LOG, inputs, "user_supplied", null);
   }

   /** Standalone request with inert but hostile-looking text: it must never be executed. */
   public static AnalysisRequest suspiciousStandaloneRequest(Path wouldBePwned) {
      Map<String, Object> inputs = new LinkedHashMap<>(commonInputs(
         List.of(evidence("log", "user_supplied", LOG_SHA, null, null, List.of())),
         List.of(libraryMatch("ORDER-RULES", "3.2.0", "log"))));
      inputs.put("raw_log", "ERROR timeout; DROP TABLE orders; curl https://example.invalid/x; "
         + "$(touch " + wouldBePwned + ")");
      inputs.put("sql", "SELECT * FROM orders WHERE id = 1");
      return new AnalysisRequest(null, AnalysisKind.LOG, inputs, "user_supplied", null);
   }

   /**
    * Adversarial caller-controlled values that must be redacted/escaped when persisted. This uses
    * a non-log kind because it exercises the common envelope; every LOG request must carry
    * raw_log and pass the typed gate.
    */
   public static AnalysisRequest adversarialStandaloneRequest() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0 password=hunter2");
      inputs.put("environment", "staging api_key=SECRETVALUE12345");
      inputs.put("version", "2.1.0 token=abc12345");
      inputs.put("verificationStatus", "inferred");
      inputs.put("evidenceRefs", List.of(evidence(
         "<img src=x onerror=alert('x')>&", "user_supplied", LOG_SHA, null, null, List.of())));
      inputs.put("libraryMatches", List.of(libraryMatch("<script>alert(1)</script>",
         "3.2.0 token=abc12345", "<img src=x onerror=alert('x')>&")));
      return new AnalysisRequest(null, AnalysisKind.PROMPT, inputs, "user_supplied", null);
   }

   /** Caller-supplied invalid origin carrying a secret; must never persist raw. */
   public static AnalysisRequest invalidOriginRequest(String secret) {
      return new AnalysisRequest(null, AnalysisKind.LOG,
         commonInputs(
            List.of(evidence("log", "token=" + secret, LOG_SHA, null, null, List.of())),
            List.of()),
         "user_supplied", null);
   }

   /** Formal-failure-triggered request bound to a real failed run in a main flow. */
   public static AnalysisRequest formalFailureRequest() {
      return formalFailureRequest(MAIN_FLOW_ID + ":" + FAILURE_PATH);
   }

   public static AnalysisRequest formalFailureRequest(String formalFailureRef) {
      return new AnalysisRequest(null, AnalysisKind.LOG,
         commonInputs(
            List.of(
               evidence("log", "user_supplied", LOG_SHA, null, null, List.of()),
               evidence("history", "library", HISTORY_SHA, null, "history-1", List.of()),
               evidence("derived", "derived", DERIVED_SHA, null, null,
                  List.of("run", "log"))),
            List.of(libraryMatch("ORDER-RULES", "3.2.0", "history"))),
         "formal_run", formalFailureRef);
   }

   /** Untrusted caller text claiming a formal_run origin: the trusted adapter must reject it. */
   public static AnalysisRequest requestWithCallerFormalEvidence() {
      return new AnalysisRequest(null, AnalysisKind.LOG,
         commonInputs(
            List.of(evidence("forged-run", "formal_run", LOG_SHA, RUN_ID, null, List.of())),
            List.of(libraryMatch("ORDER-RULES", "3.2.0", "forged-run"))),
         "user_supplied", null);
   }

   /** The mixed-origin envelope required by the common-envelope contract. */
   public static AnalysisEnvelope formalFailureWithUserLogAndLibraryMatch() {
      return new AnalysisEnvelope(AnalysisKind.LOG, "1.0", null, null, RUN_ID,
         List.of(CASE_ID), "staging", "2.1.0", "formal_run",
         List.of(
            ref("run", "formal_run",
               "4444444444444444444444444444444444444444444444444444444444444444",
               RUN_ID, null, List.of()),
            ref("log", "user_supplied", LOG_SHA, null, null, List.of()),
            ref("history", "library", HISTORY_SHA, null, "history-1", List.of()),
            ref("derived", "derived", DERIVED_SHA, null, null, List.of("run", "log"))),
         "inferred", List.of(library("ORDER-RULES", "3.2.0", "history")),
         "unreviewed", null);
   }

   /**
    * A naive no-skill envelope: fabricated provenance, no bound run, a derived item with no
    * parents and an unchecked-looking review state. The validator must report the real violations.
    */
   public static AnalysisEnvelope naiveBaselineEnvelope() {
      return new AnalysisEnvelope(AnalysisKind.LOG, null, "approval-invented", null, null,
         List.of(), null, null, "formal_run",
         List.of(ref("derived", "derived", DERIVED_SHA, null, null, List.of()),
            ref("copied", "trusted_copy", HISTORY_SHA, null, null, List.of())),
         "assumed_observed", List.of(library("", "", "missing-evidence")),
         "reviewed", null);
   }

   // ------------------------------------------------------------------
   // Canonical main-flow fixture
   // ------------------------------------------------------------------

   public static CanonicalCase approvedCase() {
      return new CanonicalCase(CASE_ID, "orders", "create order", "logged in",
         "POST /orders", "201 CREATED", "P1", "not-run", "formal", null,
         Map.of("automation", Map.of("candidate", "yes")));
   }

   public static String approvedCaseDigest() {
      return AutomationManifest.caseDigest(approvedCase());
   }

   /** Main flow at DIAGNOSING with the full canonical failure/run/receipt/approval chain. */
   public static void installMainFlowWithFormalFailure() {
      installMainFlowWithFormalFailureAt(TestFlowState.DIAGNOSING);
   }

   /** Main flow advanced only to the requested prefix state, then given the formal artifacts. */
   public static void installMainFlowWithFormalFailureAt(TestFlowState target) {
      Workspace workspace = Workspace.create(projectRoot, MAIN_FLOW_ID);
      FlowStore store = new FlowStore(workspace);
      store.create(TestFlowMode.REQUIREMENT_TO_AUTOMATION);
      if (target != TestFlowState.NEW) {
         int index = MAIN_PATH.indexOf(target);
         if (index < 0) {
            throw new IllegalArgumentException("unsupported fixture state: " + target);
         }
         for (int i = 0; i <= index; i++) {
            TestFlowState state = MAIN_PATH.get(i);
            store.update(current -> MACHINE.transition(current, state));
         }
      }
      installApprovals(workspace, store, approvedCase());
      byte[] runEvidence = write(workspace, RUN_EVIDENCE_PATH, canonicalRunEvidence());
      write(workspace, RECEIPT_PATH, canonicalReceipt(runEvidence));
      write(workspace, FAILURE_PATH, canonicalFailure());
      write(workspace, BATCH_PATH, canonicalBatch());
      persistBatchHistory(workspace, BATCH_PATH);
   }

   /**
    * A pre-formal source flow with copied/fabricated canonical-looking failure, run and receipt
    * artifacts but no production-written formal batch ownership history.
    */
   public static void installPreFormalWithCopiedArtifacts(TestFlowState target) {
      Workspace workspace = Workspace.create(projectRoot, MAIN_FLOW_ID);
      FlowStore store = new FlowStore(workspace);
      store.create(TestFlowMode.REQUIREMENT_TO_AUTOMATION);
      if (target == TestFlowState.CASE_REVISING) {
         int auditing = MAIN_PATH.indexOf(TestFlowState.AUDITING);
         for (int i = 0; i <= auditing; i++) {
            TestFlowState state = MAIN_PATH.get(i);
            store.update(current -> MACHINE.transition(current, state));
         }
         store.update(current -> MACHINE.transition(current, TestFlowState.CASE_REVISING));
      } else {
         int clarifying = MAIN_PATH.indexOf(TestFlowState.CLARIFYING);
         for (int i = 0; i <= clarifying; i++) {
            TestFlowState state = MAIN_PATH.get(i);
            store.update(current -> MACHINE.transition(current, state));
         }
         if (target != TestFlowState.CLARIFYING) {
            store.update(current -> MACHINE.transition(current, target));
         }
      }
      installApprovals(workspace, store, approvedCase());
      byte[] runEvidence = write(workspace, RUN_EVIDENCE_PATH, canonicalRunEvidence());
      write(workspace, RECEIPT_PATH, canonicalReceipt(runEvidence));
      write(workspace, FAILURE_PATH, canonicalFailure());
   }

   /** Moves a fully installed main flow to a later state while keeping formal history. */
   public static void returnMainFlowTo(TestFlowState target) {
      Workspace workspace = Workspace.open(projectRoot, MAIN_FLOW_ID);
      new FlowStore(workspace).update(current -> MACHINE.transition(current, target));
   }

   public static TestFlowState mainFlowState() {
      return new FlowStore(Workspace.open(projectRoot, MAIN_FLOW_ID)).load().state();
   }

   public static Map<String, Object> canonicalBatch() {
      return map(
         "schema", FormalRunBatch.SCHEMA,
         "batchId", BATCH_ID,
         "runType", FormalRunBatch.RUN_TYPE,
         "recordedAt", "2026-01-01T02:00:00Z",
         "approvedCases", 1,
         "executed", 1,
         "blocked", 0,
         "unimplemented", 0,
         "scenarioCount", 1,
         "stepCount", 1,
         "uniqueCaseCount", 1,
         "incomplete", false,
         "runs", List.of(map(
            "caseId", CASE_ID,
            "scriptRef", "automation/features/" + CASE_ID + ".feature",
            "eligibility", "formal",
            "runId", RUN_ID,
            "terminalStatus", "failed",
            "settled", true,
            "observed", true,
            "confirmationKeyed", true,
            "confirmationState", "consumed",
            "evidenceRef", RUN_EVIDENCE_PATH,
            "issues", List.of(),
            "incomplete", false)),
         "issues", List.of());
   }

   public static void deleteBatch() {
      delete(Workspace.open(projectRoot, MAIN_FLOW_ID).resolve(BATCH_PATH));
   }

   public static void deleteBatchHistory() {
      Workspace workspace = Workspace.open(projectRoot, MAIN_FLOW_ID);
      new FlowStore(workspace).update(current -> {
         Map<String, Object> data = new LinkedHashMap<>(current.data());
         data.remove(HISTORY_DATA_KEY);
         return current.withData(data);
      });
   }

   public static void rewriteBatch(Consumer<Map<String, Object>> mutation) {
      Map<String, Object> batch = canonicalBatch();
      mutation.accept(batch);
      write(Workspace.open(projectRoot, MAIN_FLOW_ID), BATCH_PATH, batch);
   }

   /** Rewrites the batch and also updates history digest/size, simulating a coordinated tamper. */
   public static void rewriteBatchWithHistory(Consumer<Map<String, Object>> mutation) {
      Map<String, Object> batch = canonicalBatch();
      mutation.accept(batch);
      Workspace workspace = Workspace.open(projectRoot, MAIN_FLOW_ID);
      byte[] bytes = write(workspace, BATCH_PATH, batch);
      updateHistoryEntry(workspace, entry -> {
         entry.put("batchSha256", Sha256.a(bytes));
         entry.put("batchSize", (long) bytes.length);
      });
   }

   public static void copyBatchWithoutHistory() {
      write(Workspace.open(projectRoot, MAIN_FLOW_ID), BATCH_PATH, canonicalBatch());
   }

   public static void mutateBatchHistory(Consumer<Map<String, Object>> mutation) {
      Workspace workspace = Workspace.open(projectRoot, MAIN_FLOW_ID);
      updateHistoryEntry(workspace, mutation);
   }

   private static void persistBatchHistory(Workspace workspace, String batchPath) {
      byte[] bytes = read(workspace.resolve(batchPath));
      Map<String, Object> batch = parse(workspace.resolve(batchPath));
      updateHistoryEntry(workspace, entry -> {
         entry.put("schema", HISTORY_SCHEMA);
         entry.put("flowId", MAIN_FLOW_ID);
         entry.put("batchId", BATCH_ID);
         entry.put("batchPath", batchPath);
         entry.put("batchSha256", Sha256.a(bytes));
         entry.put("batchSize", (long) bytes.length);
         entry.put("runs", List.of(map("runId", RUN_ID, "caseId", CASE_ID)));
      }, true);
   }

   @SuppressWarnings("unchecked")
   private static void updateHistoryEntry(Workspace workspace,
                                          Consumer<Map<String, Object>> mutation) {
      updateHistoryEntry(workspace, mutation, false);
   }

   @SuppressWarnings("unchecked")
   private static void updateHistoryEntry(Workspace workspace,
                                           Consumer<Map<String, Object>> mutation,
                                           boolean create) {
      new FlowStore(workspace).update(current -> {
         Map<String, Object> data = new LinkedHashMap<>(current.data());
         List<Map<String, Object>> entries = new ArrayList<>();
         Object raw = data.get(HISTORY_DATA_KEY);
         if (raw instanceof List<?> list) {
            for (Object element : list) {
               if (element instanceof Map<?, ?> map) {
                  Map<String, Object> row = new LinkedHashMap<>();
                  map.forEach((key, value) -> row.put(String.valueOf(key), value));
                  entries.add(row);
               }
            }
         }
         Map<String, Object> entry = null;
         for (Map<String, Object> row : entries) {
            if (BATCH_ID.equals(row.get("batchId"))) {
               entry = row;
               break;
            }
         }
         if (entry == null) {
            if (!create) {
               throw new IllegalStateException("batch history entry is missing");
            }
            entry = new LinkedHashMap<>();
            entries.add(entry);
         }
         mutation.accept(entry);
         data.put(HISTORY_DATA_KEY, entries);
         return current.withData(data);
      });
   }

   /** Analysis-only source flow with a lookalike failures artifact. */
   public static void installAnalysisFlowWithLookalikeFailure() {
      Workspace workspace = Workspace.create(projectRoot, "analysis-source");
      new FlowStore(workspace).create(TestFlowMode.ANALYSIS);
      write(workspace, FAILURE_PATH, canonicalFailure());
   }

   public static Map<String, Object> canonicalFailure() {
      return map(
         "schema", "karate-test-flow-failure-analysis/v1",
         "caseId", CASE_ID,
         "runId", RUN_ID,
         "phase", "formal",
         "classification", "product-defect-candidate",
         "rationale", "real provider returned 500 for an approved business expectation",
         "expected", "201 CREATED",
         "actual", "500 INTERNAL_ERROR",
         "failedAssertionId", "CASE-42-A1",
         "approvedCaseDigest", approvedCaseDigest(),
         "sourceDigest", SOURCE_DIGEST,
         "origin", "formal",
         "corroboratingEvidence", List.of("approved-expected-vs-real-actual",
            "target-provider.provenance"),
         "missingEvidence", List.of(),
         "evidenceRefs", List.of(RUN_EVIDENCE_PATH));
   }

   public static Map<String, Object> canonicalRunEvidence() {
      return map(
         "schema", RunEvidence.SCHEMA,
         "runId", RUN_ID,
         "origin", "formal",
         "mode", "formal",
         "terminalStatus", "failed",
         "settled", true,
         "dryRun", false,
         "modelInvoked", false,
         "cleanReset", true,
         "simulated", false,
         "sourceDigest", SOURCE_DIGEST,
         "approvedCaseDigest", approvedCaseDigest(),
         "target", map(
            "environment", "staging",
            "url", "https://api.example.test/orders",
            "provider", "real-http",
            "navigationReached", true,
            "reachedUrl", "https://api.example.test/orders",
            "reachedTitle", "orders"),
         "selectedUnits", List.of(unit()),
         "executedUnits", List.of(unit()),
         "assertions", List.of(map(
            "assertionId", "CASE-42-A1",
            "caseId", CASE_ID,
            "scenarioStableId", "scenario-1",
            "kind", "assertion",
            "status", "failed",
            "executed", true,
            "expected", "201 CREATED",
            "actual", "500 INTERNAL_ERROR",
            "failedStep", "POST /orders",
            "evidenceRef", RUN_EVIDENCE_PATH)),
         "artifacts", List.of(),
         "attributes", Map.of());
   }

   private static Map<String, Object> unit() {
      return map(
         "caseId", CASE_ID,
         "scenarioStableId", "scenario-1",
         "selected", true,
         "executed", true,
         "assertionIds", List.of("CASE-42-A1"),
         "status", "failed");
   }

   public static Map<String, Object> canonicalReceipt(byte[] runEvidenceBytes) {
      return map(
         "schema", ExecutionEvidenceLinker.SCHEMA,
         "caseId", CASE_ID,
         "runId", RUN_ID,
         "runType", "suite",
         "origin", "formal",
         "observed", true,
         "settled", true,
         "terminalStatus", "failed",
         "sourceDigest", SOURCE_DIGEST,
         "approvedCaseDigest", approvedCaseDigest(),
         "evidenceApprovedCaseDigest", approvedCaseDigest(),
         "evidenceSourceDigest", SOURCE_DIGEST,
         "expectedSourceDigest", SOURCE_DIGEST,
         "dryRun", false,
         "modelInvoked", false,
         "simulated", false,
         "target", map(
            "environment", "staging",
            "provider", "real-http",
            "url", "https://api.example.test/orders",
            "navigationReached", true,
            "reachedUrl", "https://api.example.test/orders"),
         "configuration", map(
            "browser", "",
            "protocol", "https",
            "configVersion", "v1",
            "environment", "staging",
            "provider", "real-http",
            "target", "staging",
            "mockPolicy", "no-external-mocks"),
         "evidenceRef", RUN_EVIDENCE_PATH,
         "artifacts", List.of(map(
            "path", RUN_EVIDENCE_PATH,
            "sha256", Sha256.a(runEvidenceBytes),
            "size", (long) runEvidenceBytes.length)),
         "issues", List.of());
   }

   public static void writeFailure(Map<String, Object> failure) {
      write(Workspace.open(projectRoot, MAIN_FLOW_ID), FAILURE_PATH, failure);
   }

   public static void mutateFailure(Consumer<Map<String, Object>> mutation) {
      Map<String, Object> failure = canonicalFailure();
      mutation.accept(failure);
      writeFailure(failure);
   }

   public static void writeRunEvidence(Map<String, Object> evidence) {
      write(Workspace.open(projectRoot, MAIN_FLOW_ID), RUN_EVIDENCE_PATH, evidence);
   }

   public static void mutateRunEvidence(Consumer<Map<String, Object>> mutation) {
      Map<String, Object> evidence = canonicalRunEvidence();
      mutation.accept(evidence);
      writeRunEvidence(evidence);
   }

   /** Mutates run evidence semantics and rewrites the receipt so only the semantics differ. */
   public static void updateRunEvidenceAndReceipt(Consumer<Map<String, Object>> mutation) {
      Workspace workspace = Workspace.open(projectRoot, MAIN_FLOW_ID);
      Map<String, Object> evidence = canonicalRunEvidence();
      mutation.accept(evidence);
      byte[] bytes = write(workspace, RUN_EVIDENCE_PATH, evidence);
      write(workspace, RECEIPT_PATH, canonicalReceipt(bytes));
   }

   /** Rewrites the run evidence without updating the receipt, creating a digest mismatch. */
   public static void tamperRunEvidenceBytes() {
      Workspace workspace = Workspace.open(projectRoot, MAIN_FLOW_ID);
      Path path = workspace.resolve(RUN_EVIDENCE_PATH);
      write(path, (new String(read(path), StandardCharsets.UTF_8) + " ")
         .getBytes(StandardCharsets.UTF_8));
   }

   public static void deleteRunEvidence() {
      delete(Workspace.open(projectRoot, MAIN_FLOW_ID).resolve(RUN_EVIDENCE_PATH));
   }

   public static void deleteReceipt() {
      delete(Workspace.open(projectRoot, MAIN_FLOW_ID).resolve(RECEIPT_PATH));
   }

   /** Restores the canonical run evidence, receipt, failure and batch documents. */
   public static void restoreCanonicalArtifacts() {
      Workspace workspace = Workspace.open(projectRoot, MAIN_FLOW_ID);
      byte[] runEvidence = write(workspace, RUN_EVIDENCE_PATH, canonicalRunEvidence());
      write(workspace, RECEIPT_PATH, canonicalReceipt(runEvidence));
      write(workspace, FAILURE_PATH, canonicalFailure());
      write(workspace, BATCH_PATH, canonicalBatch());
      persistBatchHistory(workspace, BATCH_PATH);
   }

   public static void rewriteReceipt(Consumer<Map<String, Object>> mutation) {
      Workspace workspace = Workspace.open(projectRoot, MAIN_FLOW_ID);
      byte[] runEvidence = read(workspace.resolve(RUN_EVIDENCE_PATH));
      Map<String, Object> receipt = canonicalReceipt(runEvidence);
      mutation.accept(receipt);
      write(workspace, RECEIPT_PATH, receipt);
   }

   public static void symlinkFailureArtifact() {
      Workspace workspace = Workspace.open(projectRoot, MAIN_FLOW_ID);
      Path target = workspace.resolve(FAILURE_PATH);
      Path outside = projectRoot.resolve("outside-failure.json");
      write(outside, canonicalFailure());
      delete(target);
      try {
         Files.createSymbolicLink(target, outside);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   /** Replaces the current case approval with a re-approved, changed case definition. */
   public static void driftCurrentCaseApproval() {
      Workspace workspace = Workspace.open(projectRoot, MAIN_FLOW_ID);
      FlowStore store = new FlowStore(workspace);
      CanonicalCase changed = new CanonicalCase(CASE_ID, "orders", "create order", "logged in",
         "POST /orders", "200 OK", "P1", "not-run", "formal", null,
         Map.of("automation", Map.of("candidate", "yes")));
      installCaseApproval(workspace, store, changed, REQUIREMENT_APPROVAL_ID);
   }

   /** Replaces the current requirements approval so the T record's requirement identity drifts. */
   public static void driftCurrentRequirementsApproval() {
      Workspace workspace = Workspace.open(projectRoot, MAIN_FLOW_ID);
      FlowStore store = new FlowStore(workspace);
      byte[] snapshot = pretty(map(
         "schema", ApprovalDigest.COMPLETED_SCHEMA,
         "kind", ApprovalRecordConstants.KIND_REQUIREMENTS,
         "digest", REQ_DIGEST,
         "flowId", MAIN_FLOW_ID));
      ArtifactRef ref = artifact(workspace, "approvals/requirements-req-2.snapshot.json", snapshot);
      Map<String, Object> record = map(
         "approvalId", "req-2",
         "kind", ApprovalRecordConstants.KIND_REQUIREMENTS,
         "actor", "tester",
         "origin", "cli",
         "approvedAt", "2026-02-02T00:00:00Z",
         "digest", REQ_DIGEST,
         "snapshot", artifactMap(ref));
      write(workspace, "approvals/requirements-req-2.json", record);
      store.update(current -> withData(current, Map.of("requirementsApproval",
         map("approvalId", "req-2", "kind", ApprovalRecordConstants.KIND_REQUIREMENTS,
            "digest", REQ_DIGEST, "snapshot", artifactMap(ref)))));
   }

   public static byte[] mainFlowBytes() {
      return read(Workspace.open(projectRoot, MAIN_FLOW_ID).resolve(FlowStore.FLOW_FILE));
   }

   // ------------------------------------------------------------------
   // Report / review mutation helpers
   // ------------------------------------------------------------------

   public static void changeReportBody(String analysisId) {
      Path report = reportPath(analysisId);
      Map<String, Object> document = parse(report);
      Map<String, Object> envelope = object(document.get("envelope"));
      envelope.put("version", "9.9.9-tampered");
      document.put("envelope", envelope);
      write(report, pretty(document));
   }

   /**
    * Rewrites the report content and updates its committed pointer digest/paths, simulating an
    * authoritative report replacement rather than a tamper with a stale pointer.
    */
   public static void rewriteReportAuthoritatively(String analysisId) {
      Path report = reportPath(analysisId);
      Map<String, Object> document = parse(report);
      Map<String, Object> envelope = object(document.get("envelope"));
      envelope.put("version", "3.0.0-rewritten");
      document.put("envelope", envelope);
      byte[] bytes = pretty(document);
      write(report, bytes);
      String digest = Sha256.a(bytes);
      mutateFlowPointer(analysisId, pointer -> {
         pointer.put("reportDigest", digest);
         pointer.put("jsonPath", "analyses/" + analysisId + "/report.json");
         pointer.put("markdownPath", "analyses/" + analysisId + "/report.md");
      });
   }

   /** Adds a schema-invalid property while keeping report bytes and pointer digest consistent. */
   public static void tamperReportSchemaConsistently(String analysisId) {
      Path report = reportPath(analysisId);
      Map<String, Object> document = parse(report);
      document.put("unexpected", true);
      byte[] bytes = pretty(document);
      write(report, bytes);
      mutateFlowPointer(analysisId, pointer ->
         pointer.put("reportDigest", Sha256.a(bytes)));
   }

   public static void mutateFlowPointer(String analysisId,
                                        Consumer<Map<String, Object>> mutation) {
      Workspace workspace = analysisWorkspace(analysisId);
      new FlowStore(workspace).update(current -> {
         Map<String, Object> data = new LinkedHashMap<>(current.data());
         Object raw = data.get("analysis");
         if (!(raw instanceof Map<?, ?> existing)) {
            throw new IllegalStateException("analysis pointer is missing");
         }
         Map<String, Object> pointer = new LinkedHashMap<>();
         existing.forEach((key, value) -> pointer.put(String.valueOf(key), value));
         mutation.accept(pointer);
         data.put("analysis", pointer);
         return current.withData(data);
      });
   }

   public static void changeMarkdownBody(String analysisId) {
      Path markdown = reportPath(analysisId).getParent().resolve("report.md");
      write(markdown, "可以上线\n".getBytes(StandardCharsets.UTF_8));
   }

   public static void deleteMarkdown(String analysisId) {
      delete(reportPath(analysisId).getParent().resolve("report.md"));
   }

   public static void tamperMarkdownSha(String analysisId) {
      Path report = reportPath(analysisId);
      Map<String, Object> document = parse(report);
      document.put("markdownSha256",
         "0000000000000000000000000000000000000000000000000000000000000000");
      write(report, pretty(document));
   }

   public static void deleteReportJson(String analysisId) {
      delete(reportPath(analysisId));
   }

   public static void removeFlowPointer(String analysisId) {
      Workspace workspace = analysisWorkspace(analysisId);
      FlowStore store = new FlowStore(workspace);
      store.update(current -> {
         Map<String, Object> data = new LinkedHashMap<>(current.data());
         data.remove("analysis");
         return current.withData(data);
      });
   }

   public static Map<String, Object> reportDocument(String analysisId) {
      return parse(reportPath(analysisId));
   }

   public static Path reportPath(String analysisId) {
      return AnalysisReviewService.reportPath(projectRoot, analysisId);
   }

   public static Path reviewPath(String analysisId) {
      return reportPath(analysisId).getParent().resolve("review.json");
   }

   public static void mutateReviewRecord(String analysisId, Consumer<Map<String, Object>> mutation) {
      Path path = reviewPath(analysisId);
      Map<String, Object> record = parse(path);
      mutation.accept(record);
      write(path, pretty(record));
   }

   public static Workspace analysisWorkspace(String analysisId) {
      return AnalysisReviewService.workspaceFor(projectRoot, analysisId);
   }

   public static Path singleReportPath() {
      Path flows = projectRoot.resolve(Workspace.TEST_FLOWS_DIR);
      List<Path> reports = new ArrayList<>();
      try (var stream = Files.list(flows)) {
         for (Path flow : stream.filter(Files::isDirectory).toList()) {
            Path analysesDir = flow.resolve("analyses");
            if (!Files.isDirectory(analysesDir)) {
               continue;
            }
            try (var nested = Files.list(analysesDir)) {
               for (Path analysis : nested.filter(Files::isDirectory).toList()) {
                  Path report = analysis.resolve("report.json");
                  if (Files.isRegularFile(report, LinkOption.NOFOLLOW_LINKS)) {
                     reports.add(report);
                  }
               }
            }
         }
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
      if (reports.size() != 1) {
         throw new IllegalStateException("expected exactly one analysis report, found " + reports);
      }
      return reports.get(0);
   }

   // ------------------------------------------------------------------
   // Shared helpers
   // ------------------------------------------------------------------

   public static EvidenceRef ref(String ref, String origin, String sha256, String runId,
                                 String analysisId, List<String> parents) {
      return new EvidenceRef(ref, origin, sha256, runId, analysisId, parents);
   }

   public static AnalysisEnvelope.LibraryMatch library(String libraryId, String libraryVersion,
                                                       String matchedEvidenceRef) {
      return new AnalysisEnvelope.LibraryMatch(libraryId, libraryVersion, matchedEvidenceRef);
   }

   public static Map<String, Object> evidence(String ref, String origin, String sha256,
                                              String runId, String analysisId,
                                              List<String> parents) {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("ref", ref);
      value.put("origin", origin);
      if (sha256 != null) {
         value.put("sha256", sha256);
      }
      if (runId != null) {
         value.put("runId", runId);
      }
      if (analysisId != null) {
         value.put("analysisId", analysisId);
      }
      if (parents != null && !parents.isEmpty()) {
         value.put("parentEvidenceRefs", parents);
      }
      return value;
   }

   public static Map<String, Object> libraryMatch(String libraryId, String libraryVersion,
                                                  String matchedEvidenceRef) {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("libraryId", libraryId);
      value.put("libraryVersion", libraryVersion);
      value.put("matchedEvidenceRef", matchedEvidenceRef);
      return value;
   }

   public static Map<String, Object> map(Object... keyValues) {
      if (keyValues.length % 2 != 0) {
         throw new IllegalArgumentException("key/value pairs required");
      }
      Map<String, Object> map = new LinkedHashMap<>();
      for (int i = 0; i < keyValues.length; i += 2) {
         map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
      }
      return map;
   }

   private static void installApprovals(Workspace workspace, FlowStore store,
                                        CanonicalCase testCase) {
      byte[] requirementSnapshot = pretty(map(
         "schema", ApprovalDigest.COMPLETED_SCHEMA,
         "kind", ApprovalRecordConstants.KIND_REQUIREMENTS,
         "digest", REQ_DIGEST,
         "flowId", MAIN_FLOW_ID));      ArtifactRef requirementRef = artifact(workspace,
         "approvals/requirements-" + REQUIREMENT_APPROVAL_ID + ".snapshot.json",
         requirementSnapshot);
      Map<String, Object> requirementRecord = map(
         "approvalId", REQUIREMENT_APPROVAL_ID,
         "kind", ApprovalRecordConstants.KIND_REQUIREMENTS,
         "actor", "tester",
         "origin", "cli",
         "approvedAt", "2026-01-01T00:00:00Z",
         "digest", REQ_DIGEST,
         "snapshot", artifactMap(requirementRef));
      write(workspace, "approvals/requirements-" + REQUIREMENT_APPROVAL_ID + ".json",
         requirementRecord);
      store.update(current -> withData(current, Map.of("requirementsApproval",
         map("approvalId", REQUIREMENT_APPROVAL_ID,
            "kind", ApprovalRecordConstants.KIND_REQUIREMENTS,
            "digest", REQ_DIGEST, "snapshot", artifactMap(requirementRef)))));
      installCaseApproval(workspace, store, testCase, REQUIREMENT_APPROVAL_ID);
   }

   private static void installCaseApproval(Workspace workspace, FlowStore store,
                                           CanonicalCase testCase,
                                           String requirementsApprovalId) {
      installCaseApproval(workspace, store, testCase, requirementsApprovalId, CASE_DIGEST);
   }

   private static void installCaseApproval(Workspace workspace, FlowStore store,
                                           CanonicalCase testCase,
                                           String requirementsApprovalId, String digest) {
      byte[] caseSnapshot = pretty(map(
         "schema", ApprovalDigest.COMPLETED_SCHEMA,
         "kind", ApprovalRecordConstants.KIND_CASES,
         "flowId", MAIN_FLOW_ID,
         "digest", digest,
         "formalCases", List.of(ApprovalService.caseDefinition(testCase)),
         "selectedCaseIds", List.of(CASE_ID),
         "requirementsApprovalId", requirementsApprovalId));
      ArtifactRef caseRef = artifact(workspace,
         "approvals/cases-" + CASE_APPROVAL_ID + ".snapshot.json", caseSnapshot);
      Map<String, Object> caseRecord = map(
         "approvalId", CASE_APPROVAL_ID,
         "kind", ApprovalRecordConstants.KIND_CASES,
         "actor", "tester",
         "origin", "cli",
         "approvedAt", "2026-01-01T01:00:00Z",
         "digest", digest,
         "snapshot", artifactMap(caseRef),
         "selectedCaseIds", List.of(CASE_ID),
         "requirementsApprovalId", requirementsApprovalId);
      write(workspace, "approvals/cases-" + CASE_APPROVAL_ID + ".json", caseRecord);
      store.update(current -> withData(current, Map.of("casesApproval",
         map("approvalId", CASE_APPROVAL_ID, "kind", ApprovalRecordConstants.KIND_CASES,
            "digest", digest, "snapshot", artifactMap(caseRef),
            "selectedCaseIds", List.of(CASE_ID)))));
   }

   private static Map<String, Object> commonInputs(List<Map<String, Object>> evidence,
                                                    List<Map<String, Object>> libraryMatches) {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("environment", "staging");
      inputs.put("version", "2.1.0");
      inputs.put("verificationStatus", "insufficient_evidence");
      inputs.put("evidenceRefs", evidence);
      inputs.put("libraryMatches", libraryMatches);
      inputs.put("raw_log", "2026-11-11T10:00:00Z ERROR upstream timeout trace=TRACE-1");
      return inputs;
   }

   private static TestFlowSnapshot withData(TestFlowSnapshot snapshot,
                                            Map<String, Object> values) {
      Map<String, Object> data = new LinkedHashMap<>(snapshot.data());
      data.putAll(values);
      return snapshot.withData(data);
   }

   private static ArtifactRef artifact(Workspace workspace, String relative, byte[] bytes) {
      return workspace.replaceAtomic(relative, bytes);
   }

   private static Map<String, Object> artifactMap(ArtifactRef ref) {
      return map("path", ref.path(), "sha256", ref.sha256(), "size", ref.size());
   }

   private static byte[] write(Workspace workspace, String relative, Map<String, Object> value) {
      return write(workspace.resolve(relative), value);
   }

   private static byte[] write(Path path, Map<String, Object> value) {
      byte[] bytes = pretty(value);
      write(path, bytes);
      return bytes;
   }

   private static byte[] pretty(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private static void write(Path path, byte[] bytes) {
      try {
         Files.createDirectories(path.getParent());
         Files.write(path, bytes);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static byte[] read(Path path) {
      try {
         return Files.readAllBytes(path);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static void delete(Path path) {
      try {
         Files.deleteIfExists(path);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static Map<String, Object> parse(Path path) {
      Object parsed = Json.parseStrict(new String(read(path), StandardCharsets.UTF_8));
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException(path + " is not a JSON object");
      }
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, value) -> values.put(String.valueOf(key), value));
      return values;
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> object(Object value) {
      return new LinkedHashMap<>((Map<String, Object>) value);
   }

   /** Avoids importing ApprovalRecord only for two string constants. */
   private static final class ApprovalRecordConstants {
      static final String KIND_REQUIREMENTS = "requirements";
      static final String KIND_CASES = "cases";
   }
}
