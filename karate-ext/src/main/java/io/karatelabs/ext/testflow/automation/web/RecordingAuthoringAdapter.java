package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AuthoringContext;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Validates and binds a recording run to the approved case and execution policy.
 *
 * <p>A run id or a caller-authored sidecar is never authorization. Binding requires a persisted
 * harness {@code meta.json} with a completed record/live status, exact flow/case/approved-digest
 * and target, plus a transcript whose exact bytes, replayable-action count and stable locators
 * match. The flow-scoped binding is written by {@link #bind(String)} under
 * {@code automation/recording-bindings/}; {@link #canAuthor(String)} accepts only that binding.
 * Fabricated, stale, unbound, nav-only or unstable recordings answer {@code false}.</p>
 */
public final class RecordingAuthoringAdapter {

   public static final String BINDING_SCHEMA = "karate-test-flow-recording-binding/v1";
   public static final String RECORDING_META_SCHEMA =
      "karate-test-flow-web-recording/v1";
   public static final String BINDING_DIRECTORY = "automation/recording-bindings";

   private static final Pattern RUN_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Pattern ABSOLUTE_WEB_URL =
      Pattern.compile("(?i)^(https?)://([^/\\s?#]+)");
   private static final Set<String> REPLAYABLE = Set.of(
      "nav", "click", "type", "select", "check", "uncheck", "submit", "key", "hover");
   private static final Set<String> DESKTOP_PROVIDERS = Set.of("cdp", "w3c");
   private static final Set<String> MOBILE_PROVIDERS = Set.of(
      "appium", "mobile", "native", "native-mobile", "ios", "android");
   private static final Set<String> RECORDING_KINDS = Set.of("record", "live");

   private final Workspace workspace;
   private final String flowId;
   private final String caseId;
   private final String approvedCaseDigest;
   private final String approvedTarget;
   private final CaseApprovalRequest.ExecutionPolicy policy;
   private final boolean trustedProvenance;

   RecordingAuthoringAdapter(Workspace workspace, String flowId, String caseId,
                             String approvedCaseDigest, String approvedTarget,
                             CaseApprovalRequest.ExecutionPolicy policy,
                             boolean trustedProvenance) {
      this.workspace = Objects.requireNonNull(workspace, "workspace");
      this.flowId = Objects.requireNonNull(flowId, "flowId");
      this.caseId = Objects.requireNonNull(caseId, "caseId");
      this.approvedCaseDigest = Objects.requireNonNull(approvedCaseDigest, "approvedCaseDigest");
      this.approvedTarget = Objects.requireNonNull(approvedTarget, "approvedTarget");
      this.policy = Objects.requireNonNull(policy, "policy");
      this.trustedProvenance = trustedProvenance;
   }

   public static RecordingAuthoringAdapter of(AuthoringContext context) {
      return new RecordingAuthoringAdapter(context.workspace(), context.workspace().flowId(),
         context.testCase().caseId(), context.approvedCaseDigest(),
         context.testCase().metadataText("target"), context.executionPolicy(), false);
   }

   /**
    * Trusted producer: revalidates the persisted run meta/transcript and writes the flow-scoped
    * binding. Returns false for any missing, fabricated, stale, nav-only or unstable run.
    */
   boolean bind(String recordingRunId) {
      if (!trustedProvenance) {
         return false;
      }
      Run run = inspectRun(recordingRunId);
      if (run == null) {
         return false;
      }
      Map<String, Object> binding = new LinkedHashMap<>();
      binding.put("schema", BINDING_SCHEMA);
      binding.put("runId", run.runId());
      binding.put("flowId", flowId);
      binding.put("caseId", caseId);
      binding.put("approvedCaseDigest", approvedCaseDigest);
      binding.put("provider", run.provider());
      binding.put("target", run.target());
      binding.put("replayableActions", run.replayable());
      binding.put("stableLocators", run.stableLocators());
      binding.put("transcript", artifact(run.transcriptBytes()));
      binding.put("meta", artifact(run.metaBytes()));
      workspace.replaceAtomic(bindingPath(run.runId()), pretty(binding));
      return true;
   }

   /**
    * True only for a run bound through {@link #bind(String)} whose exact meta/transcript bytes and
    * approved case/policy still match. It never throws.
    */
   public boolean canAuthor(String recordingRunId) {
      try {
         if (!trustedProvenance) {
            return false;
         }
         if (recordingRunId == null || !RUN_ID.matcher(recordingRunId).matches()
            || recordingRunId.contains("..")) {
            return false;
         }
         Path bindingPath = workspace.resolve(bindingPath(recordingRunId));
         if (!Files.isRegularFile(bindingPath)) {
            return false;
         }
         Map<String, Object> binding;
         try {
            binding = parseObject(Files.readAllBytes(bindingPath));
         } catch (IOException | RuntimeException e) {
            return false;
         }
         if (!BINDING_SCHEMA.equals(text(binding.get("schema")))
            || !recordingRunId.equals(text(binding.get("runId")))
            || !flowId.equals(text(binding.get("flowId")))
            || !caseId.equals(text(binding.get("caseId")))
            || !approvedCaseDigest.equals(text(binding.get("approvedCaseDigest")))) {
            return false;
         }
         Run run = inspectRun(recordingRunId);
         if (run == null || !run.provider().equals(text(binding.get("provider")))
            || !run.target().equals(text(binding.get("target")))
            || !approvedTarget.equals(text(binding.get("target")))
            || !(binding.get("replayableActions") instanceof Number number)
            || number.intValue() != run.replayable()
            || !(binding.get("stableLocators") instanceof Number stable)
            || stable.intValue() != run.stableLocators()
            || !(binding.get("transcript") instanceof Map<?, ?> transcript)
            || !(binding.get("meta") instanceof Map<?, ?> meta)) {
            return false;
         }
         if (!artifactMatches(run.transcriptBytes(), transcript)
            || !artifactMatches(run.metaBytes(), meta)) {
            return false;
         }
         return run.stableLocators() > 0;
      } catch (RuntimeException e) {
         return false;
      }
   }

   private Run inspectRun(String recordingRunId) {
      if (recordingRunId == null || !RUN_ID.matcher(recordingRunId).matches()
         || recordingRunId.contains("..")) {
         return null;
      }
      try {
         Path transcriptPath = workspace.resolve("runs/" + recordingRunId + "/transcript.jsonl");
         Path metaPath = workspace.resolve("runs/" + recordingRunId + "/meta.json");
         if (!Files.isRegularFile(transcriptPath) || !Files.isRegularFile(metaPath)) {
            return null;
         }
         byte[] transcriptBytes = Files.readAllBytes(transcriptPath);
         byte[] metaBytes = Files.readAllBytes(metaPath);
         Map<String, Object> meta = parseObject(metaBytes);
         if (!RECORDING_META_SCHEMA.equals(text(meta.get("schema")))
            || !recordingRunId.equals(text(meta.get("runId")))
            || !flowId.equals(text(meta.get("flowId")))
            || !caseId.equals(text(meta.get("caseId")))
            || !approvedCaseDigest.equals(text(meta.get("approvedCaseDigest")))
            || !"completed".equals(text(meta.get("status")))
            || !RECORDING_KINDS.contains(text(meta.get("kind")))
            || !(meta.get("finishedMs") instanceof Number)) {
            return null;
         }
         String provider = lower(text(meta.get("provider")));
         if (MOBILE_PROVIDERS.contains(provider) || !DESKTOP_PROVIDERS.contains(provider)) {
            return null;
         }
         String target = text(meta.get("target"));
         Matcher url = ABSOLUTE_WEB_URL.matcher(target);
         if (!url.find() || !target.equals(approvedTarget)
            || !target.equals(text(meta.get("startUrl")))
            || !hostAllowed(host(url.group(2)), policy.allowedHosts())
            || !protocolAllowed(url.group(1))) {
            return null;
         }
         ActionSummary actions = actions(transcriptBytes);
         if (!(meta.get("replayableActions") instanceof Number declared)
            || declared.intValue() != actions.replayable()
            || actions.replayable() == 0
            || actions.stableLocators() == 0) {
            return null;
         }
         return new Run(recordingRunId, provider, target, transcriptBytes, metaBytes,
            actions.replayable(), actions.stableLocators());
      } catch (IOException | RuntimeException e) {
         return null;
      }
   }

   private ActionSummary actions(byte[] transcript) {
      int replayable = 0;
      int stableLocators = 0;
      String content = new String(transcript, StandardCharsets.UTF_8);
      for (String line : content.split("\\R")) {
         if (line.isBlank()) {
            continue;
         }
         Object parsed;
         try {
            parsed = Json.parseStrict(line);
         } catch (RuntimeException e) {
            continue;
         }
         if (!(parsed instanceof Map<?, ?> event)
            || !"human_action".equals(text(event.get("type")))) {
            continue;
         }
         String action = lower(text(event.get("action")));
         if (!REPLAYABLE.contains(action)) {
            continue;
         }
         String locator = text(event.get("locator")).trim();
         if (!"nav".equals(action) && locator.isEmpty()) {
            continue;
         }
         if (!locator.isEmpty() && !stableLocator(locator)) {
            continue;
         }
         String actionUrl = text(event.get("url")).trim();
         if (!actionUrl.isEmpty()) {
            Matcher url = ABSOLUTE_WEB_URL.matcher(actionUrl);
            if (!url.find() || !hostAllowed(host(url.group(2)), policy.allowedHosts())
               || !protocolAllowed(url.group(1))) {
               continue;
            }
         }
         replayable++;
         if (!locator.isEmpty()) {
            stableLocators++;
         }
      }
      return new ActionSummary(replayable, stableLocators);
   }

   private boolean artifactMatches(byte[] bytes, Map<?, ?> artifact) {
      return Sha256.a(bytes).equals(text(artifact.get("sha256")))
         && artifact.get("size") instanceof Number size
         && size.longValue() == bytes.length;
   }

   private static Map<String, Object> artifact(byte[] bytes) {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("sha256", Sha256.a(bytes));
      value.put("size", (long) bytes.length);
      return value;
   }

   private String bindingPath(String runId) {
      return BINDING_DIRECTORY + "/" + runId + ".json";
   }

   private boolean protocolAllowed(String protocol) {
      String value = lower(protocol);
      for (String allowed : policy.protocols()) {
         String candidate = lower(allowed);
         if (candidate.equals(value) || "web".equals(candidate)) {
            return true;
         }
      }
      return false;
   }

   private static boolean stableLocator(String locator) {
      return locator.matches("#[A-Za-z_][A-Za-z0-9_-]*")
         || locator.matches("\\[[A-Za-z_][A-Za-z0-9_-]*(?:=|\\*=)\\s*[\"']?[^\\]\"'\\s]+[\"']?\\]");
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

   private static Map<String, Object> parseObject(byte[] bytes) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException("recording evidence must be a JSON object");
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }

   private static String text(Object value) {
      return value instanceof String text ? text : "";
   }

   private static String lower(String value) {
      return value == null ? "" : value.toLowerCase(Locale.ROOT);
   }

   private static byte[] pretty(Object value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private record ActionSummary(int replayable, int stableLocators) {
   }

   private record Run(String runId, String provider, String target, byte[] transcriptBytes,
                      byte[] metaBytes, int replayable, int stableLocators) {
   }
}
