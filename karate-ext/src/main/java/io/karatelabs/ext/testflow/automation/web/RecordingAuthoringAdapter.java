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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Validates that a recording run id names a real, current, replayable recording bound to the
 * approved case and execution policy.
 *
 * <p>A run id alone is never authorization and is never treated as a recording. The adapter reads
 * the persisted transcript plus its binding sidecar, verifies the exact transcript bytes, requires
 * at least one replayable {@code human_action} with a stable locator, and requires the recorded
 * case/definition digest, flow, desktop provider and start host to match the current authorization.
 * A fabricated, stale, unbound or missing recording answers {@code false}; it is never replaced by
 * a guessed or synthesized transcript.</p>
 */
public final class RecordingAuthoringAdapter {

   public static final String BINDING_SCHEMA = "karate-test-flow-recording-evidence/v1";
   public static final String BINDING_FILE = "recording-evidence.json";

   private static final Pattern RUN_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Pattern ABSOLUTE_WEB_URL =
      Pattern.compile("(?i)^(https?)://([^/\\s?#]+)");
   private static final Set<String> REPLAYABLE = Set.of(
      "nav", "click", "type", "select", "check", "uncheck", "submit", "key", "hover");
   private static final Set<String> DESKTOP_PROVIDERS = Set.of("cdp", "w3c");
   private static final Set<String> MOBILE_PROVIDERS = Set.of(
      "appium", "mobile", "native", "native-mobile", "ios", "android");

   private final Workspace workspace;
   private final String flowId;
   private final String caseId;
   private final String approvedCaseDigest;
   private final CaseApprovalRequest.ExecutionPolicy policy;

   public RecordingAuthoringAdapter(Workspace workspace, String flowId, String caseId,
                                    String approvedCaseDigest,
                                    CaseApprovalRequest.ExecutionPolicy policy) {
      this.workspace = Objects.requireNonNull(workspace, "workspace");
      this.flowId = Objects.requireNonNull(flowId, "flowId");
      this.caseId = Objects.requireNonNull(caseId, "caseId");
      this.approvedCaseDigest = Objects.requireNonNull(approvedCaseDigest, "approvedCaseDigest");
      this.policy = Objects.requireNonNull(policy, "policy");
   }

   public static RecordingAuthoringAdapter of(AuthoringContext context) {
      return new RecordingAuthoringAdapter(context.workspace(), context.workspace().flowId(),
         context.testCase().caseId(), context.approvedCaseDigest(), context.executionPolicy());
   }

   /**
    * True only for a real current replayable recording bound to this approved case and policy. It
    * never throws: any missing, stale, fabricated or unsafe evidence answers {@code false}.
    */
   public boolean canAuthor(String recordingRunId) {
      try {
         return validate(recordingRunId);
      } catch (RuntimeException e) {
         return false;
      }
   }

   private boolean validate(String recordingRunId) {
      if (recordingRunId == null || !RUN_ID.matcher(recordingRunId).matches()
         || recordingRunId.contains("..")) {
         return false;
      }
      Path directory = workspace.resolve("runs/" + recordingRunId);
      Path transcript = directory.resolve("transcript.jsonl");
      Path binding = directory.resolve(BINDING_FILE);
      if (!Files.isRegularFile(transcript) || !Files.isRegularFile(binding)) {
         return false;
      }
      byte[] transcriptBytes;
      Map<String, Object> value;
      try {
         transcriptBytes = Files.readAllBytes(transcript);
         value = parseObject(Files.readAllBytes(binding));
      } catch (IOException | RuntimeException e) {
         return false;
      }

      if (!BINDING_SCHEMA.equals(value.get("schema"))
         || !flowId.equals(text(value.get("flowId")))
         || !caseId.equals(text(value.get("caseId")))
         || !approvedCaseDigest.equals(text(value.get("approvedCaseDigest")))
         || !"live-recording".equals(text(value.get("source")))) {
         return false;
      }
      Map<String, Object> transcriptEvidence = asMap(value.get("transcript"));
      if (!Sha256.a(transcriptBytes).equals(text(transcriptEvidence.get("sha256")))
         || !(transcriptEvidence.get("size") instanceof Number size)
         || size.longValue() != transcriptBytes.length) {
         return false;
      }
      String provider = lower(text(value.get("provider")));
      if (MOBILE_PROVIDERS.contains(provider) || !DESKTOP_PROVIDERS.contains(provider)) {
         return false;
      }
      String startUrl = text(value.get("startUrl"));
      java.util.regex.Matcher url = ABSOLUTE_WEB_URL.matcher(startUrl);
      if (!url.find() || !hostAllowed(host(url.group(2)), policy.allowedHosts())) {
         return false;
      }
      if (!protocolAllowed(url.group(1))) {
         return false;
      }
      Object declaredActions = value.get("replayableActions");
      if (!(declaredActions instanceof Number number) || number.longValue() <= 0) {
         return false;
      }
      return replayableActions(transcriptBytes) > 0;
   }

   private int replayableActions(byte[] transcript) {
      int replayable = 0;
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
         replayable++;
      }
      return replayable;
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
      return !locator.isBlank();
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

   private static Map<String, Object> asMap(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         return Map.of();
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
}
