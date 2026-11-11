package io.karatelabs.ext.testflow.core;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.clarification.ClarificationReport;
import io.karatelabs.ext.testflow.design.AuditRequest;
import io.karatelabs.ext.testflow.design.CaseAudit;
import io.karatelabs.ext.testflow.design.CaseAuditService;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import io.karatelabs.ext.testflow.design.DesignAttemptArchive;
import io.karatelabs.ext.testflow.intake.EvidenceManifest;
import io.karatelabs.ext.testflow.intake.ImageInspectionLedger;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/**
 * External R gate: immutable requirements approval, digest verification and invalidation.
 *
 * <p>An approval is written only by this control-surface service. It requires closed P0 questions,
 * an admissible clarification, trustworthy Task 3 image-delivery proof for every readable
 * required image, explicit acceptance of remaining P1/P2 risks and exclusions, a non-L0
 * requirements definition, a matching expected digest and an external actor/origin. Stage and
 * model text cannot reach this API.</p>
 */
public final class ApprovalService {

   private static final Pattern FLOW_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Pattern APPROVAL_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Set<String> GENERATING_RESULTS = Set.of("可开测", "有条件开测");
   private static final Set<String> GAP_STATES = Set.of(
      "remote", "missing", "unsupported", "unreadable", "oversized");
   private static final Set<String> READABLE_STATES = Set.of(
      "pending_inspection", "inspected");
   private static final Set<String> INTERNAL_ACTORS = Set.of(
      "stage", "model", "llm", "agent", "system", "document", "flow");
   private static final Set<String> INTERNAL_ORIGINS = Set.of(
      "stage", "model", "llm", "agent", "system", "document", "flow");
   private static final Pattern ORIGIN = Pattern.compile("[A-Za-z][A-Za-z0-9_-]{1,31}");

   public static final String T_DEFINITION_SCHEMA = "karate-test-flow-t-definition/v1";
   private static final String CANONICAL_CASES_PATH = "design/canonical-cases.json";
   private static final String CASE_AUDIT_PATH = "design/case-audit.json";
   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private final Path projectRoot;
   private final TestFlowStateMachine stateMachine = new TestFlowStateMachine();

   public ApprovalService(Path projectRoot) {
      Objects.requireNonNull(projectRoot, "projectRoot");
      Path absolute = projectRoot.toAbsolutePath().normalize();
      if (!Files.isDirectory(absolute)) {
         throw new IllegalStateException("project root is not a directory: " + absolute);
      }
      this.projectRoot = absolute;
   }

   public ApprovalService(Workspace workspace) {
      this(Objects.requireNonNull(workspace, "workspace").projectRoot());
   }

   public static ApprovalService at(Path projectRoot) {
      return new ApprovalService(projectRoot);
   }

   public Path projectRoot() {
      return projectRoot;
   }

   /**
    * Approves the exact current requirements definition. A stale expected digest, a closed-gate
    * violation or an internal actor/origin fails before any approval artifact is written.
    */
   public ApprovalRecord approveRequirements(String flowId, ApprovalRequest request)
      throws ApprovalRequiredException {
      validateFlowId(flowId);
      Objects.requireNonNull(request, "request");
      Workspace workspace = Workspace.open(projectRoot, flowId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> approveLocked(workspace, store, request));
      } catch (ApprovalRequiredException e) {
         throw e;
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("requirements approval failed", e);
      }
   }

   public String currentRequirementsDigest(String flowId) {
      validateFlowId(flowId);
      Workspace workspace = Workspace.open(projectRoot, flowId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() ->
            currentRequirementsDigest(workspace, requirementsApproval(flowId)));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("cannot compute requirements digest", e);
      }
   }

   private String currentRequirementsDigest(Workspace workspace, ApprovalRecord approval) {
      return ApprovalDigest.requirements(workspace,
         promptRequirementScope(workspace, approval)).digest();
   }

   /**
    * Scoped R digest preview for an external approver: the exact digest including the optional
    * Prompt scope. Nothing is written and no state transitions; {@link #approveRequirements}
    * recomputes through the same path.
    */
   public String proposedRequirementsDigest(String flowId,
                                             PromptRequirementScope promptScope) {
      validateFlowId(flowId);
      Workspace workspace = Workspace.open(projectRoot, flowId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> ApprovalDigest.requirements(workspace, promptScope).digest());
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("cannot compute the scoped requirements digest", e);
      }
   }

   /**
    * Non-locking current R digest for callers that already hold the flow lock. It derives the
    * optional Prompt scope from the currently persisted R approval so the digest remains exactly
    * the digest the human approved.
    */
   public String currentRequirementsDigestReadOnly(Workspace workspace) {
      Objects.requireNonNull(workspace, "workspace");
      return currentRequirementsDigest(workspace,
         requirementsApproval(workspace.flowId()));
   }

   /** Non-locking current R blockers including the persisted optional Prompt scope. */
   public List<String> currentRequirementsBlockersReadOnly(Workspace workspace) {
      Objects.requireNonNull(workspace, "workspace");
      return ApprovalDigest.requirements(workspace,
         promptRequirementScope(workspace, requirementsApproval(workspace.flowId()))).blockers();
   }

   /**
    * Approves the exact T definition the human reviewed: the current R snapshot, every formal and
    * candidate case (including nonempty gaps), the audit and all non-blocking finding dispositions,
    * the explicitly selected formal case IDs and the immutable execution policy.
    */
   public ApprovalRecord approveCases(String flowId, CaseApprovalRequest request)
      throws ApprovalRequiredException {
      validateFlowId(flowId);
      Objects.requireNonNull(request, "request");
      Workspace workspace = Workspace.open(projectRoot, flowId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> approveCasesLocked(workspace, store, request));
      } catch (ApprovalRequiredException | IllegalArgumentException e) {
         throw e;
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("case approval failed", e);
      }
   }

   /**
    * Side-effect-free T proposal preview: computes the exact definition digest an external human
    * would approve for the given formal selection and execution policy. Nothing is written and no
    * state transitions; {@link #approveCases} recomputes through the same path.
    */
   public String currentCasesDigest(String flowId, List<String> selectedCaseIds,
                                    CaseApprovalRequest.ExecutionPolicy executionPolicy)
      throws ApprovalRequiredException {
      return currentCasesDigest(flowId, selectedCaseIds, executionPolicy, null);
   }

   /**
    * Same preview including an optional Prompt-test scope so the external T approver can pin the
    * exact matrix/provider/model/independent-run count/budget digest.
    */
   public String currentCasesDigest(String flowId, List<String> selectedCaseIds,
                                    CaseApprovalRequest.ExecutionPolicy executionPolicy,
                                    PromptTestScope promptScope)
      throws ApprovalRequiredException {
      validateFlowId(flowId);
      Objects.requireNonNull(selectedCaseIds, "selectedCaseIds");
      Objects.requireNonNull(executionPolicy, "executionPolicy");
      Workspace workspace = Workspace.open(projectRoot, flowId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> buildTDefinition(workspace, selectedCaseIds,
            executionPolicy, promptScope).digest());
      } catch (ApprovalRequiredException | IllegalArgumentException e) {
         throw e;
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("cannot compute case approval digest", e);
      }
   }

   /**
    * Returns the case approval currently recorded for the flow, or {@code null} when none exists
    * or the persisted record is unreadable. Missing/corrupt records fail closed.
    */
   public ApprovalRecord casesApproval(String flowId) {
      validateFlowId(flowId);
      Workspace workspace = Workspace.open(projectRoot, flowId);
      TestFlowSnapshot flow = new FlowStore(workspace).load();
      return persistedApproval(workspace, flow, "casesApproval", "cases");
   }

   /**
    * Returns the approval currently recorded for the flow, or {@code null} when none exists or
    * the persisted record cannot be read. Missing/corrupt records fail closed: they are never
    * treated as an approval.
    */
   public ApprovalRecord requirementsApproval(String flowId) {
      validateFlowId(flowId);
      Workspace workspace = Workspace.open(projectRoot, flowId);
      TestFlowSnapshot flow = new FlowStore(workspace).load();
      return persistedApproval(workspace, flow, "requirementsApproval", "requirements");
   }

   private ApprovalRecord persistedApproval(Workspace workspace, TestFlowSnapshot flow,
                                            String dataKey, String fileKind) {
      Object raw = flow.data().get(dataKey);
      if (!(raw instanceof Map<?, ?> map)) {
         return null;
      }
      Object approvalId = map.get("approvalId");
      if (!(approvalId instanceof String id) || !APPROVAL_ID.matcher(id).matches()) {
         return null;
      }
      Path recordPath = workspace.resolve("approvals/" + fileKind + "-" + id + ".json");
      if (!Files.isRegularFile(recordPath)) {
         return null;
      }
      try {
         Map<String, Object> record = parseObject(Files.readAllBytes(recordPath), recordPath);
         return approvalRecord(record);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read approval record: " + recordPath, e);
      } catch (RuntimeException e) {
         return null;
      }
   }

   /**
    * Verifies that the supplied approval still matches the persisted record, snapshot bytes and
    * current definition. A stale approval is invalidated through the state machine (returning the
    * flow to {@code CLARIFYING}); repeated checks are idempotent.
    */
   public boolean isCurrent(ApprovalRecord approval) {
      Objects.requireNonNull(approval, "approval");
      if (ApprovalRecord.KIND_CASES.equals(approval.kind())) {
         return isCurrentCases(approval);
      }
      String flowId = flowIdFor(approval.approvalId(), "requirements");
      if (flowId == null) {
         return false;
      }
      Workspace workspace = Workspace.open(projectRoot, flowId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> isCurrentLocked(workspace, store, approval));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("cannot verify approval currency", e);
      }
   }

   /**
    * T currency is a pure check. Unlike R, it does not mutate the flow: {@code resume} owns the
    * invalidation transition back to {@code AUDITING} (or {@code CLARIFYING} when R itself changed)
    * so a status read cannot silently move a post-authoring flow.
    */
   public boolean isCurrentCases(ApprovalRecord approval) {
      Objects.requireNonNull(approval, "approval");
      if (!ApprovalRecord.KIND_CASES.equals(approval.kind())) {
         return false;
      }
      String flowId = flowIdFor(approval.approvalId(), "cases");
      if (flowId == null) {
         return false;
      }
      Workspace workspace = Workspace.open(projectRoot, flowId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> isCurrentCasesLocked(workspace, flowId, approval));
      } catch (RuntimeException e) {
         return false;
      } catch (Exception e) {
         return false;
      }
   }

   /**
    * Read-only T currency check that also works after {@code COMPLETED}/{@code FAILED}. It
    * recomputes the exact T definition from the current canonical cases and approval policy and
    * compares it with the record; it never mutates the terminal flow.
    */
   public boolean isCurrentCasesReadOnly(ApprovalRecord approval) {
      Objects.requireNonNull(approval, "approval");
      if (!ApprovalRecord.KIND_CASES.equals(approval.kind())) {
         return false;
      }
      String flowId = flowIdFor(approval.approvalId(), "cases");
      if (flowId == null) {
         return false;
      }
      Workspace workspace = Workspace.open(projectRoot, flowId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> isCurrentCasesReadOnlyLocked(workspace, flowId, approval));
      } catch (RuntimeException e) {
         return false;
      } catch (Exception e) {
         return false;
      }
   }

   private boolean isCurrentCasesReadOnlyLocked(Workspace workspace, String flowId,
                                                ApprovalRecord approval) {
      TestFlowSnapshot flow = new FlowStore(workspace).load();
      if (flow.mode() == TestFlowMode.ANALYSIS) {
         return false;
      }
      ApprovalRecord persisted = casesApproval(flowId);
      if (persisted == null || !persisted.equals(approval)) {
         return false;
      }
      if (!snapshotIntact(workspace, approval)) {
         return false;
      }
      Path recordPath = workspace.resolve("approvals/cases-" + approval.approvalId() + ".json");
      Map<String, Object> record;
      try {
         record = parseObject(Files.readAllBytes(recordPath), recordPath);
      } catch (IOException | RuntimeException e) {
         return false;
      }
      ApprovalRecord requirements = requirementsApproval(flowId);
      if (requirements == null) {
         return false;
      }
      String currentRequirements;
      try {
         currentRequirements = currentRequirementsDigest(workspace, requirements);
      } catch (RuntimeException e) {
         return false;
      }
      if (!requirements.digest().equals(currentRequirements)) {
         return false;
      }
      try {
         List<String> selected = strings(record.get("selectedCaseIds"));
         CaseApprovalRequest.ExecutionPolicy policy =
            policyFromMap(asMap(record.get("executionPolicy")));
         return buildTDefinition(workspace, selected, policy,
            PromptTestScope.fromMap(record.get("promptScope")), true).digest()
            .equals(approval.digest());
      } catch (ApprovalRequiredException | RuntimeException e) {
         return false;
      }
   }

   /**
    * Invalidates a stale T approval and returns the flow to {@code AUDITING}; when the R definition
    * also changed the flow returns to {@code CLARIFYING}. Used by {@code resume} and never by a
    * read-only stage.
    */
   public void invalidateCases(String flowId, String approvalId, String reason) {
      validateFlowId(flowId);
      Workspace workspace = Workspace.open(projectRoot, flowId);
      FlowStore store = new FlowStore(workspace);
      try {
         store.withLock(() -> {
            invalidateCasesLocked(workspace, store, approvalId, reason);
            return null;
         });
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("cannot invalidate case approval", e);
      }
   }

   private ApprovalRecord approveLocked(Workspace workspace, FlowStore store,
                                        ApprovalRequest request)
      throws ApprovalRequiredException {
      TestFlowSnapshot flow = store.load();
      if (flow.mode() == TestFlowMode.ANALYSIS) {
         throw new ApprovalRequiredException(
            "analysis-only flows cannot carry a requirements approval");
      }
      if (flow.state().isTerminal()) {
         throw new ApprovalRequiredException(
            "a " + flow.state().name() + " flow cannot receive a requirements approval");
      }
      if (flow.state() != TestFlowState.AWAITING_REQUIREMENTS_APPROVAL) {
         throw new ApprovalRequiredException(
            "requirements approval is only available at AWAITING_REQUIREMENTS_APPROVAL, not "
               + flow.state().name());
      }
      validateAuthority(request);

      ClarificationReport report = loadReport(workspace);
      ApprovalDigest digest = ApprovalDigest.requirements(workspace, request.promptScope());
      if (request.expectedDigest() == null || request.expectedDigest().isBlank()) {
         throw new ApprovalRequiredException(
            "an explicit expected digest is required to approve requirements");
      }
      if (!request.expectedDigest().equals(digest.digest())) {
         throw new ApprovalRequiredException(
            "stale requirements digest: the definition changed after the approver reviewed it");
      }
      validateGate(workspace, request, digest, report);

      String approvalId = UUID.randomUUID().toString();
      String approvedAt = Instant.now().toString();
      Map<String, Object> acceptance = new LinkedHashMap<>();
      acceptance.put("riskIds", sorted(request.acceptedRiskIds()));
      acceptance.put("exclusionIds", sorted(request.acceptedExclusionIds()));

      Map<String, Object> snapshot = new LinkedHashMap<>(digest.definition());
      snapshot.put("schema", ApprovalDigest.COMPLETED_SCHEMA);
      snapshot.put("kind", ApprovalRecord.KIND_REQUIREMENTS);
      snapshot.put("digest", digest.digest());
      snapshot.put("acceptance", acceptance);
      snapshot.put("provenance", digest.provenance());
      byte[] snapshotBytes = pretty(snapshot);
      ArtifactRef snapshotRef = workspace.writeNew(
         "approvals/requirements-" + approvalId + ".snapshot.json", snapshotBytes);

      Map<String, Object> record = new LinkedHashMap<>();
      record.put("approvalId", approvalId);
      record.put("kind", ApprovalRecord.KIND_REQUIREMENTS);
      record.put("actor", request.actor());
      record.put("origin", request.origin());
      record.put("approvedAt", approvedAt);
      record.put("digest", digest.digest());
      record.put("snapshot", artifactMap(snapshotRef));
      record.put("acceptedRiskIds", sorted(request.acceptedRiskIds()));
      record.put("acceptedExclusionIds", sorted(request.acceptedExclusionIds()));
      record.put("comments", request.comments());
      byte[] recordBytes = pretty(record);
      workspace.writeNew("approvals/requirements-" + approvalId + ".json", recordBytes);

      Map<String, Object> flowApproval = new LinkedHashMap<>();
      flowApproval.put("approvalId", approvalId);
      flowApproval.put("kind", ApprovalRecord.KIND_REQUIREMENTS);
      flowApproval.put("digest", digest.digest());
      flowApproval.put("actor", request.actor());
      flowApproval.put("origin", request.origin());
      flowApproval.put("approvedAt", approvedAt);
      flowApproval.put("snapshot", artifactMap(snapshotRef));
      store.update(current -> {
         Map<String, Object> data = new LinkedHashMap<>(current.data());
         data.put("requirementsApproval", flowApproval);
         data.remove("requirementsApprovalInvalidated");
         return current.withData(data);
      });

      return new ApprovalRecord(approvalId, ApprovalRecord.KIND_REQUIREMENTS, request.actor(),
         request.origin(), approvedAt, digest.digest(), snapshotRef);
   }

   private ApprovalRecord approveCasesLocked(Workspace workspace, FlowStore store,
                                             CaseApprovalRequest request)
      throws ApprovalRequiredException {
      TestFlowSnapshot flow = store.load();
      if (flow.mode() == TestFlowMode.ANALYSIS) {
         throw new ApprovalRequiredException(
            "analysis-only flows cannot carry a case approval");
      }
      if (flow.state().isTerminal()) {
         throw new ApprovalRequiredException(
            "a " + flow.state().name() + " flow cannot receive a case approval");
      }
      if (flow.state() != TestFlowState.AWAITING_CASE_APPROVAL) {
         throw new ApprovalRequiredException(
            "case approval is only available at AWAITING_CASE_APPROVAL, not "
               + flow.state().name());
      }
      validateAuthority(request.actor(), request.origin());

      TDefinition definition = buildTDefinition(workspace, request.selectedCaseIds(),
         request.executionPolicy(), request.promptScope());
      if (request.expectedDigest() == null || request.expectedDigest().isBlank()) {
         throw new ApprovalRequiredException(
            "an explicit expected T digest is required to approve cases");
      }
      if (!request.expectedDigest().equals(definition.digest())) {
         throw new StaleApprovalException(
            "stale case definition digest: the T definition changed after the approver reviewed it");
      }
      validateAcceptedFindings(definition.audit(), request.acceptedAuditFindingIds());
      validateAcceptedCandidates(definition.cases(), request.acceptedCandidateCaseIds());

      String approvalId = UUID.randomUUID().toString();
      String approvedAt = Instant.now().toString();
      Map<String, Object> snapshot = new LinkedHashMap<>(definition.definition());
      snapshot.put("schema", ApprovalDigest.COMPLETED_SCHEMA);
      snapshot.put("kind", ApprovalRecord.KIND_CASES);
      snapshot.put("digest", definition.digest());
      snapshot.put("acceptedAuditFindingIds", sorted(request.acceptedAuditFindingIds()));
      snapshot.put("acceptedCandidateCaseIds", sorted(request.acceptedCandidateCaseIds()));
      snapshot.put("selectedCaseIds", sorted(request.selectedCaseIds()));
      snapshot.put("executionPolicy", policyMap(request.executionPolicy()));
      byte[] snapshotBytes = pretty(snapshot);
      ArtifactRef snapshotRef = workspace.writeNew(
         "approvals/cases-" + approvalId + ".snapshot.json", snapshotBytes);

      Map<String, Object> record = new LinkedHashMap<>();
      record.put("approvalId", approvalId);
      record.put("kind", ApprovalRecord.KIND_CASES);
      record.put("actor", request.actor());
      record.put("origin", request.origin());
      record.put("approvedAt", approvedAt);
      record.put("digest", definition.digest());
      record.put("snapshot", artifactMap(snapshotRef));
      record.put("acceptedAuditFindingIds", sorted(request.acceptedAuditFindingIds()));
      record.put("acceptedCandidateCaseIds", sorted(request.acceptedCandidateCaseIds()));
      record.put("selectedCaseIds", sorted(request.selectedCaseIds()));
      record.put("executionPolicy", policyMap(request.executionPolicy()));
      record.put("requirementsApprovalId", definition.requirementsApprovalId());
      if (definition.promptScope() != null) {
         record.put("promptScope", definition.promptScope().toMap());
      }
      record.put("comments", request.comments());
      byte[] recordBytes = pretty(record);
      workspace.writeNew("approvals/cases-" + approvalId + ".json", recordBytes);

      Map<String, Object> flowApproval = new LinkedHashMap<>();
      flowApproval.put("approvalId", approvalId);
      flowApproval.put("kind", ApprovalRecord.KIND_CASES);
      flowApproval.put("digest", definition.digest());
      flowApproval.put("actor", request.actor());
      flowApproval.put("origin", request.origin());
      flowApproval.put("approvedAt", approvedAt);
      flowApproval.put("snapshot", artifactMap(snapshotRef));
      flowApproval.put("selectedCaseIds", sorted(request.selectedCaseIds()));
      flowApproval.put("executionPolicy", policyMap(request.executionPolicy()));
      store.update(current -> {
         Map<String, Object> data = new LinkedHashMap<>(current.data());
         data.put("casesApproval", flowApproval);
         data.remove("casesApprovalInvalidated");
         return current.withData(data);
      });

      return new ApprovalRecord(approvalId, ApprovalRecord.KIND_CASES, request.actor(),
         request.origin(), approvedAt, definition.digest(), snapshotRef);
   }

   /**
    * Recomputes the complete current T definition projection for a read-only export comparison.
    * The requirements-approval identity is the persisted one (R semantics are compared separately
    * against the approved snapshot); every other component is the production projection used by
    * {@link #buildTDefinition}. No digest is redefined here: callers compare this map with the
    * definition components in the approved snapshot.
    */
   public Map<String, Object> currentTDefinitionProjection(Workspace workspace,
                                                           ApprovalRecord approval)
      throws ApprovalRequiredException {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(approval, "approval");
      Path recordPath = workspace.resolve("approvals/cases-" + approval.approvalId() + ".json");
      Map<String, Object> record;
      try {
         record = parseObject(Files.readAllBytes(recordPath), recordPath);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the current T approval record", e);
      } catch (RuntimeException e) {
         throw new ApprovalRequiredException(
            "the current T approval record is unreadable", e);
      }
      List<String> selected = strings(record.get("selectedCaseIds"));
      CaseApprovalRequest.ExecutionPolicy policy =
         policyFromMap(asMap(record.get("executionPolicy")));
      ApprovalRecord requirements = requirementsApproval(workspace.flowId());
      if (requirements == null) {
         throw new ApprovalRequiredException(
            "the current requirements approval is missing");
      }
      Map<String, Object> canonical = readCanonicalDocument(workspace);
      List<CanonicalCase> cases;
      try {
         cases = new CanonicalCaseValidator().read(MAPPER.valueToTree(canonical));
      } catch (IllegalArgumentException e) {
         throw new ApprovalRequiredException(
            "canonical cases are not readable for the T projection: " + e.getMessage(), e);
      }
      CaseAudit audit = freshAudit(workspace);
      List<Map<String, Object>> formalCases = new ArrayList<>();
      List<Map<String, Object>> candidateCases = new ArrayList<>();
      for (CanonicalCase value : sortedCases(cases)) {
         if (value.formal()) {
            formalCases.add(caseDefinition(value));
         } else if (value.candidate()) {
            candidateCases.add(caseDefinition(value));
         }
      }
      Map<String, Object> auditDefinition = new LinkedHashMap<>();
      auditDefinition.put("digest", audit.digest());
      auditDefinition.put("admission", audit.admission());
      auditDefinition.put("acceptedFindingIds",
         List.copyOf(new TreeSet<>(audit.nonBlockingFindingIds())));
      auditDefinition.put("unresolvedItems",
         List.copyOf(new TreeSet<>(audit.unresolvedItems())));
      Map<String, Object> requirementsApproval = new LinkedHashMap<>();
      requirementsApproval.put("approvalId", requirements.approvalId());
      requirementsApproval.put("digest", requirements.digest());
      Map<String, Object> definition = new LinkedHashMap<>();
      definition.put("schema", T_DEFINITION_SCHEMA);
      definition.put("flowId", workspace.flowId());
      definition.put("requirementsApproval", requirementsApproval);
      definition.put("formalCases", formalCases);
      definition.put("candidateCases", candidateCases);
      definition.put("audit", auditDefinition);
      definition.put("caseRevisions", caseRevisionsDefinition(workspace));
      definition.put("selectedCaseIds", List.copyOf(new TreeSet<>(selected)));
      definition.put("executionPolicy", policyMap(policy));
      PromptTestScope promptScope = PromptTestScope.fromMap(record.get("promptScope"));
      if (promptScope != null) {
         definition.put("promptScope", promptScope.toMap());
      }
      return definition;
   }

   private TDefinition buildTDefinition(Workspace workspace, List<String> selectedCaseIds,
                                        CaseApprovalRequest.ExecutionPolicy policy)
      throws ApprovalRequiredException {
      return buildTDefinition(workspace, selectedCaseIds, policy, null, false);
   }

   private TDefinition buildTDefinition(Workspace workspace, List<String> selectedCaseIds,
                                        CaseApprovalRequest.ExecutionPolicy policy,
                                        PromptTestScope promptScope)
      throws ApprovalRequiredException {
      return buildTDefinition(workspace, selectedCaseIds, policy, promptScope, false);
   }

   private TDefinition buildTDefinition(Workspace workspace, List<String> selectedCaseIds,
                                        CaseApprovalRequest.ExecutionPolicy policy,
                                        PromptTestScope promptScope,
                                        boolean allowTerminal)
      throws ApprovalRequiredException {
      TestFlowSnapshot flow = new FlowStore(workspace).load();
      if (flow.mode() == TestFlowMode.ANALYSIS
         || (!allowTerminal && flow.state().isTerminal())) {
         throw new ApprovalRequiredException(
            "a " + flow.mode().name() + "/" + flow.state().name()
               + " flow cannot carry a T definition");
      }
      ApprovalRecord requirements = requirementsApproval(workspace.flowId());
      if (requirements == null) {
         throw new ApprovalRequiredException(
            "an external requirements approval is required before case approval");
      }
      String currentRequirements;
      try {
         currentRequirements = currentRequirementsDigest(workspace, requirements);
      } catch (RuntimeException e) {
         throw new ApprovalRequiredException(
            "the requirements definition is not available for case approval", e);
      }
      if (!requirements.digest().equals(currentRequirements)) {
         throw new StaleApprovalException(
            "the requirements approval is stale; the T definition cannot be approved");
      }

      Map<String, Object> canonical = readCanonicalDocument(workspace);
      List<CanonicalCase> cases;
      try {
         cases = new CanonicalCaseValidator().read(MAPPER.valueToTree(canonical));
      } catch (IllegalArgumentException e) {
         throw new ApprovalRequiredException(
            "canonical cases are not approvable: " + e.getMessage(), e);
      }
      CaseAudit audit = freshAudit(workspace);
      Map<String, Object> persistedAudit = readAudit(workspace);
      if (!audit.digest().equals(string(persistedAudit.get("digest")))) {
         throw new StaleApprovalException(
            "the case audit is stale; rerun audit before approving T");
      }
      if (!audit.admissible()) {
         throw new ApprovalRequiredException(
            "case approval requires audit admission " + CaseAudit.ADMISSIBLE + ", not "
               + audit.admission());
      }
      List<String> selected = validateSelection(selectedCaseIds, cases);
      validatePolicy(policy, selected, cases);

      List<Map<String, Object>> formalCases = new ArrayList<>();
      List<Map<String, Object>> candidateCases = new ArrayList<>();
      for (CanonicalCase value : sortedCases(cases)) {
         if (value.formal()) {
            formalCases.add(caseDefinition(value));
         } else if (value.candidate()) {
            candidateCases.add(caseDefinition(value));
         }
      }
      Map<String, Object> auditDefinition = new LinkedHashMap<>();
      auditDefinition.put("digest", audit.digest());
      auditDefinition.put("admission", audit.admission());
      auditDefinition.put("acceptedFindingIds",
         List.copyOf(new TreeSet<>(audit.nonBlockingFindingIds())));
      auditDefinition.put("unresolvedItems",
         List.copyOf(new TreeSet<>(audit.unresolvedItems())));

      Map<String, Object> definition = new LinkedHashMap<>();
      definition.put("schema", T_DEFINITION_SCHEMA);
      definition.put("flowId", workspace.flowId());
      Map<String, Object> requirementsApproval = new LinkedHashMap<>();
      requirementsApproval.put("approvalId", requirements.approvalId());
      requirementsApproval.put("digest", requirements.digest());
      definition.put("requirementsApproval", requirementsApproval);
      definition.put("formalCases", formalCases);
      definition.put("candidateCases", candidateCases);
      definition.put("audit", auditDefinition);
      definition.put("caseRevisions", caseRevisionsDefinition(workspace));
      definition.put("selectedCaseIds", List.copyOf(new TreeSet<>(selected)));
      definition.put("executionPolicy", policyMap(policy));
      if (promptScope != null) {
         definition.put("promptScope", promptScope.toMap());
      }
      String digest = Sha256.a(canonicalJson(definition));
      return new TDefinition(digest, definition, cases, audit, requirements.approvalId(),
         promptScope);
   }

   private boolean isCurrentCasesLocked(Workspace workspace, String flowId,
                                        ApprovalRecord approval) {
      TestFlowSnapshot flow = new FlowStore(workspace).load();
      if (flow.mode() == TestFlowMode.ANALYSIS || flow.state().isTerminal()) {
         return false;
      }
      ApprovalRecord persisted = casesApproval(flowId);
      if (persisted == null || !persisted.equals(approval)) {
         return false;
      }
      if (!snapshotIntact(workspace, approval)) {
         return false;
      }
      Map<String, Object> record;
      try {
         record = parseObject(Files.readAllBytes(workspace.resolve(
            "approvals/cases-" + approval.approvalId() + ".json")),
            workspace.resolve("approvals/cases-" + approval.approvalId() + ".json"));
      } catch (IOException | RuntimeException e) {
         return false;
      }
      ApprovalRecord requirements = requirementsApproval(flowId);
      if (requirements == null) {
         return false;
      }
      String currentRequirements;
      try {
         currentRequirements = currentRequirementsDigest(workspace, requirements);
      } catch (RuntimeException e) {
         return false;
      }
      if (!requirements.digest().equals(currentRequirements)) {
         return false;
      }
      try {
         List<String> selected = strings(record.get("selectedCaseIds"));
         CaseApprovalRequest.ExecutionPolicy policy =
            policyFromMap(asMap(record.get("executionPolicy")));
         return buildTDefinition(workspace, selected, policy,
            PromptTestScope.fromMap(record.get("promptScope"))).digest().equals(approval.digest());
      } catch (ApprovalRequiredException | RuntimeException e) {
         return false;
      }
   }

   private void invalidateCasesLocked(Workspace workspace, FlowStore store, String approvalId,
                                      String reason) {
      boolean requirementsCurrent = requirementsCurrent(workspace);
      TestFlowState target = requirementsCurrent
         ? TestFlowState.AUDITING : TestFlowState.CLARIFYING;
      ApprovalRecord staleRequirements = requirementsCurrent ? null
         : requirementsApproval(workspace.flowId());
      store.update(current -> {
         TestFlowSnapshot next = current;
         if (current.state() != target && current.mode() != TestFlowMode.ANALYSIS
            && !current.state().isTerminal()) {
            try {
               next = stateMachine.transition(current, target);
            } catch (IllegalTransitionException e) {
               try {
                  next = stateMachine.transition(current, TestFlowState.AUDITING);
               } catch (IllegalTransitionException ignored) {
                  next = current;
               }
            }
         }
         Map<String, Object> data = new LinkedHashMap<>(next.data());
         data.remove("casesApproval");
         data.remove("designExport");
         data.remove("designAudit");
         Map<String, Object> marker = new LinkedHashMap<>();
         marker.put("approvalId", approvalId);
         marker.put("reason", reason);
         data.put("casesApprovalInvalidated", marker);
         if (staleRequirements != null) {
            data.remove("requirementsApproval");
            data.remove("designBinding");
            Map<String, Object> requirementsMarker = new LinkedHashMap<>();
            requirementsMarker.put("approvalId", staleRequirements.approvalId());
            requirementsMarker.put("reason", "requirements-changed-with-stale-t");
            data.put("requirementsApprovalInvalidated", requirementsMarker);
         }
         return next.withData(data);
      });
      DesignAttemptArchive.archive(workspace, store,
         requirementsCurrent
            ? DesignAttemptArchive.Scope.REPORTS_ONLY
            : DesignAttemptArchive.Scope.FULL);
   }

   private boolean requirementsCurrent(Workspace workspace) {
      ApprovalRecord requirements = requirementsApproval(workspace.flowId());
      if (requirements == null) {
         return false;
      }
      try {
         return requirements.digest().equals(
            currentRequirementsDigest(workspace, requirements));
      } catch (RuntimeException e) {
         return false;
      }
   }

   /**
    * Deterministic revision history/mappings from {@code design/case-revisions.json}. Actor,
    * origin, timestamps and free comments are approval metadata and deliberately excluded, but a
    * mapping or change-reason/digest-history tamper must change T.
    */
   private List<Map<String, Object>> caseRevisionsDefinition(Workspace workspace)
      throws ApprovalRequiredException {
      Path path = workspace.resolve("design/case-revisions.json");
      if (!Files.isRegularFile(path)) {
         return List.of();
      }
      Map<String, Object> raw;
      try {
         raw = parseObject(Files.readAllBytes(path), path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read case revisions: " + path, e);
      }
      if (!io.karatelabs.ext.testflow.design.CaseRevisionService.REVISIONS_SCHEMA
         .equals(raw.get("schema"))
         || !workspace.flowId().equals(raw.get("flowId"))) {
         throw new ApprovalRequiredException("case revisions are not valid for flow "
            + workspace.flowId());
      }
      List<Map<String, Object>> entries = new ArrayList<>();
      for (Object element : list(raw.get("history"))) {
         entries.add(revisionEntry(element));
      }
      entries.add(revisionEntry(raw));
      return List.copyOf(entries);
   }

   private Map<String, Object> revisionEntry(Object raw) throws ApprovalRequiredException {
      Map<String, Object> row = asMap(raw);
      String revisionId = string(row.get("revisionId"));
      String previousDigest = string(row.get("previousDigest"));
      String canonicalDigest = string(row.get("canonicalDigest"));
      if (revisionId == null || revisionId.isBlank()
         || previousDigest == null || !previousDigest.matches("[0-9a-f]{64}")
         || canonicalDigest == null || !canonicalDigest.matches("[0-9a-f]{64}")) {
         throw new ApprovalRequiredException(
            "case revision history is missing deterministic digest provenance");
      }
      List<Map<String, Object>> mappings = new ArrayList<>();
      for (Object element : list(row.get("mappings"))) {
         Map<String, Object> mapping = asMap(element);
         String oldCaseId = string(mapping.get("oldCaseId"));
         String newCaseId = string(mapping.get("newCaseId"));
         String changeReason = string(mapping.get("changeReason"));
         if (oldCaseId == null || oldCaseId.isBlank()
            || newCaseId == null || newCaseId.isBlank()) {
            throw new ApprovalRequiredException(
               "case revision mapping is missing an old/new case ID");
         }
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("oldCaseId", oldCaseId);
         value.put("newCaseId", newCaseId);
         value.put("changeReason", changeReason == null ? "" : changeReason);
         mappings.add(value);
      }
      Map<String, Object> entry = new LinkedHashMap<>();
      entry.put("revisionId", revisionId);
      entry.put("previousDigest", previousDigest);
      entry.put("canonicalDigest", canonicalDigest);
      entry.put("mappings", mappings);
      return entry;
   }

   private static List<?> list(Object value) {
      return value instanceof List<?> list ? list : List.of();
   }

   private CaseAudit freshAudit(Workspace workspace) throws ApprovalRequiredException {      try {
         return new CaseAuditService().audit(AuditRequest.of(workspace, false));
      } catch (RuntimeException e) {
         throw new ApprovalRequiredException(
            "the case audit cannot be recomputed: " + message(e), e);
      }
   }

   private Map<String, Object> readCanonicalDocument(Workspace workspace)
      throws ApprovalRequiredException {
      Path path = workspace.resolve(CANONICAL_CASES_PATH);
      if (!Files.isRegularFile(path)) {
         throw new ApprovalRequiredException("canonical cases are missing: " + path);
      }
      try {
         return parseObject(Files.readAllBytes(path), path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read canonical cases: " + path, e);
      }
   }

   private Map<String, Object> readAudit(Workspace workspace) throws ApprovalRequiredException {
      Path path = workspace.resolve(CASE_AUDIT_PATH);
      if (!Files.isRegularFile(path)) {
         throw new ApprovalRequiredException(
            "the case audit is missing; run audit before approving T");
      }
      try {
         return parseObject(Files.readAllBytes(path), path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read case audit: " + path, e);
      }
   }

   private List<String> validateSelection(List<String> selectedCaseIds,
                                         List<CanonicalCase> cases)
      throws ApprovalRequiredException {
      List<String> selected = new ArrayList<>(selectedCaseIds == null ? List.of()
         : selectedCaseIds);
      if (selected.isEmpty()) {
         throw new ApprovalRequiredException(
            "at least one formal case ID must be explicitly selected; an empty set can never "
               + "enter authoring");
      }
      if (new LinkedHashSet<>(selected).size() != selected.size()) {
         throw new ApprovalRequiredException("selected case IDs must be unique");
      }
      Map<String, CanonicalCase> formal = new LinkedHashMap<>();
      for (CanonicalCase value : cases) {
         if (value.formal()) {
            formal.put(value.caseId(), value);
         }
      }
      for (String id : selected) {
         CanonicalCase value = formal.get(id);
         if (value == null) {
            throw new ApprovalRequiredException(
               "selected case is not a current formal case: " + id);
         }
         String caseType = value.metadataText("caseType");
         if (caseType.isBlank() || "unclassified".equals(caseType)
            || !io.karatelabs.ext.testflow.design.CanonicalCaseValidator.CASE_TYPES
               .contains(caseType)) {
            throw new ApprovalRequiredException(
               "selected case has no classified caseType and cannot be executed: " + id);
         }
         Map<String, Object> automation = value.metadataMap("automation");
         Object candidate = automation.get("candidate");
         if (!"yes".equals(candidate)) {
            throw new ApprovalRequiredException(
               "selected case has no explicit automation-eligible assessment (candidate=yes): "
                  + id);
         }
      }
      return selected;
   }

   private void validatePolicy(CaseApprovalRequest.ExecutionPolicy policy,
                               List<String> selected, List<CanonicalCase> cases)
      throws ApprovalRequiredException {
      if (policy.targetEnvironment().isBlank()) {
         throw new ApprovalRequiredException("execution policy requires a target environment");
      }
      if (policy.allowedHosts().isEmpty()) {
         throw new ApprovalRequiredException("execution policy requires an allowed host range");
      }
      if (policy.protocols().isEmpty()) {
         throw new ApprovalRequiredException("execution policy requires explicit protocols");
      }
      if (policy.mockPolicy().isBlank()) {
         throw new ApprovalRequiredException("execution policy requires an explicit mock policy");
      }
      Set<String> selectedIds = new LinkedHashSet<>(selected);
      for (String id : policy.allowedWriteCaseIds()) {
         if (!selectedIds.contains(id)) {
            throw new ApprovalRequiredException(
               "write authorization names a case that is not selected: " + id);
         }
      }
      for (String id : policy.allowedCleanupCaseIds()) {
         if (!selectedIds.contains(id)) {
            throw new ApprovalRequiredException(
               "cleanup authorization names a case that is not selected: " + id);
         }
      }
      Set<String> writes = new LinkedHashSet<>(policy.allowedWriteCaseIds());
      Map<String, CanonicalCase> byId = new LinkedHashMap<>();
      for (CanonicalCase value : cases) {
         byId.put(value.caseId(), value);
      }
      for (String id : selected) {
         CanonicalCase value = byId.get(id);
         Object destructive = value.metadata().get("destructive");
         if (Boolean.TRUE.equals(destructive) && !writes.contains(id)) {
            throw new ApprovalRequiredException(
               "destructive case " + id + " requires explicit case-level write authorization");
         }
      }
   }

   private void validateAcceptedFindings(CaseAudit audit, List<String> supplied)
      throws ApprovalRequiredException {
      Set<String> required = new TreeSet<>(audit.nonBlockingFindingIds());
      Set<String> accepted = new TreeSet<>(supplied == null ? List.of() : supplied);
      if (!required.equals(accepted)) {
         throw new ApprovalRequiredException(
            "every non-blocking audit finding must be explicitly accepted; required="
               + required + " accepted=" + accepted);
      }
   }

   private void validateAcceptedCandidates(List<CanonicalCase> cases, List<String> supplied)
      throws ApprovalRequiredException {
      Set<String> required = new TreeSet<>();
      for (CanonicalCase value : cases) {
         if (value.candidate()) {
            required.add(value.caseId());
         }
      }
      Set<String> accepted = new TreeSet<>(supplied == null ? List.of() : supplied);
      if (!required.equals(accepted)) {
         throw new ApprovalRequiredException(
            "the actual candidate cases and their nonempty gaps must be explicitly accepted; "
               + "required=" + required + " accepted=" + accepted);
      }
   }

   private static List<CanonicalCase> sortedCases(List<CanonicalCase> cases) {
      List<CanonicalCase> sorted = new ArrayList<>(cases);
      sorted.sort((left, right) -> left.caseId().compareTo(right.caseId()));
      return sorted;
   }

   /** The exact definition projection persisted in the T approval snapshot. */
   public static Map<String, Object> caseDefinition(CanonicalCase value) {
      Map<String, Object> definition = new LinkedHashMap<>();
      definition.put("caseId", value.caseId());
      definition.put("module", value.module());
      definition.put("title", value.title());
      definition.put("preconditions", value.preconditions());
      definition.put("steps", value.steps());
      definition.put("expectedResult", value.expectedResult());
      definition.put("priority", value.priority());
      definition.put("caseSet", value.caseSet());
      if (value.gap() != null) {
         definition.put("gap", value.gap());
      }
      definition.put("metadata", metadataDefinition(value.metadata()));
      return definition;
   }

   /**
    * Execution results and the independent automation execution projection are not definition
    * content: normal execution write-back must not invalidate T.
    */
   public static Map<String, Object> metadataDefinition(Map<String, Object> metadata) {
      Map<String, Object> copy = new LinkedHashMap<>(metadata);
      Object automation = copy.get("automation");
      if (automation instanceof Map<?, ?> map) {
         Map<String, Object> projection = new LinkedHashMap<>();
         Object candidate = map.get("candidate");
         Object layer = map.get("layer");
         Object reason = map.get("reason");
         if (candidate != null) {
            projection.put("candidate", candidate);
         }
         if (layer != null) {
            projection.put("layer", layer);
         }
         if (reason != null) {
            projection.put("reason", reason);
         }
         copy.put("automation", projection);
      }
      return copy;
   }

   private static Map<String, Object> policyMap(CaseApprovalRequest.ExecutionPolicy policy) {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("targetEnvironment", policy.targetEnvironment());
      value.put("allowedHosts", policy.allowedHosts());
      value.put("protocols", policy.protocols());
      value.put("browsers", policy.browsers());
      value.put("accountRoles", policy.accountRoles());
      value.put("secretReferences", policy.secretReferences());
      value.put("allowedWriteCaseIds", policy.allowedWriteCaseIds());
      value.put("allowedCleanupCaseIds", policy.allowedCleanupCaseIds());
      value.put("mockPolicy", policy.mockPolicy());
      value.put("maxRetries", policy.maxRetries());
      value.put("maxRepairs", policy.maxRepairs());
      return value;
   }

   private static CaseApprovalRequest.ExecutionPolicy policyFromMap(Map<String, Object> map) {
      return new CaseApprovalRequest.ExecutionPolicy(
         string(map.get("targetEnvironment")), strings(map.get("allowedHosts")),
         strings(map.get("protocols")), strings(map.get("browsers")),
         strings(map.get("accountRoles")), strings(map.get("secretReferences")),
         strings(map.get("allowedWriteCaseIds")), strings(map.get("allowedCleanupCaseIds")),
         string(map.get("mockPolicy")), intValue(map.get("maxRetries")),
         intValue(map.get("maxRepairs")));
   }

   private static int intValue(Object value) {
      return value instanceof Number number ? number.intValue() : 0;
   }

   private static List<String> strings(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<String> copy = new ArrayList<>();
      for (Object element : list) {
         if (element instanceof String text) {
            copy.add(text);
         }
      }
      return copy;
   }

   private static Map<String, Object> asMap(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         return Map.of();
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }

   private static String message(Throwable throwable) {
      String message = throwable == null ? null : throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable == null ? "unknown error" : throwable.getClass().getSimpleName() : message;
   }

   private static String canonicalJson(Object value) {
      StringBuilder out = new StringBuilder();
      canonical(value, out);
      return out.toString();
   }

   /** Package-visible rehash hook so tests can prove the snapshot uses the same projection. */
   static String definitionDigest(Map<String, Object> definition) {
      return Sha256.a(canonicalJson(definition));
   }

   private static void canonical(Object value, StringBuilder out) {
      if (value == null) {
         out.append("null");
      } else if (value instanceof String text) {
         out.append('"').append(Json.escape(text)).append('"');
      } else if (value instanceof Boolean || value instanceof Number) {
         out.append(value);
      } else if (value instanceof Map<?, ?> map) {
         out.append('{');
         boolean first = true;
         for (String key : new TreeSet<>(stringKeys(map))) {
            if (!first) {
               out.append(',');
            }
            first = false;
            out.append('"').append(Json.escape(key)).append("\":");
            canonical(map.get(key), out);
         }
         out.append('}');
      } else if (value instanceof Collection<?> collection) {
         out.append('[');
         boolean first = true;
         for (Object element : collection) {
            if (!first) {
               out.append(',');
            }
            first = false;
            canonical(element, out);
         }
         out.append(']');
      } else {
         out.append('"').append(Json.escape(String.valueOf(value))).append('"');
      }
   }

   private static Set<String> stringKeys(Map<?, ?> map) {
      Set<String> keys = new LinkedHashSet<>();
      for (Object key : map.keySet()) {
         keys.add(String.valueOf(key));
      }
      return keys;
   }

   private record TDefinition(String digest, Map<String, Object> definition,
                              List<CanonicalCase> cases, CaseAudit audit,
                              String requirementsApprovalId, PromptTestScope promptScope) {
   }

   private void validateGate(Workspace workspace, ApprovalRequest request, ApprovalDigest digest,
                             ClarificationReport report)
      throws ApprovalRequiredException {
      Map<String, Object> evidenceManifest = loadEvidenceManifest(workspace);
      List<Map<String, Object>> evidence = maps(evidenceManifest.get("evidence"));
      EvidenceView evidenceView = evidenceView(workspace, evidence);

      validateClarification(report, request);
      validateEvidence(evidenceView, request);
      validateExclusions(report, evidenceView, request);
      if (!digest.blockers().isEmpty()) {
         throw new ApprovalRequiredException(
            "requirements approval is blocked: " + String.join(", ", digest.blockers()));
      }
   }

   private void validateClarification(ClarificationReport report, ApprovalRequest request)
      throws ApprovalRequiredException {
      Map<String, Object> admission = asMap(report.value().get("admission"));
      if (Boolean.TRUE.equals(admission.get("has_p0_blocking"))) {
         throw new ApprovalRequiredException(
            "requirements approval requires has_p0_blocking=false");
      }
      if (!Boolean.TRUE.equals(admission.get("can_generate_test_cases"))) {
         throw new ApprovalRequiredException(
            "requirements approval requires can_generate_test_cases=true; it is not itself an "
               + "approval");
      }
      Object result = admission.get("result");
      if (!(result instanceof String text) || !GENERATING_RESULTS.contains(text)) {
         throw new ApprovalRequiredException(
            "requirements approval requires admission 可开测 or 有条件开测, not " + result);
      }

      Set<String> p1p2 = new LinkedHashSet<>();
      Set<String> unresolvedRisks = new LinkedHashSet<>();
      for (ClarificationReport.Question question : report.questions()) {
         if (question.isUnresolvedP0()) {
            throw new ApprovalRequiredException("unresolved P0 blocks requirements approval: "
               + question.id());
         }
         if ("P1".equals(question.priority()) || "P2".equals(question.priority())) {
            p1p2.add(question.id());
            if (question.isUnresolved()) {
               unresolvedRisks.add(question.id());
            }
         }
      }
      Set<String> acceptedRisks = new LinkedHashSet<>(request.acceptedRiskIds());
      for (String id : acceptedRisks) {
         if (!p1p2.contains(id)) {
            throw new ApprovalRequiredException("accepted risk id is not a P1/P2 question: " + id);
         }
      }
      for (String id : unresolvedRisks) {
         if (!acceptedRisks.contains(id)) {
            throw new ApprovalRequiredException(
               "remaining P1/P2 risk must be explicitly accepted: " + id);
         }
      }
   }

   private void validateEvidence(EvidenceView evidence, ApprovalRequest request)
      throws ApprovalRequiredException {
      ImageInspectionLedger ledger = new ImageInspectionLedger(evidence.workspace());
      Set<String> acceptedExclusions = new LinkedHashSet<>(request.acceptedExclusionIds());
      for (EvidenceRow row : evidence.rows()) {
         if (GAP_STATES.contains(row.state())) {
            if (!acceptedExclusions.contains(row.evidenceId())) {
               throw new ApprovalRequiredException(
                  "unresolved required evidence gap blocks requirements approval: "
                     + row.evidenceId() + " (" + row.state() + ")");
            }
         } else if (READABLE_STATES.contains(row.state())) {
            if (row.sha256() == null || row.sha256().isBlank()
               || !ledger.inspected(row.evidenceId(), row.sha256())) {
               throw new ApprovalRequiredException(
                  "required image evidence has no trustworthy delivery proof: "
                     + row.evidenceId());
            }
         } else {
            throw new ApprovalRequiredException(
               "unsupported evidence state blocks requirements approval: " + row.evidenceId()
                  + " (" + row.state() + ")");
         }
      }
   }

   private void validateExclusions(ClarificationReport report, EvidenceView evidence,
                                   ApprovalRequest request)
      throws ApprovalRequiredException {
      Set<String> excludedItems = new LinkedHashSet<>();
      Object raw = report.value().get("excluded_items");
      if (raw instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof Map<?, ?> map && map.get("id") instanceof String id) {
               excludedItems.add(id);
            }
         }
      }
      Set<String> accepted = new LinkedHashSet<>(request.acceptedExclusionIds());
      Set<String> allowed = new LinkedHashSet<>(excludedItems);
      allowed.addAll(evidence.gapIds());
      for (String id : accepted) {
         if (!allowed.contains(id)) {
            throw new ApprovalRequiredException("unknown accepted exclusion id: " + id);
         }
      }
      for (String id : excludedItems) {
         if (!accepted.contains(id)) {
            throw new ApprovalRequiredException(
               "scope exclusion must be explicitly accepted: " + id);
         }
      }
   }

   private boolean isCurrentLocked(Workspace workspace, FlowStore store, ApprovalRecord approval) {
      TestFlowSnapshot flow = store.load();
      if (flow.mode() == TestFlowMode.ANALYSIS || flow.state().isTerminal()) {
         return false;
      }
      ApprovalRecord persisted = requirementsApproval(workspace.flowId());
      if (persisted == null || !persisted.equals(approval)) {
         // A superseded or unreadable record is not current; do not invalidate the record the
         // flow actually points at.
         return false;
      }
      if (flow.state() == TestFlowState.CLARIFYING) {
         invalidate(workspace, store, approval.approvalId());
         return false;
      }
      if (!snapshotIntact(workspace, approval)) {
         invalidate(workspace, store, approval.approvalId());
         return false;
      }
      String current;
      try {
         current = currentRequirementsDigest(workspace, approval);
      } catch (RuntimeException e) {
         invalidate(workspace, store, approval.approvalId());
         return false;
      }
      if (!current.equals(approval.digest())) {
         invalidate(workspace, store, approval.approvalId());
         return false;
      }
      return true;
   }

   private PromptRequirementScope promptRequirementScope(Workspace workspace,
                                                         ApprovalRecord approval) {
      if (approval == null) {
         return null;
      }
      Path snapshotPath = workspace.resolve(approval.snapshot().path());
      if (!Files.isRegularFile(snapshotPath)) {
         return null;
      }
      try {
         Map<String, Object> snapshot = parseObject(Files.readAllBytes(snapshotPath),
            snapshotPath);
         return PromptRequirementScope.fromMap(snapshot.get("promptScope"));
      } catch (IOException | RuntimeException e) {
         return null;
      }
   }

   private boolean snapshotIntact(Workspace workspace, ApprovalRecord approval) {
      Path snapshotPath = workspace.resolve(approval.snapshot().path());
      if (!Files.isRegularFile(snapshotPath)) {
         return false;
      }
      byte[] bytes;
      try {
         bytes = Files.readAllBytes(snapshotPath);
      } catch (IOException e) {
         return false;
      }
      if (!approval.snapshot().sha256().equals(Sha256.a(bytes))
         || approval.snapshot().size() != bytes.length) {
         return false;
      }
      try {
         Map<String, Object> snapshot = parseObject(bytes, snapshotPath);
         return ApprovalDigest.COMPLETED_SCHEMA.equals(snapshot.get("schema"))
            && approval.kind().equals(snapshot.get("kind"))
            && approval.digest().equals(snapshot.get("digest"));
      } catch (RuntimeException e) {
         return false;
      }
   }

   private void invalidate(Workspace workspace, FlowStore store, String approvalId) {
      store.update(current -> {
         TestFlowSnapshot next = current;
         if (current.state() != TestFlowState.CLARIFYING
            && current.mode() != TestFlowMode.ANALYSIS
            && !current.state().isTerminal()) {
            try {
               next = stateMachine.transition(current, TestFlowState.CLARIFYING);
            } catch (IllegalTransitionException e) {
               next = current;
            }
         }
         Map<String, Object> data = new LinkedHashMap<>(next.data());
         data.remove("requirementsApproval");
         data.remove("designBinding");
         Object designAudit = data.remove("designAudit");
         if (designAudit instanceof Map<?, ?> auditMap && auditMap.get("admission") != null) {
            data.put("designAuditInvalidated", auditMap);
         }
         data.remove("designExport");
         boolean clearedCases = data.remove("casesApproval") != null;
         Map<String, Object> marker = new LinkedHashMap<>();
         marker.put("approvalId", approvalId);
         marker.put("reason", "definition-changed");
         data.put("requirementsApprovalInvalidated", marker);
         if (clearedCases) {
            Map<String, Object> casesMarker = new LinkedHashMap<>();
            casesMarker.put("reason", "requirements-changed");
            data.put("casesApprovalInvalidated", casesMarker);
         }
         return next.withData(data);
      });
      DesignAttemptArchive.archive(workspace, store, DesignAttemptArchive.Scope.FULL);
   }

   private ClarificationReport loadReport(Workspace workspace) throws ApprovalRequiredException {
      Path path = workspace.resolve("clarification/clarification-report.json");
      if (!Files.isRegularFile(path)) {
         throw new ApprovalRequiredException("clarification report is missing: " + path);
      }
      try {
         return ClarificationReport.from(parseObject(Files.readAllBytes(path), path));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read clarification report: " + path, e);
      } catch (IllegalArgumentException e) {
         throw new ApprovalRequiredException(
            "clarification report is not approvable: " + e.getMessage(), e);
      }
   }

   private Map<String, Object> loadEvidenceManifest(Workspace workspace)
      throws ApprovalRequiredException {
      Path path = workspace.resolve("source/evidence-manifest.json");
      if (!Files.isRegularFile(path)) {
         throw new ApprovalRequiredException("evidence manifest is missing: " + path);
      }
      try {
         Map<String, Object> manifest = parseObject(Files.readAllBytes(path), path);
         if (!EvidenceManifest.SCHEMA.equals(manifest.get("schema"))
            || !workspace.flowId().equals(manifest.get("flowId"))) {
            throw new ApprovalRequiredException("evidence manifest is not valid for flow "
               + workspace.flowId());
         }
         return manifest;
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read evidence manifest: " + path, e);
      }
   }

   private EvidenceView evidenceView(Workspace workspace, List<Map<String, Object>> raw) {
      List<EvidenceRow> rows = new ArrayList<>();
      Set<String> gapIds = new LinkedHashSet<>();
      Set<String> seen = new LinkedHashSet<>();
      for (Map<String, Object> row : raw) {
         String evidenceId = string(row.get("evidenceId"));
         String state = string(row.get("state"));
         String sha256 = string(row.get("sha256"));
         if (evidenceId == null || evidenceId.isBlank() || state == null || state.isBlank()) {
            throw new IllegalStateException("evidence manifest contains an incomplete row");
         }
         if (!seen.add(evidenceId)) {
            throw new IllegalStateException("evidence manifest contains duplicate id: " + evidenceId);
         }
         if (GAP_STATES.contains(state)) {
            gapIds.add(evidenceId);
         }
         rows.add(new EvidenceRow(evidenceId, state, sha256));
      }
      return new EvidenceView(workspace, List.copyOf(rows), Set.copyOf(gapIds));
   }

   private void validateAuthority(ApprovalRequest request) throws ApprovalRequiredException {
      validateAuthority(request.actor(), request.origin());
   }

   private void validateAuthority(String actor, String origin) throws ApprovalRequiredException {
      if (actor == null || actor.isBlank()) {
         throw new ApprovalRequiredException("an external approval actor is required");
      }
      if (INTERNAL_ACTORS.contains(actor.trim().toLowerCase(Locale.ROOT))) {
         throw new ApprovalRequiredException(
            "stage/model text cannot act as an external approval actor: " + actor);
      }
      if (origin == null || !ORIGIN.matcher(origin).matches()) {
         throw new ApprovalRequiredException("an external approval origin is required");
      }
      if (INTERNAL_ORIGINS.contains(origin.toLowerCase(Locale.ROOT))) {
         throw new ApprovalRequiredException(
            "stage/model sources cannot act as an external approval origin: " + origin);
      }
   }

   private String flowIdFor(String approvalId, String fileKind) {
      if (approvalId == null || !APPROVAL_ID.matcher(approvalId).matches()) {
         return null;
      }
      Path flows = projectRoot.resolve(Workspace.TEST_FLOWS_DIR);
      if (!Files.isDirectory(flows)) {
         return null;
      }
      List<String> matches = new ArrayList<>();
      try (var stream = Files.list(flows)) {
         for (Path directory : stream.filter(Files::isDirectory).toList()) {
            String flowId = directory.getFileName().toString();
            if (!FLOW_ID.matcher(flowId).matches()) {
               continue;
            }
            if (Files.isRegularFile(directory.resolve(
               "approvals/" + fileKind + "-" + approvalId + ".json"))) {
               matches.add(flowId);
            }
         }
      } catch (IOException e) {
         throw new UncheckedIOException("cannot list test-flow workspaces", e);
      }
      if (matches.size() > 1) {
         throw new IllegalStateException(
            "approval id is ambiguous across flows: " + approvalId);
      }
      return matches.isEmpty() ? null : matches.get(0);
   }

   private ApprovalRecord approvalRecord(Map<String, Object> record) {
      String approvalId = string(record.get("approvalId"));
      String kind = string(record.get("kind"));
      String actor = string(record.get("actor"));
      String origin = string(record.get("origin"));
      String approvedAt = string(record.get("approvedAt"));
      String digest = string(record.get("digest"));
      Object rawSnapshot = record.get("snapshot");
      if (!(rawSnapshot instanceof Map<?, ?> snapshot)) {
         return null;
      }
      String path = string(snapshot.get("path"));
      String sha256 = string(snapshot.get("sha256"));
      Object size = snapshot.get("size");
      if (!(size instanceof Number number)) {
         return null;
      }
      try {
         return new ApprovalRecord(approvalId, kind, actor, origin, approvedAt, digest,
            new ArtifactRef(path, sha256, number.longValue()));
      } catch (IllegalArgumentException e) {
         return null;
      }
   }

   private static Map<String, Object> artifactMap(ArtifactRef artifact) {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("path", artifact.path());
      map.put("sha256", artifact.sha256());
      map.put("size", artifact.size());
      return map;
   }

   private static Map<String, Object> parseObject(byte[] bytes, Path path) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException(path + " must contain a JSON object");
      }
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, value) -> values.put(String.valueOf(key), value));
      return values;
   }

   private static List<Map<String, Object>> maps(Object value) {
      if (!(value instanceof List<?> list)) {
         throw new IllegalStateException("evidence manifest 'evidence' must be an array");
      }
      List<Map<String, Object>> maps = new ArrayList<>();
      for (Object element : list) {
         if (!(element instanceof Map<?, ?> map)) {
            throw new IllegalStateException("evidence manifest must contain objects");
         }
         Map<String, Object> values = new LinkedHashMap<>();
         map.forEach((key, item) -> values.put(String.valueOf(key), item));
         maps.add(values);
      }
      return maps;
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static List<String> sorted(List<String> values) {
      return List.copyOf(new TreeSet<>(values));
   }

   private static byte[] pretty(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private static void validateFlowId(String flowId) {
      if (flowId == null || !FLOW_ID.matcher(flowId).matches()) {
         throw new IllegalArgumentException("invalid flowId: " + flowId);
      }
   }

   private record EvidenceRow(String evidenceId, String state, String sha256) {
   }

   private record EvidenceView(Workspace workspace, List<EvidenceRow> rows, Set<String> gapIds) {
   }
}
