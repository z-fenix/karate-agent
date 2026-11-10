package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.max.jsapi.Harness;
import io.karatelabs.ext.max.run.MaxWorkspace;
import io.karatelabs.ext.robot.MatchBinding;
import io.karatelabs.ext.testflow.automation.AuthoringContext;
import io.karatelabs.ext.testflow.automation.AuthoringResult;
import io.karatelabs.ext.testflow.automation.AutomationChannel;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.AutomationManifestValidator;
import io.karatelabs.ext.testflow.automation.ChannelCapabilities;
import io.karatelabs.ext.testflow.automation.ChannelContext;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.js.Engine;
import io.karatelabs.js.JavaInvokable;
import io.karatelabs.js.SimpleObject;
import io.karatelabs.js.Terms;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/**
 * Restricted desktop Web authoring channel.
 *
 * <p>Routing is eligibility only. {@link #author(AuthoringContext)} re-reads the persisted flow
 * under the flow lock immediately before any write: the exact T approval, its snapshot, the
 * selected ids and execution policy must still match, the current canonical-case digest must equal
 * the approved digest, and only explicit {@code automation.candidate=yes} is authorable.</p>
 *
 * <p><b>Direct design.</b> The approved case is the only business oracle. Explicit live-DOM page
 * evidence supplies navigation, stable locators, observed text and screenshots; static prototype or
 * markup is never executable proof. The channel renders deterministic {@code checks/*.js} using
 * only Robot/Check bindings, replays the exact final bytes with a clean, model-free local replay,
 * and keeps the manifest {@code implemented}/{@code not-validated}. A missing stable locator or
 * non-DOM evidence blocks the case instead of guessing or substituting markup.</p>
 *
 * <p><b>Recording-backed.</b> A recording may be used only when
 * {@link RecordingAuthoringAdapter#canAuthor(String)} proves a real, current, replayable transcript
 * bound to the approved case/policy. The harness is then invoked through its JSAPI; a fabricated or
 * stale recording is blocked without invoking it.</p>
 *
 * <p>Desktop CDP/W3C only. Native mobile/Appium is not this channel.</p>
 */
public final class WebBrowserChannel implements AutomationChannel {

   public static final String CHANNEL_ID = "web-browser";
   public static final String CHECK_DIRECTORY = "automation/checks";
   public static final String EVIDENCE_DIRECTORY = "automation/evidence";
   public static final String PAGE_EVIDENCE_ASSET = "pageEvidence";
   public static final String RECORDING_ASSET = "recordingRunId";

   private static final Pattern CASE_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Pattern APPROVAL_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Pattern STABLE_ID =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{0,127}");
   private static final Pattern REQUIREMENT_PARENT =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*");
   private static final Pattern REQUIREMENT_CRITERION =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*/[A-Za-z0-9][A-Za-z0-9._:-]*");
   private static final Pattern ASSERTION_PLAN = Pattern.compile(
      "^(" + STABLE_ID.pattern() + ")\\s+text\\s+(.+)$");
   private static final Pattern UNQUOTED_TOKEN =
      Pattern.compile("[A-Za-z0-9_./:@${}-]+");
   private static final Pattern ID_LOCATOR = Pattern.compile("^#([A-Za-z_][A-Za-z0-9_-]*)$");
   private static final Pattern ATTRIBUTE_LOCATOR =
      Pattern.compile("^\\[([A-Za-z_][A-Za-z0-9_-]*)(?:=|\\*=)\\s*[\"']?([^\\]\"'\\s]+)[\"']?\\]$");
   private static final Pattern LOCATOR_LITERAL = Pattern.compile(
      "bot\\.(?:text|wait|act)\\(\\s*\"([^\"]+)\"");
   private static final Pattern ABSOLUTE_WEB_URL =
      Pattern.compile("(?i)^(https?)://([^/\\s?#]+)");
   private static final Set<String> MOBILE_PROTOCOLS = Set.of("mobile", "appium");
   private static final Set<String> MOBILE_SURFACES = Set.of(
      "mobile", "native", "native-mobile", "appium", "ios", "android");
   private static final Set<String> DESKTOP_PROVIDERS = Set.of("cdp", "w3c");
   private static final Set<String> DESKTOP_BROWSERS = Set.of(
      "cdp", "w3c", "chrome", "chromium", "desktop");
   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private final HarnessAuthorGateway harnessAuthor;
   private final RecordingAuthoringAdapter recordings;

   public WebBrowserChannel() {
      this(null, null);
   }

   public WebBrowserChannel(HarnessAuthorGateway harnessAuthor) {
      this(harnessAuthor, null);
   }

   public WebBrowserChannel(HarnessAuthorGateway harnessAuthor,
                            RecordingAuthoringAdapter recordings) {
      this.harnessAuthor = harnessAuthor;
      this.recordings = recordings;
   }

   @Override
   public String id() {
      return CHANNEL_ID;
   }

   @Override
   public boolean supports(CanonicalCase testCase) {
      if (testCase == null || !testCase.formal()) {
         return false;
      }
      if (!"yes".equals(automationCandidate(testCase))) {
         return false;
      }
      if (!"ui".equalsIgnoreCase(testCase.metadataText("caseType"))) {
         return false;
      }
      String protocol = lower(testCase.metadataText("protocol"));
      String surface = lower(testCase.metadataText("surface"));
      String layer = lower(text(testCase.metadataMap("automation").get("layer")));
      if (MOBILE_PROTOCOLS.contains(protocol) || MOBILE_SURFACES.contains(surface)
         || MOBILE_SURFACES.contains(layer) || "api".equals(layer)) {
         return false;
      }
      if (!Set.of("web", "ui", "browser").contains(surface)) {
         return false;
      }
      if (!Set.of("http", "https", "web").contains(protocol)) {
         return false;
      }
      return ABSOLUTE_WEB_URL.matcher(testCase.metadataText("target").trim()).find();
   }

   @Override
   public ChannelCapabilities capabilities(ChannelContext context) {
      return new ChannelCapabilities(CHANNEL_ID, "web", List.of("web"), "", true,
         true, false, false, true, false, false);
   }

   @Override
   public AuthoringResult author(AuthoringContext context) {
      Objects.requireNonNull(context, "context");
      FlowStore store = new FlowStore(context.workspace());
      try {
         return store.withLock(() -> authorLocked(context, store));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("Web authoring failed", e);
      }
   }

   /** Candidate-source variant used by {@link WebAuthoringExtension}. */
   AuthoringResult authorCandidate(AuthoringContext context, String candidateSource) {
      Objects.requireNonNull(context, "context");
      Objects.requireNonNull(candidateSource, "candidateSource");
      FlowStore store = new FlowStore(context.workspace());
      try {
         return store.withLock(() -> {
            CanonicalCase current = validateCurrentAuthorization(context, store);
            return publishCandidate(context, current,
               candidateSource.getBytes(StandardCharsets.UTF_8), false, "");
         });
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("Web candidate authoring failed", e);
      }
   }

   private AuthoringResult authorLocked(AuthoringContext context, FlowStore store) {
      CanonicalCase current = validateCurrentAuthorization(context, store);
      String recordingRunId = text(context.channelContext().protocolAssets()
         .get(RECORDING_ASSET)).trim();
      if (!recordingRunId.isEmpty()) {
         return authorRecording(context, current, recordingRunId);
      }
      try {
         PageEvidence page = PageEvidence.from(context.workspace(),
            context.channelContext(), current, context.executionPolicy());
         List<Assertion> assertions = approvedAssertions(current);
         validatePageEvidence(page, assertions, context.executionPolicy(), current);
         String source = renderSource(current, page, assertions);
         return publishCandidate(context, current, source.getBytes(StandardCharsets.UTF_8),
            false, "");
      } catch (WebBlocked blocked) {
         return blocked(current, blocked.getMessage());
      }
   }

   private AuthoringResult authorRecording(AuthoringContext context, CanonicalCase current,
                                           String recordingRunId) {
      RecordingAuthoringAdapter adapter = recordings != null ? recordings
         : RecordingAuthoringAdapter.of(context);
      if (!adapter.canAuthor(recordingRunId)) {
         return blocked(current, "recording.notReplayable: recording '" + recordingRunId
            + "' is not a current replayable recording bound to the approved case and policy");
      }
      HarnessAuthorGateway gateway = harnessAuthor != null ? harnessAuthor
         : HarnessAuthorGateway.jsapi(context.workspace().projectRoot());
      Map<String, Object> outcome;
      try {
         outcome = gateway.author(recordingRunId, Map.of("name", current.caseId(),
            "overwrite", true, "async", false));
      } catch (RuntimeException e) {
         return blocked(current, "recording.harnessFailed: " + message(e));
      }
      String error = text(outcome.get("error"));
      if (!error.isEmpty()) {
         return blocked(current, "recording.harnessFailed: " + error);
      }
      String checkName = text(outcome.get("check"));
      if (checkName.isBlank()) {
         checkName = current.caseId() + ".js";
      }
      if (checkName.contains("..") || checkName.startsWith("/")) {
         return blocked(current, "recording.checkPath: the authored check path is unsafe");
      }
      Path projectCheck = MaxWorkspace.checksDir(context.workspace().projectRoot())
         .resolve(checkName);
      if (!Files.isRegularFile(projectCheck)) {
         return blocked(current, "recording.checkMissing: the harness reported success but "
            + "checks/" + checkName + " does not exist");
      }
      byte[] bytes;
      try {
         bytes = Files.readAllBytes(projectCheck);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the recording-authored Web check", e);
      }
      try {
         if (context.channelContext().protocolAssets().get(PAGE_EVIDENCE_ASSET)
            instanceof Map<?, ?>) {
            return publishCandidate(context, current, bytes, true, recordingRunId);
         }
         return publishRecording(context, current, bytes, recordingRunId);
      } catch (WebBlocked blocked) {
         return blocked(current, blocked.getMessage());
      }
   }

   /**
    * Validates and publishes exact final bytes. Direct design renders the bytes first; the
    * candidate path supplies model-authored bytes. Both replay the exact bytes before publication.
    */
   private AuthoringResult publishCandidate(AuthoringContext context, CanonicalCase current,
                                            byte[] candidateBytes, boolean usedRecording,
                                            String authoringRunId) {
      PageEvidence page;
      List<Assertion> assertions;
      try {
         page = PageEvidence.from(context.workspace(), context.channelContext(), current,
            context.executionPolicy());
         assertions = approvedAssertions(current);
         validatePageEvidence(page, assertions, context.executionPolicy(), current);
      } catch (WebBlocked blocked) {
         return blocked(current, blocked.getMessage());
      }

      String source = new String(candidateBytes, StandardCharsets.UTF_8);
      SourceFacts facts;
      try {
         facts = inspectSource(source);
      } catch (WebBlocked blocked) {
         return blocked(current, blocked.getMessage());
      }
      List<ValidationIssue> sourceIssues = validateRestrictedSource(current, source, facts,
         assertions, page);
      if (!sourceIssues.isEmpty()) {
         StringBuilder limitation = new StringBuilder();
         for (ValidationIssue issue : sourceIssues) {
            if (limitation.length() > 0) {
               limitation.append("; ");
            }
            limitation.append(issue.code()).append(": ").append(issue.message());
         }
         return blocked(current, limitation.toString());
      }

      Replay replay = Replay.run(source, page, assertionIds(assertions), current.caseId());
      if (replay.assertions().isEmpty()) {
         return blocked(current, "web.replay.noExecutedAssertion: the exact final source did not "
            + "execute any real assertion" + (replay.error().isBlank() ? ""
            : " (" + replay.error() + ")"));
      }

      byte[] finalBytes = source.getBytes(StandardCharsets.UTF_8);
      String sourceDigest = Sha256.a(finalBytes);
      String relative = CHECK_DIRECTORY + "/" + current.caseId() + ".js";
      ArtifactRef checkRef = new ArtifactRef(relative, sourceDigest, finalBytes.length);
      String evidenceRef = EVIDENCE_DIRECTORY + "/" + current.caseId()
         + "-authoring-evidence.json";
      RunEvidence evidence = runEvidence(context, current, page, replay, checkRef,
         authoringRunId);

      AutomationManifest manifest = new AutomationManifest(current.caseId(),
         AutomationManifest.caseDigest(current), relative, List.of(facts.scenarioStableId()),
         facts.requirementCriteria(), facts.assertionIds(), sourceDigest,
         AutomationManifest.IMPLEMENTED, AutomationManifest.NOT_VALIDATED, evidenceRef,
         authoringRunId.isBlank() ? List.of() : List.of(authoringRunId),
         List.of("authoring replay evidence only; Task 4 owns final-source technical validation "
            + "and business result classification"),
         AutomationManifest.RunProjection.empty());
      List<ValidationIssue> manifestIssues = new AutomationManifestValidator()
         .validate(manifest);
      if (!manifestIssues.isEmpty()) {
         throw new IllegalStateException("the authored Web manifest is invalid: "
            + manifestIssues);
      }

      ArtifactRef written = context.workspace().replaceAtomic(relative, finalBytes);
      if (!written.sha256().equals(sourceDigest) || written.size() != finalBytes.length) {
         throw new IllegalStateException(
            "the published Web source digest does not match the exact final bytes");
      }
      byte[] saved = read(context.workspace(), relative);
      if (!Arrays.equals(finalBytes, saved)) {
         throw new IllegalStateException(
            "the saved Web source bytes differ from the replayed final bytes");
      }

      byte[] evidenceBytes = evidenceBytes(evidence);
      ArtifactRef evidenceArtifact = context.workspace().replaceAtomic(evidenceRef, evidenceBytes);
      List<ArtifactRef> artifacts = new ArrayList<>();
      artifacts.add(written);
      artifacts.add(evidenceArtifact);
      artifacts.addAll(page.screenshots());
      return new AuthoringResult(manifest, artifacts, usedRecording, automationCandidate(current));
   }

   /**
    * Recording-only publication: the transcript and Harness.author run are the evidence, so no
    * live-DOM replay is claimed here. Assertions are left unexecuted/unknown for Task 4; nothing is
    * fabricated as executed.
    */
   private AuthoringResult publishRecording(AuthoringContext context, CanonicalCase current,
                                            byte[] candidateBytes, String recordingRunId) {
      String source = new String(candidateBytes, StandardCharsets.UTF_8);
      SourceFacts facts;
      List<Assertion> assertions;
      try {
         facts = inspectSource(source);
         assertions = approvedAssertions(current);
      } catch (WebBlocked blocked) {
         return blocked(current, blocked.getMessage());
      }
      List<ValidationIssue> sourceIssues = validateRestrictedSource(current, source, facts,
         assertions, null);
      if (!sourceIssues.isEmpty()) {
         StringBuilder limitation = new StringBuilder();
         for (ValidationIssue issue : sourceIssues) {
            if (limitation.length() > 0) {
               limitation.append("; ");
            }
            limitation.append(issue.code()).append(": ").append(issue.message());
         }
         return blocked(current, limitation.toString());
      }

      byte[] finalBytes = source.getBytes(StandardCharsets.UTF_8);
      String sourceDigest = Sha256.a(finalBytes);
      String relative = CHECK_DIRECTORY + "/" + current.caseId() + ".js";
      String evidenceRef = EVIDENCE_DIRECTORY + "/" + current.caseId()
         + "-recording-authoring-evidence.json";
      ArtifactRef checkRef = new ArtifactRef(relative, sourceDigest, finalBytes.length);
      List<ArtifactRef> artifacts = new ArrayList<>();
      artifacts.add(checkRef);
      String transcriptRelative = "runs/" + recordingRunId + "/transcript.jsonl";
      Path transcript;
      try {
         transcript = context.workspace().resolve(transcriptRelative);
      } catch (RuntimeException e) {
         return blocked(current, "recording.transcript.escape: the recording transcript is "
            + "outside the flow workspace");
      }
      if (!Files.isRegularFile(transcript)) {
         return blocked(current, "recording.transcript.missing: the recording transcript is "
            + "missing");
      }
      try {
         byte[] transcriptBytes = Files.readAllBytes(transcript);
         artifacts.add(new ArtifactRef(transcriptRelative, Sha256.a(transcriptBytes),
            transcriptBytes.length));
      } catch (IOException e) {
         return blocked(current, "recording.transcript.unreadable: cannot read the recording "
            + "transcript");
      }

      RunEvidence.Unit selected = new RunEvidence.Unit(current.caseId(),
         scenarioId(current), true, false, assertionIds(assertions),
         RunEvidence.STATUS_UNKNOWN);
      Map<String, Object> attributes = new LinkedHashMap<>();
      attributes.put("cleanReset", false);
      attributes.put("llm", true);
      attributes.put("channel", CHANNEL_ID);
      attributes.put("recordingRunId", recordingRunId);
      RunEvidence evidence = new RunEvidence(RunEvidence.SCHEMA, recordingRunId,
         RunEvidence.ORIGIN_RECORDING, "web-recording-authoring",
         RunEvidence.STATUS_UNKNOWN, false, false, true, sourceDigest,
         AutomationManifest.caseDigest(current),
         new RunEvidence.TargetEvidence(context.executionPolicy().targetEnvironment(),
            current.metadataText("target"), "cdp", false, "", ""),
         List.of(selected), List.of(), List.of(), List.copyOf(artifacts), attributes);

      AutomationManifest manifest = new AutomationManifest(current.caseId(),
         AutomationManifest.caseDigest(current), relative, List.of(facts.scenarioStableId()),
         facts.requirementCriteria(), facts.assertionIds(), sourceDigest,
         AutomationManifest.IMPLEMENTED, AutomationManifest.NOT_VALIDATED, evidenceRef,
         List.of(recordingRunId),
         List.of("recording-backed authoring evidence is unexecuted here; Task 4 owns final-source "
            + "technical validation and business result classification"),
         AutomationManifest.RunProjection.empty());
      List<ValidationIssue> manifestIssues = new AutomationManifestValidator().validate(manifest);
      if (!manifestIssues.isEmpty()) {
         throw new IllegalStateException("the authored Web manifest is invalid: "
            + manifestIssues);
      }

      ArtifactRef written = context.workspace().replaceAtomic(relative, finalBytes);
      byte[] saved = read(context.workspace(), relative);
      if (!Arrays.equals(finalBytes, saved)) {
         throw new IllegalStateException(
            "the saved Web source bytes differ from the authored bytes");
      }
      ArtifactRef evidenceArtifact = context.workspace().replaceAtomic(evidenceRef,
         evidenceBytes(evidence));
      List<ArtifactRef> all = new ArrayList<>();
      all.add(written);
      all.add(evidenceArtifact);
      all.addAll(artifacts.subList(1, artifacts.size()));
      return new AuthoringResult(manifest, all, true, automationCandidate(current));
   }

   private RunEvidence runEvidence(AuthoringContext context, CanonicalCase current,
                                   PageEvidence page, Replay replay, ArtifactRef checkRef,
                                   String authoringRunId) {
      List<String> selectedAssertions = assertionIds(approvedAssertions(current));
      List<String> executedIds = new ArrayList<>();
      List<RunEvidence.AssertionOutcome> outcomes = new ArrayList<>();
      for (ReplayAssertion assertion : replay.assertions()) {
         executedIds.add(assertion.assertionId());
         outcomes.add(new RunEvidence.AssertionOutcome(assertion.assertionId(), current.caseId(),
            scenarioId(current), RunEvidence.KIND_ASSERTION,
            assertion.pass() ? RunEvidence.STATUS_PASSED : RunEvidence.STATUS_FAILED, true,
            assertion.expected(), assertion.actual(),
            assertion.pass() ? "" : assertion.label(), ""));
      }
      boolean allPassed = replay.passed()
         && new LinkedHashSet<>(executedIds).containsAll(selectedAssertions);
      String terminal = allPassed ? RunEvidence.STATUS_PASSED : RunEvidence.STATUS_FAILED;
      RunEvidence.Unit selectedUnit = new RunEvidence.Unit(current.caseId(),
         scenarioId(current), true, !executedIds.isEmpty(), selectedAssertions,
         terminal);
      RunEvidence.Unit executedUnit = new RunEvidence.Unit(current.caseId(),
         scenarioId(current), true, true, List.copyOf(executedIds), terminal);
      List<ArtifactRef> artifacts = new ArrayList<>();
      artifacts.add(checkRef);
      artifacts.addAll(page.screenshots());
      Map<String, Object> attributes = new LinkedHashMap<>();
      attributes.put("cleanReset", true);
      attributes.put("llm", false);
      attributes.put("channel", CHANNEL_ID);
      String runId = authoringRunId.isBlank()
         ? "web-authoring-" + current.caseId() : authoringRunId;
      return new RunEvidence(RunEvidence.SCHEMA, runId, RunEvidence.ORIGIN_AUTHORING,
         "web-authoring", terminal, true, false, false, checkRef.sha256(),
         AutomationManifest.caseDigest(current),
         new RunEvidence.TargetEvidence(context.executionPolicy().targetEnvironment(), page.url(),
            page.provider(), replay.navigationReached(), page.url(), page.title()),
         List.of(selectedUnit), List.of(executedUnit), outcomes, List.copyOf(artifacts),
         attributes);
   }

   private byte[] evidenceBytes(RunEvidence evidence) {
      try {
         return (MAPPER.writeValueAsString(evidence) + "\n").getBytes(StandardCharsets.UTF_8);
      } catch (RuntimeException e) {
         throw new IllegalStateException("cannot serialize Web authoring evidence", e);
      }
   }

   // ---- authorization ----

   private CanonicalCase validateCurrentAuthorization(AuthoringContext context, FlowStore store) {
      Workspace workspace = context.workspace();
      TestFlowSnapshot flow = store.load();
      if (flow.mode() == TestFlowMode.ANALYSIS) {
         throw new SecurityException("analysis-only flows cannot author Web automation");
      }
      if (flow.state() != TestFlowState.AUTHORING) {
         throw new SecurityException(
            "Web authoring requires the persisted AUTHORING state, not " + flow.state().name());
      }
      if (!flow.flowId().equals(workspace.flowId())) {
         throw new SecurityException("authoring context workspace does not match the flow state");
      }

      ApprovalService approvals = new ApprovalService(workspace.projectRoot());
      ApprovalRecord persisted = approvals.casesApproval(workspace.flowId());
      if (persisted == null || !persisted.equals(context.approval())) {
         throw new SecurityException(
            "the supplied case approval is not the current persisted T approval");
      }
      verifyApprovalSnapshot(workspace, context.approval(), context);
      Map<String, Object> record = approvalRecord(workspace, context.approval());
      validateSelectionAndPolicy(context, record);
      if (!approvals.isCurrentCases(context.approval())) {
         throw new SecurityException(
            "the persisted T definition digest does not recompute to the supplied approval");
      }

      CanonicalCase current = currentCase(workspace, context.testCase().caseId());
      String currentDigest = AutomationManifest.caseDigest(current);
      if (!currentDigest.equals(context.approvedCaseDigest())) {
         throw new SecurityException(
            "the approved case digest no longer matches the persisted canonical case: "
               + current.caseId());
      }
      if (!AutomationManifest.caseDigest(context.testCase()).equals(currentDigest)) {
         throw new SecurityException(
            "the authoring context case definition differs from the persisted case");
      }
      if (!"yes".equals(automationCandidate(current))) {
         throw new SecurityException(
            "authoring requires explicit automation.candidate=yes, not "
               + automationCandidate(current));
      }
      if (!supports(current)) {
         throw new SecurityException(
            "the current persisted case is not eligible for the desktop Web channel: "
               + current.caseId());
      }
      validateProtocolAuthorization(context.executionPolicy(), current);
      validateBrowserAuthorization(context.executionPolicy());
      validateSecretReferences(context);
      return current;
   }

   private void verifyApprovalSnapshot(Workspace workspace, ApprovalRecord approval,
                                       AuthoringContext context) {
      Path snapshot;
      try {
         snapshot = workspace.resolve(approval.snapshot().path());
      } catch (RuntimeException e) {
         throw new SecurityException("the approval snapshot is outside the flow workspace", e);
      }
      if (!Files.isRegularFile(snapshot)) {
         throw new SecurityException("the case approval snapshot is missing");
      }
      byte[] bytes;
      try {
         bytes = Files.readAllBytes(snapshot);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the case approval snapshot", e);
      }
      if (!approval.snapshot().sha256().equals(Sha256.a(bytes))
         || approval.snapshot().size() != bytes.length) {
         throw new SecurityException("the case approval snapshot bytes have changed");
      }
      Map<String, Object> snapshotValue = parseObject(bytes);
      if (!"karate-test-flow-approval/v1".equals(snapshotValue.get("schema"))
         || !ApprovalRecord.KIND_CASES.equals(snapshotValue.get("kind"))
         || !approval.digest().equals(snapshotValue.get("digest"))
         || !workspace.flowId().equals(snapshotValue.get("flowId"))) {
         throw new SecurityException("the case approval snapshot does not match the approval");
      }
      Set<String> snapshotSelected = new LinkedHashSet<>(
         strings(snapshotValue.get("selectedCaseIds")));
      if (!snapshotSelected.equals(new LinkedHashSet<>(context.selectedCaseIds()))) {
         throw new SecurityException(
            "the approval snapshot selection does not match the authoring context");
      }
      if (!asMap(snapshotValue.get("executionPolicy"))
         .equals(policyMap(context.executionPolicy()))) {
         throw new SecurityException(
            "the approval snapshot execution policy does not match the authoring context");
      }
   }

   private Map<String, Object> approvalRecord(Workspace workspace, ApprovalRecord approval) {
      String approvalId = approval.approvalId();
      if (approvalId == null || !APPROVAL_ID.matcher(approvalId).matches()) {
         throw new SecurityException("the approval id is not a safe stable id");
      }
      Path path;
      try {
         path = workspace.resolve("approvals/cases-" + approvalId + ".json");
      } catch (RuntimeException e) {
         throw new SecurityException("the case approval record is outside the flow workspace", e);
      }
      if (!Files.isRegularFile(path)) {
         throw new SecurityException("the persisted case approval record is missing");
      }
      try {
         return parseObject(Files.readAllBytes(path));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the case approval record", e);
      }
   }

   private void validateSelectionAndPolicy(AuthoringContext context,
                                           Map<String, Object> record) {
      Set<String> persistedIds = new LinkedHashSet<>(strings(record.get("selectedCaseIds")));
      if (!persistedIds.equals(new LinkedHashSet<>(context.selectedCaseIds()))) {
         throw new SecurityException(
            "the authoring selection no longer matches the persisted T selection");
      }
      Map<String, Object> persistedPolicy = asMap(record.get("executionPolicy"));
      if (!persistedPolicy.equals(policyMap(context.executionPolicy()))) {
         throw new SecurityException(
            "the authoring execution policy no longer matches the persisted T policy");
      }
      if (!ApprovalRecord.KIND_CASES.equals(record.get("kind"))) {
         throw new SecurityException("the persisted approval is not a case (T) approval");
      }
   }

   private CanonicalCase currentCase(Workspace workspace, String caseId) {
      if (caseId == null || !CASE_ID.matcher(caseId).matches()) {
         throw new SecurityException("the case id is not a safe stable id: " + caseId);
      }
      Path path = workspace.resolve("design/canonical-cases.json");
      if (!Files.isRegularFile(path)) {
         throw new SecurityException("the persisted canonical cases are missing");
      }
      Map<String, Object> document;
      try {
         document = parseObject(Files.readAllBytes(path));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the persisted canonical cases", e);
      }
      List<CanonicalCase> cases;
      try {
         cases = new CanonicalCaseValidator().read(MAPPER.valueToTree(document));
      } catch (RuntimeException e) {
         throw new SecurityException("the persisted canonical cases are not valid: "
            + message(e), e);
      }
      for (CanonicalCase value : cases) {
         if (caseId.equals(value.caseId())) {
            return value;
         }
      }
      throw new SecurityException(
         "the authored case is not in the persisted approved canonical set: " + caseId);
   }

   private void validateProtocolAuthorization(CaseApprovalRequest.ExecutionPolicy policy,
                                              CanonicalCase testCase) {
      String protocol = lower(testCase.metadataText("protocol"));
      if (protocol.isBlank()) {
         throw new SecurityException("the approved case has no protocol");
      }
      Set<String> allowed = new LinkedHashSet<>();
      for (String value : policy.protocols()) {
         allowed.add(lower(value));
      }
      if (!allowed.contains(protocol)
         && !(Set.of("http", "https").contains(protocol) && allowed.contains("web"))) {
         throw new SecurityException(
            "the execution policy does not authorize the approved Web protocol '" + protocol + "'");
      }
   }

   private void validateBrowserAuthorization(CaseApprovalRequest.ExecutionPolicy policy) {
      if (policy.browsers().isEmpty()) {
         throw new SecurityException(
            "the execution policy must authorize at least one desktop browser provider");
      }
      boolean desktop = false;
      for (String browser : policy.browsers()) {
         String value = lower(browser);
         if (MOBILE_SURFACES.contains(value)) {
            throw new SecurityException(
               "native mobile drivers are not desktop Web coverage: " + browser);
         }
         if (DESKTOP_BROWSERS.contains(value)) {
            desktop = true;
         }
      }
      if (!desktop) {
         throw new SecurityException(
            "the execution policy does not authorize a desktop CDP/W3C browser");
      }
   }

   private void validateSecretReferences(AuthoringContext context) {
      Set<String> supplied = new LinkedHashSet<>(context.channelContext().secretReferences());
      for (String reference : context.executionPolicy().secretReferences()) {
         if (ChannelContext.isRecognizedRawSecret(reference)) {
            throw new SecurityException(
               "the execution policy carries a raw secret value; only references are allowed");
         }
         String translated = reference.startsWith("secret://")
            ? reference : "secret://" + reference;
         if (!supplied.contains(translated)) {
            throw new SecurityException(
               "the execution policy secret reference was not supplied explicitly: "
                  + translated);
         }
      }
      for (String reference : supplied) {
         if (!ChannelContext.isExplicitSecretReference(reference)) {
            throw new SecurityException(
               "channel secret references must be explicit secret:// references");
         }
      }
   }

   // ---- approval parsing / source rendering ----

   /** Approved Web assertions from the assertionPlan; the only business oracle. */
   static List<Assertion> approvedAssertions(CanonicalCase testCase) throws WebBlocked {
      List<Assertion> assertions = new ArrayList<>();
      Set<String> ids = new LinkedHashSet<>();
      boolean parsed = false;
      for (String raw : testCase.metadataStrings("assertionPlan")) {
         String line = raw == null ? "" : raw.trim();
         if (line.isEmpty() || line.matches(REQUIREMENT_CRITERION.pattern())) {
            continue;
         }
         Matcher matcher = ASSERTION_PLAN.matcher(line);
         if (!matcher.matches()) {
            throw new WebBlocked("web.assertionPlan.unparseable: unrecognized approved Web "
               + "assertion clause: " + line);
         }
         String assertionId = matcher.group(1);
         if (!STABLE_ID.matcher(assertionId).matches()) {
            throw new WebBlocked("web.assertionPlan.invalidId: approved Web assertion id is not "
               + "stable: " + assertionId);
         }
         if (!ids.add(assertionId)) {
            throw new WebBlocked("web.assertionPlan.duplicateId: approved Web assertion id "
               + "occurs more than once: " + assertionId);
         }
         String expected = literal(matcher.group(2).trim());
         if (expected == null) {
            throw new WebBlocked("web.assertionPlan.unparseable: approved Web assertion value is "
               + "not an explicit literal: " + line);
         }
         assertions.add(new Assertion(assertionId, expected));
         parsed = true;
      }
      if (!parsed) {
         throw new WebBlocked("web.assertionPlan.required: the approved case has no explicit "
            + "Web assertion oracle");
      }
      return List.copyOf(assertions);
   }

   static List<String> approvedCriteria(CanonicalCase testCase) throws WebBlocked {
      List<String> criteria = new ArrayList<>();
      for (String criterion : testCase.metadataStrings("requirementCriteria")) {
         if (REQUIREMENT_PARENT.matcher(criterion).matches()) {
            throw new WebBlocked("web.requirement.bareParent: a bare requirement parent does not "
               + "cover a criterion: " + criterion);
         }
         if (!REQUIREMENT_CRITERION.matcher(criterion).matches()) {
            throw new WebBlocked("web.requirement.invalid: approved requirement criterion is not "
               + "a leaf ID/criterion: " + criterion);
         }
         if (!criteria.contains(criterion)) {
            criteria.add(criterion);
         }
      }
      if (criteria.isEmpty()) {
         throw new WebBlocked("web.requirement.required: the approved case has no leaf criterion");
      }
      return List.copyOf(criteria);
   }

   static List<String> assertionIds(List<Assertion> assertions) {
      List<String> ids = new ArrayList<>();
      for (Assertion assertion : assertions) {
         ids.add(assertion.assertionId());
      }
      return List.copyOf(ids);
   }

   private void validatePageEvidence(PageEvidence page, List<Assertion> assertions,
                                     CaseApprovalRequest.ExecutionPolicy policy,
                                     CanonicalCase current) {
      String target = current.metadataText("target").trim();
      if (!target.equals(page.url())) {
         throw new SecurityException(
            "page evidence URL does not match the approved Web target: " + page.url());
      }
      Matcher url = ABSOLUTE_WEB_URL.matcher(page.url());
      if (!url.find()) {
         throw new SecurityException("the approved Web target is not an absolute URL: "
            + page.url());
      }
      String host = host(url.group(2));
      if (!hostAllowed(host, policy.allowedHosts())) {
         throw new SecurityException(
            "page evidence targets a host outside the approved execution policy: " + host);
      }
      Set<String> allowedProtocols = new LinkedHashSet<>();
      for (String protocol : policy.protocols()) {
         allowedProtocols.add(lower(protocol));
      }
      if (!allowedProtocols.contains(lower(url.group(1)))
         && !allowedProtocols.contains("web")) {
         throw new SecurityException(
            "page evidence uses a protocol outside the approved execution policy: "
               + url.group(1));
      }
      if (!DESKTOP_PROVIDERS.contains(lower(page.provider()))) {
         throw new SecurityException(
            "desktop Web authoring requires CDP/W3C, not '" + page.provider() + "'");
      }
      if (!page.navigationReached()) {
         throw new WebBlocked("web.navigation.unreached: the captured evidence never reached "
            + "the approved page");
      }
      for (Assertion assertion : assertions) {
         String locator = page.locators().get(assertion.assertionId());
         if (locator == null || !stableLocator(locator)) {
            throw new WebBlocked("web.locator.missing: no stable locator for approved assertion "
               + assertion.assertionId() + " (markup is not a substitute)");
         }
         if (!domAttests(page.dom(), locator)) {
            throw new WebBlocked("web.locator.notInDom: locator '" + locator
               + "' for approved assertion " + assertion.assertionId()
               + " does not occur in the captured live DOM");
         }
         if (!page.observedText().containsKey(assertion.assertionId())) {
            throw new WebBlocked("web.observedText.missing: no observed text for approved "
               + "assertion " + assertion.assertionId());
         }
      }
      if (page.screenshots().isEmpty()) {
         throw new WebBlocked("web.screenshot.required: direct Web authoring requires captured "
            + "screenshot evidence");
      }
   }

   private List<ValidationIssue> validateRestrictedSource(CanonicalCase current, String source,
                                                          SourceFacts facts,
                                                          List<Assertion> assertions,
                                                          PageEvidence page) {
      List<ValidationIssue> issues = new ArrayList<>();
      if (!facts.scenarioStableId().matches(STABLE_ID.pattern())) {
         issues.add(ValidationIssue.of("web.source.scenario.invalid",
            "the saved check has no stable scenario id"));
      }
      List<String> expectedIds = assertionIds(assertions);
      if (!facts.assertionIds().equals(expectedIds)) {
         issues.add(ValidationIssue.of("web.source.assertions.mismatch",
            "the saved check assertion ids " + facts.assertionIds()
               + " do not match the approved assertions " + expectedIds));
      }
      List<String> criteria;
      try {
         criteria = approvedCriteria(current);
      } catch (WebBlocked blocked) {
         issues.add(ValidationIssue.of("web.requirement.invalid", blocked.getMessage()));
         criteria = List.of();
      }
      if (!facts.requirementCriteria().equals(criteria)) {
         issues.add(ValidationIssue.of("web.source.req.mismatch",
            "the saved check leaf requirement tags do not match the approved criteria"));
      }
      for (String forbidden : List.of("Robot.success", "Robot.failure", "Harness.", "Shell",
         "Http.", "karate.", "File.", "read(", "eval(")) {
         if (source.contains(forbidden)) {
            issues.add(ValidationIssue.of("web.source.forbiddenBinding",
               "the saved check uses a binding outside restricted Robot/Check authoring: "
                  + forbidden));
         }
      }
      if (ChannelContext.containsRawSecret(source)) {
         issues.add(ValidationIssue.of("web.source.rawSecret",
            "the saved check contains a recognized raw secret"));
      }
      for (Assertion assertion : assertions) {
         String id = assertion.assertionId();
         if (!source.matches("(?s).*match\\.(?:equals|contains)\\([^;]*\"" + Pattern.quote(id)
            + "[^\"]*\"[^;]*;.*")) {
            issues.add(ValidationIssue.of("web.source.assertion.missing",
               "approved assertion " + id + " has no executed match in the saved check"));
         }
      }
      Set<String> knownLocators = page == null ? Set.of()
         : new LinkedHashSet<>(page.locators().values());
      Matcher locator = LOCATOR_LITERAL.matcher(source);
      while (locator.find()) {
         String value = locator.group(1);
         if (!stableLocator(value)) {
            issues.add(ValidationIssue.of("web.source.locator.unstable",
               "the saved check targets a non-stable locator: " + value));
         } else if (page != null && !knownLocators.contains(value)
            && !domAttests(page.dom(), value)) {
            issues.add(ValidationIssue.of("web.source.locator.unapproved",
               "the saved check targets a locator with no captured DOM evidence: " + value));
         }
      }
      if (!source.contains("bot.go(")) {
         issues.add(ValidationIssue.of("web.source.navigation.missing",
            "the saved check has no explicit navigation"));
      }
      if (!source.contains("bot.text(")) {
         issues.add(ValidationIssue.of("web.source.text.missing",
            "the saved check never reads observable page text"));
      }
      return List.copyOf(issues);
   }

   private String renderSource(CanonicalCase testCase, PageEvidence page,
                               List<Assertion> assertions) throws WebBlocked {
      List<String> criteria = approvedCriteria(testCase);
      String scenario = scenarioId(testCase);
      String firstLocator = page.locators().get(assertions.get(0).assertionId());
      StringBuilder text = new StringBuilder();
      text.append("// @title: ").append(testCase.caseId()).append(' ')
         .append(oneLine(testCase.title())).append('\n');
      text.append("// @description: deterministic desktop web check from approved case and live "
         + "DOM evidence\n");
      text.append("// @scenario: ").append(scenario).append('\n');
      text.append("// @assertion: ");
      for (int index = 0; index < assertions.size(); index++) {
         text.append(index == 0 ? "" : ", ").append(assertions.get(index).assertionId());
      }
      text.append('\n');
      text.append("// @req: ").append(String.join(", ", criteria)).append('\n');
      text.append("// @provider: ").append(page.provider()).append('\n');
      text.append("// @ai: test-flow web authoring\n");
      text.append("var pageUrl = ").append(jsString(page.url())).append(";\n");
      text.append("bot.go(pageUrl);\n");
      text.append("bot.wait(").append(jsString(firstLocator)).append(");\n");
      text.append("Robot.step(").append(jsString("Reached approved page: " + page.url()))
         .append(", \"pass\");\n");
      for (Assertion assertion : assertions) {
         String locator = page.locators().get(assertion.assertionId());
         String label = assertion.assertionId() + " " + testCase.caseId();
         text.append("// ").append(assertion.assertionId())
            .append(" approved text assertion\n");
         text.append("bot.wait(").append(jsString(locator)).append(");\n");
         text.append("match.equals(bot.text(").append(jsString(locator)).append("), ")
            .append(jsString(assertion.expected())).append(", ").append(jsString(label))
            .append(");\n");
         text.append("bot.screenshot(").append(jsString(label)).append(");\n");
      }
      return text.toString();
   }

   /**
    * Non-persisted candidate diagnostics for the stage extension. Saving still goes through the
    * fully revalidated candidate path.
    */
   List<ValidationIssue> candidateIssues(AuthoringContext context, String source) {
      List<ValidationIssue> issues = new ArrayList<>();
      SourceFacts facts;
      try {
         PageEvidence page = PageEvidence.from(context.workspace(), context.channelContext(),
            context.testCase(), context.executionPolicy());
         List<Assertion> assertions = approvedAssertions(context.testCase());
         validatePageEvidence(page, assertions, context.executionPolicy(), context.testCase());
         facts = inspectSource(source);
         issues.addAll(validateRestrictedSource(context.testCase(), source, facts, assertions,
            page));
      } catch (WebBlocked blocked) {
         issues.add(ValidationIssue.of("web.candidate.blocked", blocked.getMessage()));
      }
      return List.copyOf(issues);
   }

   // ---- source inspection ----

   static SourceFacts inspectSource(String source) throws WebBlocked {
      String scenarioId = "";
      List<String> assertionIds = new ArrayList<>();
      List<String> criteria = new ArrayList<>();
      for (String raw : source.split("\\R")) {
         String line = raw.trim();
         if (!line.startsWith("//")) {
            if (line.isEmpty()) {
               continue;
            }
            break;
         }
         Matcher annotation = Pattern.compile("^//\\s*@(\\w+):\\s*(.+)$").matcher(line);
         if (!annotation.matches()) {
            continue;
         }
         String key = annotation.group(1).toLowerCase(Locale.ROOT);
         String value = annotation.group(2).trim();
         switch (key) {
            case "scenario" -> {
               if (!scenarioId.isEmpty() && !scenarioId.equals(value)) {
                  throw new WebBlocked("web.source.scenario.duplicate: the check carries "
                     + "multiple scenario ids");
               }
               scenarioId = value;
            }
            case "assertion" -> {
               for (String item : value.split(",")) {
                  String id = item.trim();
                  if (!id.isEmpty() && !assertionIds.contains(id)) {
                     assertionIds.add(id);
                  }
               }
            }
            case "req" -> {
               for (String item : value.split(",")) {
                  String criterion = item.trim();
                  if (!criterion.isEmpty() && !criteria.contains(criterion)) {
                     criteria.add(criterion);
                  }
               }
            }
            default -> {
            }
         }
      }
      if (scenarioId.isBlank()) {
         throw new WebBlocked("web.source.scenario.required: the saved check must carry an exact "
            + "@scenario= source id");
      }
      if (assertionIds.isEmpty()) {
         throw new WebBlocked("web.source.assertion.required: the saved check must carry exact "
            + "@assertion= source ids");
      }
      for (String id : assertionIds) {
         if (!STABLE_ID.matcher(id).matches()) {
            throw new WebBlocked("web.source.assertion.invalid: assertion id is not stable: "
               + id);
         }
      }
      return new SourceFacts(scenarioId, List.copyOf(assertionIds), List.copyOf(criteria));
   }

   // ---- small value types ----

   record Assertion(String assertionId, String expected) {
      Assertion {
         if (!STABLE_ID.matcher(assertionId).matches()) {
            throw new IllegalArgumentException("assertion id is not stable: " + assertionId);
         }
      }
   }

   record SourceFacts(String scenarioStableId, List<String> assertionIds,
                      List<String> requirementCriteria) {
   }

   record PageEvidence(String url, String provider, String title, String dom,
                       Map<String, String> locators, Map<String, String> observedText,
                       List<ArtifactRef> screenshots, boolean navigationReached) {

      PageEvidence {
         locators = Map.copyOf(locators);
         observedText = Map.copyOf(observedText);
         screenshots = List.copyOf(screenshots);
      }

      static PageEvidence from(Workspace workspace, ChannelContext context,
                               CanonicalCase testCase,
                               CaseApprovalRequest.ExecutionPolicy policy)
         throws WebBlocked {
         Object raw = context.protocolAssets().get(PAGE_EVIDENCE_ASSET);
         if (!(raw instanceof Map<?, ?> map)) {
            throw new WebBlocked("web.pageEvidence.required: direct Web authoring requires "
               + "explicit live-DOM page evidence; static markup is not executable proof");
         }
         Map<String, Object> page = asMap(map);
         String source = text(page.get("source"));
         if (!"live-dom".equals(source)) {
            throw new WebBlocked("web.pageEvidence.liveDom: page evidence source must be a real "
               + "live-dom capture, not '" + source + "'");
         }
         String url = text(page.get("url")).trim();
         if (!ABSOLUTE_WEB_URL.matcher(url).find()) {
            throw new WebBlocked("web.pageEvidence.url: page evidence has no absolute URL");
         }
         String provider = text(page.get("provider")).trim();
         String title = text(page.get("title"));
         String dom = text(page.get("dom"));
         if (dom.isBlank()) {
            throw new WebBlocked("web.pageEvidence.dom: page evidence has no real DOM capture");
         }
         if (!Boolean.TRUE.equals(page.get("navigationReached"))) {
            throw new WebBlocked("web.navigation.unreached: page evidence did not reach the "
               + "approved page");
         }
         Map<String, String> locators = textMap(page.get("locators"), "locators");
         Map<String, String> observedText = textMap(page.get("observedText"), "observedText");
         List<ArtifactRef> screenshots = artifacts(workspace, page.get("screenshots"));
         return new PageEvidence(url, provider, title, dom, locators, observedText,
            screenshots, true);
      }

      private static Map<String, String> textMap(Object value, String name) throws WebBlocked {
         if (!(value instanceof Map<?, ?> map)) {
            throw new WebBlocked("web.pageEvidence." + name + ": page evidence has no " + name
               + " map");
         }
         Map<String, String> result = new LinkedHashMap<>();
         for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (!(entry.getValue() instanceof String text) || text.isBlank()) {
               throw new WebBlocked("web.pageEvidence." + name
                  + ": every entry must be nonblank text");
            }
            result.put(String.valueOf(entry.getKey()), text);
         }
         return result;
      }

      private static List<ArtifactRef> artifacts(Workspace workspace, Object value)
         throws WebBlocked {
         if (!(value instanceof List<?> list) || list.isEmpty()) {
            throw new WebBlocked("web.screenshot.required: page evidence has no screenshot "
               + "artifacts");
         }
         List<ArtifactRef> artifacts = new ArrayList<>();
         for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
               throw new WebBlocked("web.screenshot.invalid: screenshot evidence must be an "
                  + "artifact reference");
            }
            String path = text(map.get("path"));
            String sha = text(map.get("sha256"));
            Object size = map.get("size");
            if (path.isBlank() || sha.isBlank() || !(size instanceof Number number)) {
               throw new WebBlocked("web.screenshot.invalid: incomplete screenshot artifact");
            }
            Path file;
            try {
               file = workspace.resolve(path);
            } catch (RuntimeException e) {
               throw new WebBlocked("web.screenshot.escape: screenshot is outside the flow "
                  + "workspace: " + path);
            }
            if (!Files.isRegularFile(file)) {
               throw new WebBlocked("web.screenshot.missing: screenshot artifact is missing: "
                  + path);
            }
            byte[] bytes;
            try {
               bytes = Files.readAllBytes(file);
            } catch (IOException e) {
               throw new WebBlocked("web.screenshot.unreadable: " + path);
            }
            if (!Sha256.a(bytes).equals(sha) || bytes.length != number.longValue()) {
               throw new WebBlocked("web.screenshot.changed: screenshot bytes do not match the "
                  + "evidence digest: " + path);
            }
            artifacts.add(new ArtifactRef(path, sha, bytes.length));
         }
         return List.copyOf(artifacts);
      }
   }

   /** Local deterministic replay result. No browser, model or network call is involved. */
   record Replay(boolean navigationReached, boolean passed, List<ReplayAssertion> assertions,
                 String error) {
      Replay {
         assertions = List.copyOf(assertions);
         error = error == null ? "" : error;
      }

      static Replay run(String source, PageEvidence page, List<String> approvedAssertionIds,
                        String caseId) {
         List<ReplayAssertion> received = new ArrayList<>();
         FakeBot bot = new FakeBot(page);
         MatchBinding match = new MatchBinding().onAssertion(event -> {
            String label = text(event.get("label"));
            String assertionId = matchedAssertionId(label, approvedAssertionIds);
            if (assertionId == null) {
               return;
            }
            received.add(new ReplayAssertion(assertionId, label, stringValue(event.get("expected")),
               stringValue(event.get("actual")), Boolean.TRUE.equals(event.get("pass"))));
         });
         Engine engine = new Engine();
         engine.putRootBinding("bot", bot);
         engine.putRootBinding("match", match);
         engine.putRootBinding("Robot", new ReplayRobot(bot));
         engine.putRootBinding("__arg", Map.of());
         String error = "";
         try {
            engine.eval(source);
         } catch (RuntimeException e) {
            error = message(e);
         }
         boolean allPassed = error.isEmpty() && !received.isEmpty();
         for (ReplayAssertion assertion : received) {
            if (!assertion.pass()) {
               allPassed = false;
            }
         }
         return new Replay(bot.navigated && page.url().equals(bot.currentUrl), allPassed,
            List.copyOf(received), error);
      }

      private static String matchedAssertionId(String label, List<String> approved) {
         for (String id : approved) {
            if (label.startsWith(id + " ") || label.equals(id)) {
               return id;
            }
         }
         return null;
      }
   }

   record ReplayAssertion(String assertionId, String label, String expected, String actual,
                          boolean pass) {
   }

   private static final class FakeBot implements SimpleObject {
      private final PageEvidence page;
      private boolean navigated;
      private String currentUrl = "";
      private final List<String> screenshots = new ArrayList<>();
      private final List<String> actions = new ArrayList<>();

      private FakeBot(PageEvidence page) {
         this.page = page;
      }

      @Override
      public Object jsGet(String name) {
         return switch (name) {
            case "go" -> (JavaInvokable) args -> {
               String url = string(args, 0);
               if (!page.url().equals(url)) {
                  throw new IllegalStateException("unapproved page navigation: " + url);
               }
               navigated = true;
               currentUrl = url;
               return Map.of("url", url);
            };
            case "wait" -> (JavaInvokable) args -> {
               requireKnownLocator(string(args, 0));
               return true;
            };
            case "act" -> (JavaInvokable) args -> {
               requireKnownLocator(string(args, 0));
               actions.add(string(args, 0));
               return Map.of("ok", true);
            };
            case "text" -> (JavaInvokable) args -> {
               String locator = string(args, 0);
               requireKnownLocator(locator);
               for (Map.Entry<String, String> entry : page.locators().entrySet()) {
                  if (entry.getValue().equals(locator)) {
                     return page.observedText().get(entry.getKey());
                  }
               }
               throw new IllegalStateException("no observed text for locator: " + locator);
            };
            case "screenshot" -> (JavaInvokable) args -> {
               screenshots.add(string(args, 0));
               return Map.of("ok", true);
            };
            case "reset" -> (JavaInvokable) args -> null;
            default -> Terms.UNDEFINED;
         };
      }

      private void requireKnownLocator(String locator) {
         if (!page.locators().containsValue(locator) && !domAttests(page.dom(), locator)) {
            throw new IllegalStateException("locator has no captured DOM evidence: " + locator);
         }
      }

      @Override
      public Collection<String> jsKeys() {
         return List.of("go", "wait", "act", "text", "screenshot", "reset");
      }
   }

   private static final class ReplayRobot implements SimpleObject {
      private final FakeBot bot;

      private ReplayRobot(FakeBot bot) {
         this.bot = bot;
      }

      @Override
      public Object jsGet(String name) {
         return switch (name) {
            case "step" -> (JavaInvokable) args -> {
               bot.actions.add(string(args, 0));
               return "Step recorded: " + string(args, 0);
            };
            case "success", "failure" -> (JavaInvokable) args -> {
               throw new IllegalStateException("a saved check must not control the loop exit");
            };
            default -> Terms.UNDEFINED;
         };
      }

      @Override
      public Collection<String> jsKeys() {
         return List.of("step", "success", "failure");
      }
   }

   // ---- helpers ----

   private AuthoringResult blocked(CanonicalCase testCase, String limitation) {
      return new AuthoringResult(AutomationManifest.notImplemented(testCase, limitation),
         List.of(), false, AuthoringResult.CANDIDATE_BLOCKED);
   }

   static String scenarioId(CanonicalCase testCase) {
      return testCase.caseId() + "-main";
   }

   private static boolean stableLocator(String locator) {
      return locator != null
         && (ID_LOCATOR.matcher(locator).matches()
            || ATTRIBUTE_LOCATOR.matcher(locator).matches());
   }

   static boolean domAttests(String dom, String locator) {
      Matcher id = ID_LOCATOR.matcher(locator);
      if (id.matches()) {
         return dom.matches("(?s).*\\bid\\s*=\\s*[\"']" + Pattern.quote(id.group(1))
            + "[\"'].*");
      }
      Matcher attribute = ATTRIBUTE_LOCATOR.matcher(locator);
      if (attribute.matches()) {
         return dom.matches("(?s).*\\b" + Pattern.quote(attribute.group(1))
            + "\\s*=\\s*[\"']?" + Pattern.quote(attribute.group(2)) + "[\"']?.*");
      }
      return false;
   }

   private static String literal(String raw) {
      String value = raw == null ? "" : raw.trim();
      if (value.isEmpty()) {
         return null;
      }
      if (value.startsWith("\"") || value.startsWith("'")) {
         char quote = value.charAt(0);
         if (value.length() < 2 || value.charAt(value.length() - 1) != quote) {
            return null;
         }
         String inner = value.substring(1, value.length() - 1);
         if (quote == '\'') {
            return inner.replace("\\'", "'").replace("\\\\", "\\");
         }
         try {
            Object parsed = Json.parseStrict(value);
            return parsed instanceof String text ? text : null;
         } catch (RuntimeException e) {
            return null;
         }
      }
      if (value.matches("-?\\d+(\\.\\d+)?") || "true".equals(value) || "false".equals(value)
         || "null".equals(value)) {
         return value;
      }
      return UNQUOTED_TOKEN.matcher(value).matches() ? value : null;
   }

   private static String jsString(String value) {
      return "\"" + Json.escape(value) + "\"";
   }

   private static String oneLine(String value) {
      return value == null ? "" : value.replaceAll("[\\r\\n]+", " ").trim();
   }

   private static String host(String authority) {
      String host = lower(authority);
      int colon = host.indexOf(':');
      return colon >= 0 ? host.substring(0, colon) : host;
   }

   private static boolean hostAllowed(String host, List<String> allowedHosts) {
      for (String allowed : allowedHosts) {
         String value = lower(allowed);
         if (value.equals(host)) {
            return true;
         }
         if (value.startsWith("*.") && host.endsWith(value.substring(1))
            && host.length() > value.length() - 1) {
            return true;
         }
      }
      return false;
   }

   private static byte[] read(Workspace workspace, String relative) {
      try {
         return Files.readAllBytes(workspace.resolve(relative));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read saved Web source: " + relative, e);
      }
   }

   private static Map<String, Object> parseObject(byte[] bytes) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new SecurityException("expected a JSON object");
      }
      return asMap(map);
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

   private static Map<String, Object> asMap(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         return Map.of();
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }

   private static List<String> strings(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<String> copy = new ArrayList<>();
      for (Object item : list) {
         if (item instanceof String text) {
            copy.add(text);
         }
      }
      return copy;
   }

   private static String automationCandidate(CanonicalCase testCase) {
      return text(testCase.metadataMap("automation").get("candidate"));
   }

   private static String text(Object value) {
      return value instanceof String text ? text : "";
   }

   private static String lower(String value) {
      return value == null ? "" : value.toLowerCase(Locale.ROOT);
   }

   private static String message(Throwable throwable) {
      String value = throwable == null ? null : throwable.getMessage();
      return value == null || value.isBlank()
         ? throwable == null ? "unknown error" : throwable.getClass().getSimpleName() : value;
   }

   private static String string(Object[] args, int index) {
      return index < args.length && args[index] != null ? String.valueOf(args[index]) : "";
   }

   private static String stringValue(Object value) {
      return value == null ? "" : String.valueOf(value);
   }

   /** Internal fail-closed signal that maps to {@code automation.candidate=blocked}. */
   static final class WebBlocked extends RuntimeException {
      WebBlocked(String message) {
         super(message);
      }
   }
}
