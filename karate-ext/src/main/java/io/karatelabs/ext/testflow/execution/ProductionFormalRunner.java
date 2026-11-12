package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.ChannelContext;
import io.karatelabs.ext.testflow.automation.api.ApiAssertionMapper;
import io.karatelabs.ext.testflow.automation.web.WebBrowserChannel;
import io.karatelabs.ext.testflow.automation.web.WebDriverSession;
import io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.gherkin.Feature;
import io.karatelabs.gherkin.FeatureSection;
import io.karatelabs.gherkin.Scenario;
import io.karatelabs.gherkin.Step;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/**
 * Trusted production runner for one formal unit.
 *
 * <p>Execution is deliberately two-phase so a settled terminal run is settled in the confirmation
 * ledger before any auxiliary persistence. {@link #start} performs only policy prevalidation and
 * the actual gateway/driver run, returning the {@link RunRecord}. The caller settles that record
 * immediately; {@link Pending#complete()} then reads evidence and mirrors it into the workspace.
 * A post-run I/O failure is recorded as an evidence/link issue, never as an unsettled interruption
 * that would release a settled product-red key.</p>
 *
 * <p>Before any gateway call or driver session it applies the digest-verified T policy: exact REST
 * request targets are resolved from the parsed Gherkin model and checked against
 * {@code allowedHosts}/{@code protocols}; destructive/write/cleanup requirements are enforced only
 * on cases that carry those semantics; browser provider aliases are normalized before opening a
 * driver; raw secrets and unauthorized {@code secret://} usage fail closed. {@code accountRoles}
 * and {@code secretReferences} are approved allowances, not requirements to use credentials. Task 5
 * performs zero retries and zero repairs.</p>
 */
final class ProductionFormalRunner {

   private static final String WEB_SCRIPT_SUFFIX = ".js";
   private static final String RUN_META_SCHEMA = "karate-test-flow-run-meta/v1";
   private static final Pattern BROWSER_VERSION =
      Pattern.compile("(?:Chrome|Chromium|Firefox|Version)/([0-9]+(?:\\.[0-9]+)*)");
   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "PATCH");
   private static final Set<String> METHODS = Set.of(
      "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
   private static final Set<String> MOBILE_PROVIDERS = Set.of(
      "mobile", "appium", "native", "native-mobile", "ios", "android");
   private static final Set<String> DESKTOP_PROVIDERS = Set.of(
      "cdp", "w3c", "chrome", "chromium", "desktop");
   private static final Pattern SECRET_REFERENCE =
      Pattern.compile("secret://[A-Za-z0-9][A-Za-z0-9._:/@-]{0,255}");
   private static final Pattern URL_STEP = Pattern.compile(
      "(?i)^(?:given|when|then|and|but)?\\s*url\\s+(.+)$");
   private static final Pattern PATH_STEP = Pattern.compile(
      "(?i)^(?:given|when|then|and|but)?\\s*path\\s+(.+)$");
   private static final Pattern METHOD_STEP = Pattern.compile(
      "(?i)^(?:given|when|then|and|but)?\\s*method\\s+([A-Za-z]+).*$");

   private final Path projectRoot;
   private final WebDriverSessionProvider webProvider;

   ProductionFormalRunner(Path projectRoot, WebDriverSessionProvider webProvider) {
      this.projectRoot = Objects.requireNonNull(projectRoot, "projectRoot")
         .toAbsolutePath().normalize();
      this.webProvider = Objects.requireNonNull(webProvider, "webProvider");
   }

   Pending start(Workspace workspace, CanonicalCase approvedCase, AutomationManifest manifest,
                 CaseApprovalRequest.ExecutionPolicy policy, String configVersion,
                 Map<String, String> props) {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(approvedCase, "approvedCase");
      Objects.requireNonNull(manifest, "manifest");
      Objects.requireNonNull(policy, "policy");
      if (!approvedCase.caseId().equals(manifest.caseId())
         || !AutomationManifest.caseDigest(approvedCase).equals(manifest.approvedCaseDigest())) {
         throw new SecurityException(
            "the formal manifest does not bind the current approved case");
      }
      enforceBasePolicy(policy);
      enforceSourceSecrets(workspace, manifest, policy);
      if (io.karatelabs.ext.testflow.automation.ProtocolSource.PROTOCOLS.contains(approvedCase.metadataText("protocol"))) {
         var started = ProtocolExecutionBridge.start(workspace, approvedCase, manifest, policy,
            "formal", configVersion, props);
         return new Pending(started.record(), null, List.of(), () -> {
            var executed = started.complete().get();
            return new Completed(executed.evidence(), List.of());
         });
      }
      if (manifest.scriptRef().endsWith(WEB_SCRIPT_SUFFIX)) {
         return startWeb(workspace, approvedCase, manifest, policy, configVersion);
      }
      return startRest(workspace, approvedCase, manifest, policy, configVersion, props);
   }

   private Pending startRest(Workspace workspace, CanonicalCase approvedCase,
                             AutomationManifest manifest,
                             CaseApprovalRequest.ExecutionPolicy policy,
                             String configVersion, Map<String, String> props) {
      ResolvedRequest request = resolveRestRequest(workspace, approvedCase, manifest, policy);
      enforceWriteCleanup(policy, approvedCase, request.method(), false);
      RunnerFormalObservationAdapter adapter = new RunnerFormalObservationAdapter(projectRoot,
         manifest.sourceDigest(), manifest.approvedCaseDigest(), policy.targetEnvironment(),
         "rest", policy.allowedHosts(), policy.protocols(), request.url());
      adapter.bindApproval(workspace);
      KarateRunGateway gateway = new KarateRunGateway(projectRoot, adapter);
      SuiteRequest suiteRequest = SuiteRequest.builder()
         .paths(workspace.resolve(manifest.scriptRef()).toString())
         .origin(SuiteRequest.ORIGIN_FORMAL)
         .mode(SuiteRequest.MODE_FORMAL)
         .formal(true)
         .caseId(manifest.caseId())
         .approvedCaseDigest(manifest.approvedCaseDigest())
         .sourceDigest(manifest.sourceDigest())
         .env(policy.targetEnvironment())
         .props(props)
         .configVersion(configVersion)
         .mockPolicy(policy.mockPolicy())
         .browser(first(policy.browsers()))
         .protocol(approvedCase.metadataText("protocol"))
         .target(request.url())
         .provider("rest")
         .environment(policy.targetEnvironment())
         .build();
      RunRecord record = gateway.suite(suiteRequest);
      return new Pending(record, null, List.of(),
         () -> completeRest(gateway, workspace, record));
   }

   private static Completed completeRest(KarateRunGateway gateway, Workspace workspace,
                                         RunRecord record) {
      List<String> issues = new ArrayList<>();
      if (record.attributes().containsKey(KarateRunGateway.EVIDENCE_PERSISTENCE_FAILURE)) {
         // Settlement uses the real returned totals, but partial native artifacts cannot be
         // reconstructed into complete business evidence after finalization failed.
         return new Completed(RunEvidence.empty(), List.of("evidence.persistence:"
            + record.attributes().get(KarateRunGateway.EVIDENCE_PERSISTENCE_FAILURE)));
      }
      RunEvidence evidence;
      try {
         evidence = gateway.readEvidence(record.runId());
      } catch (RuntimeException e) {
         evidence = RunEvidence.empty();
         issues.add("evidence.unreadable:" + message(e));
      }
      if (!evidence.runId().isBlank()) {
         try {
            for (ArtifactRef artifact : record.artifacts()) {
               Path original = workspace.projectRoot().resolve(artifact.path()).normalize();
               Path owned = workspace.projectRoot().resolve("runs").resolve(record.runId()).toRealPath();
               if (!original.toRealPath().startsWith(owned)) throw new SecurityException("native artifact escapes owned run");
               byte[] bytes = Files.readAllBytes(original);
               if (bytes.length != artifact.size() || !Sha256.a(bytes).equals(artifact.sha256()))
                  throw new SecurityException("native artifact changed before mirror");
               workspace.replaceAtomic(artifact.path(), bytes);
            }
         } catch (IOException | RuntimeException e) {
            issues.add("evidence.mirror:" + message(e));
         }
      }
      return new Completed(evidence, issues);
   }

   private Pending startWeb(Workspace workspace, CanonicalCase approvedCase,
                            AutomationManifest manifest,
                            CaseApprovalRequest.ExecutionPolicy policy,
                            String configVersion) {
      String target = approvedCase.metadataText("target").trim();
      validateAllowed(target, policy, true);
      enforceWriteCleanup(policy, approvedCase, "", true);
      enforceBrowserPolicy(policy);
      String runId = "formal-web-" + safe(manifest.caseId()) + "-"
         + UUID.randomUUID().toString().substring(0, 8);
      WebDriverSession session = webProvider.open(projectRoot, runId);
      RunEvidence evidence;
      WebBrowserChannel.FormalReplay replay;
      try {
         enforceBrowserAuthorization(policy, session);
         replay = WebBrowserChannel.observeFormal(workspace, runId, approvedCase, manifest,
            policy.targetEnvironment(), session);
         evidence = replay.evidence();
      } catch (RuntimeException e) {
         closeQuietly(runId, session);
         throw e;
      }

      // The replay has already reached a settled terminal state. Record construction therefore
      // reuses the replay-carried check artifact and never re-reads the saved source; any residual
      // record problem becomes an issue on the returned Pending instead of releasing the key.
      List<String> issues = new ArrayList<>();
      // Capture the actual terminal page before closing this run's owned session. These bytes
      // remain Web-channel evidence; they are never relabelled as native REST Runner reports.
      List<ArtifactRef> observedArtifacts = new ArrayList<>(evidence.artifacts());
      try {
         observedArtifacts.addAll(replay.persistWaitFailure(workspace));
      } catch (RuntimeException persistenceFailure) {
         issues.add("evidence.web-wait:" + message(persistenceFailure));
      }
      try {
         String dom = session.dom();
         if (dom == null || dom.isBlank()) throw new IllegalStateException("formal Web DOM is unavailable");
         observedArtifacts.add(workspace.replaceAtomic("runs/" + runId + "/dom.html", dom.getBytes(StandardCharsets.UTF_8)));
         observedArtifacts.add(session.screenshot(workspace, "runs/" + runId + "/screenshots/final.png", "formal terminal page"));
      } catch (RuntimeException captureFailure) {
         issues.add("evidence.web-capture:" + message(captureFailure));
      }
      evidence = new RunEvidence(evidence.schema(), evidence.runId(), evidence.origin(), evidence.mode(),
         evidence.terminalStatus(), evidence.settled(), evidence.dryRun(), evidence.modelInvoked(), evidence.cleanReset(),
         evidence.simulated(), evidence.sourceDigest(), evidence.approvedCaseDigest(), evidence.target(), evidence.selectedUnits(),
         evidence.executedUnits(), evidence.assertions(), observedArtifacts, evidence.attributes());
      byte[] checkBytes = null;
      try {
         checkBytes = Files.readAllBytes(workspace.resolve(manifest.scriptRef()));
      } catch (IOException | RuntimeException e) {
         issues.add("evidence.check.missing:" + manifest.scriptRef());
      }
      ArtifactRef check = checkBytes == null ? null
         : new ArtifactRef("runs/" + runId + "/check.js", Sha256.a(checkBytes),
            checkBytes.length);
      WebMeta meta = webMeta(runId, approvedCase, policy, configVersion, session, evidence,
         check, checkBytes, issues);
      RunEvidence configured = withWebConfiguration(evidence, meta);
      RunRecord record;
      try {
         record = webRecord(runId, approvedCase, manifest, policy, configVersion, session,
            configured, meta, issues);
      } catch (RuntimeException e) {
         issues.add("web.record:" + message(e));
         record = webRunRecord(runId, approvedCase, manifest, policy, configVersion, session,
            configured, meta, List.of());
      }
      try {
         webProvider.close(projectRoot, runId, session);
      } catch (RuntimeException e) {
         issues.add("web.close:" + message(e));
      }
      String scriptRef = manifest.scriptRef();
      RunRecord settledRecord = record;
      RunEvidence finalEvidence = configured;
      return new Pending(settledRecord, finalEvidence, List.copyOf(issues),
         () -> completeWeb(workspace, settledRecord, finalEvidence, scriptRef, meta));
   }

   private static Completed completeWeb(Workspace workspace, RunRecord record,
                                        RunEvidence evidence, String scriptRef, WebMeta meta) {
      List<String> issues = new ArrayList<>();
      try {
         workspace.replaceAtomic("runs/" + record.runId() + "/meta.json", meta.bytes());
      } catch (RuntimeException e) {
         issues.add("evidence.meta:" + message(e));
      }
      if (meta.check() != null && meta.checkBytes() != null) {
         try {
            workspace.replaceAtomic(meta.check().path(), meta.checkBytes());
         } catch (RuntimeException e) {
            issues.add("evidence.check.persist:" + message(e));
         }
      }
      try {
         persistWorkspaceEvidence(workspace, record, evidence);
      } catch (RuntimeException e) {
         issues.add("evidence.mirror:" + message(e));
      }
      String checkIssue = checkEvidenceIssue(workspace, evidence, scriptRef);
      if (!checkIssue.isEmpty()) {
         issues.add(checkIssue);
      }
      return new Completed(evidence, issues);
   }

   /**
    * Non-throwing record construction: the check artifact comes from the exact bytes the replay
    * already read. A replay artifact/serialization problem is an issue, never a post-replay throw.
    */
   private static RunRecord webRecord(String runId, CanonicalCase approvedCase,
                                      AutomationManifest manifest,
                                      CaseApprovalRequest.ExecutionPolicy policy,
                                      String configVersion, WebDriverSession session,
                                      RunEvidence evidence, WebMeta meta, List<String> issues) {
      List<ArtifactRef> artifacts = new ArrayList<>();
      if (meta.check() == null) {
         // The saved source disappeared after replay. The replay-carried artifact is still the
         // exact evidence this run observed; the run already carries a check-missing issue.
         ArtifactRef replayCheck = replayCheckArtifact(manifest, evidence);
         if (replayCheck == null) {
            issues.add("evidence.check.missing:" + manifest.scriptRef());
         } else {
            artifacts.add(replayCheck);
         }
      } else {
         artifacts.add(meta.check());
      }
      artifacts.add(meta.artifact());
      for (ArtifactRef artifact : evidence.artifacts()) {
         if (artifact.path().startsWith("runs/" + runId + "/") && !artifacts.contains(artifact)) artifacts.add(artifact);
      }
      ArtifactRef evidenceRef = evidenceArtifact("runs/" + runId
         + "/testflow-run-evidence.json", evidence, issues);
      if (evidenceRef != null) {
         artifacts.add(evidenceRef);
      }
      return webRunRecord(runId, approvedCase, manifest, policy, configVersion, session, evidence,
         meta, artifacts);
   }

   private static ArtifactRef replayCheckArtifact(AutomationManifest manifest,
                                                  RunEvidence evidence) {
      for (ArtifactRef artifact : evidence.artifacts()) {
         if (artifact.path().equals(manifest.scriptRef())) {
            return artifact;
         }
      }
      return null;
   }

   private static ArtifactRef evidenceArtifact(String relative, RunEvidence evidence,
                                               List<String> issues) {
      try {
         byte[] bytes = evidenceBytes(evidence);
         return new ArtifactRef(relative, Sha256.a(bytes), bytes.length);
      } catch (RuntimeException e) {
         issues.add("evidence.serialize:" + message(e));
         return null;
      }
   }

   private static RunRecord webRunRecord(String runId, CanonicalCase approvedCase,
                                         AutomationManifest manifest,
                                         CaseApprovalRequest.ExecutionPolicy policy,
                                         String configVersion, WebDriverSession session,
                                         RunEvidence evidence, WebMeta meta,
                                         List<ArtifactRef> artifacts) {
      boolean passed = RunEvidence.STATUS_PASSED.equals(evidence.terminalStatus());
      boolean failed = RunEvidence.STATUS_FAILED.equals(evidence.terminalStatus());
      Map<String, Object> attributes = new LinkedHashMap<>();
      attributes.put("formal", true);
      attributes.put("channel", WebBrowserChannel.CHANNEL_ID);
      attributes.put("formalReplay", true);
      return new RunRecord(runId, RunRecord.TYPE_SUITE, SuiteRequest.ORIGIN_FORMAL,
         SuiteRequest.MODE_FORMAL, approvedCase.metadataText("target"), session.provider(),
         policy.targetEnvironment(), configVersion, policy.mockPolicy(), meta.browser(),
         meta.protocol(), manifest.sourceDigest(), evidence.settled(), evidence.terminalStatus(),
         false, passed ? 1 : 0, failed ? 1 : 0, evidence.settled() ? 1 : 0, artifacts,
         attributes);
   }

   /** Authenticated configuration for a Web formal replay, persisted beside the run evidence. */
   private record WebMeta(ArtifactRef artifact, byte[] bytes, ArtifactRef check,
                          byte[] checkBytes, String browser, String browserVersion,
                          String protocol, String configVersion) {
   }

   private static WebMeta webMeta(String runId, CanonicalCase approvedCase,
                                  CaseApprovalRequest.ExecutionPolicy policy,
                                  String configVersion, WebDriverSession session,
                                  RunEvidence evidence, ArtifactRef check, byte[] checkBytes,
                                  List<String> issues) {
      Map<String, Object> capabilities = new LinkedHashMap<>();
      try {
         capabilities.putAll(session.capabilities());
      } catch (RuntimeException e) {
         issues.add("web.capabilities:" + message(e));
      }
      String browser = text(capabilities.get("browser"));
      String browserVersion = text(capabilities.get("browserVersion"));
      String userAgent = text(capabilities.get("userAgent"));
      if (browser.isBlank()) {
         String lower = userAgent.toLowerCase(Locale.ROOT);
         if (lower.contains("chrome") || lower.contains("chromium")) {
            browser = "chrome";
         } else if (lower.contains("firefox")) {
            browser = "firefox";
         } else if (lower.contains("safari")) {
            browser = "safari";
         } else {
            browser = session.provider();
         }
      }
      if (browserVersion.isBlank()) {
         Matcher matcher = BROWSER_VERSION.matcher(userAgent);
         if (matcher.find()) {
            browserVersion = matcher.group(1);
         }
      }
      String protocol = approvedCase.metadataText("protocol").trim();
      if (protocol.isBlank()) {
         protocol = scheme(evidence.target().url());
      }
      if (protocol.isBlank()) {
         protocol = "web";
      }
      Map<String, Object> configuration = new LinkedHashMap<>();
      configuration.put("environment", policy.targetEnvironment());
      configuration.put("target", evidence.target().url());
      configuration.put("provider", evidence.target().provider());
      configuration.put("protocol", protocol);
      configuration.put("browser", browser);
      configuration.put("browserVersion", browserVersion);
      configuration.put("configVersion", configVersion);
      configuration.put("capabilities", capabilities);
      Map<String, Object> document = new LinkedHashMap<>();
      document.put("schema", RUN_META_SCHEMA);
      document.put("runId", runId);
      document.put("configuration", configuration);
      byte[] bytes = Json.of(document).toStringPretty().concat("\n")
         .getBytes(StandardCharsets.UTF_8);
      ArtifactRef artifact = new ArtifactRef("runs/" + runId + "/meta.json", Sha256.a(bytes),
         bytes.length);
      return new WebMeta(artifact, bytes, check, checkBytes, browser, browserVersion, protocol,
         configVersion);
   }

   private static RunEvidence withWebConfiguration(RunEvidence evidence, WebMeta meta) {
      Map<String, Object> attributes = new LinkedHashMap<>(evidence.attributes());
      attributes.put("channel", WebBrowserChannel.CHANNEL_ID);
      attributes.put("browser", meta.browser());
      attributes.put("browserVersion", meta.browserVersion());
      attributes.put("protocol", meta.protocol());
      attributes.put("configVersion", meta.configVersion());
      attributes.put("environment", evidence.target().environment());
      attributes.put("provider", evidence.target().provider());
      attributes.put("target", evidence.target().url());
      List<ArtifactRef> artifacts = new ArrayList<>(evidence.artifacts());
      artifacts.add(meta.artifact());
      if (meta.check() != null) {
         artifacts.add(meta.check());
      }
      return new RunEvidence(evidence.schema(), evidence.runId(), evidence.origin(),
         evidence.mode(), evidence.terminalStatus(), evidence.settled(), evidence.dryRun(),
         evidence.modelInvoked(), evidence.cleanReset(), evidence.simulated(),
         evidence.sourceDigest(), evidence.approvedCaseDigest(), evidence.target(),
         evidence.selectedUnits(), evidence.executedUnits(), evidence.assertions(),
         List.copyOf(artifacts), attributes);
   }

   private static String scheme(String url) {
      try {
         String value = URI.create(url).getScheme();
         return value == null ? "" : value.toLowerCase(Locale.ROOT);
      } catch (RuntimeException e) {
         return "";
      }
   }

   private static String text(Object value) {
      return value instanceof String text ? text : "";
   }

   /**
    * Post-settlement disclosure: the saved check is auxiliary evidence after replay. Missing,
    * changed or unreadable bytes are reported on the completed run and never affect settlement.
    */
   private static String checkEvidenceIssue(Workspace workspace, RunEvidence evidence,
                                            String scriptRef) {
      ArtifactRef expected = null;
      for (ArtifactRef artifact : evidence.artifacts()) {
         if (artifact.path().equals(scriptRef)) {
            expected = artifact;
            break;
         }
      }
      if (expected == null) {
         return "";
      }
      try {
         Path check = workspace.resolve(scriptRef);
         if (!Files.isRegularFile(check)) {
            return "evidence.check.missing:" + scriptRef;
         }
         byte[] bytes = Files.readAllBytes(check);
         if (!Sha256.a(bytes).equals(expected.sha256())) {
            return "evidence.check.changed:" + scriptRef;
         }
      } catch (IOException | RuntimeException e) {
         return "evidence.check.unreadable:" + scriptRef;
      }
      return "";
   }

   private static void persistWorkspaceEvidence(Workspace workspace, RunRecord record,
                                                RunEvidence evidence) {
      String relative = "runs/" + record.runId() + "/testflow-run-evidence.json";
      workspace.replaceAtomic(relative, evidenceBytes(evidence));
   }

   private static void enforceBasePolicy(CaseApprovalRequest.ExecutionPolicy policy) {
      if (policy.targetEnvironment().isBlank()) {
         throw new SecurityException("policy.environment.missing");
      }
      String mock = policy.mockPolicy();
      if (!mock.isBlank() && !"none".equalsIgnoreCase(mock)
         && !"no-external-mocks".equalsIgnoreCase(mock)) {
         throw new SecurityException(
            "policy.unenforced:mockPolicy: unsupported mock policy '" + mock + "'");
      }
      // accountRoles and secretReferences are approved allowances, not usage requirements.
   }

   private static void enforceSourceSecrets(Workspace workspace, AutomationManifest manifest,
                                            CaseApprovalRequest.ExecutionPolicy policy) {
      String source;
      try {
         source = Files.readString(workspace.resolve(manifest.scriptRef()),
            StandardCharsets.UTF_8);
      } catch (IOException | RuntimeException e) {
         throw new SecurityException("source.unreadable: " + message(e), e);
      }
      if (ChannelContext.containsRawSecret(source)) {
         throw new SecurityException(
            "policy.secret.raw: the formal source contains raw credential material");
      }
      Set<String> allowed = new java.util.LinkedHashSet<>(policy.secretReferences());
      Matcher matcher = SECRET_REFERENCE.matcher(source);
      while (matcher.find()) {
         String reference = matcher.group();
         if (!allowed.contains(reference)
            && !allowed.contains(reference.substring("secret://".length()))) {
            throw new SecurityException("policy.secret.unauthorized:" + reference);
         }
      }
   }

   private static void enforceBrowserPolicy(CaseApprovalRequest.ExecutionPolicy policy) {
      if (policy.browsers().isEmpty()) {
         throw new SecurityException("policy.browser.missing");
      }
      boolean desktop = false;
      for (String browser : policy.browsers()) {
         String value = browser == null ? "" : browser.toLowerCase(Locale.ROOT);
         if (MOBILE_PROVIDERS.contains(value)) {
            throw new SecurityException("policy.browser.mobile:" + value);
         }
         if (DESKTOP_PROVIDERS.contains(value)) {
            desktop = true;
         }
      }
      if (!desktop) {
         throw new SecurityException(
            "policy.browser.unauthorized: no desktop CDP/W3C provider authorized");
      }
   }

   private static void enforceBrowserAuthorization(
      CaseApprovalRequest.ExecutionPolicy policy, WebDriverSession session) {
      String provider = session.provider() == null ? "" : session.provider();
      if (MOBILE_PROVIDERS.contains(provider.toLowerCase(Locale.ROOT))) {
         throw new SecurityException("policy.browser.mobile:" + provider);
      }
      for (String browser : policy.browsers()) {
         if (browserAllows(browser, provider)) {
            return;
         }
      }
      throw new SecurityException("policy.browser.unauthorized:" + provider);
   }

   /** Chrome/chromium/desktop are aliases that authorize the actual cdp/w3c provider. */
   static boolean browserAllows(String allowed, String provider) {
      String value = allowed == null ? "" : allowed.toLowerCase(Locale.ROOT);
      String actual = provider == null ? "" : provider.toLowerCase(Locale.ROOT);
      if (value.equals(actual) || "desktop".equals(value)) {
         return true;
      }
      return ("chrome".equals(value) || "chromium".equals(value))
         && ("cdp".equals(actual) || "w3c".equals(actual));
   }

   private static void enforceWriteCleanup(CaseApprovalRequest.ExecutionPolicy policy,
                                            CanonicalCase approvedCase, String method,
                                            boolean web) {
      boolean destructive = Boolean.TRUE.equals(approvedCase.metadata().get("destructive"));
      String normalized = method == null ? "" : method.toUpperCase(Locale.ROOT);
      if (web) {
         if (destructive && !policy.allowedWriteCaseIds().contains(approvedCase.caseId())) {
            throw new SecurityException("policy.write.unauthorized:" + approvedCase.caseId());
         }
         return;
      }
      if (destructive || WRITE_METHODS.contains(normalized)) {
         if (!policy.allowedWriteCaseIds().contains(approvedCase.caseId())) {
            throw new SecurityException("policy.write.unauthorized:" + approvedCase.caseId());
         }
      } else if ("DELETE".equals(normalized)
         && !policy.allowedCleanupCaseIds().contains(approvedCase.caseId())) {
         throw new SecurityException("policy.cleanup.unauthorized:" + approvedCase.caseId());
      }
   }

   /**
    * Resolves the exact REST request target from the parsed Gherkin steps before any network call.
    * Description/comment text is never request structure. A variable-built/unresolvable target,
    * zero requests or more than one request is blocked; the runner never guesses.
    */
   private static ResolvedRequest resolveRestRequest(Workspace workspace,
                                                      CanonicalCase approvedCase,
                                                      AutomationManifest manifest,
                                                      CaseApprovalRequest.ExecutionPolicy policy) {
      byte[] bytes;
      try {
         bytes = Files.readAllBytes(workspace.resolve(manifest.scriptRef()));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the exact REST source", e);
      }
      if (manifest.sourceDigest().isBlank() || !Sha256.a(bytes).equals(manifest.sourceDigest())) {
         throw new SecurityException("the exact REST source changed before execution");
      }
      ParsedRequests parsed = parseRequests(bytes);
      if (parsed.unresolved()) {
         throw new SecurityException(
            "policy.target.unresolved: the REST request target cannot be resolved from the "
               + "parsed exact source");
      }
      if (parsed.requests().isEmpty()) {
         throw new SecurityException(
            "policy.target.missing: the REST source has no executable request");
      }
      if (parsed.requests().size() > 1) {
         throw new SecurityException(
            "observation.multiple-exchanges: formal REST observation supports exactly one "
               + "request target");
      }
      ResolvedRequest request = parsed.requests().get(0);
      validateAllowed(request.url(), policy, false);
      return request;
   }

   static ParsedRequests parseRequests(byte[] bytes) {
      FeatureSource featureSource;
      Feature feature;
      try {
         featureSource = FeatureSource.of(bytes);
         feature = featureSource.feature();
      } catch (RuntimeException e) {
         return new ParsedRequests(List.of(), true);
      }
      if (feature == null || !featureSource.editable()) {
         return new ParsedRequests(List.of(), true);
      }
      boolean unresolved = false;
      String base = "";
      String path = "";
      List<ResolvedRequest> requests = new ArrayList<>();
      for (FeatureSection section : feature.getSections()) {
         if (section.isOutline()) {
            unresolved = true;
            continue;
         }
         Scenario scenario = section.getScenario();
         if (scenario == null) {
            continue;
         }
         for (Step step : scenario.getStepsIncludingBackground()) {
            String line = (step.getKeyword() + " " + step.getText()).trim();
            line = line.replaceFirst("(?i)^(given|when|then|and|but)\\s+", "");
            line = line.replaceFirst("^\\*\\s*", "");
            line = ApiAssertionMapper.stripTrailingComment(line);
            if (line.isEmpty()) {
               continue;
            }
            Matcher url = URL_STEP.matcher(line);
            if (url.matches()) {
               String value = unquote(url.group(1).trim());
               if (absolute(value)) {
                  base = value;
                  path = "";
               } else {
                  unresolved = true;
               }
               continue;
            }
            Matcher pathStep = PATH_STEP.matcher(line);
            if (pathStep.matches()) {
               String value = unquote(pathStep.group(1).trim());
               if (!value.startsWith("/") || variableBuilt(value)) {
                  unresolved = true;
               } else {
                  path = value;
               }
               continue;
            }
            Matcher method = METHOD_STEP.matcher(line);
            if (method.matches()) {
               String verb = method.group(1).toUpperCase(Locale.ROOT);
               if (!METHODS.contains(verb) || !absolute(base) || unresolved) {
                  unresolved = true;
               } else {
                  requests.add(new ResolvedRequest(combine(base, path), verb));
               }
            }
         }
      }
      return new ParsedRequests(List.copyOf(requests), unresolved);
   }

   private static void validateAllowed(String url,
                                       CaseApprovalRequest.ExecutionPolicy policy,
                                       boolean web) {
      URI uri;
      try {
         uri = URI.create(url);
      } catch (RuntimeException e) {
         throw new SecurityException("policy.target.unresolved: malformed target URL", e);
      }
      String host = uri.getHost() == null ? "" : uri.getHost();
      boolean hostAllowed = false;
      for (String allowed : policy.allowedHosts()) {
         if (allowed != null && !allowed.isBlank() && allowed.equalsIgnoreCase(host)) {
            hostAllowed = true;
            break;
         }
      }
      if (!hostAllowed) {
         throw new SecurityException("policy.host.unauthorized:" + host);
      }
      String protocol = uri.getScheme() == null ? ""
         : uri.getScheme().toLowerCase(Locale.ROOT);
      boolean protocolAllowed = false;
      for (String allowed : policy.protocols()) {
         String value = allowed == null ? "" : allowed.toLowerCase(Locale.ROOT);
         if (value.equals(protocol)
            || ("web".equals(value) && web
               && ("http".equals(protocol) || "https".equals(protocol)))
            || ("rest".equals(value)
               && ("http".equals(protocol) || "https".equals(protocol)))) {
            protocolAllowed = true;
            break;
         }
      }
      if (!protocolAllowed) {
         throw new SecurityException("policy.protocol.unauthorized:" + protocol);
      }
   }

   private static String combine(String base, String path) {
      if (path.isEmpty()) {
         return base;
      }
      if (base.endsWith("/") && path.startsWith("/")) {
         return base.substring(0, base.length() - 1) + path;
      }
      if (!base.endsWith("/") && !path.startsWith("/")) {
         return base + "/" + path;
      }
      return base + path;
   }

   private static boolean absolute(String value) {
      String lower = value.toLowerCase(Locale.ROOT);
      return lower.startsWith("http://") || lower.startsWith("https://");
   }

   private static boolean variableBuilt(String value) {
      return value.contains("${") || value.contains("#(") || value.contains("$(");
   }

   private static String unquote(String value) {
      String text = value.trim();
      if ((text.startsWith("'") && text.endsWith("'") && text.length() >= 2)
         || (text.startsWith("\"") && text.endsWith("\"") && text.length() >= 2)) {
         return text.substring(1, text.length() - 1);
      }
      return text;
   }

   private void closeQuietly(String runId, WebDriverSession session) {
      try {
         webProvider.close(projectRoot, runId, session);
      } catch (RuntimeException ignored) {
         // The original execution failure owns the result.
      }
   }

   private static byte[] evidenceBytes(RunEvidence evidence) {
      try {
         return (MAPPER.writeValueAsString(evidence) + "\n")
            .getBytes(StandardCharsets.UTF_8);
      } catch (RuntimeException e) {
         throw new IllegalStateException("cannot serialize formal evidence", e);
      }
   }

   private static String first(List<String> values) {
      return values.isEmpty() ? "" : values.get(0);
   }

   private static String safe(String value) {
      return value.replaceAll("[^A-Za-z0-9._-]", "-");
   }

   private static String message(Throwable throwable) {
      String message = throwable == null ? null : throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable == null ? "unknown error" : throwable.getClass().getSimpleName() : message;
   }

   /** The result of the execution phase, before any auxiliary evidence persistence. */
   record Pending(RunRecord record, RunEvidence evidence, List<String> issues,
                  Supplier<Completed> completion) {
      Pending {
         record = Objects.requireNonNull(record, "record");
         issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
         completion = Objects.requireNonNull(completion, "completion");
      }

      Completed complete() {
         return completion.get();
      }
   }

   /** The optional evidence read/mirror outcome; failures are issues, never a release signal. */
   record Completed(RunEvidence evidence, List<String> issues) {
      Completed {
         evidence = Objects.requireNonNull(evidence, "evidence");
         issues = List.copyOf(Objects.requireNonNull(issues, "issues"));
      }
   }

   record ResolvedRequest(String url, String method) {
   }

   record ParsedRequests(List<ResolvedRequest> requests, boolean unresolved) {
   }
}
