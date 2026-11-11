package io.karatelabs.ext.testflow.bug;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.core.ArtifactIO;
import io.karatelabs.ext.agent.llm.SecretRedactor;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/**
 * Creates and locally persists product Bug drafts from formal-run evidence.
 *
 * <p>Creation is gated by {@link BugEvidenceGate}; every rejected bundle returns {@link
 * Optional#empty()} rather than a degraded draft. Accepted drafts are local only:
 * {@code status=draft}, {@code severity/priority=UNTRIAGED}, {@code owner} and
 * {@code externalTrackerKey} unset. JSON, Markdown and artifact links are redacted while
 * {@code secret://} references remain usable. No tracker, notification, network write, release
 * decision or rule-library update is performed.</p>
 */
public final class BugDraftService {

   public static final String BUGS_SCHEMA = "karate-test-flow-bugs/v1";
   public static final String BUGS_FILE = "bugs/bugs.json";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final SecretRedactor SECRETS = new SecretRedactor(Map::of);
   private static final Pattern ASSIGNED_SECRET = Pattern.compile(
      "(?i)(\\b(?:token|password|passwd|secret|api[_-]?key)\\s*[=:]\\s*)[^\\s&,;]+");
   private static final Pattern SECRET_REFERENCE =
      Pattern.compile("secret://[A-Za-z0-9._~:/@+-]+");
   private static final int FINGERPRINT_PREFIX = 12;

   private final BugEvidenceGate gate;

   public BugDraftService() {
      this(new BugEvidenceGate());
   }

   BugDraftService(BugEvidenceGate gate) {
      this.gate = Objects.requireNonNull(gate, "gate");
   }

   /**
    * Returns a draft only when the exact formal product-defect gate passes. Any missing, stale,
    * authoring/dry-run/mock-only or otherwise untrustworthy evidence yields an empty result.
    */
   public Optional<BugDraft> create(BugEvidence evidence) {
      if (!gate.validate(evidence).isEmpty()) {
         return Optional.empty();
      }
      RunEvidence.AssertionOutcome outcome = BugEvidenceGate.failedOutcome(evidence);
      if (outcome == null) {
         return Optional.empty();
      }
      RunEvidence run = evidence.formalRun();
      AutomationManifest manifest = evidence.manifest();
      String failureMessage = join(outcome.failedStep(), outcome.expected(), outcome.actual());
      String fingerprint = fingerprint(evidence, outcome);
      String bugId = "BUG-" + fingerprint.substring(0, FINGERPRINT_PREFIX)
         .toUpperCase(Locale.ROOT);
      List<String> criteria = evidence.approvedCase().metadataStrings("requirementCriteria");
      if (criteria.isEmpty()) {
         criteria = manifest.requirementCriteria();
      }
      List<String> steps = reproductionSteps(evidence.approvedCase().steps());
      String scenario = text(outcome.scenarioStableId());
      String title = evidence.approvedCase().caseId() + "｜"
         + evidence.approvedCase().title() + "｜" + scenario + "｜" + outcome.assertionId();
      String mockDisclosure = "none (real provider " + run.target().provider() + ")";
      BugDraft draft = new BugDraft(BugDraft.SCHEMA, redact(bugId), redact(fingerprint),
         BugDraft.STATUS_DRAFT, evidence.diagnosis().classification().wire(), redact(title),
         redact(failureMessage), redactAll(criteria), redact(evidence.approvedCase().caseId()),
         redact(evidence.approvedCase().priority()), redact(manifest.scriptRef()),
         redact(scenario), redact(outcome.failedStep()), redact(outcome.assertionId()),
         redact(run.runId()), "formal", redact(run.sourceDigest()),
         redact(manifest.approvedCaseDigest()), redact(evidence.firstSeen()),
         redact(evidence.lastSeen()), redactAll(evidence.regressionHistory()),
         redact(run.target().environment()), redact(run.target().url()),
         redact(run.target().provider()),
         redact(evidence.approvedCase().metadataText("protocol")), "",
         redact(mockDisclosure), redact(evidence.approvedCase().preconditions()),
         redactAll(steps), redact(automationReference(evidence)), redact(outcome.expected()),
         redact(outcome.actual()), redact(failureMessage), redactEvidence(evidence.evidence()),
         redactAll(evidence.suppressionDisclosures()), BugDraft.UNTRIAGED, BugDraft.UNTRIAGED,
         null, null, redactAuxiliary(evidence.auxiliary()));
      return Optional.of(draft);
   }

   /**
    * Formal-analysis handoff: creates and persists a draft only when the existing Plan 03 formal
    * gate accepts the exact approved case, manifest, settled real formal run and diagnosis.
    *
    * <p>The ten-section analysis view is retained only in {@code auxiliary}; its historical root
    * causes, similarity levels and global risk never become the Bug's expected/actual/root-cause
    * facts or its severity/priority (both stay {@code UNTRIAGED}). A missing/stale T approval,
    * mock/model/authoring evidence or an incomplete formal bundle returns empty without writing a
    * Bug.</p>
    */
   public Optional<BugDraft> handoffFromAnalysis(Workspace workspace, BugEvidence evidence,
                                                 BugEvidence.AuxiliaryView view)
      throws ApprovalRequiredException {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(evidence, "evidence");
      Objects.requireNonNull(view, "view");
      BugEvidence bound = new BugEvidence(evidence.schema(), evidence.approvedCase(),
         evidence.manifest(), evidence.formalRun(), evidence.diagnosis(), evidence.evidence(),
         view, evidence.firstSeen(), evidence.lastSeen(), evidence.regressionHistory(),
         evidence.suppressionDisclosures(), evidence.automationReference());
      Optional<BugDraft> created = createTrusted(workspace, bound);
      if (created.isEmpty()) {
         return Optional.empty();
      }
      save(workspace, created.get());
      return created;
   }

   /**
    * Trusted workspace-bound creation: the in-memory gate plus the persisted current T approval,
    * approved manifest/static mapping, exact saved run evidence and required artifact bytes.
    * Caller records alone are never authorization.
    */
   public Optional<BugDraft> createTrusted(Workspace workspace, BugEvidence evidence)
      throws ApprovalRequiredException {
      Objects.requireNonNull(workspace, "workspace");
      Optional<BugDraft> created = create(evidence);
      if (created.isEmpty()) {
         return Optional.empty();
      }
      List<ValidationIssue> issues = new ArrayList<>(verifySaved(workspace, created.get()));
      AutomationManifest manifest = evidence.manifest();
      RunEvidence run = evidence.formalRun();
      if (!manifest.approvedCaseDigest().equals(created.get().approvedCaseDigest())
         || !run.approvedCaseDigest().equals(created.get().approvedCaseDigest())) {
         issues.add(ValidationIssue.of("bug.approved-case-digest",
            "the Bug is not bound to the exact approved case digest"));
      }
      if (!manifest.sourceDigest().equals(created.get().sourceDigest())
         || !run.sourceDigest().equals(created.get().sourceDigest())) {
         issues.add(ValidationIssue.of("bug.source-digest",
            "the Bug is not bound to the exact final source digest"));
      }
      if (evidence.diagnosis().approvedCaseDigest().isBlank()
         || evidence.diagnosis().sourceDigest().isBlank()) {
         issues.add(ValidationIssue.of("bug.diagnosis-digest",
            "the diagnosis has no exact case/source digest"));
      }
      return issues.isEmpty() ? created : Optional.empty();
   }

   /**
    * Writes the redacted aggregate {@code bugs/bugs.json} and one {@code BUG-*.md} draft under the
    * flow lock. The draft is revalidated against the current T approval, approved manifest/static
    * mapping, persisted run evidence and artifact bytes; a directly constructed or fabricated
    * draft cannot become trusted formal evidence.
    */
   public List<ArtifactRef> save(Workspace workspace, BugDraft draft) {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(draft, "draft");
      try {
         return new FlowStore(workspace).withLock(() -> saveLocked(workspace, draft));
      } catch (ApprovalRequiredException e) {
         throw new IllegalStateException("the current T approval is not valid", e);
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("cannot save the Bug draft", e);
      }
   }

   private List<ArtifactRef> saveLocked(Workspace workspace, BugDraft draft)
      throws ApprovalRequiredException {
      List<ValidationIssue> issues = verifySaved(workspace, draft);
      if (!issues.isEmpty()) {
         throw new IllegalArgumentException("refusing to persist an unverified Bug draft: "
            + issues.get(0).code());
      }
      BugDraft safe = redactDraft(draft);
      List<Map<String, Object>> bugs = loadBugs(workspace);
      Map<String, Object> value = safe.toMap();
      boolean replaced = false;
      for (int index = 0; index < bugs.size(); index++) {
         Map<String, Object> existing = bugs.get(index);
         if (!safe.fingerprint().equals(existing.get("fingerprint"))) {
            continue;
         }
         value.put("firstSeen", earliest(string(existing.get("firstSeen")),
            string(value.get("firstSeen"))));
         value.put("lastSeen", latest(string(existing.get("lastSeen")),
            string(value.get("lastSeen"))));
         value.put("regressionHistory", history(existing.get("regressionHistory"),
            value.get("regressionHistory")));
         value.put("owner", redactNullable(string(existing.get("owner"))));
         value.put("externalTrackerKey",
            redactNullable(string(existing.get("externalTrackerKey"))));
         bugs.set(index, value);
         replaced = true;
         break;
      }
      if (!replaced) {
         bugs.add(value);
      }
      bugs.sort(Comparator.comparing(bug -> string(bug.get("bugId"))));
      Map<String, Object> document = new LinkedHashMap<>();
      document.put("schema", BUGS_SCHEMA);
      document.put("bugs", bugs);
      var limits = io.karatelabs.ext.testflow.core.ArtifactLimits.defaults();
      List<io.karatelabs.ext.testflow.export.ExportManifest.SourceSnapshot> sources = new ArrayList<>();
      for (BugEvidence.Evidence item : safe.evidence()) {
         var snapshot = io.karatelabs.ext.testflow.export.ExportPublisher.snapshot(workspace.root(), item.relativePath(), limits);
         if (!snapshot.artifact().sha256().equals(item.sha256())) throw new IllegalStateException("Bug evidence changed before export");
         sources.add(snapshot);
      }
      sources.add(io.karatelabs.ext.testflow.export.ExportPublisher.snapshot(workspace.root(), safe.scriptRef(), limits));
      sources.add(io.karatelabs.ext.testflow.export.ExportPublisher.snapshot(workspace.root(), "execution/formal/" + safe.runId() + ".json", limits));
      io.karatelabs.ext.testflow.core.InputBudget.check(document, limits);
      Map<String,byte[]> planned = new LinkedHashMap<>();
      planned.put("bugs/" + safe.bugId() + ".md", safe.markdown().getBytes(StandardCharsets.UTF_8));
      planned.put(BUGS_FILE, pretty(document));
      return io.karatelabs.ext.testflow.export.ExportPublisher.publish(workspace.root(), planned,
         sources, List.of(), workspace.root(), workspace.root(), List.copyOf(planned.keySet()), limits);
   }

   /**
    * Workspace-bound revalidation of one saved/loaded Bug. Returns all issues; an empty list is the
    * only trusted state. Used by save and by report export before consuming a Bug classification.
    */
   public List<ValidationIssue> verifySaved(Workspace workspace, BugDraft draft)
      throws ApprovalRequiredException {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(draft, "draft");
      List<ValidationIssue> issues = new ArrayList<>();
      ApprovalService approvals = new ApprovalService(workspace.projectRoot());
      ApprovalRecord approval;
      try {
         approval = approvals.casesApproval(workspace.flowId());
      } catch (RuntimeException e) {
         throw new ApprovalRequiredException(
            "a current T approval is required before a Bug can be trusted", e);
      }
      if (approval == null) {
         throw new ApprovalRequiredException(
            "a current T approval is required before a Bug can be trusted");
      }
      boolean current;
      try {
         current = approvals.isCurrentCasesReadOnly(approval);
      } catch (RuntimeException e) {
         current = false;
      }
      if (!current) {
         throw new ApprovalRequiredException(
            "the T approval is stale; a Bug cannot be trusted");
      }
      List<String> selected = selectedCases(workspace, approval, issues);
      if (!selected.contains(draft.caseId())) {
         issues.add(ValidationIssue.of("bug.case.unselected",
            "the Bug case is not in the current T selection"));
      }
      List<CanonicalCase> canonical = canonicalCases(workspace);
      CanonicalCase approved = null;
      for (CanonicalCase value : canonical) {
         if (value.caseId().equals(draft.caseId())) {
            approved = value;
            break;
         }
      }
      if (approved == null || !approved.formal()) {
         issues.add(ValidationIssue.of("bug.case.missing",
            "the Bug case is not a current formal canonical case"));
         return List.copyOf(issues);
      }
      String expectedCaseDigest = AutomationManifest.caseDigest(approved);
      if (!expectedCaseDigest.equals(draft.approvedCaseDigest())) {
         issues.add(ValidationIssue.of("bug.case-digest",
            "the Bug approved-case digest does not match the current approved case"));
      }
      ApprovedEvidenceIndex index = ApprovedEvidenceIndex.load(workspace, canonical,
         new LinkedHashSet<>(selected));
      ApprovedEvidenceIndex.CaseExpectation expectation = index.forCase(draft.caseId());
      ApprovedEvidenceIndex.UnitExpectation unit = null;
      if (expectation == null || !expectation.available()) {
         issues.add(ValidationIssue.of("bug.approved-expectation",
            "no complete persisted approved manifest/static expectation is available"));
      } else {
         unit = expectation.unitFor(draft.scriptRef(), draft.sourceDigest());
         if (unit == null) {
            issues.add(ValidationIssue.of("bug.script.not-approved",
               "the Bug script/source is not an approved automation unit"));
         } else {
            if (!unit.scriptRef().equals(draft.scriptRef())) {
               issues.add(ValidationIssue.of("bug.script.not-approved",
                  "the Bug script is not the approved script reference"));
            }
            if (!unit.sourceDigest().equals(draft.sourceDigest())) {
               issues.add(ValidationIssue.of("bug.source-digest",
                  "the Bug does not bind the approved unit source digest"));
            }
            if (!unit.scenarioStableIds().contains(draft.scenarioStableId())) {
               issues.add(ValidationIssue.of("bug.scenario.not-approved",
                  "the Bug scenario is not in the approved unit mapping"));
            }
            if (!unit.assertionIds().contains(draft.assertionId())) {
               issues.add(ValidationIssue.of("bug.assertion.not-approved",
                  "the Bug assertion is not in the approved unit mapping"));
            }
            if (!unit.approvesPair(draft.scenarioStableId(), draft.assertionId())) {
               issues.add(ValidationIssue.of("bug.assertion-scenario.not-approved",
                  "the Bug assertion and scenario are not an exact approved pair"));
            }
            if (!verifyArtifact(workspace, draft.scriptRef(), draft.sourceDigest())) {
               issues.add(ValidationIssue.of("bug.script.bytes",
                  "the saved script bytes do not match the approved source digest"));
            }
         }
      }
      RunEvidence evidence = verifiedReceipt(workspace, draft, expectedCaseDigest, unit, issues);
      if (evidence != null) {
         if (!RunEvidence.ORIGIN_FORMAL.equals(evidence.origin())
            || !RunEvidence.STATUS_FAILED.equals(evidence.terminalStatus())
            || !evidence.settled() || evidence.dryRun() || evidence.simulated()
            || evidence.modelInvoked() || !evidence.realRun()
            || !draft.sourceDigest().equals(evidence.sourceDigest())
            || !draft.approvedCaseDigest().equals(evidence.approvedCaseDigest())) {
            issues.add(ValidationIssue.of("bug.run.binding",
               "the saved run evidence is not the exact settled real failed formal run"));
         }
         if (!realProvider(evidence) || !qualifier(evidence).isEmpty()) {
            issues.add(ValidationIssue.of("bug.run.real-provider",
               "the saved run is not a real non-mock/model/oracle SUT/provider run"));
         }
         RunEvidence.TargetEvidence target = evidence.target();
         if (target.environment().isBlank() || target.provider().isBlank()
            || !target.navigationReached() || target.url().isBlank()
            || !target.url().equals(target.reachedUrl())) {
            issues.add(ValidationIssue.of("bug.run.target",
               "the saved run did not reach the exact real target"));
         }
         RunEvidence.AssertionOutcome outcome = failedOutcome(evidence, draft.assertionId());
         if (outcome == null
            || outcome.expected().isBlank() || outcome.actual().isBlank()
            || outcome.expected().equals(outcome.actual())
            || outcome.failedStep().isBlank()
            || !draft.scenarioStableId().equals(outcome.scenarioStableId())) {
            issues.add(ValidationIssue.of("bug.run.outcome",
               "the Bug is not the exact failed approved assertion outcome"));
         } else {
            String fingerprint = fingerprint(draft.caseId(), outcome.scenarioStableId(),
               outcome.assertionId(), outcome.failedStep(), outcome.expected(),
               outcome.actual());
            if (!fingerprint.equals(draft.fingerprint())
               || !("BUG-" + fingerprint.substring(0, FINGERPRINT_PREFIX)
                  .toUpperCase(Locale.ROOT)).equals(draft.bugId())) {
               issues.add(ValidationIssue.of("bug.fingerprint",
                  "the Bug id/fingerprint is not derived from the exact failure signature"));
            }
            if (!redact(outcome.expected()).equals(draft.expected())
               || !redact(outcome.actual()).equals(draft.actual())
               || !redact(outcome.failedStep()).equals(draft.failedStep())) {
               issues.add(ValidationIssue.of("bug.run.redacted-outcome",
                  "the redacted Bug outcome does not match the persisted raw outcome"));
            }
         }
      }
      boolean runArtifactTraced = false;
      Map<String, String> runArtifacts = runArtifactSet(workspace, draft.runId(), evidence, issues);
      for (String type : BugEvidence.REQUIRED_EVIDENCE_TYPES) {
         BugEvidence.Evidence item = null;
         for (BugEvidence.Evidence candidate : draft.evidence()) {
            if (type.equals(candidate.type())) {
               item = candidate;
               break;
            }
         }
         if (item == null) {
            issues.add(ValidationIssue.of("bug.evidence.missing:" + type,
               "the required " + type + " evidence is missing"));
            continue;
         }
         if (item.relativePath().isBlank()
            || !item.sha256().matches("[0-9a-f]{64}")
            || !BugEvidence.ORIGIN_FORMAL_RUN.equals(item.origin())
            || !draft.runId().equals(item.runId())
            || !runOwned(item.relativePath(), draft.runId())) {
            issues.add(ValidationIssue.of("bug.evidence.path:" + type,
               "the required " + type + " evidence must be an artifact of the exact run"));
            continue;
         }
         if (!verifyArtifact(workspace, item.relativePath(), item.sha256())) {
            issues.add(ValidationIssue.of("bug.evidence.artifact:" + type,
               "the required " + type + " artifact is missing or changed"));
         }
         if (!item.sha256().equals(runArtifacts.get(item.relativePath()))) {
            issues.add(ValidationIssue.of("bug.evidence.membership:" + type,
               "the required " + type + " artifact is not an original artifact of the run"));
         }
         if (item.relativePath().equals("runs/" + draft.runId()
            + "/testflow-run-evidence.json")) {
            runArtifactTraced = true;
         }
      }
      if (!runArtifactTraced) {
         issues.add(ValidationIssue.of("bug.evidence.run-artifact",
            "no mandatory evidence points at the exact saved run artifact"));
      }
      return List.copyOf(issues);
   }

   private static List<String> selectedCases(Workspace workspace, ApprovalRecord approval,
                                             List<ValidationIssue> issues) {
      Path path = workspace.resolve(approval.snapshot().path());
      if (!safeRegular(path)) {
         issues.add(ValidationIssue.of("bug.approval.snapshot",
            "the current T approval snapshot is missing or not a regular file"));
         return List.of();
      }
      try {
         byte[] bytes = ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, io.karatelabs.ext.testflow.core.ArtifactLimits.defaults().maxStageOutputBytes());
         if (!approval.snapshot().sha256().equals(Sha256.a(bytes))
            || approval.snapshot().size() != bytes.length) {
            issues.add(ValidationIssue.of("bug.approval.snapshot",
               "the current T approval snapshot bytes changed"));
            return List.of();
         }
         Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?> map)) {
            issues.add(ValidationIssue.of("bug.approval.snapshot",
               "the T approval snapshot is not a JSON object"));
            return List.of();
         }
         return strings(map.get("selectedCaseIds"));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the T approval snapshot", e);
      } catch (RuntimeException e) {
         issues.add(ValidationIssue.of("bug.approval.snapshot",
            "the T approval snapshot is unreadable"));
         return List.of();
      }
   }

   private static List<CanonicalCase> canonicalCases(Workspace workspace) {
      Path path = workspace.resolve("design/canonical-cases.json");
      if (!safeRegular(path)) {
         return List.of();
      }
      try {
         return new CanonicalCaseValidator().read(MAPPER.readTree(ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, io.karatelabs.ext.testflow.core.ArtifactLimits.defaults().maxStageOutputBytes())));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read canonical cases", e);
      } catch (RuntimeException e) {
         return List.of();
      }
   }

   /**
    * Authenticates the exact saved run evidence through the formal link receipt before any Bug
    * mandatory artifact may use its inventory. The link schema, exact run/case identity, current
    * approved case/source digests, evidence-ref ownership and the link's recorded evidence digest
    * must all match the actual evidence bytes. A locally edited RunEvidence file therefore cannot
    * add a fake artifact, and an untrusted/missing receipt rejects the Bug with explicit issues.
    */
   private static RunEvidence verifiedReceipt(Workspace workspace, BugDraft draft,
                                              String expectedCaseDigest,
                                              ApprovedEvidenceIndex.UnitExpectation unit,
                                              List<ValidationIssue> issues) {
      String runId = draft.runId();
      if (runId == null || !runId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")) {
         issues.add(ValidationIssue.of("bug.receipt.run-id",
            "the Bug has no safe exact run id for a formal receipt"));
         return null;
      }
      String evidencePath = "runs/" + runId + "/testflow-run-evidence.json";
      Path linkPath = workspace.resolve("execution/formal/" + runId + ".json");
      if (!safeRegular(linkPath)) {
         issues.add(ValidationIssue.of("bug.receipt.missing",
            "the exact formal link receipt is missing or unreadable"));
         return null;
      }
      Map<String, Object> link;
      try {
         Object parsed = Json.parseStrict(new String(ArtifactIO.readChecked(linkPath.toAbsolutePath().getParent(), linkPath, io.karatelabs.ext.testflow.core.ArtifactLimits.defaults().maxStageOutputBytes()), StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?> map)) {
            issues.add(ValidationIssue.of("bug.receipt.schema",
               "the formal link receipt is not a JSON object"));
            return null;
         }
         link = new LinkedHashMap<>();
         map.forEach((key, value) -> link.put(String.valueOf(key), value));
      } catch (IOException | RuntimeException e) {
         issues.add(ValidationIssue.of("bug.receipt.unreadable",
            "the formal link receipt is unreadable"));
         return null;
      }
      boolean trusted = true;
      if (!io.karatelabs.ext.testflow.execution.ExecutionEvidenceLinker.SCHEMA
         .equals(string(link.get("schema")))) {
         issues.add(ValidationIssue.of("bug.receipt.schema",
            "the formal link receipt schema is not trusted"));
         trusted = false;
      }
      if (!draft.caseId().equals(string(link.get("caseId")))
         || !runId.equals(string(link.get("runId")))) {
         issues.add(ValidationIssue.of("bug.receipt.identity",
            "the formal link receipt does not name this exact case/run"));
         trusted = false;
      }
      if (!draft.sourceDigest().equals(string(link.get("sourceDigest")))
         || !expectedCaseDigest.equals(string(link.get("approvedCaseDigest")))) {
         issues.add(ValidationIssue.of("bug.receipt.current-digests",
            "the formal link receipt does not bind the current approved case/source"));
         trusted = false;
      }
      String evidenceRef = string(link.get("evidenceRef"));
      if (!evidencePath.equals(evidenceRef)) {
         issues.add(ValidationIssue.of("bug.receipt.evidence-ref",
            "the formal link receipt does not name the exact run-owned evidence artifact"));
         trusted = false;
      }
      String recordedSha = "";
      long recordedSize = -1L;
      if (link.get("artifacts") instanceof List<?> artifacts) {
         for (Object element : artifacts) {
            if (element instanceof Map<?, ?> artifact
               && evidencePath.equals(string(artifact.get("path")))) {
               recordedSha = string(artifact.get("sha256"));
               recordedSize = artifact.get("size") instanceof Number size
                  ? size.longValue() : -1L;
               break;
            }
         }
      }
      if (recordedSha.isBlank() || recordedSize < 0) {
         issues.add(ValidationIssue.of("bug.receipt.inventory",
            "the formal receipt inventory does not contain the run evidence digest"));
         trusted = false;
      }
      Path evidenceFile = workspace.resolve(evidencePath);
      if (!safeRegular(evidenceFile)) {
         issues.add(ValidationIssue.of("bug.receipt.evidence-missing",
            "the exact saved run evidence is missing or not a regular file"));
         return null;
      }
      RunEvidence evidence;
      try {
         byte[] bytes = ArtifactIO.readChecked(evidenceFile.toAbsolutePath().getParent(), evidenceFile, io.karatelabs.ext.testflow.core.ArtifactLimits.defaults().maxStageOutputBytes());
         if (!Sha256.a(bytes).equals(recordedSha) || bytes.length != recordedSize) {
            issues.add(ValidationIssue.of("bug.receipt.digest",
               "the saved run evidence bytes do not match the formal receipt digest"));
            return null;
         }
         evidence = MAPPER.readValue(bytes, RunEvidence.class);
      } catch (IOException | RuntimeException e) {
         issues.add(ValidationIssue.of("bug.receipt.evidence-unreadable",
            "the saved run evidence is unreadable"));
         return null;
      }
      if (!runId.equals(evidence.runId())
         || !draft.sourceDigest().equals(evidence.sourceDigest())
         || !expectedCaseDigest.equals(evidence.approvedCaseDigest())) {
         issues.add(ValidationIssue.of("bug.receipt.evidence-binding",
            "the saved run evidence does not bind this exact case/source/run"));
         trusted = false;
      }
      boolean unitMatches = false;
      for (RunEvidence.Unit selected : evidence.selectedUnits()) {
         if (!selected.caseId().isBlank() && !selected.caseId().equals(draft.caseId())) {
            trusted = false;
         }
         if (draft.scenarioStableId().equals(selected.scenarioStableId())
            && selected.assertionIds().contains(draft.assertionId())) {
            unitMatches = true;
         }
      }
      for (RunEvidence.Unit executed : evidence.executedUnits()) {
         if (!executed.caseId().isBlank() && !executed.caseId().equals(draft.caseId())) {
            trusted = false;
         }
      }
      if (!unitMatches) {
         issues.add(ValidationIssue.of("bug.receipt.case-unit",
            "the receipt's selected unit identity is not the Bug's approved case/unit"));
         trusted = false;
      }
      if (unit != null && !unit.scriptRef().equals(draft.scriptRef())) {
         issues.add(ValidationIssue.of("bug.receipt.case-unit",
            "the Bug unit is not the approved exact unit"));
         trusted = false;
      }
      return trusted ? evidence : null;
   }

   private static RunEvidence.AssertionOutcome failedOutcome(RunEvidence evidence,
                                                              String assertionId) {
      for (RunEvidence.AssertionOutcome outcome : evidence.assertions()) {
         if (outcome.actualAssertion() && RunEvidence.STATUS_FAILED.equals(outcome.status())
            && outcome.assertionId().equals(assertionId)) {
            return outcome;
         }
      }
      return null;
   }

   private static boolean realProvider(RunEvidence evidence) {
      if (!RunEvidence.ORIGIN_FORMAL.equals(evidence.origin()) || !evidence.realRun()
         || evidence.dryRun() || evidence.simulated() || evidence.modelInvoked()) {
         return false;
      }
      RunEvidence.TargetEvidence target = evidence.target();
      if (target.environment().isBlank() || target.provider().isBlank()
         || !target.navigationReached() || target.url().isBlank()
         || !target.url().equals(target.reachedUrl())) {
         return false;
      }
      return qualifier(evidence).isEmpty();
   }

   private static String qualifier(RunEvidence evidence) {
      for (String key : List.of("mockOnly", "oracleOnly", "modelOnly")) {
         Object value = evidence.attributes().get(key);
         if (Boolean.TRUE.equals(value)
            || (value instanceof String text && "true".equalsIgnoreCase(text.trim()))) {
            return key;
         }
      }
      Object declared = evidence.attributes().get("evidenceQualifier");
      if (declared instanceof String text && !text.isBlank()) {
         return text.toLowerCase(Locale.ROOT);
      }
      String provider = evidence.target().provider().toLowerCase(Locale.ROOT);
      if (provider.contains("mock") || provider.contains("oracle")
         || provider.contains("model")) {
         return provider;
      }
      return "";
   }

   private static Map<String, String> runArtifactSet(Workspace workspace, String runId,
                                                     RunEvidence evidence,
                                                     List<ValidationIssue> issues) {
      Map<String, String> artifacts = new LinkedHashMap<>();
      String evidencePath = "runs/" + runId + "/testflow-run-evidence.json";
      Path evidenceFile = workspace.resolve(evidencePath);
      if (safeRegular(evidenceFile)) {
         try {
            byte[] bytes = ArtifactIO.readChecked(evidenceFile.toAbsolutePath().getParent(), evidenceFile, io.karatelabs.ext.testflow.core.ArtifactLimits.defaults().maxStageOutputBytes());
            artifacts.put(evidencePath, Sha256.a(bytes));
         } catch (IOException e) {
            issues.add(ValidationIssue.of("bug.run.evidence",
               "the exact run evidence is unreadable"));
         }
      }
      if (evidence != null) {
         for (io.karatelabs.ext.testflow.core.ArtifactRef artifact : evidence.artifacts()) {
            String path = artifact.path();
            if (path == null || path.isBlank() || !runOwned(path, runId)) {
               continue;
            }
            artifacts.put(path, artifact.sha256());
         }
      }
      return artifacts;
   }

   /**
    * A mandatory artifact must be a normalized relative path owned by the exact run directory.
    * A string prefix alone is not ownership: {@code runs/<id>/../other/...} normalizes away.
    */
   private static boolean runOwned(String relative, String runId) {
      try {
         Path path = Path.of(relative);
         if (path.isAbsolute() || relative.indexOf('\\') >= 0) {
            return false;
         }
         String normalized = path.normalize().toString().replace('\\', '/');
         return normalized.equals(relative)
            && normalized.startsWith("runs/" + runId + "/");
      } catch (RuntimeException e) {
         return false;
      }
   }

   private static boolean verifyArtifact(Workspace workspace, String relative, String sha) {
      try {
         Path path = workspace.resolve(relative);
         if (!safeRegular(path)) {
            return false;
         }
         return Sha256.a(ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, io.karatelabs.ext.testflow.core.ArtifactLimits.defaults().maxStageOutputBytes())).equals(sha);
      } catch (IOException | RuntimeException e) {
         return false;
      }
   }

   private static boolean safeRegular(Path path) {
      return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
         && !Files.isSymbolicLink(path);
   }

   private static BugDraft redactDraft(BugDraft draft) {
      Object redacted = redactValue(draft.toMap());
      if (!(redacted instanceof Map<?, ?> map)) {
         throw new IllegalStateException("cannot redact the Bug draft");
      }
      @SuppressWarnings("unchecked")
      Map<String, Object> value = (Map<String, Object>) map;
      return BugDraft.fromMap(value);
   }

   private static Object redactValue(Object value) {
      if (value instanceof String text) {
         return redact(text);
      }
      if (value instanceof Map<?, ?> map) {
         Map<String, Object> copy = new LinkedHashMap<>();
         map.forEach((key, item) -> copy.put(redact(String.valueOf(key)),
            redactValue(item)));
         return copy;
      }
      if (value instanceof List<?> list) {
         List<Object> copy = new ArrayList<>();
         for (Object item : list) {
            copy.add(redactValue(item));
         }
         return copy;
      }
      return value;
   }

   private static String redactNullable(String value) {
      return value == null || value.isBlank() ? null : redact(value);
   }

   public static String redact(String value) {
      if (value == null || value.isBlank()) {
         return value == null ? "" : value;
      }
      Matcher matcher = SECRET_REFERENCE.matcher(value);
      StringBuilder redacted = new StringBuilder(value.length());
      int last = 0;
      while (matcher.find()) {
         redacted.append(redactSegment(value.substring(last, matcher.start())));
         redacted.append(matcher.group());
         last = matcher.end();
      }
      redacted.append(redactSegment(value.substring(last)));
      return redacted.toString();
   }

   private static String redactSegment(String value) {
      String masked = SECRETS.apply(value);
      return ASSIGNED_SECRET.matcher(masked).replaceAll("$1‹masked›");
   }

   private static List<String> redactAll(List<String> values) {
      List<String> redacted = new ArrayList<>();
      for (String value : values) {
         redacted.add(redact(value));
      }
      return redacted;
   }

   private static List<BugEvidence.Evidence> redactEvidence(
      List<BugEvidence.Evidence> values) {
      List<BugEvidence.Evidence> redacted = new ArrayList<>();
      for (BugEvidence.Evidence value : values) {
         redacted.add(new BugEvidence.Evidence(redact(value.evidenceId()), redact(value.type()),
            redact(value.origin()), redact(value.runId()), redact(value.relativePath()),
            redact(value.sha256()), redact(value.mediaType()), redact(value.description())));
      }
      return redacted;
   }

   private static BugEvidence.AuxiliaryView redactAuxiliary(
      BugEvidence.AuxiliaryView value) {
      Map<String, String> scope = new LinkedHashMap<>();
      value.regressionScope().forEach((key, item) -> scope.put(redact(key), redact(item)));
      return new BugEvidence.AuxiliaryView(redact(value.inputSummary()),
         redact(value.phenomenon()), redactAll(value.impactedModules()),
         redactAll(value.logTroubleshooting()), redactAll(value.sqlTroubleshooting()),
         redactAll(value.historicalBugs()), scope, redact(value.riskLevel()),
         redactAll(value.hypotheses()), redactAll(value.manualReviewChecklist()));
   }

   private static String automationReference(BugEvidence evidence) {
      return evidence.automationReference().isBlank()
         ? evidence.manifest().scriptRef() : evidence.automationReference();
   }

   private static List<String> reproductionSteps(String steps) {
      List<String> values = new ArrayList<>();
      for (String line : text(steps).split("\\R")) {
         if (!line.isBlank()) {
            values.add(line.trim());
         }
      }
      return List.copyOf(values);
   }

   /**
    * Fingerprint = case + stable scenario + stable assertion + normalized failure signature. It is
    * stable across repeated runs and does not deduplicate by title similarity.
    */
   static String fingerprint(BugEvidence evidence,
                             RunEvidence.AssertionOutcome outcome) {
      return fingerprint(evidence.approvedCase().caseId(), outcome.scenarioStableId(),
         outcome.assertionId(), outcome.failedStep(), outcome.expected(), outcome.actual());
   }

   static String fingerprint(String caseId, String scenario, String assertion, String failedStep,
                             String expected, String actual) {
      String signature = caseId + "\n" + scenario + "\n" + assertion + "\n"
         + normalize(failedStep + "|" + expected + "|" + actual);
      return io.karatelabs.ext.common.Sha256.a(signature.getBytes(StandardCharsets.UTF_8));
   }

   static String normalize(String value) {
      String lower = value == null ? "" : value.toLowerCase(Locale.ROOT);
      lower = lower.replaceAll("\\s+", " ").trim();
      lower = lower.replaceAll("\\b[0-9a-f]{8,}\\b", "<hex>");
      return lower.replaceAll("\\b\\d+\\b", "#");
   }

   private static List<Map<String, Object>> loadBugs(Workspace workspace) {
      java.nio.file.Path path = workspace.resolve(BUGS_FILE);
      if (java.nio.file.Files.isSymbolicLink(path)) {
         throw new IllegalArgumentException("Bug index is a symbolic link: " + BUGS_FILE);
      }
      if (!safeRegular(path)) {
         if (java.nio.file.Files.exists(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw new IllegalArgumentException("Bug index is unreadable: " + BUGS_FILE);
         }
         return new ArrayList<>();
      }
      Object parsed;
      try {
         parsed = Json.parseStrict(new String(ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, io.karatelabs.ext.testflow.core.ArtifactLimits.defaults().maxStageOutputBytes()), StandardCharsets.UTF_8));
      } catch (java.io.IOException e) {
         throw new IllegalArgumentException("Bug index is unreadable: " + BUGS_FILE, e);
      }
      if (!(parsed instanceof Map<?, ?> document)) {
         throw new IllegalStateException("Bug drafts are not a JSON object: " + path);
      }
      if (!BUGS_SCHEMA.equals(string(document.get("schema")))) {
         throw new IllegalStateException("Bug draft schema is not " + BUGS_SCHEMA);
      }
      List<Map<String, Object>> bugs = new ArrayList<>();
      if (document.get("bugs") instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof Map<?, ?> map) {
               Map<String, Object> value = new LinkedHashMap<>();
               map.forEach((key, item) -> value.put(String.valueOf(key), item));
               bugs.add(value);
            }
         }
      }
      return bugs;
   }

   private static byte[] pretty(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private static List<String> history(Object first, Object second) {
      Set<String> values = new LinkedHashSet<>();
      for (Object source : List.of(first, second)) {
         if (source instanceof List<?> list) {
            for (Object element : list) {
               if (element instanceof String text && !text.isBlank()) {
                  values.add(text);
               }
            }
         }
      }
      return List.copyOf(values);
   }

   private static String earliest(String first, String second) {
      if (first.isBlank()) {
         return second;
      }
      if (second.isBlank()) {
         return first;
      }
      return first.compareTo(second) <= 0 ? first : second;
   }

   private static String latest(String first, String second) {
      if (first.isBlank()) {
         return second;
      }
      if (second.isBlank()) {
         return first;
      }
      return first.compareTo(second) >= 0 ? first : second;
   }

   private static String join(String... values) {
      List<String> parts = new ArrayList<>();
      for (String value : values) {
         if (value != null && !value.isBlank()) {
            parts.add(value.trim());
         }
      }
      return String.join(" | ", parts);
   }

   private static String string(Object value) {
      return value instanceof String text ? text : "";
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

   private static String text(String value) {
      return value == null ? "" : value;
   }
}
