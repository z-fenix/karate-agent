package io.karatelabs.ext.testflow.execution;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.web.WebBrowserChannel;
import io.karatelabs.ext.testflow.automation.web.WebDriverSession;
import io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/**
 * Trusted production runner for one formal unit.
 *
 * <p>Before any gateway or driver is invoked it applies the digest-verified T execution policy:
 * the exact resolved REST request target is validated against {@code allowedHosts}/{@code
 * protocols}; destructive/write and cleanup authorizations are enforced; and any approved
 * constraint this boundary cannot enforce ({@code accountRoles}, {@code secretReferences}, an
 * unsupported mock policy, a missing/unauthorized browser) blocks the unit with a specific
 * fail-closed reason. Task 5 performs zero retries and zero repairs; {@code maxRetries} is a
 * ceiling it stays under, and {@code maxRepairs} remains Task 6's concern.</p>
 *
 * <p>REST features then run through {@link KarateRunGateway} with a channel-owned
 * {@link RunnerFormalObservationAdapter} that reads the actual recorded HTTP exchange. Web checks
 * run through {@link WebBrowserChannel#replayForFormal} with a provider-owned driver session and
 * the exact saved check. Both paths produce a real {@link RunRecord} and typed
 * {@link RunEvidence} with {@code origin=formal}; no request metadata is copied into proof. The
 * Web session is closed and its owned scratch removed in {@code finally}.</p>
 */
final class ProductionFormalRunner {

   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final Set<String> WRITE_METHODS =
      Set.of("POST", "PUT", "PATCH", "DELETE");
   private static final Set<String> METHODS = Set.of(
      "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");
   private static final Set<String> MOBILE_PROVIDERS = Set.of(
      "mobile", "appium", "native", "native-mobile", "ios", "android");
   private static final Set<String> DESKTOP_PROVIDERS = Set.of(
      "cdp", "w3c", "chrome", "chromium", "desktop");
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

   Result run(Workspace workspace, CanonicalCase approvedCase, AutomationManifest manifest,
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
      enforceUnenforcedConstraints(policy);
      if (manifest.scriptRef().endsWith(".js")) {
         return runWeb(workspace, approvedCase, manifest, policy, configVersion);
      }
      return runRest(workspace, approvedCase, manifest, policy, configVersion, props);
   }

   private Result runRest(Workspace workspace, CanonicalCase approvedCase,
                          AutomationManifest manifest,
                          CaseApprovalRequest.ExecutionPolicy policy, String configVersion,
                          Map<String, String> props) {
      ResolvedRequest request = resolveRestRequest(workspace, approvedCase, manifest, policy);
      enforceWriteCleanup(policy, approvedCase, request.method(), false);
      RunObservation.Adapter adapter = new RunnerFormalObservationAdapter(projectRoot,
         manifest.sourceDigest(), manifest.approvedCaseDigest(), policy.targetEnvironment(),
         "rest", policy.allowedHosts(), policy.protocols(), request.url());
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
      RunEvidence evidence = gateway.readEvidence(record.runId());
      persistWorkspaceEvidence(workspace, record, evidence);
      return new Result(record, evidence);
   }

   private Result runWeb(Workspace workspace, CanonicalCase approvedCase,
                         AutomationManifest manifest,
                         CaseApprovalRequest.ExecutionPolicy policy, String configVersion) {
      String target = approvedCase.metadataText("target").trim();
      validateAllowed(target, policy, true);
      enforceWriteCleanup(policy, approvedCase, "", true);
      enforceBrowserPolicy(policy);
      String runId = "formal-web-" + safe(manifest.caseId()) + "-"
         + UUID.randomUUID().toString().substring(0, 8);
      WebDriverSession session = webProvider.open(projectRoot, runId);
      try {
         enforceBrowserAuthorization(policy, session);
         RunEvidence evidence = WebBrowserChannel.replayForFormal(workspace, runId, approvedCase,
            manifest, policy.targetEnvironment(), session);
         String evidenceRelative = "runs/" + runId + "/testflow-run-evidence.json";
         byte[] evidenceBytes = evidenceBytes(evidence);
         workspace.replaceAtomic(evidenceRelative, evidenceBytes);
         ArtifactRef check = checkArtifact(workspace, manifest);
         ArtifactRef evidenceRef = new ArtifactRef(evidenceRelative,
            Sha256.a(evidenceBytes), evidenceBytes.length);
         List<ArtifactRef> artifacts = new ArrayList<>();
         artifacts.add(check);
         artifacts.add(evidenceRef);
         boolean passed = RunEvidence.STATUS_PASSED.equals(evidence.terminalStatus());
         boolean failed = RunEvidence.STATUS_FAILED.equals(evidence.terminalStatus());
         Map<String, Object> attributes = new LinkedHashMap<>();
         attributes.put("formal", true);
         attributes.put("channel", WebBrowserChannel.CHANNEL_ID);
         attributes.put("formalReplay", true);
         RunRecord record = new RunRecord(runId, RunRecord.TYPE_SUITE,
            SuiteRequest.ORIGIN_FORMAL, SuiteRequest.MODE_FORMAL, target, session.provider(),
            policy.targetEnvironment(), configVersion, policy.mockPolicy(),
            first(policy.browsers()), "web", manifest.sourceDigest(), evidence.settled(),
            evidence.terminalStatus(), false, passed ? 1 : 0, failed ? 1 : 0,
            evidence.settled() ? 1 : 0, artifacts, attributes);
         return new Result(record, evidence);
      } finally {
         webProvider.close(projectRoot, runId, session);
      }
   }

   /**
    * Mirrors the REST run evidence into the flow workspace so the formal link document's
    * {@code runs/<runId>/testflow-run-evidence.json} reference resolves from the workspace. The
    * original project-root gateway artifacts remain the raw runner references.
    */
   private static void persistWorkspaceEvidence(Workspace workspace, RunRecord record,
                                                RunEvidence evidence) {
      String relative = "runs/" + record.runId() + "/testflow-run-evidence.json";
      workspace.replaceAtomic(relative, evidenceBytes(evidence));
   }

   private static void enforceUnenforcedConstraints(
      CaseApprovalRequest.ExecutionPolicy policy) {
      if (policy.targetEnvironment().isBlank()) {
         throw new SecurityException("policy.environment.missing");
      }
      if (!policy.accountRoles().isEmpty()) {
         throw new SecurityException(
            "policy.unenforced:accountRoles: the formal runner has no account-role injection");
      }
      if (!policy.secretReferences().isEmpty()) {
         throw new SecurityException(
            "policy.unenforced:secretReferences: the formal runner has no secret-reference "
               + "injection");
      }
      String mock = policy.mockPolicy();
      if (!mock.isBlank() && !"none".equalsIgnoreCase(mock)
         && !"no-external-mocks".equalsIgnoreCase(mock)) {
         throw new SecurityException(
            "policy.unenforced:mockPolicy: unsupported mock policy '" + mock + "'");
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
      if (policy.browsers().isEmpty()) {
         throw new SecurityException("policy.browser.missing");
      }
      String provider = session.provider() == null ? "" : session.provider().toLowerCase(
         Locale.ROOT);
      if (MOBILE_PROVIDERS.contains(provider)) {
         throw new SecurityException("policy.browser.mobile:" + provider);
      }
      boolean allowed = false;
      for (String browser : policy.browsers()) {
         String value = browser == null ? "" : browser.toLowerCase(Locale.ROOT);
         if (value.equals(provider) || "desktop".equals(value)) {
            allowed = true;
            break;
         }
      }
      if (!allowed) {
         throw new SecurityException("policy.browser.unauthorized:" + provider);
      }
   }

   private static void enforceWriteCleanup(CaseApprovalRequest.ExecutionPolicy policy,
                                            CanonicalCase approvedCase, String method,
                                            boolean web) {
      boolean destructive = Boolean.TRUE.equals(approvedCase.metadata().get("destructive"));
      String normalized = method == null ? "" : method.toUpperCase(Locale.ROOT);
      boolean writes = destructive || WRITE_METHODS.contains(normalized);
      if (writes && !policy.allowedWriteCaseIds().contains(approvedCase.caseId())) {
         throw new SecurityException(
            "policy.write.unauthorized:" + approvedCase.caseId());
      }
      if (web) {
         if (!policy.allowedWriteCaseIds().isEmpty()
            && !policy.allowedWriteCaseIds().contains(approvedCase.caseId())) {
            throw new SecurityException(
               "policy.write.unauthorized:" + approvedCase.caseId());
         }
         if (!policy.allowedCleanupCaseIds().isEmpty()
            && !policy.allowedCleanupCaseIds().contains(approvedCase.caseId())) {
            throw new SecurityException(
               "policy.cleanup.unauthorized:" + approvedCase.caseId());
         }
      } else if ("DELETE".equals(normalized)
         && !policy.allowedCleanupCaseIds().contains(approvedCase.caseId())) {
         throw new SecurityException(
            "policy.cleanup.unauthorized:" + approvedCase.caseId());
      }
   }

   /**
    * Resolves the exact REST request target from the exact saved source before any network call.
    * A variable-built/unresolvable target, zero requests or more than one request is blocked; the
    * runner never guesses or selects one arbitrary exchange.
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
      ParsedRequests parsed = parseRequests(new String(bytes, StandardCharsets.UTF_8));
      if (parsed.unresolved()) {
         throw new SecurityException(
            "policy.target.unresolved: the REST request target cannot be resolved from the "
               + "exact source");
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

   private static ParsedRequests parseRequests(String source) {
      boolean unresolved = false;
      String base = "";
      String path = "";
      List<ResolvedRequest> requests = new ArrayList<>();
      for (String raw : source.split("\\R")) {
         String line = raw.trim();
         if (line.isEmpty() || line.startsWith("#")) {
            continue;
         }
         if (line.startsWith("*")) {
            line = line.substring(1).trim();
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

   private static ArtifactRef checkArtifact(Workspace workspace, AutomationManifest manifest) {
      try {
         Path check = workspace.resolve(manifest.scriptRef());
         byte[] bytes = Files.readAllBytes(check);
         return new ArtifactRef(manifest.scriptRef(), Sha256.a(bytes), bytes.length);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the saved Web check artifact", e);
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

   record Result(RunRecord record, RunEvidence evidence) {
      Result {
         record = Objects.requireNonNull(record, "record");
         evidence = Objects.requireNonNull(evidence, "evidence");
      }
   }

   private record ResolvedRequest(String url, String method) {
   }

   private record ParsedRequests(List<ResolvedRequest> requests, boolean unresolved) {
   }
}
