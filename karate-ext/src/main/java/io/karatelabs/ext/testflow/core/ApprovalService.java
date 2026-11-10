package io.karatelabs.ext.testflow.core;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.clarification.ClarificationReport;
import io.karatelabs.ext.testflow.intake.EvidenceManifest;
import io.karatelabs.ext.testflow.intake.ImageInspectionLedger;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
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
         return store.withLock(() -> ApprovalDigest.requirements(workspace).digest());
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("cannot compute requirements digest", e);
      }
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
      Object raw = flow.data().get("requirementsApproval");
      if (!(raw instanceof Map<?, ?> map)) {
         return null;
      }
      Object approvalId = map.get("approvalId");
      if (!(approvalId instanceof String id) || !APPROVAL_ID.matcher(id).matches()) {
         return null;
      }
      Path recordPath = workspace.resolve("approvals/requirements-" + id + ".json");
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
      String flowId = flowIdFor(approval.approvalId());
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
      ApprovalDigest digest = ApprovalDigest.requirements(workspace);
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
         invalidate(store, approval.approvalId());
         return false;
      }
      if (!snapshotIntact(workspace, approval)) {
         invalidate(store, approval.approvalId());
         return false;
      }
      String current;
      try {
         current = ApprovalDigest.requirements(workspace).digest();
      } catch (RuntimeException e) {
         invalidate(store, approval.approvalId());
         return false;
      }
      if (!current.equals(approval.digest())) {
         invalidate(store, approval.approvalId());
         return false;
      }
      return true;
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

   private void invalidate(FlowStore store, String approvalId) {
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
         Map<String, Object> marker = new LinkedHashMap<>();
         marker.put("approvalId", approvalId);
         marker.put("reason", "definition-changed");
         data.put("requirementsApprovalInvalidated", marker);
         return next.withData(data);
      });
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
      String actor = request.actor();
      if (actor == null || actor.isBlank()) {
         throw new ApprovalRequiredException("an external approval actor is required");
      }
      if (INTERNAL_ACTORS.contains(actor.trim().toLowerCase(Locale.ROOT))) {
         throw new ApprovalRequiredException(
            "stage/model text cannot act as an external approval actor: " + actor);
      }
      String origin = request.origin();
      if (origin == null || !ORIGIN.matcher(origin).matches()) {
         throw new ApprovalRequiredException("an external approval origin is required");
      }
      if (INTERNAL_ORIGINS.contains(origin.toLowerCase(Locale.ROOT))) {
         throw new ApprovalRequiredException(
            "stage/model sources cannot act as an external approval origin: " + origin);
      }
   }

   private String flowIdFor(String approvalId) {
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
               "approvals/requirements-" + approvalId + ".json"))) {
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

   private static Map<String, Object> asMap(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         return Map.of();
      }
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, item) -> values.put(String.valueOf(key), item));
      return values;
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
