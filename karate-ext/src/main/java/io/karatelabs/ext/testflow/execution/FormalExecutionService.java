package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider;
import io.karatelabs.ext.testflow.core.ApprovalDigest;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/**
 * Digest-keyed formal execution over the Task 4 eligibility contract.
 *
 * <p>Nothing supplied by the caller authorizes a run. Inside the trusted Workspace/flow lock the
 * service re-reads the persisted current T approval, its selected case ids and execution policy,
 * the current canonical approved cases and the exact saved source, then recomputes complete
 * {@link StaticEligibility} through {@link StaticEligibilityService}. Only formal-eligible units
 * are executed. Product-red units reserve their exact four-component
 * {@link FormalEligibilityKey} in the durable {@link ConfirmationLedger}; any settled terminal
 * confirmation consumes it and only an unsettled infrastructure interruption releases it. Every
 * formal run is linked under a separate {@code execution/formal/} history; authoring and dry-run
 * evidence is never merged into it. No business execution result or Bug is written here.</p>
 *
 * <p>Observed target/provider/navigation proof can only come from the channel-owned
 * {@link RunGateway} evidence at this boundary. A gateway that cannot observe a protocol fails
 * closed (the link is recorded with {@code observed=false}); formal REST/Web channel-owned
 * observation wiring is not fabricated here.</p>
 */
public final class FormalExecutionService {

   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final String BATCH_DIRECTORY = "execution/formal/batches";

   private final RunGateway gateway;
   private final Path productionRoot;
   private final ProductionFormalRunner productionRunner;
   private final ExecutionEvidenceLinker linker;

   /**
    * Test/non-production seam. The only public execution entry is {@link #at(Path)}; a
    * caller-constructed gateway is not production authorization.
    */
   FormalExecutionService(RunGateway gateway) {
      this(Objects.requireNonNull(gateway, "gateway"), null, null, new ExecutionEvidenceLinker());
   }

   FormalExecutionService(RunGateway gateway, ExecutionEvidenceLinker linker) {
      this(Objects.requireNonNull(gateway, "gateway"), null, null,
         Objects.requireNonNull(linker, "linker"));
   }

   private FormalExecutionService(Path projectRoot, WebDriverSessionProvider webProvider,
                                  ExecutionEvidenceLinker linker) {
      this(null, Objects.requireNonNull(projectRoot, "projectRoot"),
         Objects.requireNonNull(webProvider, "webProvider"), linker);
   }

   private FormalExecutionService(RunGateway gateway, Path productionRoot,
                                  WebDriverSessionProvider webProvider,
                                  ExecutionEvidenceLinker linker) {
      if (gateway == null && productionRoot == null) {
         throw new IllegalArgumentException(
            "a run gateway or a production project root is required");
      }
      this.gateway = gateway;
      this.productionRoot = productionRoot == null ? null
         : productionRoot.toAbsolutePath().normalize();
      this.productionRunner = this.productionRoot == null ? null
         : new ProductionFormalRunner(this.productionRoot, webProvider);
      this.linker = Objects.requireNonNull(linker, "linker");
   }

   /**
    * Production entry point. Dry-run accounting uses the existing local runner; formal REST runs
    * use the channel-owned recorded-HTTP observation adapter and formal Web runs use the Web
    * channel's clean-reset replay with the production Robot driver provider.
    */
   public static FormalExecutionService at(Path projectRoot) {
      return new FormalExecutionService(projectRoot, WebDriverSessionProvider.robot(),
         new ExecutionEvidenceLinker());
   }

   /** Explicit trusted-Java driver dependency; never a stage or caller-authored evidence input. */
   public static FormalExecutionService at(Path projectRoot, WebDriverSessionProvider webProvider) {
      return new FormalExecutionService(projectRoot, webProvider, new ExecutionEvidenceLinker());
   }

   public FormalRunBatch execute(ExecutionRequest request) {
      Objects.requireNonNull(request, "request");
      Workspace workspace = request.workspace();
      try {
         return new FlowStore(workspace).withLock(() -> executeLocked(workspace, request));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("formal execution failed", e);
      }
   }

   /** Durable execution-owner operation. A started operation without a settled owned batch is
    * deliberately not replayable; StageJournal recovery alone cannot grant execution. */
   public FormalRunBatch executeOnce(ExecutionRequest request, String operationId) {
      if (operationId == null || !operationId.matches("[A-Za-z0-9._-]{1,160}")) throw new IllegalArgumentException("invalid formal operation id");
      try {
         return new FlowStore(request.workspace()).withLock(() -> {
            var store = new FlowStore(request.workspace());
            var operations = map(store.load().data().get("formalOperations"));
            String binding = requestBinding(request);
            if (operations.containsKey(operationId)) return reconcile(request, operationId);
            Map<String, Object> operation = new LinkedHashMap<>();
            operation.put("binding", binding);
            operation.put("batchId", "formal-batch-" + UUID.randomUUID());
            operation.put("status", "started");
            operations.put(operationId, operation);
            store.update(flow -> { var data = new LinkedHashMap<>(flow.data()); data.put("formalOperations", operations); return flow.withData(data); });
            executeLocked(request.workspace(), request, string(operation.get("batchId")), operationId);
            return reconcile(request, operationId);
         });
      } catch (RuntimeException failure) { throw failure; }
      catch (Exception failure) { throw new IllegalStateException("formal operation failed", failure); }
   }

   /** Adopts the existing regression settled by BoundedRepairService.complete; never executes a
    * second suite. Exact current approval, configuration, source inventory and original receipts
    * must all match before this operation can become the coordinator's current formal batch. */
   public FormalRunBatch bindCompletedRegression(ExecutionRequest request, String operationId, String batchId) {
      if (operationId == null || !operationId.matches("[A-Za-z0-9._-]{1,160}")) throw new IllegalArgumentException("invalid formal operation id");
      try {
         return new FlowStore(request.workspace()).withLock(() -> {
            String binding = requestBinding(request);
            var batch = loadOwnedBatch(request.workspace(), batchId);
            var document = map(Json.parseStrict(new String(io.karatelabs.ext.testflow.automation.ApprovedAuthoring.read(request.workspace(),
               BATCH_DIRECTORY + "/" + batchId + ".json"), StandardCharsets.UTF_8)));
            if (!configurationDigest(request).equals(document.get("configurationDigest"))) throw new SecurityException("regression configuration changed");
            for (var run : batch.runs()) {
               var manifest = request.manifests().stream().filter(value -> value.caseId().equals(run.caseId()) && value.scriptRef().equals(run.scriptRef())).findFirst().orElseThrow();
               if (!manifest.sourceDigest().equals(run.evidence().sourceDigest()) || !manifest.approvedCaseDigest().equals(run.evidence().approvedCaseDigest()))
                  throw new SecurityException("regression saved-source binding changed");
            }
            var store = new FlowStore(request.workspace());
            var operations = map(store.load().data().get("formalOperations"));
            if (operations.containsKey(operationId)) return reconcile(request, operationId);
            operations.put(operationId, Map.of("binding", binding, "batchId", batchId, "status", "completed"));
            store.update(flow -> { var data = new LinkedHashMap<>(flow.data()); data.put("formalOperations", operations); return flow.withData(data); });
            return reconcile(request, operationId);
         });
      } catch (RuntimeException failure) { throw failure; }
      catch (Exception failure) { throw new IllegalStateException("regression reconciliation failed", failure); }
   }

   /** Read-only reconciliation. Never starts a new run, even when all green units lack a ledger key. */
   public FormalRunBatch reconcile(ExecutionRequest request, String operationId) {
      var operation = map(map(new FlowStore(request.workspace()).load().data().get("formalOperations")).get(operationId));
      if (!"completed".equals(operation.get("status")) || !requestBinding(request).equals(operation.get("binding")))
         throw new SecurityException("formal operation has no compatible owned completion; replay refused");
      return loadOwnedBatch(request.workspace(), string(operation.get("batchId")));
   }

   /** Diagnostic-only read: exact settled owner/receipts, never eligibility or replay authority. */
   public FormalRunBatch reconcileForDiagnosis(ExecutionRequest request, String operationId) {
      var operation = map(map(new FlowStore(request.workspace()).load().data().get("formalOperations")).get(operationId));
      if (!"completed".equals(operation.get("status")) || !requestBinding(request).equals(operation.get("binding")))
         throw new SecurityException("diagnostic operation has no compatible owned completion");
      return loadOwnedBatch(request.workspace(), string(operation.get("batchId")), true);
   }

   private String requestBinding(ExecutionRequest request) {
      var workspace = request.workspace();
      var approvals = new ApprovalService(workspace.projectRoot());
      var approval = approvals.casesApproval(workspace.flowId());
      if (approval == null || !approvals.isCurrentCases(approval)) throw new SecurityException("formal operation requires current R/T");
      Map<String, Object> binding = new LinkedHashMap<>();
      binding.put("approvalId", approval.approvalId());
      binding.put("snapshot", approval.snapshot());
      binding.put("manifests", request.manifests());
      binding.put("configVersion", request.configVersion());
      binding.put("propsDigest", io.karatelabs.ext.common.Sha256.a(MAPPER.writeValueAsBytes(request.props())));
      for (var manifest : request.manifests()) if (!manifest.scriptRef().isBlank() && !exactSource(workspace, manifest))
         throw new SecurityException("formal operation saved source changed");
      return io.karatelabs.ext.common.Sha256.a(MAPPER.writeValueAsBytes(binding));
   }

   /** Read-only original history, not current-source execution or replay authorization. */
   public static FormalRunBatch readOwnedHistory(Workspace workspace, String batchId) {
      var approvals = new ApprovalService(workspace.projectRoot());
      var approval = approvals.casesApproval(workspace.flowId());
      if (approval == null || !approvals.isCurrentCasesReadOnly(approval))
         throw new SecurityException("historical presentation requires current R/T");
      return loadOwnedBatch(workspace, batchId);
   }

   public static FormalRunBatch readDiagnosticHistory(Workspace workspace, String batchId) {
      var approvals = new ApprovalService(workspace.projectRoot());
      var approval = approvals.casesApproval(workspace.flowId());
      if (approval == null || !approvals.isCurrentCasesReadOnly(approval)) throw new SecurityException("diagnostic history requires current R/T");
      return loadOwnedBatch(workspace, batchId, true);
   }

   private static FormalRunBatch loadOwnedBatch(Workspace workspace, String batchId) {
      return loadOwnedBatch(workspace, batchId, false);
   }

   private static FormalRunBatch loadOwnedBatch(Workspace workspace, String batchId, boolean diagnosticOnly) {
      Object historyValue = new FlowStore(workspace).load().data().get(FormalRunBatch.HISTORY_DATA_KEY);
      if (!(historyValue instanceof List<?> entries)) throw new SecurityException("formal batch ownership missing");
      var history = entries.stream().map(value -> FormalRunBatch.BatchHistory.fromMap(map(value)))
         .filter(value -> value.flowId().equals(workspace.flowId()) && value.batchId().equals(batchId)).findFirst().orElseThrow(() -> new SecurityException("formal batch ownership missing"));
      byte[] bytes = io.karatelabs.ext.testflow.automation.ApprovedAuthoring.read(workspace, history.batchPath());
      if (bytes.length != history.batchSize() || !io.karatelabs.ext.common.Sha256.a(bytes).equals(history.batchSha256()))
         throw new SecurityException("formal batch receipt changed");
      var document = map(Json.parseStrict(new String(bytes, StandardCharsets.UTF_8)));
      if (!FormalRunBatch.SCHEMA.equals(document.get("schema")) || !batchId.equals(document.get("batchId"))
         || !new ApprovalService(workspace.projectRoot()).casesApproval(workspace.flowId()).approvalId().equals(document.get("approvalId")))
         throw new SecurityException("formal batch identity changed");
      List<FormalRunBatch.FormalRun> runs = new ArrayList<>();
      for (Object item : (List<?>) document.get("runs")) {
         var value = map(item);
         var record = MAPPER.convertValue(value.get("record"), RunRecord.class);
         var evidence = MAPPER.convertValue(value.get("evidence"), RunEvidence.class);
         var receipt = MAPPER.convertValue(value.get("linkReceipt"), ArtifactRef.class);
         verifyReceipt(workspace, receipt);
         for (var artifact : record.artifacts()) verifyReceipt(workspace, artifact);
         var mirror = MAPPER.readValue(io.karatelabs.ext.testflow.automation.ApprovedAuthoring.read(workspace,
            "runs/" + record.runId() + "/testflow-run-evidence.json"), RunEvidence.class);
         if (!evidence.equals(mirror) || !evidence.runId().equals(record.runId()) || !evidence.settled() || !record.settled())
            throw new SecurityException("formal original run receipt unavailable");
         if (!RunEvidence.ORIGIN_FORMAL.equals(evidence.origin())) {
            if (!diagnosticOnly || !Boolean.TRUE.equals(value.get("incomplete")) || Boolean.TRUE.equals(value.get("observed")))
               throw new SecurityException("formal original run observation unavailable");
            var manifestDocument = map(Json.parseStrict(new String(io.karatelabs.ext.testflow.automation.ApprovedAuthoring.read(workspace, ApprovedEvidenceIndex.MANIFEST_FILE), StandardCharsets.UTF_8)));
            var manifest = ((List<?>) manifestDocument.get("manifests")).stream().map(m -> MAPPER.convertValue(m, AutomationManifest.class))
               .filter(m -> m.caseId().equals(value.get("caseId")) && m.scriptRef().equals(value.get("scriptRef"))).findFirst().orElseThrow();
            NativeTransportProof.verifyOriginal(workspace, manifest, record, evidence, "formal");
         }
         runs.add(new FormalRunBatch.FormalRun(string(value.get("caseId")), string(value.get("scriptRef")), string(value.get("eligibility")),
            record, evidence, string(value.get("evidenceRef")), Boolean.TRUE.equals(value.get("observed")), Boolean.TRUE.equals(value.get("confirmationKeyed")),
            string(value.get("confirmationState")), strings(value.get("issues")), Boolean.TRUE.equals(value.get("incomplete"))));
      }
      if (!history.runs().equals(runs.stream().map(run -> new FormalRunBatch.RunRef(run.runId(), run.caseId())).toList()))
         throw new SecurityException("formal batch run ownership changed");
      return new FormalRunBatch(FormalRunBatch.SCHEMA, batchId, FormalRunBatch.RUN_TYPE, runs,
         ((Number) document.get("approvedCases")).intValue(), ((Number) document.get("executed")).intValue(),
         ((Number) document.get("blocked")).intValue(), ((Number) document.get("unimplemented")).intValue(),
         ((Number) document.get("scenarioCount")).intValue(), ((Number) document.get("stepCount")).intValue(),
         ((Number) document.get("uniqueCaseCount")).intValue(), strings(document.get("issues")), Boolean.TRUE.equals(document.get("incomplete")));
   }

   private static void verifyReceipt(Workspace workspace, ArtifactRef ref) {
      if (ref == null) throw new SecurityException("formal artifact receipt missing");
      byte[] bytes = io.karatelabs.ext.testflow.automation.ApprovedAuthoring.read(workspace, ref.path());
      if (bytes.length != ref.size() || !io.karatelabs.ext.common.Sha256.a(bytes).equals(ref.sha256())) throw new SecurityException("formal artifact receipt changed");
   }

   private FormalRunBatch.FormalRun retainedConfirmation(Workspace workspace, AutomationManifest manifest,
                                                          ConfirmationLedger ledger, ExecutionRequest request) {
      String runId = ledger.consumedTerminalRunId(FormalEligibilityKey.of(manifest));
      if (runId.isBlank()) return null;
      Object value = new FlowStore(workspace).load().data().get(FormalRunBatch.HISTORY_DATA_KEY);
      if (!(value instanceof List<?> entries)) return null;
      for (Object item : entries) {
         try {
            var history = FormalRunBatch.BatchHistory.fromMap(map(item));
            if (history.runs().stream().noneMatch(run -> run.runId().equals(runId) && run.caseId().equals(manifest.caseId()))) continue;
            var batch = loadOwnedBatch(workspace, history.batchId());
            var document = map(Json.parseStrict(new String(io.karatelabs.ext.testflow.automation.ApprovedAuthoring.read(workspace, history.batchPath()), StandardCharsets.UTF_8)));
            if (!configurationDigest(request).equals(document.get("configurationDigest"))) continue;
            for (var run : batch.runs()) {
               if (run.runId().equals(runId) && run.caseId().equals(manifest.caseId()) && run.scriptRef().equals(manifest.scriptRef())
                  && run.observed() && !run.incomplete() && run.confirmationKeyed() && "consumed".equals(run.confirmationState())
                  && run.evidence().sourceDigest().equals(manifest.sourceDigest())
                  && run.evidence().approvedCaseDigest().equals(manifest.approvedCaseDigest())
                  && new java.util.LinkedHashSet<>(run.evidence().selectedUnits().stream().flatMap(unit -> unit.assertionIds().stream()).toList()).equals(new java.util.LinkedHashSet<>(manifest.assertionIds()))) return run;
            }
         } catch (RuntimeException invalid) { /* unavailable original evidence never permits replay */ }
      }
      return null;
   }

   private static String configurationDigest(ExecutionRequest request) {
      return io.karatelabs.ext.common.Sha256.a(MAPPER.writeValueAsBytes(Map.of("configVersion", request.configVersion(), "props", request.props())));
   }

   private FormalRunBatch executeLocked(Workspace workspace, ExecutionRequest request) {
      return executeLocked(workspace, request, "formal-batch-" + UUID.randomUUID(), null);
   }

   private FormalRunBatch executeLocked(Workspace workspace, ExecutionRequest request, String batchId, String operationId) {
      ApprovalRecord approval;
      ApprovalService approvals;
      try {
         approvals = new ApprovalService(workspace.projectRoot());
         approval = approvals.casesApproval(workspace.flowId());
      } catch (RuntimeException e) {
         return blocked(batchId, 0, 0, 0, List.of("approval.unavailable:" + message(e)));
      }
      if (approval == null) {
         return blocked(batchId, 0, 0, 0, List.of("approval.required"));
      }
      try {
         if (!approvals.isCurrentCases(approval)) {
            return blocked(batchId, 0, 0, 0, List.of("approval.stale"));
         }
      } catch (RuntimeException e) {
         return blocked(batchId, 0, 0, 0, List.of("approval.stale:" + message(e)));
      }

      Map<String, Object> snapshot;
      try {
         snapshot = readApprovalSnapshot(workspace, approval);
      } catch (RuntimeException e) {
         return blocked(batchId, 0, 0, 0, List.of("approval.snapshot.invalid:"
            + message(e)));
      }
      List<String> selected = strings(snapshot.get("selectedCaseIds"));
      if (selected.isEmpty()) {
         return blocked(batchId, 0, 0, 0, List.of("approval.selection.missing"));
      }
      CaseApprovalRequest.ExecutionPolicy policy;
      try {
         policy = policyFromMap(map(snapshot.get("executionPolicy")));
      } catch (RuntimeException e) {
         return blocked(batchId, selected.size(), 0, 0,
            List.of("approval.policy.invalid:" + message(e)));
      }
      RunGateway dryGateway = gateway != null ? gateway : new KarateRunGateway(productionRoot);

      Map<String, CanonicalCase> canonical;
      try {
         canonical = byId(readCanonicalCases(workspace));
      } catch (RuntimeException e) {
         return blocked(batchId, 0, 0, 0, List.of("canonical.invalid:" + message(e)));
      }
      List<CanonicalCase> approved = new ArrayList<>();
      List<String> issues = new ArrayList<>();
      for (String caseId : selected) {
         CanonicalCase testCase = canonical.get(caseId);
         if (testCase == null || !testCase.formal()) {
            return blocked(batchId, selected.size(), 0, 0,
               List.of("approval.case.unavailable:" + caseId));
         }
         approved.add(testCase);
      }

      List<AutomationManifest> selectedManifests = new ArrayList<>();
      Set<String> selectedIds = new LinkedHashSet<>(selected);
      for (AutomationManifest manifest : request.manifests()) {
         if (selectedIds.contains(manifest.caseId())) {
            selectedManifests.add(manifest);
         } else {
            issues.add("manifest.unselected:" + manifest.caseId());
         }
      }

      StaticEligibility eligibility;
      try {
         eligibility = new StaticEligibilityService(dryGateway, workspace)
            .account(approved, selectedManifests);
      } catch (RuntimeException e) {
         return blocked(batchId, approved.size(), 0, 0,
            List.of("static.failed:" + message(e)));
      }
      for (StaticEligibility.CaseEligibility item : eligibility.cases()) {
         if (item.formalEligible()) {
            continue;
         }
         for (String issue : item.issues()) {
            issues.add("static." + item.caseId() + ":" + issue);
         }
      }

      List<FormalRunBatch.FormalRun> runs = new ArrayList<>();
      ConfirmationLedger ledger = new ConfirmationLedger(workspace);
      Set<String> scenarioIds = new TreeSet<>();
      int stepCount = 0;
      int runtimeBlocked = 0;

      for (CanonicalCase testCase : approved) {
         StaticEligibility.CaseEligibility caseEligibility =
            eligibility.caseResult(testCase.caseId());
         if (caseEligibility == null || !caseEligibility.formalEligible()) {
            continue;
         }
         for (StaticEligibility.UnitEligibility unit : caseEligibility.units()) {
            if (!unit.formalEligible()) {
               continue;
            }
            AutomationManifest manifest = manifestFor(selectedManifests, testCase.caseId(),
               unit.scriptRef());
            if (manifest == null) {
               runtimeBlocked++;
               issues.add("manifest.missing:" + testCase.caseId() + ":" + unit.scriptRef());
               continue;
            }
            if (!exactSource(workspace, manifest)) {
               runtimeBlocked++;
               issues.add("source.changed:" + manifest.scriptRef());
               continue;
            }

            boolean productRed = StaticEligibility.FORMAL_ELIGIBLE_PRODUCT_RED
               .equals(unit.eligibility());
            ConfirmationToken token = null;
            if (productRed) {
               try {
                  token = ledger.tryConsume(FormalEligibilityKey.of(manifest),
                     lastAuthoringRunId(manifest));
               } catch (ConfirmationConsumedException e) {
                  FormalRunBatch.FormalRun retained = retainedConfirmation(workspace, manifest, ledger, request);
                  if (retained != null) {
                     runs.add(retained);
                     scenarioIds.addAll(retained.evidence().selectedScenarioStableIds());
                     stepCount += executedAssertionCount(retained.evidence());
                  } else {
                     runtimeBlocked++;
                     issues.add("confirmation.consumed-without-compatible-receipt:" + manifest.caseId());
                  }
                  continue;
               }
            }

            RunRecord record;
            RunEvidence evidence = null;
            ProductionFormalRunner.Pending pending = null;
            try {
               if (productionRoot == null) {
                  record = gateway.suite(suiteRequest(workspace, manifest, policy, request));
               } else {
                  pending = productionRunner.start(workspace, testCase, manifest, policy,
                     request.configVersion(), request.props());
                  record = pending.record();
                  evidence = pending.evidence();
               }
            } catch (RuntimeException e) {
               if (token != null) {
                  ledger.release(token);
               }
               runtimeBlocked++;
               issues.add("run.failed:" + manifest.caseId() + ":" + message(e));
               continue;
            }
            if (record.dryRun() || !SuiteRequest.ORIGIN_FORMAL.equals(record.origin())) {
               if (token != null) {
                  ledger.release(token);
               }
               runtimeBlocked++;
               issues.add("run.not-formal:" + record.runId());
               continue;
            }
            if (token != null) {
               try {
                  ledger.settle(token, record);
               } catch (IllegalArgumentException e) {
                  ledger.release(token);
                  runtimeBlocked++;
                  issues.add("run.not-formal:" + record.runId());
                  continue;
               }
            }

            List<String> runIssues = new ArrayList<>();
            if (pending != null) {
               runIssues.addAll(pending.issues());
               ProductionFormalRunner.Completed completed;
               try {
                  completed = pending.complete();
               } catch (RuntimeException e) {
                  completed = new ProductionFormalRunner.Completed(RunEvidence.empty(),
                     List.of("evidence.persistence:" + message(e)));
               }
               runIssues.addAll(completed.issues());
               if (evidence == null) {
                  evidence = completed.evidence();
               }
            }
            issues.addAll(runIssues);
            if (evidence == null) {
               try {
                  evidence = gateway.readEvidence(record.runId());
               } catch (RuntimeException e) {
                  evidence = RunEvidence.empty();
                  issues.add("evidence.unreadable:" + record.runId());
                  runIssues.add("evidence.unreadable:" + record.runId());
               }
            }
            // Settlement is already durable. A link-document write failure is disclosed as an
            // issue and must never abort the batch or erase/release the terminal record.
            ExecutionEvidenceLinker.Linked link;
            try {
               link = linker.link(workspace, testCase.caseId(), record, evidence,
                  manifest.approvedCaseDigest(), manifest.sourceDigest());
            } catch (RuntimeException e) {
               String issue = "evidence.link:" + message(e);
               issues.add(issue);
               link = new ExecutionEvidenceLinker.Linked(false, "", record, evidence,
                  List.of(issue));
            }
            List<String> linkedIssues = new ArrayList<>(link.issues());
            linkedIssues.addAll(runIssues);
            boolean runIncomplete = !linkedIssues.isEmpty() || !link.observed()
               || !evidence.realRun();
            runs.add(new FormalRunBatch.FormalRun(testCase.caseId(), unit.scriptRef(),
               unit.eligibility(), record, evidence, link.evidenceRef(), link.observed(),
               token != null, confirmationState(token, record), linkedIssues, runIncomplete));

            if (evidence.realRun() && RunEvidence.ORIGIN_FORMAL.equals(evidence.origin())) {
               scenarioIds.addAll(evidence.selectedScenarioStableIds());
               stepCount += executedAssertionCount(evidence);
            }
         }
      }

      boolean batchIncomplete = !issues.isEmpty()
         || eligibility.blocked() + runtimeBlocked > 0
         || eligibility.unimplemented() > 0
         || runs.stream().anyMatch(FormalRunBatch.FormalRun::incomplete);
      FormalRunBatch batch = new FormalRunBatch(FormalRunBatch.SCHEMA, batchId,
         FormalRunBatch.RUN_TYPE, runs, eligibility.approvedCases(), runs.size(),
         eligibility.blocked() + runtimeBlocked, eligibility.unimplemented(),
         scenarioIds.size(), stepCount, eligibility.approvedCases(), issues, batchIncomplete);
      persistBatch(workspace, batch, operationId, approval.approvalId(), configurationDigest(request));
      return batch;
   }

   private FormalRunBatch blocked(String batchId, int approvedCases, int blocked,
                                  int unimplemented, List<String> issues) {
      return new FormalRunBatch(FormalRunBatch.SCHEMA, batchId, FormalRunBatch.RUN_TYPE,
         List.of(), approvedCases, 0, blocked, unimplemented, 0, 0, approvedCases, issues);
   }

   private SuiteRequest suiteRequest(Workspace workspace, AutomationManifest manifest,
                                     CaseApprovalRequest.ExecutionPolicy policy,
                                     ExecutionRequest request) {
      String environment = policy.targetEnvironment();
      return SuiteRequest.builder()
         .paths(workspace.resolve(manifest.scriptRef()).toString())
         .origin(SuiteRequest.ORIGIN_FORMAL)
         .mode(SuiteRequest.MODE_FORMAL)
         .formal(true)
         .caseId(manifest.caseId())
         .approvedCaseDigest(manifest.approvedCaseDigest())
         .sourceDigest(manifest.sourceDigest())
         .env(environment)
         .props(request.props())
         .configVersion(request.configVersion())
         .mockPolicy(policy.mockPolicy())
         .browser(first(policy.browsers()))
         .protocol(first(policy.protocols()))
         .target(environment)
         .environment(environment)
         .build();
   }

   private static boolean exactSource(Workspace workspace, AutomationManifest manifest) {
      if (manifest.sourceDigest().isBlank() || manifest.scriptRef().isBlank()) {
         return false;
      }
      try {
         Path source = workspace.resolve(manifest.scriptRef());
         if (!Files.isRegularFile(source)) {
            return false;
         }
         return Sha256.a(Files.readAllBytes(source)).equals(manifest.sourceDigest());
      } catch (IOException | RuntimeException e) {
         return false;
      }
   }

   private static Map<String, Object> readApprovalSnapshot(Workspace workspace,
                                                           ApprovalRecord approval) {
      Path path;
      try {
         path = workspace.resolve(approval.snapshot().path());
      } catch (RuntimeException e) {
         throw new SecurityException("the approval snapshot escapes the flow workspace", e);
      }
      byte[] bytes;
      try {
         bytes = Files.readAllBytes(path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the approval snapshot", e);
      }
      if (!approval.snapshot().sha256().equals(Sha256.a(bytes))
         || approval.snapshot().size() != bytes.length) {
         throw new SecurityException("the approval snapshot bytes changed");
      }
      Map<String, Object> snapshot;
      try {
         Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalStateException("the approval snapshot is not a JSON object");
         }
         snapshot = new LinkedHashMap<>();
         map.forEach((key, value) -> snapshot.put(String.valueOf(key), value));
      } catch (RuntimeException e) {
         throw new IllegalStateException("cannot parse the approval snapshot", e);
      }
      if (!ApprovalDigest.COMPLETED_SCHEMA.equals(snapshot.get("schema"))
         || !ApprovalRecord.KIND_CASES.equals(snapshot.get("kind"))
         || !approval.digest().equals(snapshot.get("digest"))
         || !workspace.flowId().equals(snapshot.get("flowId"))) {
         throw new SecurityException("the approval snapshot does not match the current T approval");
      }
      return snapshot;
   }

   private static CaseApprovalRequest.ExecutionPolicy policyFromMap(Map<String, Object> map) {
      return new CaseApprovalRequest.ExecutionPolicy(string(map.get("targetEnvironment")),
         strings(map.get("allowedHosts")), strings(map.get("protocols")),
         strings(map.get("browsers")), strings(map.get("accountRoles")),
         strings(map.get("secretReferences")), strings(map.get("allowedWriteCaseIds")),
         strings(map.get("allowedCleanupCaseIds")), string(map.get("mockPolicy")),
         intValue(map.get("maxRetries")), intValue(map.get("maxRepairs")));
   }

   private static int intValue(Object value) {
      return value instanceof Number number ? number.intValue() : 0;
   }

   private static List<CanonicalCase> readCanonicalCases(Workspace workspace) {      Path path = workspace.resolve("design/canonical-cases.json");
      if (!Files.isRegularFile(path)) {
         throw new IllegalStateException("canonical cases are missing");
      }
      try {
         Object parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?>)) {
            throw new IllegalStateException("canonical cases are not a JSON object");
         }
         return new CanonicalCaseValidator().read(MAPPER.valueToTree(parsed));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read canonical cases", e);
      }
   }

   private static Map<String, CanonicalCase> byId(List<CanonicalCase> cases) {
      Map<String, CanonicalCase> byId = new LinkedHashMap<>();
      for (CanonicalCase testCase : cases) {
         if (byId.putIfAbsent(testCase.caseId(), testCase) != null) {
            throw new IllegalStateException("duplicate canonical case id: " + testCase.caseId());
         }
      }
      return byId;
   }

   private static AutomationManifest manifestFor(List<AutomationManifest> manifests,
                                                  String caseId, String scriptRef) {
      for (AutomationManifest manifest : manifests) {
         if (manifest.caseId().equals(caseId) && manifest.scriptRef().equals(scriptRef)) {
            return manifest;
         }
      }
      return null;
   }

   private static String lastAuthoringRunId(AutomationManifest manifest) {
      List<String> ids = manifest.authoringRunIds();
      return ids.isEmpty() ? "" : ids.get(ids.size() - 1);
   }

   private static String confirmationState(ConfirmationToken token, RunRecord record) {
      if (token == null) {
         return "";
      }
      if (record.terminal()) {
         return "consumed";
      }
      return record.settled() ? "consumed" : "released";
   }

   private static int executedAssertionCount(RunEvidence evidence) {
      int count = 0;
      for (RunEvidence.AssertionOutcome outcome : evidence.assertions()) {
         if (outcome.actualAssertion()) {
            count++;
         }
      }
      return count;
   }

   private void persistBatch(Workspace workspace, FormalRunBatch batch, String operationId, String approvalId, String configurationDigest) {
      Map<String, Object> document = new LinkedHashMap<>();
      document.put("approvalId", approvalId);
      document.put("configurationDigest", configurationDigest);
      document.put("schema", FormalRunBatch.SCHEMA);
      document.put("batchId", batch.batchId());
      document.put("runType", batch.runType());
      document.put("recordedAt", java.time.Instant.now().toString());
      document.put("approvedCases", batch.approvedCases());
      document.put("executed", batch.executed());
      document.put("blocked", batch.blocked());
      document.put("unimplemented", batch.unimplemented());
      document.put("scenarioCount", batch.scenarioCount());
      document.put("stepCount", batch.stepCount());
      document.put("uniqueCaseCount", batch.uniqueCaseCount());
      document.put("incomplete", batch.incomplete());
      List<Map<String, Object>> runs = new ArrayList<>();
      for (FormalRunBatch.FormalRun run : batch.runs()) {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("caseId", run.caseId());
         value.put("scriptRef", run.scriptRef());
         value.put("eligibility", run.eligibility());
         value.put("runId", run.runId());
         value.put("terminalStatus", run.terminalStatus());
         value.put("settled", run.settled());
         value.put("observed", run.observed());
         value.put("confirmationKeyed", run.confirmationKeyed());
         value.put("confirmationState", run.confirmationState());
         value.put("evidenceRef", run.evidenceRef());
         value.put("issues", run.issues());
         value.put("incomplete", run.incomplete());
         value.put("record", MAPPER.convertValue(run.record(), Map.class));
         value.put("evidence", MAPPER.convertValue(run.evidence(), Map.class));
         if (!run.evidenceRef().isBlank()) {
            byte[] linked = io.karatelabs.ext.testflow.automation.ApprovedAuthoring.read(workspace, run.evidenceRef());
            value.put("linkReceipt", Map.of("path", run.evidenceRef(), "sha256", io.karatelabs.ext.common.Sha256.a(linked), "size", linked.length));
         }
         runs.add(value);
      }
      document.put("runs", runs);
      document.put("issues", batch.issues());
      byte[] bytes = (Json.of(document).toStringPretty() + "\n")
         .getBytes(StandardCharsets.UTF_8);
      String relative = BATCH_DIRECTORY + "/" + batch.batchId() + ".json";
      ArtifactRef ref = workspace.replaceAtomic(relative, bytes);
      persistFlowBoundHistory(workspace, batch, relative, ref, operationId);
   }

   /**
    * Atomically records the exact batch identity in the source flow's durable data under the
    * already-held flow lock. Only this flow-bound entry (with the exact batch bytes digest/size and
    * run/case ids) can authorize analysis ownership; a copied batch in another flow has no such
    * entry. If this update fails, the batch remains diagnostic but can never authorize ownership.
    */
   private void persistFlowBoundHistory(Workspace workspace, FormalRunBatch batch,
                                        String relative, ArtifactRef ref, String operationId) {
      List<FormalRunBatch.RunRef> refs = new ArrayList<>();
      for (FormalRunBatch.FormalRun run : batch.runs()) {
         refs.add(new FormalRunBatch.RunRef(run.runId(), run.caseId()));
      }
      FormalRunBatch.BatchHistory history = new FormalRunBatch.BatchHistory(
         FormalRunBatch.HISTORY_SCHEMA, workspace.flowId(), batch.batchId(), relative,
         ref.sha256(), ref.size(), refs);
      try {
         new FlowStore(workspace).update(current -> {
            Map<String, Object> data = new LinkedHashMap<>(current.data());
            List<Map<String, Object>> entries = new ArrayList<>();
            Object existing = data.get(FormalRunBatch.HISTORY_DATA_KEY);
            if (existing instanceof List<?> list) {
               for (Object element : list) {
                  if (element instanceof Map<?, ?> map) {
                     Map<String, Object> row = new LinkedHashMap<>();
                     map.forEach((key, value) -> row.put(String.valueOf(key), value));
                     if (!batch.batchId().equals(row.get("batchId"))) {
                        entries.add(row);
                     }
                  }
               }
            }
            entries.add(history.toMap());
            data.put(FormalRunBatch.HISTORY_DATA_KEY, entries);
            if (operationId != null) {
               var operations = map(data.get("formalOperations"));
               var operation = map(operations.get(operationId));
               if (!batch.batchId().equals(operation.get("batchId")) || !"started".equals(operation.get("status")))
                  throw new SecurityException("formal operation ownership changed");
               operation.put("status", "completed");
               operations.put(operationId, operation);
               data.put("formalOperations", operations);
            }
            return current.withData(data);
         });
      } catch (RuntimeException ignored) {
         // Ownership fails closed because the flow history entry is absent.
      }
   }

   private static Map<String, Object> map(Object value) {
      Map<String, Object> copy = new LinkedHashMap<>();
      if (value instanceof Map<?, ?> map) {
         map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      }
      return copy;
   }

   private static List<String> strings(Object value) {
      List<String> values = new ArrayList<>();
      if (value instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof String text && !text.isBlank()) {
               values.add(text);
            }
         }
      }
      return List.copyOf(values);
   }

   private static String first(Object value) {
      if (value instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof String text && !text.isBlank()) {
               return text;
            }
         }
      }
      return "";
   }

   private static String string(Object value) {
      return value instanceof String text ? text : "";
   }

   private static String message(Throwable throwable) {
      String message = throwable == null ? null : throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable == null ? "unknown error" : throwable.getClass().getSimpleName() : message;
   }
}
