package io.karatelabs.ext.testflow.execution;

import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.web.WebBrowserChannel;
import io.karatelabs.ext.testflow.automation.web.WebDriverSession;
import io.karatelabs.ext.testflow.automation.web.WebDriverSessionProvider;
import io.karatelabs.ext.testflow.core.ArtifactRef;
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
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/**
 * Trusted production runner for one formal unit.
 *
 * <p>REST features run through the existing {@link KarateRunGateway} with a channel-owned
 * {@link RunnerFormalObservationAdapter} that reads the actual recorded HTTP exchange. Web checks
 * run through {@link WebBrowserChannel#replayForFormal} with a provider-owned driver session and
 * the exact saved check. Both paths produce a real {@link RunRecord} and typed
 * {@link RunEvidence} with {@code origin=formal}; no request metadata is copied into proof. The
 * Web session is closed and its owned scratch removed in {@code finally}; REST runs own no
 * external service and never stop a pre-existing one.</p>
 */
final class ProductionFormalRunner {

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private final Path projectRoot;
   private final WebDriverSessionProvider webProvider;

   ProductionFormalRunner(Path projectRoot, WebDriverSessionProvider webProvider) {
      this.projectRoot = Objects.requireNonNull(projectRoot, "projectRoot")
         .toAbsolutePath().normalize();
      this.webProvider = Objects.requireNonNull(webProvider, "webProvider");
   }

   Result run(Workspace workspace, CanonicalCase approvedCase, AutomationManifest manifest,
              String environment, List<String> allowedHosts, List<String> allowedProtocols,
              String configVersion, String mockPolicy, Map<String, String> props) {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(approvedCase, "approvedCase");
      Objects.requireNonNull(manifest, "manifest");
      if (!approvedCase.caseId().equals(manifest.caseId())
         || !AutomationManifest.caseDigest(approvedCase).equals(manifest.approvedCaseDigest())) {
         throw new SecurityException(
            "the formal manifest does not bind the current approved case");
      }
      if (manifest.scriptRef().endsWith(".js")) {
         return runWeb(workspace, approvedCase, manifest, environment, allowedHosts,
            allowedProtocols, configVersion, mockPolicy);
      }
      return runRest(workspace, approvedCase, manifest, environment, allowedHosts,
         allowedProtocols, configVersion, mockPolicy, props);
   }

   private Result runRest(Workspace workspace, CanonicalCase approvedCase,
                          AutomationManifest manifest, String environment,
                          List<String> allowedHosts, List<String> allowedProtocols,
                          String configVersion, String mockPolicy, Map<String, String> props) {
      RunObservation.Adapter adapter = new RunnerFormalObservationAdapter(projectRoot,
         manifest.sourceDigest(), manifest.approvedCaseDigest(), environment, "rest",
         allowedHosts, allowedProtocols);
      KarateRunGateway gateway = new KarateRunGateway(projectRoot, adapter);
      SuiteRequest request = SuiteRequest.builder()
         .paths(workspace.resolve(manifest.scriptRef()).toString())
         .origin(SuiteRequest.ORIGIN_FORMAL)
         .mode(SuiteRequest.MODE_FORMAL)
         .formal(true)
         .caseId(manifest.caseId())
         .approvedCaseDigest(manifest.approvedCaseDigest())
         .sourceDigest(manifest.sourceDigest())
         .env(environment)
         .props(props)
         .configVersion(configVersion)
         .mockPolicy(mockPolicy)
         .protocol(approvedCase.metadataText("protocol"))
         .build();
      RunRecord record = gateway.suite(request);
      RunEvidence evidence = gateway.readEvidence(record.runId());
      return new Result(record, evidence);
   }

   private Result runWeb(Workspace workspace, CanonicalCase approvedCase,
                         AutomationManifest manifest, String environment,
                         List<String> allowedHosts, List<String> allowedProtocols,
                         String configVersion, String mockPolicy) {
      String target = approvedCase.metadataText("target").trim();
      requireAllowed(target, allowedHosts, allowedProtocols);
      String runId = "formal-web-" + safe(manifest.caseId()) + "-"
         + UUID.randomUUID().toString().substring(0, 8);
      WebDriverSession session = webProvider.open(projectRoot, runId);
      try {
         RunEvidence evidence = WebBrowserChannel.replayForFormal(workspace, runId, approvedCase,
            manifest, environment, session);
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
            environment, configVersion, mockPolicy, "", "web", manifest.sourceDigest(),
            evidence.settled(), evidence.terminalStatus(), false, passed ? 1 : 0,
            failed ? 1 : 0, evidence.settled() ? 1 : 0, artifacts, attributes);
         return new Result(record, evidence);
      } finally {
         webProvider.close(projectRoot, runId, session);
      }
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
         throw new IllegalStateException("cannot serialize formal Web evidence", e);
      }
   }

   private static void requireAllowed(String url, List<String> allowedHosts,
                                      List<String> allowedProtocols) {
      URI uri;
      try {
         uri = URI.create(url);
      } catch (RuntimeException e) {
         throw new SecurityException("the approved Web target is not a valid URL: " + url, e);
      }
      if (!allowedHosts.isEmpty()) {
         String host = uri.getHost() == null ? "" : uri.getHost();
         boolean allowed = false;
         for (String value : allowedHosts) {
            if (value != null && value.equalsIgnoreCase(host)) {
               allowed = true;
               break;
            }
         }
         if (!allowed) {
            throw new SecurityException(
               "the approved Web target host is outside the T execution policy: " + host);
         }
      }
      if (!allowedProtocols.isEmpty()) {
         String protocol = uri.getScheme() == null ? ""
            : uri.getScheme().toLowerCase(Locale.ROOT);
         boolean allowed = false;
         for (String value : allowedProtocols) {
            if (value != null && value.equalsIgnoreCase(protocol)) {
               allowed = true;
               break;
            }
         }
         if (!allowed) {
            throw new SecurityException(
               "the approved Web target protocol is outside the T execution policy: " + protocol);
         }
      }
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
}
