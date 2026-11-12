package io.karatelabs.ext.testflow.automation;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.web.WebAuthoringService;
import io.karatelabs.ext.testflow.automation.web.WebBrowserChannel;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.execution.*;
import io.karatelabs.ext.testflow.diagnosis.*;
import io.karatelabs.ext.testflow.bug.*;
import io.karatelabs.ext.testflow.report.ExecutionReportService;
import io.karatelabs.ext.testflow.stage.TestFlowStageExecutor;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.UnaryOperator;
import tools.jackson.databind.json.JsonMapper;

/** One bounded durable post-T dispatch, under the caller's existing reentrant flow lock. */
public final class PostApprovalCoordinator {
   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private final Workspace workspace;
   private final FlowStore store;
   private final TestFlowStageExecutor stages;
   private final UnaryOperator<String> redactor;
   private final BiConsumer<TestFlowState, Workspace> afterWork;
   private final FormalExecutionService execution;

   public PostApprovalCoordinator(Workspace workspace, TestFlowStageExecutor stages, UnaryOperator<String> redactor) {
      this(workspace, stages, redactor, (phase, ignored) -> { });
   }

   // Narrow crash seam; not a stage capability, external executor, or mutable global hook.
   PostApprovalCoordinator(Workspace workspace, TestFlowStageExecutor stages, UnaryOperator<String> redactor,
                           BiConsumer<TestFlowState, Workspace> afterWork) {
      this(workspace, stages, redactor, afterWork, io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider.robot());
   }

   public PostApprovalCoordinator(Workspace workspace, TestFlowStageExecutor stages, UnaryOperator<String> redactor,
                                 io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider sessions) {
      this(workspace, stages, redactor, (phase, ignored) -> { }, sessions);
   }

   PostApprovalCoordinator(Workspace workspace, TestFlowStageExecutor stages, UnaryOperator<String> redactor,
                                  BiConsumer<TestFlowState, Workspace> afterWork,
                                  io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider sessions) {
      this.workspace = workspace;
      this.store = new FlowStore(workspace);
      this.stages = stages;
      this.redactor = redactor;
      this.afterWork = afterWork;
      this.execution = FormalExecutionService.at(workspace.projectRoot(), sessions);
   }

   public void resume() throws ApprovalRequiredException {
      try {
         store.withLock(() -> { resumeLocked(); return null; });
      } catch (ApprovalRequiredException failure) { throw failure; }
      catch (RuntimeException failure) { throw failure; }
      catch (Exception failure) { throw new IllegalStateException("post-approval dispatch failed", failure); }
   }

   private void resumeLocked() throws ApprovalRequiredException {
      var flow = store.load();
      var phase = flow.state();
      Scope scope = currentScope();
      var journal = new StageJournal(store);
      StageManifest stage = null;
      Object pointer = flow.data().get("postApprovalStage");
      if (pointer instanceof String id) {
         stage = journal.load(id);
         if (!stage.stage().equals("post-" + phase.name())
            || !scope.approval().approvalId().equals(stage.inputs().get("approvalId"))) {
            block("post-approval receipt phase/approval mismatch");
            return;
         }
         if (StageManifest.COMPLETED.equals(stage.status())) {
            try {
               verifyOutputs(stage.outputs());
               if (phase == TestFlowState.EXECUTING) {
                  Object owner = store.load().data().get("postApprovalFormalOperation");
                  if (!(owner instanceof String operation)) throw new SecurityException("formal owner receipt missing");
                  formal(scope, operation, true); // A completed journal is not independent execution ownership.
               }
               advance(TestFlowState.fromWire(String.valueOf(stage.outputs().get("nextState"))));
            } catch (RuntimeException invalid) {
               block("post-approval completion receipts unavailable or changed; replay refused");
            }
            return;
         }
         if (phase == TestFlowState.EXECUTING) {
            try {
               Work recovered = formal(scope, id, true);
               if (stage.isRunning()) journal.interrupt(id);
               var receipt = journal.begin("post-EXECUTING", Map.of("approvalId", scope.approval().approvalId(), "reconciledOperation", id));
               store.update(value -> { var data = new LinkedHashMap<>(value.data()); data.put("postApprovalStage", receipt.id()); return value.withData(data); });
               settle(journal, receipt.id(), recovered);
               advance(recovered.next());
            } catch (RuntimeException missing) {
               block("formal execution completion unavailable or incompatible; replay refused");
            }
            return;
         }
         if (phase != TestFlowState.REPORTING) {
            block("post-approval interrupted live work has no trustworthy completion; replay refused");
            return;
         }
         // Export is read-only with respect to SUT/automation. An interrupted export may retry.
         if (stage.isRunning()) journal.interrupt(stage.id());
      }
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("approvalId", scope.approval().approvalId());
      inputs.put("approvalDigest", scope.approval().digest());
      inputs.put("sources", sourceInventory());
      stage = journal.begin("post-" + phase.name(), inputs);
      String id = stage.id();
      store.update(value -> {
         var data = new LinkedHashMap<>(value.data());
         data.put("postApprovalStage", id);
         return value.withData(data);
      });
      try {
         currentScope(); // immediately before any channel-owned work
         Work result = switch (phase) {
            case AUTHORING -> author(scope);
            case VALIDATING_AUTHORING -> validate(scope);
            case STATIC_VERIFYING -> staticVerify(scope);
            case EXECUTING -> formal(scope, id, false);
            case DIAGNOSING -> diagnose(scope);
            case REPAIRING -> repair(scope, id);
            case REPORTING -> report(scope);
            default -> throw new IllegalStateException("post-approval conditional phase requires its owning approved control: " + phase);
         };
         afterWork.accept(phase, workspace);
         settle(journal, id, result);
         advance(result.next());
      } catch (RuntimeException failure) {
         journal.interrupt(id);
         if (phase == TestFlowState.REPORTING) throw failure;
         String detail = redactor.apply(String.valueOf(failure.getMessage()));
         store.update(value -> { var data = new LinkedHashMap<>(value.data()); data.put("postApprovalFailure", detail); return value.withData(data); });
         block("post-approval " + phase + " failed; ambiguous work is not replayable: " + detail);
      }
   }

   private void settle(StageJournal journal, String id, Work result) {
      Map<String, Object> outputs = new LinkedHashMap<>();
      outputs.put("nextState", result.next().name());
      outputs.put("artifacts", result.artifacts().stream().map(ref -> Map.of("path", ref.path(), "sha256", ref.sha256(), "size", ref.size())).toList());
      outputs.put("sources", sourceInventory());
      journal.complete(id, outputs);
   }

   private ExecutionRequest executionRequest() {
      var approval = new ApprovalService(workspace.projectRoot()).casesApproval(workspace.flowId());
      return ExecutionRequest.builder().workspace(workspace).manifests(manifests()).configVersion(approval.snapshot().sha256()).props(Map.of()).build();
   }

   private Work formal(Scope scope, String operationId, boolean recover) {
      if (!recover) store.update(value -> { var data = new LinkedHashMap<>(value.data()); data.put("postApprovalFormalOperation", operationId); return value.withData(data); });
      FormalRunBatch batch;
      Object repaired = store.load().data().get("postApprovalRepairBatch");
      if (repaired instanceof String batchId) {
         batch = execution.bindCompletedRegression(executionRequest(), operationId, batchId);
         store.update(value -> { var data = new LinkedHashMap<>(value.data()); data.remove("postApprovalRepairBatch"); return value.withData(data); });
      } else {
         if (recover) batch = execution.reconcileForDiagnosis(executionRequest(), operationId);
         else {
            try { batch = execution.executeOnce(executionRequest(), operationId); }
            catch (SecurityException unavailableObservation) {
               // The real run may already be settled. Only its exact owned diagnostic receipt
               // can bridge the missing business observation; never execute a second request.
               try { batch = execution.reconcileForDiagnosis(executionRequest(), operationId); }
               catch (RuntimeException noDiagnosticCompletion) {
                  unavailableObservation.addSuppressed(noDiagnosticCompletion);
                  throw unavailableObservation;
               }
            }
         }
      }
      return new Work(TestFlowState.DIAGNOSING, List.of(ref("execution/formal/batches/" + batch.batchId() + ".json")));
   }

   private FormalRunBatch currentBatch() {
      Object operationId = store.load().data().get("postApprovalFormalOperation");
      if (!(operationId instanceof String id)) throw new SecurityException("current formal operation ownership missing");
      return execution.reconcile(executionRequest(), id);
   }

   private FormalRunBatch diagnosticBatch() {
      Object operationId = store.load().data().get("postApprovalFormalOperation");
      if (!(operationId instanceof String id)) throw new SecurityException("current diagnostic operation ownership missing");
      return execution.reconcileForDiagnosis(executionRequest(), id);
   }

   private Work diagnose(Scope scope) {
      List<ArtifactRef> artifacts = new ArrayList<>();
      boolean repair = false;
      for (var run : diagnosticBatch().runs()) {
         if (!RunEvidence.STATUS_FAILED.equals(run.terminalStatus())) continue;
         var manifest = manifests().stream().filter(value -> value.caseId().equals(run.caseId()) && value.scriptRef().equals(run.scriptRef())).findFirst().orElseThrow();
         var transport = NativeTransportProof.find(workspace, manifest, run.runId(), "formal");
         if (transport.isPresent()) { artifacts.add(transport.get().save(workspace)); continue; }
         var evidence = run.evidence();
         var failure = evidence.assertions().stream().filter(value -> value.actualAssertion() && RunEvidence.STATUS_FAILED.equals(value.status())
            && manifest.assertionIds().contains(value.assertionId())).findFirst().orElse(null);
         var waitProof = StaleWaitProof.authenticate(workspace, scope.approval(), manifest, run);
         var evidenceRefs = new ArrayList<String>();
         evidenceRefs.add("runs/" + run.runId() + "/testflow-run-evidence.json");
         waitProof.ifPresent(value -> evidenceRefs.addAll(value.evidenceRefs()));
         var proof = new DiagnosisRequest.Corroboration(failure == null ? "" : failure.expected(), failure == null ? "" : failure.actual(),
            failure == null ? "" : failure.assertionId(), manifest.assertionIds(), run.observed(), evidence.realRun(), false,
            waitProof.isPresent(), false, false, false, run.incomplete());
         var analysis = new FailureDiagnosisService().diagnose(new DiagnosisRequest(run.caseId(), DiagnosisRequest.PHASE_FORMAL,
            run.runId(), evidence, "", List.of(), proof, evidenceRefs));
         Map<String, Object> document = new LinkedHashMap<>(MAPPER.convertValue(analysis, Map.class));
         document.put("classification", analysis.classification().wire());
         document.put("approvalId", scope.approval().approvalId());
         artifacts.add(workspace.replaceAtomic("failures/" + run.runId() + ".json", MAPPER.writeValueAsBytes(document)));
         repair |= analysis.repairable();
      }
      return new Work(repair ? TestFlowState.REPAIRING : TestFlowState.REPORTING, artifacts);
   }

   private FailureAnalysis savedAnalysis(FormalRunBatch.FormalRun run, Scope scope) {
      Map<String, Object> document = new LinkedHashMap<>(read("failures/" + run.runId() + ".json"));
      if (!scope.approval().approvalId().equals(document.remove("approvalId"))) throw new SecurityException("diagnosis approval changed");
      document.put("classification", FailureClassification.fromWire(String.valueOf(document.get("classification"))).name());
      var analysis = MAPPER.convertValue(document, FailureAnalysis.class);
      if (!analysis.runId().equals(run.runId()) || !analysis.sourceDigest().equals(run.evidence().sourceDigest())
         || !analysis.approvedCaseDigest().equals(run.evidence().approvedCaseDigest())) throw new SecurityException("diagnosis run binding changed");
      return analysis;
   }

   private Work repair(Scope scope, String operationId) throws ApprovalRequiredException {
      for (var run : currentBatch().runs()) {
         if (!RunEvidence.STATUS_FAILED.equals(run.terminalStatus())) continue;
         var analysis = savedAnalysis(run, scope);
         if (!analysis.repairable()) continue; // Product, environment and inconclusive never enter repair.
         var manifest = manifests().stream().filter(value -> value.caseId().equals(run.caseId()) && value.scriptRef().equals(run.scriptRef())).findFirst().orElseThrow();
         var testCase = scope.cases().stream().filter(value -> value.caseId().equals(run.caseId())).findFirst().orElseThrow();
         var context = new io.karatelabs.ext.testflow.repair.RepairContext(run.caseId(), manifest.scriptRef(),
            manifest.scriptRef().endsWith(".js") ? "web-browser" : "rest-api", "formal", analysis.classification(),
            manifest.scenarioStableIds(), manifest.assertionIds(), manifest.requirementCriteria(), manifest.approvedCaseDigest(), manifest.sourceDigest(), scope.policy());
         var waitProof = StaleWaitProof.authenticate(workspace, scope.approval(), manifest, run)
            .orElseThrow(() -> new SecurityException("current authenticated stale-wait proof required"));
         var service = new io.karatelabs.ext.testflow.repair.BoundedRepairService(workspace, execution);
         if (service.usedRepairs(context) >= scope.policy().maxRepairs()) throw new IllegalStateException("approved shared repair budget exhausted");
         String attemptId = operationId + "-candidate";
         String base = "analyses/post-approval-repair/" + attemptId;
         byte[] before = ApprovedAuthoring.read(workspace, manifest.scriptRef());
         Map<String, Object> input = new LinkedHashMap<>();
         input.put("approvedCase", testCase); input.put("manifest", manifest); input.put("diagnosis", analysis);
         input.put("source", new String(before, java.nio.charset.StandardCharsets.UTF_8));
         workspace.replaceAtomic(base + "/input/repair-input.json", MAPPER.writeValueAsBytes(input));
         var policy = io.karatelabs.ext.testflow.stage.StageContext.Policy.builder().stage("repair")
            .task("Read repair-input.json. Propose only a bounded automation-source correction preserving every approved oracle, method, target, assertion and requirement. Write repair-candidate.json with a source string. No approvals, execution, shell, generic files, networking or Bug claims.")
            .maxIterations(4).historyWindow(1).deadlineMillis(60000).budgetTokens(8000).redactor(redactor)
            .transcriptPath(workspace.resolve(base + "/transcript.json"))
            .requiredOutputs(List.of("repair-candidate.json")).build();
         var stageContext = new io.karatelabs.ext.testflow.stage.StageContext(workspace.flowId(), attemptId, workspace,
            workspace.resolve(base + "/input"), workspace.resolve(base + "/output"), policy);
         var candidate = stages.execute(stageContext);
         if (!candidate.success()) throw new IllegalStateException("restricted repair candidate did not complete");
         String output = workspace.root().relativize(stageContext.stageOutputDir().resolve("repair-candidate.json")).toString();
         var outputRef = ref(output);
         // StageResult receipts are relative to the confined stage output directory, not
         // the flow workspace. Compare the same bytes under that documented path basis.
         var stageOutputRef = new ArtifactRef("repair-candidate.json", outputRef.sha256(), outputRef.size());
         if (!candidate.flowId().equals(workspace.flowId()) || !candidate.stageRunId().equals(attemptId)
            || !candidate.outputDir().equals(stageContext.stageOutputDir()) || !candidate.outputs().contains(stageOutputRef))
            throw new SecurityException("repair candidate receipt changed");
         Object text = read(output).get("source");
         if (!(text instanceof String source)) throw new SecurityException("repair candidate source is missing");
         currentScope();
         if (!waitProof.permits(before, source.getBytes(java.nio.charset.StandardCharsets.UTF_8)))
            throw new SecurityException("candidate must remove only authenticated redundant waits");
         var accepted = service.repair(new io.karatelabs.ext.testflow.repair.RepairRequest(attemptId, context, run.runId(), before,
            source.getBytes(java.nio.charset.StandardCharsets.UTF_8), List.of("failures/" + run.runId() + ".json", output)));
         if (!accepted.accepted()) throw new IllegalStateException("bounded repair rejected: " + accepted.codes());
         var completed = service.complete(context, attemptId, testCase, manifests(), scope.approval().snapshot().sha256(), Map.of());
         if (!completed.complete() || completed.regressionBatchId().isBlank()) throw new IllegalStateException("repair follow-up incomplete: " + completed.codes());
         store.update(value -> { var data = new LinkedHashMap<>(value.data()); data.put("postApprovalRepairBatch", completed.regressionBatchId()); return value.withData(data); });
         // complete already ran final-source validation, static checks and the whole eligible suite.
         // EXECUTING will reconcile that batch, not start another regression.
         return new Work(TestFlowState.EXECUTING, List.of(outputRef, ref(completed.attemptRef() + ".completion.json"),
            ref(ApprovedEvidenceIndex.MANIFEST_FILE), ref("execution/formal/batches/" + completed.regressionBatchId() + ".json")));
      }
      throw new SecurityException("no exact current formal automation-defect diagnosis authorizes repair");
   }

   private Work report(Scope scope) throws ApprovalRequiredException {
      var bugs = new BugDraftService();
      for (var run : diagnosticBatch().runs()) {
         if (!RunEvidence.STATUS_FAILED.equals(run.terminalStatus())) continue;
         var manifestForTransport = manifests().stream().filter(m -> m.caseId().equals(run.caseId()) && m.scriptRef().equals(run.scriptRef())).findFirst().orElseThrow();
         var transport = NativeTransportProof.find(workspace, manifestForTransport, run.runId(), "formal");
         if (transport.isPresent()) {
            var transportIssues = new ArrayList<String>();
            if (NativeTransportProof.readHistory(workspace, transportIssues).stream().noneMatch(h -> run.runId().equals(h.get("runId"))) || !transportIssues.isEmpty())
               throw new SecurityException("saved transport diagnosis changed");
            continue; // Diagnostic-only history never enters the business Bug gate.
         }
         var analysis = savedAnalysis(run, scope);
         if (!analysis.productDefectCandidate()) continue;
         var manifest = manifests().stream().filter(value -> value.caseId().equals(run.caseId()) && value.scriptRef().equals(run.scriptRef())).findFirst().orElseThrow();
         var testCase = scope.cases().stream().filter(value -> value.caseId().equals(run.caseId())).findFirst().orElseThrow();
         String evidencePath = "runs/" + run.runId() + "/testflow-run-evidence.json";
         var artifact = run.record().artifacts().stream().filter(value -> value.path().equals(evidencePath)).findFirst().orElseThrow(() -> new SecurityException("original formal evidence artifact missing"));
         List<BugEvidence.Evidence> entries = new ArrayList<>();
         for (String type : BugEvidence.REQUIRED_EVIDENCE_TYPES) entries.add(new BugEvidence.Evidence("EV-" + type, type,
            BugEvidence.ORIGIN_FORMAL_RUN, run.runId(), artifact.path(), artifact.sha256(), "application/json", type + " from exact original settled formal evidence"));
         String now = java.time.Instant.now().toString();
         var evidence = new BugEvidence(BugEvidence.SCHEMA, testCase, manifest, run.evidence(), analysis, entries, null,
            now, now, List.of(run.runId()), List.of(), manifest.scriptRef());
         var draft = bugs.createTrusted(workspace, evidence);
         if (draft.isEmpty()) throw new SecurityException("formal product failure did not qualify trusted Bug evidence");
         bugs.save(workspace, draft.get());
      }
      var reports = new ExecutionReportService(ArtifactLimits.defaults(), redactor);
      var exported = reports.exportWithReport(reports.load(workspace, null));
      return new Work(TestFlowState.COMPLETED, exported.artifacts());
   }

   private Work author(Scope scope) {
      List<AuthoringResult> results = new ArrayList<>();
      boolean web = false;
      for (var assignment : ChannelRegistry.standard().route(scope.cases())) {
         var testCase = assignment.testCase();
         if (assignment.channel() instanceof WebBrowserChannel) { web = true; continue; }
         if (assignment.channel() == null) {
            results.add(new AuthoringResult(assignment.manifest(), List.of(), false,
               String.valueOf(testCase.metadataMap("automation").get("candidate"))));
         } else {
            results.add(assignment.channel().author(new AuthoringContext(workspace, scope.approval(), scope.selected(),
               scope.policy(), testCase, AutomationManifest.caseDigest(testCase), ChannelContext.empty())));
         }
      }
      if (web) results.addAll(new WebAuthoringService(workspace.projectRoot()).author(workspace.flowId()).results());
      ConditionalAuthoringService.publish(workspace, results);
      List<ArtifactRef> artifacts = new ArrayList<>();
      for (var result : results) artifacts.addAll(result.artifacts());
      artifacts.add(ref(ApprovedEvidenceIndex.MANIFEST_FILE));
      return new Work(TestFlowState.VALIDATING_AUTHORING, artifacts);
   }

   private Work validate(Scope scope) throws ApprovalRequiredException {
      List<AuthoringResult> results = new ArrayList<>();
      List<ArtifactRef> artifacts = new ArrayList<>();
      for (var manifest : manifests()) {
         if (!scope.selected().contains(manifest.caseId()) || manifest.scriptRef().isBlank()) continue;
         var testCase = scope.cases().stream().filter(value -> value.caseId().equals(manifest.caseId())).findFirst().orElseThrow();
         // Conditional channels retain their explicit observation-adapter limitation; never run
         // an optional provider through the REST bridge as a substitute.
         if (!testCase.metadataText("surface").equals("web")
            && !java.util.Set.of("rest", "http", "https").contains(testCase.metadataText("protocol"))) continue;
         currentScope();
         var evidence = RepairExecutionBridge.authoringValidation(workspace, testCase, manifest, scope.policy(), scope.approval().snapshot().sha256(), Map.of());
         String path = "automation/validation/" + manifest.caseId() + "/" + evidence.runId() + ".json";
         artifacts.add(workspace.replaceAtomic(path, MAPPER.writeValueAsBytes(evidence)));
         var validation = new TechnicalValidationService().validateSaved(workspace, testCase, manifest, evidence);
         artifacts.add(workspace.replaceAtomic("automation/validation/" + manifest.caseId() + "/technical-validation.json", MAPPER.writeValueAsBytes(validation)));
         var refreshed = manifest.withTechnicalValidation(validation.status()).withAutomationStatus(validation.automationStatus())
            .withEvidenceRef(path).withAuthoringRunIds(java.util.stream.Stream.concat(manifest.authoringRunIds().stream(), java.util.stream.Stream.of(evidence.runId())).distinct().toList());
         NativeTransportProof.find(workspace, refreshed, evidence.runId(), "authoring").ifPresent(proof -> artifacts.add(proof.save(workspace)));
         results.add(new AuthoringResult(refreshed, List.of(), false, "yes"));
      }
      ConditionalAuthoringService.publish(workspace, results);
      artifacts.add(ref(ApprovedEvidenceIndex.MANIFEST_FILE));
      return new Work(TestFlowState.STATIC_VERIFYING, artifacts);
   }

   private Work staticVerify(Scope scope) {
      new StaticEligibilityService(new KarateRunGateway(workspace.projectRoot()), workspace).account(scope.cases(), manifests());
      return new Work(TestFlowState.EXECUTING, List.of(ref(ApprovedEvidenceIndex.MANIFEST_FILE)));
   }

   private Scope currentScope() throws ApprovalRequiredException {
      var approvals = new ApprovalService(workspace.projectRoot());
      var t = approvals.casesApproval(workspace.flowId());
      if (t == null || !approvals.isCurrentCases(t)) throw new ApprovalRequiredException("current immutable R/T required for post-approval dispatch");
      var snapshot = ApprovedAuthoring.snapshot(workspace, t);
      var selected = ApprovedAuthoring.strings(snapshot.get("selectedCaseIds"));
      List<CanonicalCase> cases = new ArrayList<>();
      for (String id : selected) {
         var testCase = ApprovedAuthoring.cases(workspace).stream().filter(value -> value.caseId().equals(id) && value.formal()).findFirst().orElseThrow();
         cases.add(testCase);
      }
      return new Scope(t, selected, ApprovedAuthoring.policy(ApprovedAuthoring.map(snapshot.get("executionPolicy"))), List.copyOf(cases));
   }

   private Map<String, String> sourceInventory() {
      Map<String, String> sources = new LinkedHashMap<>();
      for (var manifest : manifests()) if (!manifest.scriptRef().isBlank()) sources.put(manifest.scriptRef(), ref(manifest.scriptRef()).sha256());
      return sources;
   }

   private List<AutomationManifest> manifests() {
      if (!Files.exists(workspace.resolve(ApprovedEvidenceIndex.MANIFEST_FILE))) return List.of();
      var document = read(ApprovedEvidenceIndex.MANIFEST_FILE);
      if (!ApprovedEvidenceIndex.MANIFEST_SCHEMA.equals(document.get("schema")) || !(document.get("manifests") instanceof List<?> list))
         throw new SecurityException("invalid current automation inventory");
      return list.stream().map(value -> MAPPER.convertValue(value, AutomationManifest.class)).toList();
   }

   private Map<String, Object> read(String path) {
      return ApprovedAuthoring.map(Json.parseStrict(new String(ApprovedAuthoring.read(workspace, path), java.nio.charset.StandardCharsets.UTF_8)));
   }

   private ArtifactRef ref(String path) {
      byte[] bytes = ApprovedAuthoring.read(workspace, path);
      return new ArtifactRef(path, Sha256.a(bytes), bytes.length);
   }

   private void verifyOutputs(Map<String, Object> outputs) {
      if (!(outputs.get("artifacts") instanceof List<?> refs)) throw new SecurityException("stage output receipts missing");
      for (Object item : refs) {
         var expected = MAPPER.convertValue(item, ArtifactRef.class);
         if (!expected.equals(ref(expected.path()))) throw new SecurityException("stage output receipt changed: " + expected.path());
      }
      if (!sourceInventory().equals(outputs.get("sources"))) throw new SecurityException("stage saved-source inventory changed");
   }

   private void advance(TestFlowState target) {
      store.update(value -> {
         var data = new LinkedHashMap<>(value.data());
         data.remove("postApprovalStage");
         return new TestFlowStateMachine().transition(value, target).withData(data);
      });
   }

   private void block(String reason) {
      store.update(value -> {
         var blocked = new TestFlowStateMachine().transition(value, TestFlowState.BLOCKED);
         var data = new LinkedHashMap<>(blocked.data());
         data.put("blockers", List.of(reason));
         return blocked.withData(data);
      });
   }

   private record Scope(ApprovalRecord approval, List<String> selected, CaseApprovalRequest.ExecutionPolicy policy, List<CanonicalCase> cases) { }
   private record Work(TestFlowState next, List<ArtifactRef> artifacts) { }
}
