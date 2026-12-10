package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.max.jsapi.Check;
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
   public static final String CAPTURE_RUN_ASSET = "captureRunId";
   public static final String CAPTURE_PROVENANCE_FILE = "capture-provenance.json";
   public static final String CAPTURE_PROVENANCE_SCHEMA =
      "karate-test-flow-web-capture-provenance/v1";
   public static final String CAPTURE_PRODUCER = "web-browser-channel";
   public static final String RECORDING_ASSET = "recordingRunId";

   private static final Pattern RUN_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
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
   private final WebDriverSession defaultSession;

   public WebBrowserChannel() {
      this(null, null, null);
   }

   /**
    * Production entry point backed by an existing Robot {@link io.karatelabs.ext.robot.Bot}. The
    * channel obtains DOM, reached target, stable locators and screenshots from {@link BotDriver}
    * through {@link BotWebDriverSession}; a caller cannot inject DOM/text JSON.
    */
   public WebBrowserChannel(io.karatelabs.ext.robot.Bot bot) {
      this(null, null, BotWebDriverSession.of(bot));
   }

   WebBrowserChannel(HarnessAuthorGateway harnessAuthor) {
      this(harnessAuthor, null, null);
   }

   /** Package-private driver seam; production uses the Bot constructor or the authoring service. */
   WebBrowserChannel(WebDriverSession defaultSession) {
      this(null, null, defaultSession);
   }

   WebBrowserChannel(HarnessAuthorGateway harnessAuthor,
                     RecordingAuthoringAdapter recordings) {
      this(harnessAuthor, recordings, null);
   }

   WebBrowserChannel(HarnessAuthorGateway harnessAuthor,
                     RecordingAuthoringAdapter recordings,
                     WebDriverSession defaultSession) {
      this.harnessAuthor = harnessAuthor;
      this.recordings = recordings;
      this.defaultSession = defaultSession;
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
            WebDriverSession session = session(context.channelContext());
            if (session == null) {
               return blocked(current, "web.driver.unavailable: candidate Web authoring requires "
                  + "a real desktop driver session");
            }
            List<Assertion> assertions;
            PageEvidence page;
            try {
               assertions = approvedAssertions(current);
               page = capturePage(session, context, current, assertions);
            } catch (WebBlocked blocked) {
               return blocked(current, blocked.getMessage());
            }
            return publishCaptured(context, current, page, assertions,
               candidateSource.getBytes(StandardCharsets.UTF_8), false, "", session, null);
         });
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("Web candidate authoring failed", e);
      }
   }

   /**
    * Captures the driver page once under the flow lock so review and publication reuse exactly the
    * same DOM/locator/text/screenshot evidence. Nothing is written by this step.
    */
   Prepared prepare(AuthoringContext context) {
      Objects.requireNonNull(context, "context");
      FlowStore store = new FlowStore(context.workspace());
      try {
         return store.withLock(() -> {
            CanonicalCase current = validateCurrentAuthorization(context, store);
            WebDriverSession session = session(context.channelContext());
            if (session == null) {
               throw new WebBlocked("web.driver.unavailable: candidate Web authoring requires a "
                  + "real desktop driver session");
            }
            List<Assertion> assertions = approvedAssertions(current);
            PageEvidence page = capturePage(session, context, current, assertions);
            return new Prepared(current, session, assertions, page);
         });
      } catch (WebBlocked blocked) {
         throw blocked;
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("Web authoring capture failed", e);
      }
   }

   /** Publishes a previously captured page, revalidating current T without recapturing. */
   AuthoringResult publish(AuthoringContext context, Prepared prepared, String candidateSource,
                           boolean usedRecording, String authoringRunId) {
      Objects.requireNonNull(context, "context");
      Objects.requireNonNull(prepared, "prepared");
      Objects.requireNonNull(candidateSource, "candidateSource");
      FlowStore store = new FlowStore(context.workspace());
      try {
         return store.withLock(() -> {
            CanonicalCase current = validateCurrentAuthorization(context, store);
            if (!AutomationManifest.caseDigest(current)
               .equals(AutomationManifest.caseDigest(prepared.current()))) {
               throw new SecurityException(
                  "the approved case changed after page capture; capture again before publishing");
            }
            return publishCaptured(context, current, prepared.page(), prepared.assertions(),
               candidateSource.getBytes(StandardCharsets.UTF_8), usedRecording, authoringRunId,
               prepared.session(), null);
         });
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("Web candidate publication failed", e);
      }
   }

   private AuthoringResult authorLocked(AuthoringContext context, FlowStore store) {
      CanonicalCase current = validateCurrentAuthorization(context, store);
      String recordingRunId = text(context.channelContext().protocolAssets()
         .get(RECORDING_ASSET)).trim();
      if (!recordingRunId.isEmpty()) {
         return authorRecording(context, current, recordingRunId);
      }
      WebDriverSession session = session(context.channelContext());
      if (session == null) {
         return blocked(current, "web.driver.unavailable: direct Web authoring requires a real "
            + "desktop driver session (BotWebDriverSession); no caller-authored capture JSON is "
            + "accepted");
      }
      try {
         List<Assertion> assertions = approvedAssertions(current);
         PageEvidence page = capturePage(session, context, current, assertions);
         String source = renderSource(current, page, assertions);
         return publishCaptured(context, current, page, assertions,
            source.getBytes(StandardCharsets.UTF_8), false, "", session, null);
      } catch (WebBlocked blocked) {
         return blocked(current, blocked.getMessage());
      }
   }

   private AuthoringResult authorRecording(AuthoringContext context, CanonicalCase current,
                                           String recordingRunId) {
      WebDriverSession session = session(context.channelContext());
      if (session == null) {
         return blocked(current, "web.driver.unavailable: recording Web authoring requires a real "
            + "desktop driver session for exact-source replay");
      }
      RecordingAuthoringAdapter adapter = recordings != null ? recordings
         : RecordingAuthoringAdapter.of(context);
      RecordingPlan plan = adapter.plan(recordingRunId);
      if (plan == null) {
         return blocked(current, "recording.notReplayable: recording '" + recordingRunId
            + "' is not a completed trusted recording bound to the approved flow/case/digest and "
            + "policy with a validated stable action plan");
      }
      if (!plan.caseId().equals(current.caseId())
         || !plan.approvedCaseDigest().equals(AutomationManifest.caseDigest(current))
         || !plan.target().equals(current.metadataText("target").trim())) {
         return blocked(current, "recording.notReplayable: the validated recording plan is not "
            + "bound to the current approved case/target");
      }
      List<Assertion> assertions;
      PageEvidence page;
      String canonical;
      try {
         assertions = approvedAssertions(current);
         validateRecordedActionPlan(plan);
         // The validated actions drive both this capture and the canonical clean-reset replay.
         replayRecordedActions(session, plan);
         page = captureCurrentPage(session, context, current, assertions);
         validateRecordedActions(plan, page);
         canonical = renderSource(current, page, assertions, plan);
      } catch (WebBlocked blocked) {
         return blocked(current, blocked.getMessage());
      }
      byte[] candidateBytes = canonical.getBytes(StandardCharsets.UTF_8);
      if (harnessAuthor != null) {
         HarnessAuthorGateway gateway = harnessAuthor;
         String checkName = current.caseId() + ".js";
         Path staged;
         try {
            staged = context.workspace().resolve("checks/" + checkName);
         } catch (SecurityException e) {
            return blocked(current, "recording.checkPath: the staged check path escapes the flow "
               + "workspace");
         }
         byte[] before = Files.isRegularFile(staged) ? readFileOrBlock(staged) : null;
         try {
            Map<String, Object> outcome;
            try {
               outcome = gateway.author(recordingRunId, Map.of("name", current.caseId(),
                  "overwrite", false, "async", false));
            } catch (RuntimeException e) {
               return blocked(current, "recording.harnessFailed: " + message(e));
            }
            String error = text(outcome.get("error"));
            if (!error.isEmpty()) {
               return blocked(current, "recording.harnessFailed: " + error);
            }
            String status = text(outcome.get("status"));
            if (!"completed".equals(status) || !Boolean.TRUE.equals(outcome.get("changed"))) {
               return blocked(current, "recording.harnessIncomplete: Harness.author must complete "
                  + "and report changed=true (status=" + status + ", changed="
                  + outcome.get("changed") + ")");
            }
            if (!Files.isRegularFile(staged)) {
               return blocked(current, "recording.checkMissing: the harness reported success but "
                  + "checks/" + checkName + " does not exist");
            }
            byte[] bytes;
            try {
               bytes = Files.readAllBytes(staged);
            } catch (IOException e) {
               throw new UncheckedIOException("cannot read the recording-authored Web check", e);
            }
            if (before != null && Arrays.equals(before, bytes)) {
               return blocked(current, "recording.checkUnchanged: Harness.author did not change the "
                  + "staged check");
            }
            candidateBytes = bytes;
            RecordingPlan currentPlan = adapter.plan(recordingRunId);
            if (currentPlan == null
               || !currentPlan.actions().equals(plan.actions())
               || !currentPlan.catalogSha256().equals(plan.catalogSha256())) {
               return blocked(current, "recording.changed: the recording or its binding changed "
                  + "during authoring");
            }
         } finally {
            try {
               if (before == null) {
                  Files.deleteIfExists(staged);
               } else if (!Files.isRegularFile(staged)
                  || !Arrays.equals(before, Files.readAllBytes(staged))) {
                  Files.createDirectories(staged.getParent());
                  Files.write(staged, before);
               }
            } catch (IOException ignored) {
               // A staged copy is internal; pre-existing unrelated content is restored when changed.
            }
         }
      }
      return publishCaptured(context, current, page, assertions, candidateBytes, true,
         recordingRunId, session, plan);
   }

   /** Reject unsafe or non-canonical action shapes before any driver action or artifact write. */
   static void validateRecordedActionPlan(RecordingPlan plan) throws WebBlocked {
      if (plan.actions().isEmpty()) {
         throw new WebBlocked("recording.action.required: the validated recording has no actions");
      }
      boolean navigationSeen = false;
      for (int index = 0; index < plan.actions().size(); index++) {
         RecordingPlan.Action action = plan.actions().get(index);
         if (action.navigation()) {
            if (navigationSeen || index != 0) {
               throw new WebBlocked("recording.action.navigation: the canonical replay accepts only "
                  + "one leading navigation to the approved target");
            }
            navigationSeen = true;
         }
         for (String value : List.of(action.action(), action.locator(), action.value(), action.key(),
            action.url())) {
            if (ChannelContext.containsRawSecret(value)) {
               throw new WebBlocked("recording.action.secret: a recorded action contains a raw "
                  + "secret; use explicit secret:// references instead");
            }
         }
      }
   }

   /**
    * Replays the validated recording plan through the channel-owned driver. Navigation drives the
    * approved target and each human action is executed with the driver's real {@code act} verb; a
    * driver failure blocks instead of letting the recording become an inert authorization gate.
    */
   private static void replayRecordedActions(WebDriverSession session, RecordingPlan plan)
      throws WebBlocked {
      boolean navigated = false;
      for (RecordingPlan.Action action : plan.actions()) {
         try {
            if (action.navigation()) {
               session.go(action.url());
               navigated = true;
               continue;
            }
            if (!navigated) {
               // A recording may start after the human already reached the page; the approved
               // target still anchors the replay.
               session.go(plan.target());
               navigated = true;
            }
            session.waitFor(action.locator());
            String driverAction = driverAction(action);
            String value = action.value();
            if ("key".equals(driverAction) && !action.key().isBlank()) {
               value = action.key();
            }
            session.act(action.locator(), driverAction, value);
         } catch (RuntimeException e) {
            throw new WebBlocked("recording.action.failed: the recorded " + action.action()
               + " action at '" + action.locator() + "' could not be executed ("
               + message(e) + ")");
         }
      }
   }

   /**
    * Every recorded action must be stable and attested by the page actually captured after replay.
    * A stable-looking locator that is not on the approved page is a wrong action, not an oracle.
    */
   private static void validateRecordedActions(RecordingPlan plan, PageEvidence page)
      throws WebBlocked {
      if (plan.actions().isEmpty()) {
         throw new WebBlocked("recording.action.required: the validated recording has no actions");
      }
      for (RecordingPlan.Action action : plan.actions()) {
         if (action.navigation()) {
            continue;
         }
         if (!stableLocator(action.locator())) {
            throw new WebBlocked("recording.action.unstable: the recorded action targets a "
               + "non-stable locator: " + action.locator());
         }
         if (!domAttests(page.dom(), action.locator())) {
            throw new WebBlocked("recording.action.notInDom: the recorded action targets '"
               + action.locator() + "' which is not in the captured approved page DOM");
         }
      }
   }

   private static String driverAction(RecordingPlan.Action action) {
      return switch (action.action()) {
         case "type" -> "input";
         default -> action.action();
      };
   }

   private static PageEvidence capturePage(WebDriverSession session, AuthoringContext context,
                                           CanonicalCase current, List<Assertion> assertions)
      throws WebBlocked {
      return PageEvidence.capture(session, context.workspace(), current,
         context.executionPolicy(), assertions);
   }

   /** Capture the state produced by recording replay; never navigate it away before reading. */
   private static PageEvidence captureCurrentPage(WebDriverSession session,
                                                  AuthoringContext context,
                                                  CanonicalCase current,
                                                  List<Assertion> assertions) throws WebBlocked {
      return PageEvidence.capture(session, context.workspace(), current,
         context.executionPolicy(), assertions, true);
   }

   private static byte[] readFileOrBlock(Path path) {
      try {
         return Files.readAllBytes(path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the staged Web check", e);
      }
   }

   /**
    * Validates and publishes exact final bytes using the page captured once for this attempt.
    * Publication requires real clean-reset Check replay evidence; a failed reset, missing executed
    * assertion or unreached navigation blocks before any artifact is written.
    */
   private AuthoringResult publishCaptured(AuthoringContext context, CanonicalCase current,
                                           PageEvidence page, List<Assertion> assertions,
                                           byte[] candidateBytes, boolean usedRecording,
                                           String authoringRunId, WebDriverSession session,
                                           RecordingPlan recordingPlan) {
      String source = new String(candidateBytes, StandardCharsets.UTF_8);
      String canonical;
      try {
         canonical = renderSource(current, page, assertions, recordingPlan);
      } catch (WebBlocked blocked) {
         return blocked(current, blocked.getMessage());
      }
      if (!canonical.equals(source)) {
         return blocked(current, "web.source.notCanonical: the candidate source is not exactly "
            + "the approved-case-driven canonical check; arbitrary caller/model/Harness source "
            + "is rejected before publication");
      }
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
      Replay replay = Replay.run(context.workspace(), session, current, source, assertions,
         page.url());
      if (!replay.resetFailure().isBlank() || !replay.cleanReset()) {
         return blocked(current, "web.replay.reset: the clean-reset Check replay did not prove a "
            + "successful driver reset" + (replay.resetFailure().isBlank() ? ""
            : " (" + replay.resetFailure() + ")"));
      }
      if (replay.assertions().isEmpty()) {
         return blocked(current, "web.replay.noExecutedAssertion: the exact final source did not "
            + "execute any real Check assertion");
      }
      if (!replay.navigationReached()) {
         return blocked(current, "web.replay.navigation: the clean-reset Check replay did not "
            + "reach the approved target");
      }

      byte[] finalBytes = source.getBytes(StandardCharsets.UTF_8);
      String sourceDigest = Sha256.a(finalBytes);
      String relative = CHECK_DIRECTORY + "/" + current.caseId() + ".js";
      ArtifactRef checkRef = new ArtifactRef(relative, sourceDigest, finalBytes.length);
      String evidenceRef = EVIDENCE_DIRECTORY + "/" + current.caseId()
         + (usedRecording ? "-recording-" : "-") + "authoring-evidence.json";
      List<ArtifactRef> provenance = provenanceArtifacts(context.workspace(), page,
         usedRecording, authoringRunId);
      RunEvidence evidence = runEvidence(context, current, page, replay, checkRef,
         usedRecording, authoringRunId, provenance, recordingPlan);

      AutomationManifest manifest = new AutomationManifest(current.caseId(),
         AutomationManifest.caseDigest(current), relative, List.of(facts.scenarioStableId()),
         facts.requirementCriteria(), facts.assertionIds(), sourceDigest,
         AutomationManifest.IMPLEMENTED, AutomationManifest.NOT_VALIDATED, evidenceRef,
         authoringRunId.isBlank() ? List.of() : List.of(authoringRunId),
         List.of("authoring clean-reset Check replay evidence; Task 4 owns final-source technical "
            + "validation and business result classification"),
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
            "the saved Web source bytes differ from the reviewed final bytes");
      }

      byte[] evidenceBytes = evidenceBytes(evidence);
      ArtifactRef evidenceArtifact = context.workspace().replaceAtomic(evidenceRef, evidenceBytes);
      byte[] savedEvidence = read(context.workspace(), evidenceRef);
      if (!Arrays.equals(evidenceBytes, savedEvidence)
         || !evidenceArtifact.sha256().equals(Sha256.a(savedEvidence))
         || evidenceArtifact.size() != savedEvidence.length) {
         throw new IllegalStateException(
            "the saved Web evidence bytes do not match the published artifact");
      }
      List<ArtifactRef> artifacts = new ArrayList<>();
      artifacts.add(written);
      artifacts.add(evidenceArtifact);
      artifacts.addAll(provenance);
      artifacts.addAll(page.screenshots());
      return new AuthoringResult(manifest, artifacts, usedRecording, automationCandidate(current));
   }

   record Prepared(CanonicalCase current, WebDriverSession session, List<Assertion> assertions,
                   PageEvidence page) {
   }

   /** Package-private canonical renderer used by the stage extension's review. */
   String renderCanonical(CanonicalCase testCase, PageEvidence page, List<Assertion> assertions)
      throws WebBlocked {
      return renderSource(testCase, page, assertions);
   }

   private List<ArtifactRef> provenanceArtifacts(Workspace workspace, PageEvidence page,
                                                 boolean usedRecording, String recordingRunId) {
      List<ArtifactRef> artifacts = new ArrayList<>();
      artifacts.add(workspaceArtifact(workspace,
         "runs/" + page.captureRunId() + "/meta.json"));
      artifacts.add(workspaceArtifact(workspace,
         "runs/" + page.captureRunId() + "/dom.html"));
      if (usedRecording && !recordingRunId.isBlank()) {
         artifacts.add(workspaceArtifact(workspace,
            "runs/" + recordingRunId + "/transcript.jsonl"));
         artifacts.add(workspaceArtifact(workspace,
            "runs/" + recordingRunId + "/recording-catalog.json"));
      }
      return List.copyOf(artifacts);
   }

   private static ArtifactRef workspaceArtifact(Workspace workspace, String relative) {
      byte[] bytes = read(workspace, relative);
      return new ArtifactRef(relative, Sha256.a(bytes), bytes.length);
   }

   private RunEvidence runEvidence(AuthoringContext context, CanonicalCase current,
                                   PageEvidence page, Replay replay, ArtifactRef checkRef,
                                   boolean usedRecording, String recordingRunId,
                                   List<ArtifactRef> provenance, RecordingPlan recordingPlan) {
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
      String terminal = replay.passed() ? RunEvidence.STATUS_PASSED : RunEvidence.STATUS_FAILED;
      RunEvidence.Unit selectedUnit = new RunEvidence.Unit(current.caseId(),
         scenarioId(current), true, !executedIds.isEmpty(), selectedAssertions, terminal);
      RunEvidence.Unit executedUnit = new RunEvidence.Unit(current.caseId(),
         scenarioId(current), true, true, List.copyOf(executedIds), terminal);
      List<ArtifactRef> artifacts = new ArrayList<>();
      artifacts.add(checkRef);
      artifacts.addAll(provenance);
      artifacts.addAll(page.screenshots());
      Map<String, Object> attributes = new LinkedHashMap<>();
      attributes.put("cleanReset", replay.cleanReset());
      boolean modelInvoked = usedRecording && harnessAuthor != null;
      attributes.put("llm", modelInvoked);
      attributes.put("channel", CHANNEL_ID);
      attributes.put("captureRunId", page.captureRunId());
      attributes.put("evidenceClass", "clean-reset-replay");
      if (recordingPlan != null) {
         attributes.put("recordingPlanRunId", recordingPlan.runId());
         attributes.put("recordingCatalogSha256", recordingPlan.catalogSha256());
         attributes.put("recordingMetaSha256", recordingPlan.metaSha256());
         attributes.put("recordedActions", recordedActionRows(recordingPlan));
      }
      String runId = usedRecording && !recordingRunId.isBlank()
         ? recordingRunId : "web-authoring-" + current.caseId();
      String reachedUrl = replay.reachedUrl().isBlank() ? page.url() : replay.reachedUrl();
      return new RunEvidence(RunEvidence.SCHEMA, runId,
         usedRecording ? RunEvidence.ORIGIN_RECORDING : RunEvidence.ORIGIN_AUTHORING,
         "web-authoring", terminal, true, false, modelInvoked, replay.cleanReset(), false,
         checkRef.sha256(), AutomationManifest.caseDigest(current),
         new RunEvidence.TargetEvidence(context.executionPolicy().targetEnvironment(), page.url(),
            page.provider(), replay.navigationReached(), reachedUrl, page.title()),
         List.of(selectedUnit), List.of(executedUnit), outcomes, List.copyOf(artifacts),
         attributes);
   }

   private static List<Map<String, Object>> recordedActionRows(RecordingPlan plan) {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (RecordingPlan.Action action : plan.actions()) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("action", action.action());
         row.put("locator", action.locator());
         row.put("value", action.value());
         row.put("key", action.key());
         row.put("url", action.url());
         rows.add(row);
      }
      return List.copyOf(rows);
   }

   /** Records at the invocation boundary, never by parsing Check exception prose. */
   private static final class WaitTrace implements SimpleObject {
      private final WebDriverSession session;
      private final String[] lines;
      private int next;
      private int failedLine;
      private CdpWaitOperation.Failure failure;
      WaitTrace(WebDriverSession session, String source) {
         this.session = session;
         this.lines = source.split("\\n", -1);
      }

      @Override public Object jsGet(String name) {
         if (!"wait".equals(name)) return session.jsGet(name);
         return (JavaInvokable) args -> {
            String selector = args.length == 1 ? String.valueOf(args[0]) : "";
            int line = -1;
            while (next < lines.length) {
               int index = next++;
               if (lines[index].strip().startsWith("bot.wait(")) {
                  line = index;
                  break;
               }
            }
            boolean bound = line >= 0 && lines[line].strip().equals("bot.wait(" + jsString(selector) + ");");
            try {
               session.waitFor(selector);
            } catch (CdpWaitOperation.Failure nativeFailure) {
               if (bound) {
                  failure = nativeFailure;
                  failedLine = line + 1;
               }
               throw nativeFailure;
            }
            return null;
         };
      }
      @Override public Collection<String> jsKeys() { return session.jsKeys(); }
   }

   record Replay(boolean navigationReached, boolean cleanReset, boolean passed,
                 String reachedUrl, List<ReplayAssertion> assertions, String error,
                 String resetFailure, WaitTrace waitTrace) {
      Replay {
         assertions = List.copyOf(assertions);
         error = error == null ? "" : error;
         resetFailure = resetFailure == null ? "" : resetFailure;
      }

      static Replay run(Workspace workspace, WebDriverSession session, CanonicalCase testCase,
                        String source, List<Assertion> approved, String target) {
         List<ReplayAssertion> events = new ArrayList<>();
         String[] error = {""};
         MatchBinding match = new MatchBinding().onAssertion(event -> {
            String label = text(event.get("label"));
            String assertionId = matchedAssertionId(label, approved);
            if (assertionId != null) {
               events.add(new ReplayAssertion(assertionId, label,
                  stringValue(event.get("expected")), stringValue(event.get("actual")),
                  Boolean.TRUE.equals(event.get("pass"))));
            }
         });
         WaitTrace waitTrace = new WaitTrace(session, source);
         try {
            Path directory = workspace.resolve("automation/replay");
            workspace.replaceAtomic("automation/replay/" + testCase.caseId() + ".js",
               source.getBytes(StandardCharsets.UTF_8));
            Engine engine = new Engine();
            engine.putRootBinding("bot", waitTrace);
            engine.putRootBinding("match", match);
            engine.putRootBinding("Robot", new ReplayRobot());
            engine.putRootBinding("__arg", Map.of());
            Check check = Check.at(directory, engine);
            check.run(testCase.caseId() + ".js", null, Map.of("reset", true));
         } catch (Throwable failure) {
            error[0] = message(failure);
         } finally {
            try {
               Files.deleteIfExists(workspace.resolve(
                  "automation/replay/" + testCase.caseId() + ".js"));
            } catch (IOException ignored) {
               // Replay source is internal.
            }
         }
         boolean navigation = target.equals(session.url());
         boolean reset = session.resetCalled() && session.resetFailure().isBlank();
         boolean passed = error[0].isEmpty() && navigation && reset
            && events.size() == approved.size();
         for (ReplayAssertion event : events) {
            passed = passed && event.pass();
         }
         return new Replay(navigation, reset, passed, session.url(), events, error[0],
            session.resetFailure(), waitTrace);
      }

      private static String matchedAssertionId(String label, List<Assertion> approved) {
         for (Assertion assertion : approved) {
            if (label.startsWith(assertion.assertionId() + " ")
               || label.equals(assertion.assertionId())) {
               return assertion.assertionId();
            }
         }
         return null;
      }
   }

   record ReplayAssertion(String assertionId, String label, String expected, String actual,
                          boolean pass) {
   }

   private static final class ReplayRobot implements SimpleObject {
      @Override
      public Object jsGet(String name) {
         return switch (name) {
            case "step" -> (JavaInvokable) args -> "Step recorded: " + stringValue(
               args.length > 0 ? args[0] : null);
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

   private static String stringValue(Object value) {
      return value == null ? "" : String.valueOf(value);
   }

   /**
    * Production formal replay of one exact saved check through a channel-owned driver session.
    *
    * <p>This is the Web channel's formal observation seam: it re-reads the exact saved source,
    * requires the manifest digest, the approved case oracle and the approved target, then executes
    * the restricted {@code Check.run} replay with a real clean reset. The returned
    * {@link RunEvidence} has {@code origin=formal} and carries only facts observed by the replay
    * (navigation, reached URL, provider, reset, assertion expected/actual). The caller owns and
    * closes the session; this method never invents a target, provider or assertion.</p>
    *
    * <p><b>Trusted-caller contract:</b> this is a channel seam, not an authorization token. The
    * caller must have revalidated the current T approval, exact saved source, approved case and
    * static eligibility before invoking it; the returned evidence does not by itself authorize a
    * business result or a downstream write.</p>
    */
   public static RunEvidence replayForFormal(Workspace workspace, String runId,
                                             CanonicalCase approvedCase,
                                             AutomationManifest manifest, String environment,
                                             WebDriverSession session) {
      return observeFormal(workspace, runId, approvedCase, manifest, environment, session).evidence();
   }

   public static FormalReplay observeFormal(Workspace workspace, String runId, CanonicalCase approvedCase,
                                             AutomationManifest manifest, String environment, WebDriverSession session) {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(approvedCase, "approvedCase");
      Objects.requireNonNull(manifest, "manifest");
      Objects.requireNonNull(session, "session");
      if (runId == null || runId.isBlank()) {
         throw new IllegalArgumentException("runId must not be blank");
      }
      if (!approvedCase.caseId().equals(manifest.caseId())) {
         throw new IllegalArgumentException("the Web manifest belongs to another approved case");
      }
      if (!AutomationManifest.caseDigest(approvedCase).equals(manifest.approvedCaseDigest())) {
         throw new IllegalArgumentException(
            "the Web manifest does not bind the current approved case digest");
      }
      byte[] bytes;
      try {
         bytes = Files.readAllBytes(workspace.resolve(manifest.scriptRef()));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the saved Web check", e);
      }
      if (manifest.sourceDigest().isBlank() || !Sha256.a(bytes).equals(manifest.sourceDigest())) {
         throw new IllegalArgumentException(
            "the exact saved Web check changed before formal replay");
      }
      String source = new String(bytes, StandardCharsets.UTF_8);
      List<Assertion> assertions;
      try {
         assertions = approvedAssertions(approvedCase);
      } catch (WebBlocked blocked) {
         throw new IllegalArgumentException(
            "the approved Web oracle is not replayable: " + blocked.getMessage(), blocked);
      }
      String target = approvedCase.metadataText("target").trim();
      List<String> targets = navigationTargets(source);
      if (targets.size() != 1 || !targets.get(0).equals(target)) {
         throw new IllegalArgumentException(
            "the saved Web check navigation does not match the approved target");
      }
      Replay replay = Replay.run(workspace, session, approvedCase, source, assertions, target);
      String scenarioId = scenarioId(approvedCase);
      List<String> approvedIds = assertionIds(assertions);
      List<String> executedIds = new ArrayList<>();
      List<RunEvidence.AssertionOutcome> outcomes = new ArrayList<>();
      for (ReplayAssertion assertion : replay.assertions()) {
         if (!executedIds.contains(assertion.assertionId())) {
            executedIds.add(assertion.assertionId());
         }
         outcomes.add(new RunEvidence.AssertionOutcome(assertion.assertionId(),
            approvedCase.caseId(), scenarioId, RunEvidence.KIND_ASSERTION,
            assertion.pass() ? RunEvidence.STATUS_PASSED : RunEvidence.STATUS_FAILED, true,
            assertion.expected(), assertion.actual(),
            assertion.pass() ? "" : assertion.label(), ""));
      }
      String terminal = replay.passed() ? RunEvidence.STATUS_PASSED : RunEvidence.STATUS_FAILED;
      RunEvidence.Unit selected = new RunEvidence.Unit(approvedCase.caseId(), scenarioId, true,
         !executedIds.isEmpty(), approvedIds, terminal);
      RunEvidence.Unit executed = new RunEvidence.Unit(approvedCase.caseId(), scenarioId, true,
         true, List.copyOf(executedIds), terminal);
      ArtifactRef check = new ArtifactRef(manifest.scriptRef(), manifest.sourceDigest(),
         bytes.length);
      Map<String, Object> attributes = new LinkedHashMap<>();
      attributes.put("channel", CHANNEL_ID);
      attributes.put("evidenceClass", "formal-clean-reset-replay");
      attributes.put("cleanReset", replay.cleanReset());
      attributes.put("provider", session.provider());
      RunEvidence evidence = new RunEvidence(RunEvidence.SCHEMA, runId, RunEvidence.ORIGIN_FORMAL, "web-formal",
         terminal, true, false, false, replay.cleanReset(), false, manifest.sourceDigest(),
         manifest.approvedCaseDigest(),
         new RunEvidence.TargetEvidence(environment == null ? "" : environment, target,
            session.provider(), replay.navigationReached(), replay.reachedUrl(), session.title()),
         List.of(selected), List.of(executed), outcomes, List.of(check), attributes);
      return new FormalReplay(evidence, replay.waitTrace());
   }

   /** Only the real replay constructs this live-session observation; persistence is owner-inventoried. */
   public static final class FormalReplay {
      private final RunEvidence evidence;
      private final WaitTrace trace;
      private FormalReplay(RunEvidence evidence, WaitTrace trace) {
         this.evidence = evidence;
         this.trace = trace;
      }
      public RunEvidence evidence() { return evidence; }

      public List<ArtifactRef> persistWaitFailure(Workspace workspace) {
         if (trace.failure == null) return List.of();
         Map<String, Object> receipt = new LinkedHashMap<>(trace.failure.observe());
         var approval = new io.karatelabs.ext.testflow.core.ApprovalService(workspace.projectRoot()).casesApproval(workspace.flowId());
         receipt.put("runId", evidence.runId());
         receipt.put("caseId", evidence.selectedUnits().getFirst().caseId());
         receipt.put("sourceDigest", evidence.sourceDigest());
         receipt.put("approvedCaseDigest", evidence.approvedCaseDigest());
         receipt.put("approvalId", approval.approvalId());
         receipt.put("approvalSnapshot", approval.snapshot().sha256());
         receipt.put("provider", evidence.target().provider());
         receipt.put("target", evidence.target().url());
         receipt.put("failedLine", trace.failedLine);
         receipt.put("statement", trace.lines[trace.failedLine - 1]);
         receipt.put("sourceRef", "runs/" + evidence.runId() + "/check.js");
         receipt.put("domRef", "runs/" + evidence.runId() + "/dom.html");
         List<Integer> waits = new ArrayList<>();
         for (int i = 0; i < trace.lines.length; i++) {
            if (trace.lines[i].strip().equals(trace.lines[trace.failedLine - 1].strip())) waits.add(i + 1);
         }
         receipt.put("redundantWaitLines", waits);
         return List.of(workspace.replaceAtomic("runs/" + evidence.runId() + "/wait-failure.json", evidenceBytesForReceipt(receipt)));
      }

      private static byte[] evidenceBytesForReceipt(Map<String, Object> value) {
         return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
      }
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
      validateCaseTargetAuthorization(context.executionPolicy(), current);
      validateBrowserAuthorization(context.executionPolicy());
      validateSecretReferences(context);
      return current;
   }

   private void validateCaseTargetAuthorization(CaseApprovalRequest.ExecutionPolicy policy,
                                                CanonicalCase testCase) {
      String target = testCase.metadataText("target").trim();
      Matcher url = ABSOLUTE_WEB_URL.matcher(target);
      if (!url.find()) {
         throw new SecurityException("the approved Web target is not an absolute URL: " + target);
      }
      if (!hostAllowed(host(url.group(2)), policy.allowedHosts())
         || !protocolAllowed(url.group(1), policy)) {
         throw new SecurityException(
            "the approved Web target is outside the execution policy: " + target);
      }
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
      boolean found = false;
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
         String locator = "";
         if (expected == null) {
            ParsedValue parsed = parseAssertionValue(matcher.group(2).trim());
            expected = parsed == null ? null : parsed.expected();
            locator = parsed == null ? "" : parsed.locator();
         }
         if (expected == null) {
            throw new WebBlocked("web.assertionPlan.unparseable: approved Web assertion value is "
               + "not an explicit literal: " + line);
         }
         assertions.add(new Assertion(assertionId, expected, locator, raw));
         found = true;
      }
      if (!found) {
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
         if (!page.texts().containsKey(assertion.assertionId())) {
            throw new WebBlocked("web.observedText.missing: no captured DOM text for approved "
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
      } else if (!facts.scenarioStableId().equals(scenarioId(current))) {
         issues.add(ValidationIssue.of("web.source.scenario.mismatch",
            "the saved check scenario id must be exactly " + scenarioId(current)));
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
      Set<String> knownLocators = new LinkedHashSet<>(page.locators().values());
      Matcher locator = LOCATOR_LITERAL.matcher(source);
      while (locator.find()) {
         String value = locator.group(1);
         if (!stableLocator(value)) {
            issues.add(ValidationIssue.of("web.source.locator.unstable",
               "the saved check targets a non-stable locator: " + value));
         } else if (!knownLocators.contains(value)
            && !domAttests(page.dom(), value)) {
            issues.add(ValidationIssue.of("web.source.locator.unapproved",
               "the saved check targets a locator with no captured DOM evidence: " + value));
         }
      }
      List<String> targets = navigationTargets(source);
      String approvedTarget = current.metadataText("target");
      if (targets.isEmpty()) {
         issues.add(ValidationIssue.of("web.source.navigation.missing",
            "the saved check has no executable bot.go navigation"));
      } else if (targets.size() != 1 || !approvedTarget.equals(targets.get(0))) {
         issues.add(ValidationIssue.of("web.source.navigation.target",
            "the saved check navigation must be exactly the approved target " + approvedTarget
               + ", got " + targets));
      }
      if (!source.contains("bot.text(")) {
         issues.add(ValidationIssue.of("web.source.text.missing",
            "the saved check never reads observable page text"));
      }
      return List.copyOf(issues);
   }

   private String renderSource(CanonicalCase testCase, PageEvidence page,
                               List<Assertion> assertions) throws WebBlocked {
      return renderSource(testCase, page, assertions, null);
   }

   private String renderSource(CanonicalCase testCase, PageEvidence page,
                               List<Assertion> assertions, RecordingPlan recordingPlan)
      throws WebBlocked {
      List<String> criteria = approvedCriteria(testCase);
      String scenario = scenarioId(testCase);
      String firstLocator = page.locators().get(assertions.get(0).assertionId());
      if (firstLocator == null || firstLocator.isBlank()) {
         throw new WebBlocked("web.locator.missing: no approved stable locator for "
            + assertions.get(0).assertionId());
      }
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
      if (recordingPlan != null) {
         for (RecordingPlan.Action action : recordingPlan.actions()) {
            if (action.navigation()) {
               continue;
            }
            String driverAction = driverAction(action);
            String value = "key".equals(driverAction) && !action.key().isBlank()
               ? action.key() : action.value();
            text.append("bot.wait(").append(jsString(action.locator())).append(");\n");
            text.append("bot.act(").append(jsString(action.locator())).append(", ")
               .append(jsString(driverAction));
            if (!value.isEmpty()) {
               text.append(", ").append(jsString(value));
            }
            text.append(");\n");
         }
      }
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
      try {
         return candidateIssues(context, prepare(context), source);
      } catch (WebBlocked blocked) {
         issues.add(ValidationIssue.of("web.candidate.blocked", blocked.getMessage()));
         return List.copyOf(issues);
      } catch (SecurityException e) {
         issues.add(ValidationIssue.of("web.candidate.unauthorized", message(e)));
         return List.copyOf(issues);
      } catch (Exception e) {
         issues.add(ValidationIssue.of("web.candidate.error", message(e)));
         return List.copyOf(issues);
      }
   }

   /** Candidate diagnostics for an already captured page; never captures a second time. */
   List<ValidationIssue> candidateIssues(AuthoringContext context, Prepared prepared,
                                         String source) {
      List<ValidationIssue> issues = new ArrayList<>();
      try {
         CanonicalCase current = prepared.current();
         PageEvidence page = prepared.page();
         List<Assertion> assertions = prepared.assertions();
         validatePageEvidence(page, assertions, context.executionPolicy(), current);
         if (!renderSource(current, page, assertions).equals(source)) {
            issues.add(ValidationIssue.of("web.source.notCanonical",
               "the candidate source is not exactly the approved-case-driven canonical check"));
            return List.copyOf(issues);
         }
         SourceFacts facts = inspectSource(source);
         issues.addAll(validateRestrictedSource(current, source, facts, assertions, page));
         return List.copyOf(issues);
      } catch (WebBlocked blocked) {
         issues.add(ValidationIssue.of("web.candidate.blocked", blocked.getMessage()));
         return List.copyOf(issues);
      } catch (SecurityException e) {
         issues.add(ValidationIssue.of("web.candidate.unauthorized", message(e)));
         return List.copyOf(issues);
      } catch (Exception e) {
         issues.add(ValidationIssue.of("web.candidate.error", message(e)));
         return List.copyOf(issues);
      }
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

   record Assertion(String assertionId, String expected, String locator, String planEntry) {
      Assertion {
         if (!STABLE_ID.matcher(assertionId).matches()) {
            throw new IllegalArgumentException("assertion id is not stable: " + assertionId);
         }
         locator = locator == null ? "" : locator.trim();
      }
   }

   record SourceFacts(String scenarioStableId, List<String> assertionIds,
                      List<String> requirementCriteria) {
   }

   /**
    * Driver-captured page evidence. The DOM is the source of every assertion actual; a caller's
    * text map is only a cross-check and a contradiction blocks. Capture provenance (flow, approved
    * case/digest, target, provider, run status and artifact hashes) must come from a persisted run.
    */
   record PageEvidence(String captureRunId, String url, String provider, String title, String dom,
                       Map<String, String> locators, Map<String, String> texts,
                       List<ArtifactRef> screenshots, boolean navigationReached) {

      PageEvidence {
         locators = Map.copyOf(locators);
         texts = Map.copyOf(texts);
         screenshots = List.copyOf(screenshots);
      }

      /**
       * Captures the approved page through the real driver session. DOM, reached URL, stable
       * locators, text and screenshots all come from the driver; no caller-populated capture JSON
       * is accepted.
       */
      static PageEvidence capture(WebDriverSession session, Workspace workspace,
                                  CanonicalCase testCase,
                                  CaseApprovalRequest.ExecutionPolicy policy,
                                  List<Assertion> assertions) throws WebBlocked {
         return capture(session, workspace, testCase, policy, assertions, false);
      }

      static PageEvidence capture(WebDriverSession session, Workspace workspace,
                                  CanonicalCase testCase,
                                  CaseApprovalRequest.ExecutionPolicy policy,
                                  List<Assertion> assertions,
                                  boolean preserveCurrentPage) throws WebBlocked {
         String target = testCase.metadataText("target").trim();
         Matcher url = ABSOLUTE_WEB_URL.matcher(target);
         if (!url.find()) {
            throw new SecurityException("the approved Web target is not an absolute URL: "
               + target);
         }
         if (!hostAllowed(host(url.group(2)), policy.allowedHosts())
            || !protocolAllowed(url.group(1), policy)) {
            throw new SecurityException(
               "the approved Web target is outside the execution policy: " + target);
         }
         String provider = lower(session.provider());
         if (!DESKTOP_PROVIDERS.contains(provider)) {
            throw new SecurityException("desktop Web authoring requires CDP/W3C, not '"
               + session.provider() + "'");
         }
         if (!preserveCurrentPage) {
            session.go(target);
         }
         if (!target.equals(session.url())) {
            throw new WebBlocked("web.navigation.unreached: the driver did not reach the exact "
               + "approved target");
         }
         String dom = session.dom();
         if (dom == null || dom.isBlank()) {
            throw new WebBlocked("web.capture.dom: the driver returned no DOM");
         }
         Map<String, String> locators = new LinkedHashMap<>();
         Map<String, String> texts = new LinkedHashMap<>();
         for (Assertion assertion : assertions) {
            String locator = assertion.locator();
            if (locator.isBlank() || !stableLocator(locator)) {
               throw new WebBlocked("web.locator.missing: no stable approved locator for approved "
                  + "assertion " + assertion.assertionId() + " (markup is not a substitute)");
            }
            if (!domAttests(dom, locator)) {
               throw new WebBlocked("web.locator.notInDom: locator '" + locator
                  + "' for approved assertion " + assertion.assertionId()
                  + " does not occur in the captured live DOM");
            }
            String actual;
            try {
               session.waitFor(locator);
               actual = normalizeText(session.text(locator));
            } catch (RuntimeException e) {
               throw new WebBlocked("web.locator.missing: the driver has no stable element for "
                  + "approved assertion " + assertion.assertionId() + " at '" + locator + "' ("
                  + e.getMessage() + ")");
            }
            if (actual == null) {
               actual = domText(dom, locator);
            }
            if (actual == null) {
               throw new WebBlocked("web.locator.notInDom: the driver DOM has no text for "
                  + assertion.assertionId());
            }
            locators.put(assertion.assertionId(), locator);
            texts.put(assertion.assertionId(), actual);
         }
         String captureRunId = WebBrowserChannel.captureRunId(testCase);
         List<ArtifactRef> screenshots = new ArrayList<>();
         for (Assertion assertion : assertions) {
            String label = assertion.assertionId() + " " + testCase.caseId();
            ArtifactRef screenshot = session.screenshot(workspace,
               "runs/" + captureRunId + "/screenshots/" + assertion.assertionId() + ".png",
               label);
            screenshots.add(normalizeScreenshot(workspace, captureRunId, assertion.assertionId(),
               screenshot));
         }
         String title = session.title();
         writeCaptureEvidence(workspace, captureRunId, testCase, provider, target, dom, title,
            locators, texts, screenshots);
         return new PageEvidence(captureRunId, target, provider, title, dom, locators, texts,
            screenshots, true);
      }

      private static String normalizeText(String value) {
         if (value == null) {
            return null;
         }
         return value.replaceAll("\\s+", " ").trim();
      }

      /**
       * Normalizes and containment-checks the driver screenshot path before publication. A session
       * cannot point evidence at another run or outside the capture's own screenshot directory.
       */
      private static ArtifactRef normalizeScreenshot(Workspace workspace, String captureRunId,
                                                     String assertionId, ArtifactRef reference)
         throws WebBlocked {
         if (reference == null || reference.path() == null || reference.path().isBlank()) {
            throw new WebBlocked("web.screenshot.path: the driver returned no screenshot path");
         }
         String path = reference.path().replace('\\', '/').trim();
         if (path.startsWith("/") || path.matches("^[A-Za-z]:.*")
            || Arrays.asList(path.split("/")).contains("..")) {
            throw new SecurityException("the driver screenshot path is not confined: " + path);
         }
         String prefix = "runs/" + captureRunId + "/screenshots/";
         if (!path.startsWith(prefix) || path.length() <= prefix.length()
            || path.substring(prefix.length()).contains("/")) {
            throw new SecurityException(
               "the driver screenshot is outside the capture run: " + path);
         }
         Path resolved = workspace.resolve(path).normalize();
         Path directory = workspace.resolve(prefix).normalize();
         if (!resolved.startsWith(directory) || !Files.isRegularFile(resolved)) {
            throw new SecurityException(
               "the driver screenshot is outside the capture run: " + path);
         }
         byte[] bytes = read(workspace, path);
         if (!isPng(bytes)) {
            throw new WebBlocked("web.screenshot.notPng: the driver screenshot is not a PNG");
         }
         String digest = Sha256.a(bytes);
         if (!digest.equals(reference.sha256()) || reference.size() != bytes.length) {
            throw new SecurityException(
               "the driver screenshot artifact digest does not match its bytes: " + path);
         }
         return new ArtifactRef(path, digest, bytes.length);
      }

      private static void writeCaptureEvidence(Workspace workspace, String captureRunId,
                                               CanonicalCase testCase, String provider,
                                               String target, String dom, String title,
                                               Map<String, String> locators,
                                               Map<String, String> texts,
                                               List<ArtifactRef> screenshots) {
         workspace.replaceAtomic("runs/" + captureRunId + "/dom.html",
            dom.getBytes(StandardCharsets.UTF_8));
         Map<String, Object> meta = new LinkedHashMap<>();
         meta.put("schema", "karate-test-flow-web-capture/v1");
         meta.put("runId", captureRunId);
         meta.put("flowId", workspace.flowId());
         meta.put("caseId", testCase.caseId());
         meta.put("approvedCaseDigest", AutomationManifest.caseDigest(testCase));
         meta.put("kind", "capture");
         meta.put("status", "completed");
         meta.put("startedMs", 1L);
         meta.put("finishedMs", 2L);
         meta.put("provider", provider);
         meta.put("target", target);
         meta.put("startUrl", target);
         meta.put("navigation", Map.of("to", target, "reached", true, "title", title));
         meta.put("locators", locators);
         meta.put("texts", texts);
         List<Map<String, Object>> screenshotMaps = new ArrayList<>();
         for (ArtifactRef screenshot : screenshots) {
            screenshotMaps.add(Map.of("path", screenshot.path(), "sha256",
               screenshot.sha256(), "size", screenshot.size()));
         }
         meta.put("screenshots", screenshotMaps);
         workspace.replaceAtomic("runs/" + captureRunId + "/meta.json",
            (Json.of(meta).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8));
         WebCaptureRecorder.record(workspace, captureRunId, testCase, provider, target, dom,
            title, locators, texts, true, screenshots);
      }
   }

   /** One approved assertion evaluated against the captured driver DOM. */
   record Observation(String assertionId, String expected, String actual, boolean pass) {
   }

   // ---- helpers ----

   static AuthoringResult blocked(CanonicalCase testCase, String limitation) {
      return new AuthoringResult(AutomationManifest.notImplemented(testCase, limitation),
         List.of(), false, AuthoringResult.CANDIDATE_BLOCKED);
   }

   static String scenarioId(CanonicalCase testCase) {
      return testCase.caseId() + "-main";
   }

   static String captureRunId(CanonicalCase testCase) {
      return "web-capture-" + testCase.caseId();
   }

   /**
    * The channel-owned session is authoritative. {@link ChannelContext} protocol assets are never a
    * driver-trust channel; a caller cannot inject DOM/text/reset evidence through them.
    */
   private WebDriverSession session(ChannelContext context) {
      return defaultSession;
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

   /** Extracts one element's visible text from the captured DOM; never from a caller text map. */
   static String domText(String dom, String locator) {
      String attributeName;
      String attributeValue;
      Matcher id = ID_LOCATOR.matcher(locator);
      if (id.matches()) {
         attributeName = "id";
         attributeValue = id.group(1);
      } else {
         Matcher attribute = ATTRIBUTE_LOCATOR.matcher(locator);
         if (!attribute.matches()) {
            return null;
         }
         attributeName = attribute.group(1);
         attributeValue = attribute.group(2);
      }
      Pattern element = Pattern.compile("(?is)<([a-zA-Z][a-zA-Z0-9:-]*)\\b[^>]*\\b"
         + Pattern.quote(attributeName) + "\\s*=\\s*([\"'])" + Pattern.quote(attributeValue)
         + "\\2[^>]*>(.*?)</\\1\\s*>");
      Matcher matcher = element.matcher(dom);
      if (!matcher.find()) {
         return null;
      }
      String text = matcher.group(3).replaceAll("(?s)<[^>]+>", " ");
      text = text.replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
         .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'");
      return text.replaceAll("\\s+", " ").trim();
   }

   private static boolean isPng(byte[] bytes) {
      return bytes != null && bytes.length >= 8
         && (bytes[0] & 0xFF) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4E
         && bytes[3] == 0x47 && bytes[4] == 0x0D && bytes[5] == 0x0A
         && bytes[6] == 0x1A && bytes[7] == 0x0A;
   }

   private static boolean protocolAllowed(String protocol,
                                          CaseApprovalRequest.ExecutionPolicy policy) {
      String value = lower(protocol);
      for (String allowed : policy.protocols()) {
         String candidate = lower(allowed);
         if (candidate.equals(value) || "web".equals(candidate)) {
            return true;
         }
      }
      return false;
   }

   /** Non-comment executable navigation targets, resolving simple string variables. */
   static List<String> navigationTargets(String source) {
      Map<String, String> variables = new LinkedHashMap<>();
      List<String> targets = new ArrayList<>();
      for (String raw : source.split("\\R")) {
         String line = stripLineComment(raw).trim();
         if (line.isEmpty()) {
            continue;
         }
         Matcher variable = Pattern.compile(
            "^(?:var|let|const)?\\s*([A-Za-z_$][A-Za-z0-9_$]*)\\s*=\\s*\"([^\"]+)\"\\s*;?$")
            .matcher(line);
         if (variable.matches()) {
            variables.put(variable.group(1), variable.group(2));
            continue;
         }
         Matcher go = Pattern.compile(
            "bot\\.go\\(\\s*(?:\"([^\"]+)\"|([A-Za-z_$][A-Za-z0-9_$]*))\\s*\\)")
            .matcher(line);
         if (go.find()) {
            String target = go.group(1) != null ? go.group(1) : variables.get(go.group(2));
            if (target == null) {
               targets.add("");
            } else {
               targets.add(target);
            }
         }
      }
      return List.copyOf(targets);
   }

   private static String stripLineComment(String raw) {
      char quote = 0;
      boolean escape = false;
      for (int index = 0; index < raw.length(); index++) {
         char value = raw.charAt(index);
         if (quote != 0) {
            if (escape) {
               escape = false;
            } else if (value == '\\') {
               escape = true;
            } else if (value == quote) {
               quote = 0;
            }
            continue;
         }
         if (value == '\'' || value == '"') {
            quote = value;
            continue;
         }
         if (value == '/' && index + 1 < raw.length() && raw.charAt(index + 1) == '/'
            && (index == 0 || Character.isWhitespace(raw.charAt(index - 1)))) {
            return raw.substring(0, index);
         }
      }
      return raw;
   }

   private static Map<String, Object> map(Object value) {
      return asMap(value);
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

   /**
    * Parses {@code <expected> at <locator>}. The expected literal is independent of the locator, so
    * a consistent product-red page still has a stable element identity.
    */
   private static ParsedValue parseAssertionValue(String raw) {
      String value = raw == null ? "" : raw.trim();
      for (int index = value.lastIndexOf(" at "); index >= 0;
           index = value.lastIndexOf(" at ", index - 1)) {
         String prefix = value.substring(0, index).trim();
         String suffix = value.substring(index + 4).trim();
         String expected = literal(prefix);
         String locator = literal(suffix);
         if (expected != null && locator != null && stableLocator(locator)) {
            return new ParsedValue(expected, locator);
         }
      }
      return null;
   }

   private record ParsedValue(String expected, String locator) {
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

   /** Internal fail-closed signal that maps to {@code automation.candidate=blocked}. */
   static final class WebBlocked extends RuntimeException {
      WebBlocked(String message) {
         super(message);
      }
   }
}
