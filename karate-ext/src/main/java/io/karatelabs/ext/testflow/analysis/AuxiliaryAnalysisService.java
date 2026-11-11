package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.core.ArtifactIO;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.analysis.bug.BugAnalysisWorkflow;
import io.karatelabs.ext.testflow.analysis.bug.BugInputException;
import io.karatelabs.ext.testflow.analysis.linkage.LinkageWorkflow;
import io.karatelabs.ext.testflow.analysis.log.LogAnalysisWorkflow;
import io.karatelabs.ext.testflow.analysis.log.LogInputException;
import io.karatelabs.ext.testflow.analysis.regression.RegressionWorkflow;
import io.karatelabs.ext.testflow.analysis.sql.SqlAnalysisWorkflow;
import io.karatelabs.ext.testflow.analysis.sql.SqlInputException;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.bug.BugDraftService;
import io.karatelabs.ext.testflow.core.ApprovalDigest;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.TestFlowStateMachine;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.diagnosis.DiagnosisRequest;
import io.karatelabs.ext.testflow.diagnosis.FailureAnalysis;
import io.karatelabs.ext.testflow.diagnosis.FailureClassification;
import io.karatelabs.ext.testflow.execution.ExecutionEvidenceLinker;
import io.karatelabs.ext.testflow.execution.FormalRunBatch;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.ext.testflow.execution.RunRecord;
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
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/**
 * Isolated orchestration for the auxiliary analysis-only toolbox workflows.
 *
 * <p>{@code analyze} creates or continues an {@link TestFlowMode#ANALYSIS} workspace under the
 * same in-process/cross-process lock as the rest of the flow and materializes only the
 * analysis-only layout. It validates the common envelope, persists the JSON sidecar and Markdown
 * with atomic replacement (authoritative JSON last), and routes only
 * {@code ANALYZING_AUX → REPORTING}, or {@code BLOCKED}/{@code FAILED} on a blocked or unexpected
 * outcome. It has no model, network, database or tracker capability.</p>
 *
 * <p>A {@code formal_run} request is accepted only after the canonical failure analysis, the
 * exact persisted run evidence and the exact formal receipt have been verified under the source
 * main-flow lock. Approval refs are copied only when the current approval snapshots exactly bind
 * the failed case digest; otherwise they are left null. Caller-supplied text can never claim
 * formal provenance.</p>
 */
public final class AuxiliaryAnalysisService {

   /**
    * Optional typed projection contributed by one domain workflow. It may only add schema-valid
    * sidecar fields and its fixed Markdown sections; the common envelope, review binding and
    * no-business-verdict rules remain owned by this service.
    */
   public interface Projection {
      /** Identity of the immutable request used by the owning typed preparation. */
      default String requestBinding() { return null; }

      Map<String, Object> documentFields();

      void appendMarkdown(StringBuilder out);

      /**
       * True only for a partial Bug report that may carry null/absent environment/version because
       * those required inputs are missing. Complete Bug reports and every other workflow keep the
       * exact nonblank target requirements.
       */
      default boolean allowsMissingTargetFields() {
         return false;
      }
   }

   /**
    * Optional projection that receives the verified formal-failure context. It is called only
    * after the canonical failure, exact run/receipt, approvals and flow-bound batch ownership
    * have been verified, and before the report is persisted. Only a projection implementing this
    * seam can perform the formal-only Bug draft handoff.
    */
   public interface FormalHandoff extends Projection {

      void bindFormalFailure(FormalContext context);
   }

   /**
    * Verified formal evidence exposed to a {@link FormalHandoff} projection. The source workspace
    * and artifacts are the exact ones checked by the common formal binding.
    */
   public record FormalContext(
      Workspace source,
      FailureAnalysis failure,
      RunEvidence run,
      Map<String, Map<String, Object>> receiptArtifacts,
      CanonicalCase approvedCase
   ) {
   }

   private static final TestFlowStateMachine STATE_MACHINE = new TestFlowStateMachine();
   private static final AnalysisEnvelopeValidator VALIDATOR = new AnalysisEnvelopeValidator();
   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final Pattern FLOW_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
   private static final String ZERO_DIGEST =
      "0000000000000000000000000000000000000000000000000000000000000000";
   private static final List<String> PROVENANCE_INPUT_KEYS =
      List.of("requirementApprovalRef", "testApprovalRef", "runId", "caseIds");
   private static final Set<String> ALLOWED_PROJECTION_FIELDS =
      Set.of("regression", "log", "bug", "sql", "prompt", "linkage");
   private static final Set<String> PROTECTED_REPORT_FIELDS = Set.of(
      "schema", "analysisId", "flowId", "envelope", "markdownPath", "markdownSha256",
      "jsonPath", "linkageStatus", "businessTestVerdict", "reportDigest");

   private final Path projectRoot;

   public AuxiliaryAnalysisService(Path projectRoot) {
      Objects.requireNonNull(projectRoot, "projectRoot");
      Path absolute = projectRoot.toAbsolutePath().normalize();
      if (!Files.isDirectory(absolute)) {
         throw new IllegalStateException("project root is not a directory: " + absolute);
      }
      this.projectRoot = absolute;
   }

   public AnalysisResult analyze(AnalysisRequest request) {
      Objects.requireNonNull(request, "request");
      if (request.workflowKind() == AnalysisKind.REGRESSION) {
         return analyzeInternal(request, null, current -> {
            RegressionWorkflow.Prepared prepared = RegressionWorkflow.prepare(current);
            return new Prepared(prepared.request(), prepared.projection());
         });
      }
      if (request.workflowKind() == AnalysisKind.LOG) {
         // There is no envelope-only/common LOG success path: every log request enters the typed
         // raw_log/three-category gate, and a missing or malformed required input blocks the exact
         // analysis flow instead of persisting a normal workflow=log report.
         return analyzeInternal(request, null, current -> {
            LogAnalysisWorkflow.Prepared prepared = LogAnalysisWorkflow.prepare(current);
            return new Prepared(prepared.request(), prepared.projection());
         });
      }
      if (request.workflowKind() == AnalysisKind.BUG) {
         // Every Bug request enters the typed required-input/manual gate. A complete external
         // analysis never allocates a Bug; only a verified formal failure can hand off.
         return analyzeInternal(request, null, current -> {
            BugAnalysisWorkflow.Prepared prepared = BugAnalysisWorkflow.prepare(current);
            return new Prepared(prepared.request(), prepared.projection());
         });
      }
      if (request.workflowKind() == AnalysisKind.SQL) {
         // Every SQL request enters the typed static gate: missing/malformed SQL or evidence
         // inputs block the exact analysis flow instead of persisting a common-only report.
         return analyzeInternal(request, null, current -> {
            SqlAnalysisWorkflow.Prepared prepared = SqlAnalysisWorkflow.prepare(current);
            return new Prepared(prepared.request(), prepared.projection());
         });
      }
      if (request.workflowKind() == AnalysisKind.PROMPT) {
         // Standalone Prompt analysis may only produce a plan/NOT_RUN. It never constructs a
         // harness or invokes a model; only the explicit post-T TestFlowService route may run
         // controlled fresh contexts.
         return analyzeInternal(request,
            io.karatelabs.ext.testflow.analysis.prompt.PromptTestService.standalonePlan(request),
            null);
      }
      if (request.workflowKind() == AnalysisKind.LINKAGE) {
         // Linkage is the only composition workflow. Its preparation runs the four mandatory
         // child workflows in fixed order under their own gates, then builds a separate index.
         return analyzeInternal(request, null, current -> {
            LinkageWorkflow.Prepared prepared = LinkageWorkflow.prepare(projectRoot, current);
            return new Prepared(prepared.request(), prepared.projection());
         });
      }
      return analyzeInternal(request, null, null);
   }

   /**
    * Runs one auxiliary analysis with an explicit typed domain projection. A regression or log
    * request is prepared deterministically inside the locked path so typed-input failures follow
    * the same BLOCKED contract as the common envelope.
    */
   public AnalysisResult analyze(AnalysisRequest request, Projection projection) {
      Objects.requireNonNull(request, "request");
      return analyzeInternal(request, projection, null);
   }

   private AnalysisResult analyzeInternal(AnalysisRequest request, Projection projection,
                                          Preparation preparation) {
      String flowId = request.flowId() == null
         ? "analysis-" + UUID.randomUUID() : request.flowId();
      Path flowFile = projectRoot.resolve(Workspace.TEST_FLOWS_DIR).resolve(flowId)
         .resolve(FlowStore.FLOW_FILE);
      Workspace workspace;
      if (Files.isRegularFile(flowFile)) {
         workspace = Workspace.open(projectRoot, flowId);
         TestFlowSnapshot existing = new FlowStore(workspace).load();
         if (existing.mode() != TestFlowMode.ANALYSIS) {
            // Never create analysis-only directories in a main-flow workspace.
            throw new IllegalArgumentException(
               "flow " + flowId + " is not an analysis-only flow");
         }
      } else {
         // The mode is rechecked inside analyzeLocked under the flow lock. A concurrent process
         // creating a main flow between this check and createAnalysis is a narrow TOCTOU residual:
         // the recheck refuses analysis, but the just-created empty analysis directories can remain.
         workspace = Workspace.createAnalysis(projectRoot, flowId);
      }
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> analyzeLocked(workspace, store, request, flowId,
            projection, preparation));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("auxiliary analysis failed", e);
      }
   }

   private AnalysisResult analyzeLocked(Workspace workspace, FlowStore store,
                                        AnalysisRequest request, String flowId,
                                        Projection projection, Preparation preparation) {
      boolean exists = Files.isRegularFile(workspace.resolve(FlowStore.FLOW_FILE));
      if (exists) {
         TestFlowSnapshot current = store.load();
         if (current.mode() != TestFlowMode.ANALYSIS) {
            throw new IllegalArgumentException(
               "flow " + flowId + " is not an analysis-only flow");
         }
         if (current.state() == TestFlowState.BLOCKED) {
            throw new AnalysisBlockedException(flowId, storedBlockers(current),
               "analysis flow is blocked: " + flowId);
         }
         if (current.state() != TestFlowState.NEW) {
            throw new IllegalArgumentException(
               "analysis flow " + flowId + " is already " + current.state()
                  + "; one analysis task owns one flow");
         }
      } else {
         store.create(TestFlowMode.ANALYSIS);
      }
      store.update(current -> STATE_MACHINE.transition(current, TestFlowState.ANALYZING_AUX));

      AnalysisRequest effectiveRequest = request;
      Projection effectiveProjection = projection;
      if (preparation != null) {
         try {
            Prepared prepared = preparation.prepare(request);
            effectiveRequest = prepared.request();
            effectiveProjection = prepared.projection();
         } catch (AnalysisBlockedException e) {
            throw e;
         } catch (IllegalArgumentException e) {
            String code = e instanceof LogInputException typed
               ? typed.code()
               : e instanceof BugInputException bugTyped
                  ? bugTyped.code() : e instanceof SqlInputException sqlTyped
                     ? sqlTyped.code() : "analysis.request.invalid";
            List<String> blockers = List.of(code + ": " + redact(message(e)));
            block(store, blockers);
            throw new AnalysisBlockedException(flowId, blockers, "analysis request is invalid",
               e);
         }
      }

      String analysisId = UUID.randomUUID().toString();
      try {
         if (effectiveProjection != null) {
            if (!ownsProjection(effectiveRequest.workflowKind(), effectiveProjection))
               throw new IllegalArgumentException("typed projection is not owned by the requested workflow");
            Map<String,Object> fields = effectiveProjection.documentFields();
            validateProjectionFields(fields);
            if (!fields.keySet().equals(Set.of(effectiveRequest.workflowKind().wireName()))
               || !effectiveRequest.bindingDigest().equals(effectiveProjection.requestBinding()))
               throw new IllegalArgumentException("typed projection does not bind this exact prepared request");
            io.karatelabs.ext.testflow.core.InputBudget.check(fields, effectiveRequest.limits());
         }
         EnvelopeBuild built;
         try {
            built = buildEnvelope(flowId, effectiveRequest);
         } catch (AnalysisBlockedException e) {
            block(store, e.blockers());
            throw e;
         } catch (IllegalArgumentException e) {
            List<String> blockers = List.of("analysis.request.invalid: " + redact(message(e)));
            block(store, blockers);
            throw new AnalysisBlockedException(flowId, blockers, "analysis request is invalid",
               e);
         }
         AnalysisEnvelope envelope = built.envelope();
         boolean allowMissingTargets = effectiveProjection != null
            && effectiveProjection.allowsMissingTargetFields();
         List<ValidationIssue> issues = VALIDATOR.validate(envelope, allowMissingTargets);
         if (!issues.isEmpty()) {
            List<String> blockers = issueMessages(issues);
            block(store, blockers);
            throw new AnalysisBlockedException(flowId, blockers,
               "analysis envelope is invalid: " + summarize(issues));
         }
         if (effectiveProjection instanceof FormalHandoff handoff
            && built.binding().context() != null) {
            handoff.bindFormalFailure(built.binding().context());
         }
         AnalysisReport report = writeReport(workspace, flowId, analysisId, envelope,
            effectiveProjection, effectiveRequest.limits(), built.binding().context(), store);
         return new AnalysisResult(flowId, report, null);
      } catch (AnalysisBlockedException e) {
         throw e;
      } catch (RuntimeException e) {
         fail(store, redact(message(e)));
         throw e;
      }
   }

   private EnvelopeBuild buildEnvelope(String flowId, AnalysisRequest request) {
      Map<String, Object> inputs = request.inputs();
      for (String key : PROVENANCE_INPUT_KEYS) {
         if (inputs.containsKey(key)) {
            throw blocked(flowId, "analysis.inputs.provenance",
               "analysis inputs cannot supply " + key
                  + "; approvals, runs and case association are derived by the trusted adapter");
         }
      }
      String trigger = request.triggerOrigin();
      FormalBinding binding = AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(trigger)
         ? bindFormalFailure(flowId, request.formalFailureRef()) : FormalBinding.NONE;

      List<EvidenceRef> evidence = new ArrayList<>();
      if (binding.evidence() != null) {
         evidence.add(binding.evidence());
      }
      for (EvidenceRef supplied : parseEvidence(flowId, inputs.get("evidenceRefs"))) {
         if (EvidenceRef.ORIGIN_FORMAL_RUN.equals(supplied.origin())) {
            throw blocked(flowId, "analysis.evidence.formal",
               "caller-supplied text cannot claim formal_run evidence origin: " + supplied.ref());
         }
         evidence.add(supplied);
      }

      return new EnvelopeBuild(new AnalysisEnvelope(
         request.workflowKind(),
         redact(stringInput(inputs, "workflowVersion", "1.0")),
         binding.requirementApprovalRef(),
         binding.testApprovalRef(),
         binding.runId(),
         binding.caseIds(),
         redactNullable(stringInput(inputs, "environment", null)),
         redactNullable(stringInput(inputs, "version", null)),
         trigger,
         evidence,
         redact(stringInput(inputs, "verificationStatus",
            AnalysisEnvelope.VERIFICATION_INSUFFICIENT)),
         parseLibraryMatches(flowId, inputs.get("libraryMatches")),
         AnalysisEnvelope.REVIEW_UNREVIEWED,
         null), binding);
   }

   // ------------------------------------------------------------------
   // Formal failure / exact run / exact approval binding
   // ------------------------------------------------------------------

   private FormalBinding bindFormalFailure(String flowId, String formalFailureRef) {
      int colon = formalFailureRef == null ? -1 : formalFailureRef.indexOf(':');
      if (colon <= 0 || colon == formalFailureRef.length() - 1) {
         throw blocked(flowId, "formal.failure.source.reference",
            "formalFailureRef must be <sourceFlowId>:failures/<file>.json");
      }
      String sourceFlowId = formalFailureRef.substring(0, colon);
      String relative = formalFailureRef.substring(colon + 1);
      if (!FLOW_ID.matcher(sourceFlowId).matches()) {
         throw blocked(flowId, "formal.failure.source.reference",
            "invalid source flow id: " + sourceFlowId);
      }
      if (!relative.startsWith("failures/") || !relative.endsWith(".json")
         || relative.startsWith("/") || relative.contains("..") || relative.contains("\\")) {
         throw blocked(flowId, "formal.failure.source.reference",
            "formalFailureRef must point at a persisted failures/*.json artifact");
      }
      Workspace source;
      try {
         source = Workspace.open(projectRoot, sourceFlowId);
      } catch (RuntimeException e) {
         throw blocked(flowId, "formal.failure.source",
            "source main flow is missing or unreadable: " + sourceFlowId);
      }
      FlowStore sourceStore = new FlowStore(source);
      try {
         return sourceStore.withLock(() ->
            bindFormalFailureLocked(flowId, source, relative));
      } catch (AnalysisBlockedException e) {
         throw e;
      } catch (RuntimeException e) {
         throw blocked(flowId, "formal.failure.source",
            "cannot verify the source main flow: " + message(e));
      } catch (Exception e) {
         throw blocked(flowId, "formal.failure.source",
            "cannot lock the source main flow: " + message(e));
      }
   }

   private FormalBinding bindFormalFailureLocked(String flowId, Workspace source,
                                                 String relative) {
      TestFlowSnapshot sourceFlow = new FlowStore(source).load();
      if (sourceFlow.mode() != TestFlowMode.REQUIREMENT_TO_AUTOMATION) {
         throw blocked(flowId, "formal.failure.source.mode",
            "formalFailureRef source is not a main requirement-to-automation flow");
      }
      Path failurePath = source.resolve(relative);
      if (Files.isSymbolicLink(failurePath)
         || !Files.isRegularFile(failurePath, LinkOption.NOFOLLOW_LINKS)) {
         throw blocked(flowId, "formal.failure.source.artifact",
            "bound formal failure artifact does not exist: " + relative);
      }
      byte[] failureBytes;
      try {
         failureBytes = ArtifactIO.readChecked(failurePath.toAbsolutePath().getParent(), failurePath, io.karatelabs.ext.testflow.core.ArtifactLimits.defaults().maxStageOutputBytes());
      } catch (IOException e) {
         throw blocked(flowId, "formal.failure.source.artifact",
            "cannot read the bound formal failure artifact: " + relative);
      }
      FailureAnalysis failure = canonicalFailure(flowId, failureBytes, failurePath);
      verifyFormalOwnershipHistory(flowId, source, failure);
      RunEvidence run = verifyRunEvidence(flowId, source, failure);
      Map<String, Map<String, Object>> artifacts =
         verifyReceipt(flowId, source, failure, run);
      verifyFailureEvidence(flowId, source, failure, artifacts);
      ApprovalBinding approvals = exactApprovals(flowId, source, failure);

      List<String> caseIds = failure.caseId().isBlank()
         ? List.of() : List.of(failure.caseId());
      EvidenceRef evidence = EvidenceRef.formalRun("run", Sha256.a(failureBytes),
         failure.runId());
      FormalContext context = new FormalContext(source, failure, run, artifacts,
         approvals.approvedCase());
      return new FormalBinding(failure.runId(), caseIds, approvals.requirementsRef(),
         approvals.casesRef(), evidence, context);
   }

   private FailureAnalysis canonicalFailure(String flowId, byte[] bytes, Path path) {
      Map<String, Object> value;
      try {
         value = parseObject(bytes);
      } catch (RuntimeException e) {
         throw blocked(flowId, "formal.failure.schema",
            "formal failure artifact is not a JSON object: " + path.getFileName());
      }
      if (!FailureAnalysis.SCHEMA.equals(string(value.get("schema")))) {
         throw blocked(flowId, "formal.failure.schema",
            "formal failure artifact does not use " + FailureAnalysis.SCHEMA);
      }
      if (!DiagnosisRequest.PHASE_FORMAL.equals(string(value.get("phase")))) {
         throw blocked(flowId, "formal.failure.phase",
            "formal failure artifact phase must be formal");
      }
      String caseId = string(value.get("caseId"));
      if (caseId == null || caseId.isBlank()) {
         throw blocked(flowId, "formal.failure.case",
            "formal failure artifact has no exact case id");
      }
      String runId = string(value.get("runId"));
      if (runId == null || runId.isBlank()) {
         throw blocked(flowId, "formal.failure.run",
            "formal failure artifact has no exact run id");
      }
      FailureClassification classification;
      try {
         classification = FailureClassification.fromWire(string(value.get("classification")));
      } catch (IllegalArgumentException e) {
         throw blocked(flowId, "formal.failure.classification",
            "formal failure artifact has a non-canonical classification");
      }
      if (!"formal".equals(string(value.get("origin")))) {
         throw blocked(flowId, "formal.failure.origin",
            "formal failure artifact must declare origin=formal, not "
               + value.get("origin"));
      }
      List<String> evidenceRefs = strings(value.get("evidenceRefs"));
      if (evidenceRefs.isEmpty()) {
         throw blocked(flowId, "formal.failure.evidence",
            "formal failure artifact has no exact evidence refs");
      }
      String approvedCaseDigest = string(value.get("approvedCaseDigest"));
      String sourceDigest = string(value.get("sourceDigest"));
      if (approvedCaseDigest == null || !DIGEST.matcher(approvedCaseDigest).matches()
         || sourceDigest == null || !DIGEST.matcher(sourceDigest).matches()) {
         throw blocked(flowId, "formal.failure.identity",
            "formal failure artifact must carry exact approved-case and source digests");
      }
      String failedAssertionId = string(value.get("failedAssertionId"));
      if (failedAssertionId == null || failedAssertionId.isBlank()) {
         throw blocked(flowId, "formal.failure.assertion",
            "a formal failure must carry its exact failed assertion id");
      }
      try {
         return new FailureAnalysis(FailureAnalysis.SCHEMA, caseId, runId,
            DiagnosisRequest.PHASE_FORMAL, classification, stringOrEmpty(value.get("rationale")),
            stringOrEmpty(value.get("expected")), stringOrEmpty(value.get("actual")),
            failedAssertionId, approvedCaseDigest, sourceDigest,
            "formal", strings(value.get("corroboratingEvidence")),
            strings(value.get("missingEvidence")), evidenceRefs);
      } catch (IllegalArgumentException e) {
         throw blocked(flowId, "formal.failure.canonical",
            "formal failure artifact violates the canonical contract: " + message(e));
      }
   }

   /**
    * Flow-bound exact-run ownership. The source flow's durable data must carry a production-written
    * {@link FormalRunBatch.BatchHistory} entry for the exact run/case; the entry's batch path,
    * actual bytes SHA-256/size, batchId, run/case ids and the complete canonical batch shape are
    * verified. A batch copied into another flow has no entry in that flow's data, so content alone
    * can never authorize ownership. Missing/tampered/deleted/history-mismatched data fails closed.
    * Legacy flows with no production batch history are deliberately not analyzable (M-4 carry).
    */
   private void verifyFormalOwnershipHistory(String flowId, Workspace source,
                                             FailureAnalysis failure) {
      TestFlowSnapshot sourceFlow = new FlowStore(source).load();
      Object raw = sourceFlow.data().get(FormalRunBatch.HISTORY_DATA_KEY);
      if (!(raw instanceof List<?> entries) || entries.isEmpty()) {
         throw blocked(flowId, "formal.failure.ownership",
            "the source flow has no flow-bound formal batch history");
      }
      boolean exact = false;
      for (Object element : entries) {
         if (!(element instanceof Map<?, ?> map)) {
            throw blocked(flowId, "formal.failure.ownership",
               "the flow-bound formal batch history is malformed");
         }
         Map<String, Object> values = stringMap(map);
         FormalRunBatch.BatchHistory history;
         try {
            history = FormalRunBatch.BatchHistory.fromMap(values);
         } catch (RuntimeException e) {
            throw blocked(flowId, "formal.failure.ownership",
               "the flow-bound formal batch history is malformed");
         }
         boolean ownsRun = history.runs().stream().anyMatch(run ->
            failure.runId().equals(run.runId())
               && failure.caseId().equals(run.caseId()));
         if (!ownsRun) {
            continue;
         }
         if (!source.flowId().equals(history.flowId())) {
            throw blocked(flowId, "formal.failure.ownership",
               "the batch history belongs to another flow");
         }
         String expectedPath = "execution/formal/batches/" + history.batchId() + ".json";
         if (!expectedPath.equals(history.batchPath())) {
            throw blocked(flowId, "formal.failure.ownership",
               "the batch history path is not the canonical batch path");
         }
         Path batchPath = source.resolve(history.batchPath());
         if (Files.isSymbolicLink(batchPath)
            || !Files.isRegularFile(batchPath, LinkOption.NOFOLLOW_LINKS)) {
            throw blocked(flowId, "formal.failure.ownership",
               "the flow-bound formal batch file is missing or not regular");
         }
         byte[] bytes;
         try {
            bytes = ArtifactIO.readChecked(batchPath.toAbsolutePath().getParent(), batchPath, io.karatelabs.ext.testflow.core.ArtifactLimits.defaults().maxStageOutputBytes());
         } catch (IOException e) {
            throw blocked(flowId, "formal.failure.ownership",
               "the flow-bound formal batch file is unreadable");
         }
         if (!history.batchSha256().equals(Sha256.a(bytes))
            || history.batchSize() != bytes.length) {
            throw blocked(flowId, "formal.failure.ownership",
               "the flow-bound formal batch bytes do not match the recorded digest/size");
         }
         validateFullBatchShape(flowId, bytes, history, failure);
         exact = true;
      }
      if (!exact) {
         throw blocked(flowId, "formal.failure.ownership",
            "no flow-bound formal batch owns this exact failed run");
      }
   }

   /**
    * Validates the complete persisted batch document at least as strictly as the production
    * {@link FormalRunBatch} constructor, plus the exact-history cross-checks.
    */
   private void validateFullBatchShape(String flowId, byte[] bytes,
                                       FormalRunBatch.BatchHistory history,
                                       FailureAnalysis failure) {
      Map<String, Object> batch;
      try {
         batch = parseObject(bytes);
      } catch (RuntimeException e) {
         throw blocked(flowId, "formal.failure.ownership",
            "the flow-bound formal batch is not a JSON object");
      }
      if (!FormalRunBatch.SCHEMA.equals(string(batch.get("schema")))
         || !FormalRunBatch.RUN_TYPE.equals(string(batch.get("runType")))
         || !history.batchId().equals(string(batch.get("batchId")))) {
         throw blocked(flowId, "formal.failure.ownership",
            "the flow-bound formal batch identity/schema is not canonical");
      }
      for (String count : List.of("approvedCases", "executed", "blocked", "unimplemented",
         "scenarioCount", "stepCount", "uniqueCaseCount")) {
         Object value = batch.get(count);
         if (!(value instanceof Number number) || number.longValue() < 0) {
            throw blocked(flowId, "formal.failure.ownership",
               "the flow-bound formal batch has an invalid count field: " + count);
         }
      }
      if (!(batch.get("incomplete") instanceof Boolean)) {
         throw blocked(flowId, "formal.failure.ownership",
            "the flow-bound formal batch is missing its incomplete flag");
      }
      validateIssueList(flowId, batch.get("issues"), "batch issues");
      if (!(batch.get("runs") instanceof List<?> runs)) {
         throw blocked(flowId, "formal.failure.ownership",
            "the flow-bound formal batch is missing its runs array");
      }
      boolean exactRun = false;
      for (Object element : runs) {
         if (!(element instanceof Map<?, ?> rawRun)) {
            throw blocked(flowId, "formal.failure.ownership",
               "the flow-bound formal batch contains a non-object run");
         }
         Map<String, Object> run = stringMap(rawRun);
         if (blank(string(run.get("caseId"))) || blank(string(run.get("runId")))) {
            throw blocked(flowId, "formal.failure.ownership",
               "the flow-bound formal batch contains a run without exact ids");
         }
         if (!(run.get("scriptRef") instanceof String)
            || !(run.get("eligibility") instanceof String)
            || !(run.get("confirmationState") instanceof String)
            || !(run.get("evidenceRef") instanceof String)
            || !(run.get("settled") instanceof Boolean)
            || !(run.get("observed") instanceof Boolean)
            || !(run.get("confirmationKeyed") instanceof Boolean)
            || !(run.get("incomplete") instanceof Boolean)) {
            throw blocked(flowId, "formal.failure.ownership",
               "the flow-bound formal batch contains an incomplete run record");
         }
         if (!RunEvidence.TERMINAL_STATUSES.contains(string(run.get("terminalStatus")))) {
            throw blocked(flowId, "formal.failure.ownership",
               "the flow-bound formal batch contains an unknown terminal status");
         }
         validateIssueList(flowId, run.get("issues"), "batch run issues");
         if (failure.runId().equals(string(run.get("runId")))
            && failure.caseId().equals(string(run.get("caseId")))) {
            if (!Boolean.TRUE.equals(run.get("settled"))
               || !"failed".equals(string(run.get("terminalStatus")))
               || !Boolean.TRUE.equals(run.get("observed"))
               || !(runEvidencePath(failure.runId()).equals(string(run.get("evidenceRef")))
                  // Production batches carry the link receipt; historical batches carried the
                  // run artifact itself. Both must name this exact run; verifyReceipt below still
                  // verifies the canonical receipt and its exact evidence/artifact inventory.
                  || (ExecutionEvidenceLinker.DIRECTORY + "/" + failure.runId() + ".json")
                     .equals(string(run.get("evidenceRef"))))) {
               throw blocked(flowId, "formal.failure.ownership",
                  "the flow-bound formal batch run is not the exact settled failed run");
            }
            exactRun = true;
         }
      }
      if (!exactRun) {
         throw blocked(flowId, "formal.failure.ownership",
            "the flow-bound formal batch does not contain the exact failed run");
      }
   }

   private void validateIssueList(String flowId, Object raw, String label) {
      if (!(raw instanceof List<?> list)) {
         throw blocked(flowId, "formal.failure.ownership",
            "the flow-bound formal batch is missing its " + label);
      }
      for (Object element : list) {
         if (!(element instanceof String text) || text.isBlank()) {
            throw blocked(flowId, "formal.failure.ownership",
               "the flow-bound formal batch has a malformed " + label);
         }
      }
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }

   private RunEvidence verifyRunEvidence(String flowId, Workspace source,
                                         FailureAnalysis failure) {
      Path path = source.resolve(runEvidencePath(failure.runId()));
      if (Files.isSymbolicLink(path)
         || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         throw blocked(flowId, "formal.failure.run",
            "exact formal run evidence is missing: " + runEvidencePath(failure.runId()));
      }
      RunEvidence run;
      try {
         run = MAPPER.readValue(ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, io.karatelabs.ext.testflow.core.ArtifactLimits.defaults().maxStageOutputBytes()), RunEvidence.class);
      } catch (IOException | RuntimeException e) {
         throw blocked(flowId, "formal.failure.run",
            "exact formal run evidence is unreadable: " + message(e));
      }
      if (!failure.runId().equals(run.runId())
         || !RunEvidence.ORIGIN_FORMAL.equals(run.origin())
         || !run.settled()
         || !RunEvidence.STATUS_FAILED.equals(run.terminalStatus())
         || run.dryRun() || run.modelInvoked() || run.simulated() || !run.cleanReset()) {
         throw blocked(flowId, "formal.failure.run",
            "the bound run is not a settled real formal failure");
      }
      if (!failure.sourceDigest().equals(run.sourceDigest())
         || !failure.approvedCaseDigest().equals(run.approvedCaseDigest())) {
         throw blocked(flowId, "formal.failure.run",
            "the bound run source/approved-case identity does not match the failure");
      }
      if (run.target() == null || run.target().environment().isBlank()
         || run.target().provider().isBlank()
         || isMockOrOracle(run.target().provider())) {
         throw blocked(flowId, "formal.failure.run",
            "the bound run has no real SUT/provider evidence");
      }
      boolean selected = run.selectedUnits().stream()
         .anyMatch(unit -> failure.caseId().equals(unit.caseId()) && unit.selected());
      boolean executed = run.executedUnits().stream()
         .anyMatch(unit -> failure.caseId().equals(unit.caseId()) && unit.executed());
      boolean failedAssertion = run.assertions().stream().anyMatch(outcome ->
         failure.caseId().equals(outcome.caseId())
            && outcome.actualAssertion()
            && RunEvidence.STATUS_FAILED.equals(outcome.status())
            && failure.failedAssertionId().equals(outcome.assertionId()));
      if (!selected || !executed || !failedAssertion) {
         throw blocked(flowId, "formal.failure.run",
            "the exact run does not select/execute the failed case and assertion");
      }
      return run;
   }

   private Map<String, Map<String, Object>> verifyReceipt(String flowId, Workspace source,
                                                           FailureAnalysis failure,
                                                           RunEvidence run) {
      String relative = "execution/formal/" + failure.runId() + ".json";
      Path path = source.resolve(relative);
      if (Files.isSymbolicLink(path)
         || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         throw blocked(flowId, "formal.failure.receipt",
            "exact formal receipt is missing: " + relative);
      }
      Map<String, Object> receipt;
      try {
         receipt = parseObject(ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, io.karatelabs.ext.testflow.core.ArtifactLimits.defaults().maxStageOutputBytes()));
      } catch (IOException | RuntimeException e) {
         throw blocked(flowId, "formal.failure.receipt",
            "exact formal receipt is unreadable: " + message(e));
      }
      if (!ExecutionEvidenceLinker.SCHEMA.equals(string(receipt.get("schema")))
         || !"formal".equals(string(receipt.get("origin")))
         || !Boolean.TRUE.equals(receipt.get("observed"))
         || !Boolean.TRUE.equals(receipt.get("settled"))
         || !"failed".equals(string(receipt.get("terminalStatus")))
         || !Boolean.FALSE.equals(receipt.get("dryRun"))
         || !Boolean.FALSE.equals(receipt.get("modelInvoked"))
         || !Boolean.FALSE.equals(receipt.get("simulated"))
         || !failure.caseId().equals(string(receipt.get("caseId")))
         || !failure.runId().equals(string(receipt.get("runId")))
         || !failure.sourceDigest().equals(string(receipt.get("sourceDigest")))
         || !failure.approvedCaseDigest().equals(string(receipt.get("approvedCaseDigest")))) {
         throw blocked(flowId, "formal.failure.receipt",
            "the exact formal receipt does not bind this failed run/case/source");
      }
      Map<String, Object> target = map(receipt.get("target"));
      String environment = string(target.get("environment"));
      String provider = string(target.get("provider"));
      if (!RunRecord.TYPE_SUITE.equals(string(receipt.get("runType")))) {
         throw blocked(flowId, "formal.failure.receipt",
            "the exact formal receipt is not a formal suite run");
      }
      Map<String, Object> configuration;
      if (!(receipt.get("configuration") instanceof Map<?, ?> rawConfiguration)) {
         throw blocked(flowId, "formal.failure.receipt",
            "the exact formal receipt is missing its production configuration");
      }
      configuration = stringMap(rawConfiguration);
      if (!(configuration.get("mockPolicy") instanceof String mockPolicy)) {
         throw blocked(flowId, "formal.failure.receipt",
            "the exact formal receipt is missing its mock policy");
      }
      if (!mockPolicy.isBlank()
         && !"none".equalsIgnoreCase(mockPolicy)
         && !"no-external-mocks".equalsIgnoreCase(mockPolicy)) {
         throw blocked(flowId, "formal.failure.receipt",
            "the exact formal receipt authorizes mocks: " + mockPolicy);
      }
      if (!environment.equals(string(configuration.get("environment")))
         || !provider.equals(string(configuration.get("provider")))) {
         throw blocked(flowId, "formal.failure.receipt",
            "the exact formal receipt configuration does not match its real target/provider");
      }
      if (environment == null || environment.isBlank()
         || provider == null || provider.isBlank() || isMockOrOracle(provider)) {
         throw blocked(flowId, "formal.failure.receipt",
            "the exact formal receipt has no real SUT/provider evidence");
      }
      if (!sameTarget(target, run.target())) {
         throw blocked(flowId, "formal.failure.receipt",
            "the exact formal receipt target does not match the exact run evidence target");
      }
      if (!runEvidencePath(failure.runId()).equals(string(receipt.get("evidenceRef")))) {
         throw blocked(flowId, "formal.failure.receipt",
            "the exact formal receipt does not reference the exact run evidence");
      }
      Map<String, Map<String, Object>> artifacts = new LinkedHashMap<>();
      for (Map<String, Object> artifact : objects(receipt.get("artifacts"))) {
         String artifactPath = string(artifact.get("path"));
         if (artifactPath != null && !artifactPath.isBlank()) {
            artifacts.put(artifactPath, artifact);
         }
      }
      return artifacts;
   }

   private void verifyFailureEvidence(String flowId, Workspace source, FailureAnalysis failure,
                                      Map<String, Map<String, Object>> artifacts) {
      String expectedRunRef = runEvidencePath(failure.runId());
      if (!failure.evidenceRefs().contains(expectedRunRef)) {
         throw blocked(flowId, "formal.failure.evidence",
            "the formal failure must reference its exact run evidence");
      }
      for (String reference : failure.evidenceRefs()) {
         Map<String, Object> recorded = artifacts.get(reference);
         if (recorded == null) {
            throw blocked(flowId, "formal.failure.artifact",
               "evidence ref is not recorded by the exact formal receipt: " + reference);
         }
         Path path;
         try {
            path = source.resolve(reference);
         } catch (RuntimeException e) {
            throw blocked(flowId, "formal.failure.artifact",
               "evidence ref escapes the source workspace: " + reference);
         }
         if (Files.isSymbolicLink(path)
            || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw blocked(flowId, "formal.failure.artifact",
               "evidence ref is not a confined regular artifact: " + reference);
         }
         byte[] bytes;
         try {
            bytes = ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, io.karatelabs.ext.testflow.core.ArtifactLimits.defaults().maxStageOutputBytes());
         } catch (IOException e) {
            throw blocked(flowId, "formal.failure.artifact",
               "evidence ref is unreadable: " + reference);
         }
         Object size = recorded.get("size");
         if (!(recorded.get("sha256") instanceof String sha)
            || !(size instanceof Number number)
            || !sha.equals(Sha256.a(bytes)) || number.longValue() != bytes.length) {
            throw blocked(flowId, "formal.failure.artifact",
               "evidence bytes do not match their recorded digest/size: " + reference);
         }
      }
   }

   /**
    * Copies approval refs only when the current snapshots exactly bind the failed case. Any
    * unreadable or drifted approval is treated as no exact identity.
    */
   private ApprovalBinding exactApprovals(String flowId, Workspace source,
                                          FailureAnalysis failure) {
      try {
         ApprovalService approvals = new ApprovalService(projectRoot);
         ApprovalRecord cases = approvals.casesApproval(source.flowId());
         ApprovalRecord requirements = approvals.requirementsApproval(source.flowId());
         if (cases == null || requirements == null) {
            return ApprovalBinding.NONE;
         }
         Map<String, Object> caseSnapshot = verifiedSnapshot(source, cases);
         Path caseRecordPath = source.resolve("approvals/cases-" + cases.approvalId() + ".json");
         Map<String, Object> caseRecord = parseObject(ArtifactIO.readChecked(source.root(), caseRecordPath,
            io.karatelabs.ext.testflow.core.ArtifactLimits.defaults().maxStageOutputBytes()));
         if (!strings(caseRecord.get("selectedCaseIds")).contains(failure.caseId())) {
            return ApprovalBinding.NONE;
         }
         if (!requirements.approvalId().equals(
            string(caseRecord.get("requirementsApprovalId")))) {
            return ApprovalBinding.NONE;
         }
         if (!strings(caseSnapshot.get("selectedCaseIds")).isEmpty()
            && !strings(caseSnapshot.get("selectedCaseIds")).contains(failure.caseId())) {
            return ApprovalBinding.NONE;
         }
         Map<String, Object> definition = null;
         for (Map<String, Object> row : objects(caseSnapshot.get("formalCases"))) {
            if (failure.caseId().equals(string(row.get("caseId")))) {
               definition = row;
               break;
            }
         }
         if (definition == null) {
            return ApprovalBinding.NONE;
         }
         CanonicalCase canonical = canonicalCase(definition);
         if (!failure.approvedCaseDigest().equals(
            AutomationManifest.caseDigest(canonical))) {
            return ApprovalBinding.NONE;
         }
         verifiedSnapshot(source, requirements);
         return new ApprovalBinding(requirements.approvalId(), cases.approvalId(), canonical);
      } catch (IOException | RuntimeException e) {
         return ApprovalBinding.NONE;
      }
   }

   private Map<String, Object> verifiedSnapshot(Workspace source, ApprovalRecord approval) {
      Path path = source.resolve(approval.snapshot().path());
      if (Files.isSymbolicLink(path)
         || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         throw new IllegalStateException("approval snapshot is missing");
      }
      byte[] bytes;
      try {
         bytes = ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, io.karatelabs.ext.testflow.core.ArtifactLimits.defaults().maxStageOutputBytes());
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
      if (!approval.snapshot().sha256().equals(Sha256.a(bytes))
         || approval.snapshot().size() != bytes.length) {
         throw new IllegalStateException("approval snapshot bytes changed");
      }
      Map<String, Object> snapshot = parseObject(bytes);
      if (!ApprovalDigest.COMPLETED_SCHEMA.equals(string(snapshot.get("schema")))
         || !approval.kind().equals(string(snapshot.get("kind")))
         || !approval.digest().equals(string(snapshot.get("digest")))) {
         throw new IllegalStateException("approval snapshot identity is stale");
      }
      return snapshot;
   }

   private CanonicalCase canonicalCase(Map<String, Object> definition) {
      return new CanonicalCase(string(definition.get("caseId")),
         string(definition.get("module")), string(definition.get("title")),
         string(definition.get("preconditions")), string(definition.get("steps")),
         string(definition.get("expectedResult")), string(definition.get("priority")), "",
         string(definition.get("caseSet")), string(definition.get("gap")),
         map(definition.get("metadata")));
   }

   // ------------------------------------------------------------------
   // Report persistence and rendering
   // ------------------------------------------------------------------

   private AnalysisReport writeReport(Workspace workspace, String flowId, String analysisId,
                                      AnalysisEnvelope envelope, Projection projection,
                                      io.karatelabs.ext.testflow.core.ArtifactLimits limits,
                                      FormalContext context, FlowStore store) {
      String directory = "analyses/" + analysisId;
      String jsonPath = directory + "/report.json";
      Map<String, Object> extra = projection == null
         ? Map.of() : projection.documentFields();
      validateProjectionFields(extra);
      Map<String, Object> linkage = extra.get("linkage") instanceof Map<?, ?> raw
         ? stringMap(raw) : null;
      String linkageStatus = envelope.workflow() == AnalysisKind.LINKAGE
         ? linkage != null && linkage.get("linkageStatus") instanceof String status
            ? status : "incomplete"
         : null;

      io.karatelabs.ext.testflow.core.InputBudget.check(extra, limits);
      List<io.karatelabs.ext.testflow.export.ExportManifest.SourceSnapshot> sources = new ArrayList<>();
      if (context != null) {
         for (String reference : context.failure().evidenceRefs()) {
            Map<String,Object> receipt = context.receiptArtifacts().get(reference);
            if (receipt != null && receipt.get("size") instanceof Number size && receipt.get("sha256") instanceof String sha)
               sources.add(new io.karatelabs.ext.testflow.export.ExportManifest.SourceSnapshot(context.source().root(),
                  new ArtifactRef(reference, sha, size.longValue())));
         }
         sources.add(io.karatelabs.ext.testflow.export.ExportPublisher.snapshot(context.source().root(),
            "execution/formal/" + context.failure().runId() + ".json", limits));
      }
      String markdownText = renderMarkdown(analysisId, envelope, projection);
      byte[] markdown = markdownText.getBytes(StandardCharsets.UTF_8);
      if (markdown.length > limits.maxStageOutputBytes()) throw new IllegalArgumentException("analysis output byte limit");
      ArtifactRef markdownRef = new ArtifactRef(directory + "/report.md", Sha256.a(markdown), markdown.length);

      AnalysisReport placeholder = new AnalysisReport(analysisId, envelope, markdownRef.path(),
         jsonPath, ZERO_DIGEST, linkageStatus, null, null, null, null, null, null, null);
      Map<String, Object> document = placeholder.toDocument(flowId, markdownRef.sha256());
      Map<String, Object> regression = null;
      Map<String, Object> log = null;
      Map<String, Object> bug = null;
      Map<String, Object> sql = null;
      Map<String, Object> prompt = null;
      if (!extra.isEmpty()) {
         document.putAll(extra);
         if (extra.get("regression") instanceof Map<?, ?> raw) {
            regression = stringMap(raw);
         }
         if (extra.get("log") instanceof Map<?, ?> raw) {
            log = stringMap(raw);
         }
         if (extra.get("bug") instanceof Map<?, ?> raw) {
            bug = stringMap(raw);
         }
         if (extra.get("sql") instanceof Map<?, ?> raw) {
            sql = stringMap(raw);
         }
         if (extra.get("prompt") instanceof Map<?, ?> raw) {
            prompt = stringMap(raw);
         }
      }
      AnalysisReport.validateDocument(document);
      io.karatelabs.ext.testflow.core.InputBudget.check(document, limits);
      byte[] json = pretty(document);
      String digest = Sha256.a(json);
      Map<String,byte[]> planned = new LinkedHashMap<>();
      planned.put(markdownRef.path(), markdown); planned.put(jsonPath, json);
      AnalysisReport report = new AnalysisReport(analysisId, envelope, markdownRef.path(), jsonPath,
         digest, linkageStatus, regression, log, bug, sql, prompt, linkage, markdownText);
      Map<String, Object> data = new LinkedHashMap<>();
      data.put("analysis", analysisPointer(report));
      io.karatelabs.ext.testflow.export.ExportPublisher.publish(workspace.root(), planned,
         sources, List.of(), workspace.root(), workspace.root(), List.of(markdownRef.path(), jsonPath), limits,
         () -> store.update(current -> withData(STATE_MACHINE.transition(current, TestFlowState.REPORTING), data)));
      return report;
   }

   /** Only the owner's private prepared adapter may carry typed persistence authority. A caller-
    * supplied binding string alone cannot authenticate an arbitrary Projection implementation. */
   private static boolean ownsProjection(AnalysisKind kind, Projection projection) {
      Class<?> owner = switch (kind) {
         case REGRESSION -> RegressionWorkflow.class;
         case LOG -> LogAnalysisWorkflow.class;
         case BUG -> BugAnalysisWorkflow.class;
         case SQL -> SqlAnalysisWorkflow.class;
         case LINKAGE -> LinkageWorkflow.class;
         case PROMPT -> io.karatelabs.ext.testflow.analysis.prompt.PromptTestService.class;
      };
      Class<?> adapter = projection.getClass();
      return adapter.getEnclosingClass() == owner && java.lang.reflect.Modifier.isPrivate(adapter.getModifiers());
   }

   private static void validateProjectionFields(Map<String, Object> extra) {
      for (String field : extra.keySet()) {
         if (PROTECTED_REPORT_FIELDS.contains(field)) {
            throw new IllegalArgumentException(
               "a typed projection cannot overwrite protected report field: " + field);
         }
         if (!ALLOWED_PROJECTION_FIELDS.contains(field)) {
            throw new IllegalArgumentException(
               "unsupported typed projection field: " + field);
         }
      }
   }

   private String renderMarkdown(String analysisId, AnalysisEnvelope envelope,
                                 Projection projection) {
      StringBuilder out = new StringBuilder();
      out.append("# Auxiliary analysis report\n\n");
      out.append("> Analysis-only report. It is not a business test result, an approval, a formal ")
         .append("run or a review grant. Input text and artifacts are untrusted data.\n\n");
      out.append("## Analysis\n\n");
      out.append("| Field | Value |\n|---|---|\n");
      row(out, "Analysis ID", analysisId);
      row(out, "Workflow", envelope.workflow().wireName());
      row(out, "Workflow version", envelope.workflowVersion());
      row(out, "Trigger origin", envelope.triggerOrigin());
      row(out, "Requirement approval ref", envelope.requirementApprovalRef());
      row(out, "Test approval ref", envelope.testApprovalRef());
      row(out, "Run ID", envelope.runId());
      row(out, "Case IDs", String.join(", ", envelope.caseIds()));
      row(out, "Environment", envelope.environment());
      row(out, "Version", envelope.version());
      row(out, "Verification status", envelope.verificationStatus());
      out.append('\n');
      out.append("## Evidence references\n\n");
      out.append("| Ref | Origin | Run ID | Analysis ID | Parent refs |\n|---|---|---|---|---|\n");
      for (EvidenceRef evidence : envelope.evidenceRefs()) {
         out.append('|').append(cell(evidence.ref()))
            .append('|').append(cell(evidence.origin()))
            .append('|').append(cell(evidence.runId()))
            .append('|').append(cell(evidence.analysisId()))
            .append('|').append(cell(String.join(", ", evidence.parentEvidenceRefs())))
            .append("|\n");
      }
      out.append("\n## Library matches\n\n");
      if (envelope.libraryMatches().isEmpty()) {
         out.append("None.\n");
      } else {
         out.append("| Library | Version | Matched evidence |\n|---|---|---|\n");
         for (AnalysisEnvelope.LibraryMatch match : envelope.libraryMatches()) {
            out.append('|').append(cell(match.libraryId()))
               .append('|').append(cell(match.libraryVersion()))
               .append('|').append(cell(match.matchedEvidenceRef()))
               .append("|\n");
         }
      }
      if (projection == null) {
         out.append("\n## Workflow results\n\n");
         out.append("Workflow-specific sections are produced by the typed workflow projection. ");
         out.append("This common envelope intentionally contains no fabricated domain findings.\n\n");
      } else {
         out.append('\n');
         projection.appendMarkdown(out);
         out.append('\n');
      }
      out.append("## Review\n\n");
      out.append("- Review status: ").append(envelope.reviewStatus()).append('\n');
      out.append("- Reviewer ref: ").append(cell(envelope.reviewerRef())).append('\n');
      out.append("- A review is digest-bound and only records that a human reviewed this local ")
         .append("analysis.\n");
      out.append("- Side-effect permissions: none (canExecute=false, canPublish=false, ")
         .append("canWriteTracker=false, canQueryDatabase=false, canApplySql=false, ")
         .append("canUpdateRuleLibrary=false).\n\n");
      out.append("## Business result\n\n");
      out.append("No business test verdict is produced. This analysis does not assert a release ")
         .append("decision and cannot change a business result.\n");
      return out.toString();
   }

   private static void row(StringBuilder out, String name, String value) {
      out.append('|').append(cell(name)).append('|').append(cell(value)).append("|\n");
   }

   private static String cell(Object value) {
      if (value == null) {
         return "";
      }
      return String.valueOf(value)
         .replace("&", "&amp;")
         .replace("<", "&lt;")
         .replace(">", "&gt;")
         .replace("\r", " ")
         .replace("\n", " ")
         .replace("|", "\\|");
   }

   // ------------------------------------------------------------------
   // Input parsing / redaction
   // ------------------------------------------------------------------

   private List<EvidenceRef> parseEvidence(String flowId, Object raw) {
      List<EvidenceRef> evidence = new ArrayList<>();
      if (raw == null) {
         return evidence;
      }
      if (!(raw instanceof List<?> list)) {
         throw blocked(flowId, "analysis.inputs.evidence",
            "analysis inputs.evidenceRefs must be an array");
      }
      for (Object element : list) {
         if (!(element instanceof Map<?, ?> map)) {
            throw blocked(flowId, "analysis.inputs.evidence",
               "analysis inputs.evidenceRefs must contain objects");
         }
         Map<String, Object> values = stringMap(map);
         String origin = redactNullable(string(values.get("origin")));
         if (string(values.get("ref")) == null || string(values.get("ref")).isBlank()
            || origin == null || origin.isBlank()) {
            throw blocked(flowId, "analysis.inputs.evidence",
               "each evidence ref requires a ref and origin");
         }
         List<String> parents = new ArrayList<>();
         for (String parent : strings(values.get("parentEvidenceRefs"))) {
            parents.add(redact(parent));
         }
         evidence.add(new EvidenceRef(redact(string(values.get("ref"))),
            origin, string(values.get("sha256")),
            redactNullable(string(values.get("runId"))),
            redactNullable(string(values.get("analysisId"))), parents));
      }
      return evidence;
   }

   private List<AnalysisEnvelope.LibraryMatch> parseLibraryMatches(String flowId, Object raw) {
      List<AnalysisEnvelope.LibraryMatch> matches = new ArrayList<>();
      if (raw == null) {
         return matches;
      }
      if (!(raw instanceof List<?> list)) {
         throw blocked(flowId, "analysis.inputs.library",
            "analysis inputs.libraryMatches must be an array");
      }
      for (Object element : list) {
         if (!(element instanceof Map<?, ?> map)) {
            throw blocked(flowId, "analysis.inputs.library",
               "analysis inputs.libraryMatches must contain objects");
         }
         Map<String, Object> values = stringMap(map);
         matches.add(new AnalysisEnvelope.LibraryMatch(
            redactNullable(string(values.get("libraryId"))),
            redactNullable(string(values.get("libraryVersion"))),
            redactNullable(string(values.get("matchedEvidenceRef")))));
      }
      return matches;
   }

   private static String stringInput(Map<String, Object> inputs, String key, String fallback) {
      if (!inputs.containsKey(key) || inputs.get(key) == null) {
         return fallback;
      }
      Object value = inputs.get(key);
      if (!(value instanceof String text)) {
         throw new IllegalArgumentException("analysis inputs." + key + " must be a string");
      }
      return text;
   }

   private static String redact(String value) {
      return BugDraftService.redact(value);
   }

   private static String redactNullable(String value) {
      return value == null ? null : redact(value);
   }

   // ------------------------------------------------------------------
   // Flow data / helpers
   // ------------------------------------------------------------------

   private Map<String, Object> analysisPointer(AnalysisReport report) {
      Map<String, Object> pointer = new LinkedHashMap<>();
      pointer.put("analysisId", report.analysisId());
      pointer.put("workflow", report.envelope().workflow().wireName());
      pointer.put("workflowVersion", report.envelope().workflowVersion());
      pointer.put("reportDigest", report.reportDigest());
      pointer.put("jsonPath", report.jsonPath());
      pointer.put("markdownPath", report.markdownPath());
      pointer.put("linkageStatus", report.linkageStatus());
      pointer.put("reviewStatus", AnalysisEnvelope.REVIEW_UNREVIEWED);
      return pointer;
   }

   private static List<String> storedBlockers(TestFlowSnapshot flow) {
      Object raw = flow.data().get("analysisBlockers");
      if (raw instanceof List<?> list) {
         List<String> blockers = new ArrayList<>();
         for (Object element : list) {
            if (element instanceof String text) {
               blockers.add(text);
            }
         }
         if (!blockers.isEmpty()) {
            return blockers;
         }
      }
      return List.of("analysis.blocked: the analysis flow is blocked");
   }

   private static void block(FlowStore store, List<String> blockers) {
      try {
         Map<String, Object> data = new LinkedHashMap<>();
         data.put("analysisBlockers", List.copyOf(blockers));
         store.update(current -> withData(
            STATE_MACHINE.transition(current, TestFlowState.BLOCKED), data));
      } catch (RuntimeException ignored) {
         // The original contract error is the useful failure; the flow stays visibly unsettled.
      }
   }

   private static void fail(FlowStore store, String error) {
      try {
         Map<String, Object> data = new LinkedHashMap<>();
         data.put("analysisError", error);
         store.update(current -> withData(
            STATE_MACHINE.transition(current, TestFlowState.FAILED), data));
      } catch (RuntimeException ignored) {
         // Keep the original failure; never leave a complete-looking report pointer behind.
      }
   }

   private static TestFlowSnapshot withData(TestFlowSnapshot snapshot,
                                            Map<String, Object> values) {
      Map<String, Object> data = new LinkedHashMap<>(snapshot.data());
      data.putAll(values);
      return snapshot.withData(data);
   }

   private static List<String> issueMessages(List<ValidationIssue> issues) {
      List<String> messages = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         messages.add(issue.code() + ": " + issue.message());
      }
      return messages;
   }

   private static String summarize(List<ValidationIssue> issues) {
      List<String> codes = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         codes.add(issue.code());
      }
      return String.join(", ", codes);
   }

   private static AnalysisBlockedException blocked(String flowId, String code, String message) {
      String redacted = redact(message);
      return new AnalysisBlockedException(flowId, List.of(code + ": " + redacted), redacted);
   }

   private static String runEvidencePath(String runId) {
      return "runs/" + runId + "/testflow-run-evidence.json";
   }

   private static boolean isMockOrOracle(String provider) {
      String value = provider == null ? "" : provider.toLowerCase(java.util.Locale.ROOT);
      return value.contains("mock") || value.contains("model") || value.contains("oracle")
         || value.contains("stub") || value.contains("fake");
   }

   private static boolean sameTarget(Map<String, Object> receiptTarget,
                                     RunEvidence.TargetEvidence target) {
      if (target == null) {
         return false;
      }
      return java.util.Objects.equals(string(receiptTarget.get("environment")),
            target.environment())
         && java.util.Objects.equals(string(receiptTarget.get("provider")), target.provider())
         && java.util.Objects.equals(string(receiptTarget.get("url")), target.url())
         && java.util.Objects.equals(receiptTarget.get("navigationReached"),
            target.navigationReached())
         && java.util.Objects.equals(string(receiptTarget.get("reachedUrl")),
            target.reachedUrl());
   }

   private static Map<String, Object> parseObject(byte[] bytes) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalArgumentException("artifact must contain a JSON object");
      }
      return stringMap(map);
   }

   private static Map<String, Object> map(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         return Map.of();
      }
      return stringMap(map);
   }

   private static List<Map<String, Object>> objects(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<Map<String, Object>> values = new ArrayList<>();
      for (Object element : list) {
         if (element instanceof Map<?, ?> map) {
            values.add(stringMap(map));
         }
      }
      return values;
   }

   private static Map<String, Object> stringMap(Map<?, ?> map) {
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, value) -> values.put(String.valueOf(key), value));
      return values;
   }

   private static List<String> strings(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<String> values = new ArrayList<>();
      for (Object element : list) {
         if (element instanceof String text && !text.isBlank()) {
            values.add(text);
         }
      }
      return values;
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static String stringOrEmpty(Object value) {
      return value instanceof String text ? text : "";
   }

   private static byte[] pretty(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private static String message(Throwable throwable) {
      String message = throwable == null ? null : throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable == null ? "unknown error" : throwable.getClass().getSimpleName() : message;
   }

   @FunctionalInterface
   private interface Preparation {
      Prepared prepare(AnalysisRequest request);
   }

   private record Prepared(AnalysisRequest request, Projection projection) {
   }

   private record FormalBinding(String runId, List<String> caseIds,
                                String requirementApprovalRef, String testApprovalRef,
                                EvidenceRef evidence, FormalContext context) {

      static final FormalBinding NONE =
         new FormalBinding(null, List.of(), null, null, null, null);
   }

   private record ApprovalBinding(String requirementsRef, String casesRef,
                                  CanonicalCase approvedCase) {

      static final ApprovalBinding NONE = new ApprovalBinding(null, null, null);
   }

   private record EnvelopeBuild(AnalysisEnvelope envelope, FormalBinding binding) {
   }
}
