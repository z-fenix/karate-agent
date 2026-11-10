package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.RecordingMetadata;
import io.karatelabs.ext.common.Sha256;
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
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Production recording catalog backed by the persisted harness run store.
 *
 * <p>The catalog is loaded only from the reserved {@code runs/<id>} product run store. A completed
 * recording is accepted only when the recording flow's own {@code recording-catalog.json} marker,
 * {@code meta.json} and {@code transcript.jsonl} agree on the run, flow/case/approved-case digest,
 * exact target, desktop provider, transcript/meta digests and replayable-action count, and every
 * recorded URL stays inside the approved execution policy. A caller-supplied path or a marker
 * without the recording-stop fields never authorizes anything.</p>
 */
public final class RunStoreRecordingCatalog implements RecordingCatalog {

   public static final String CATALOG_SCHEMA = "karate-test-flow-recording-catalog/v1";
   public static final String CATALOG_PRODUCER = "recording";
   public static final String CATALOG_FILE = "recording-catalog.json";
   public static final String STATUS_STOPPED = "stopped";

   private static final Pattern RUN_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
   private static final Pattern ABSOLUTE_WEB_URL =
      Pattern.compile("(?i)^(https?)://([^/\\s?#]+)");
   private static final Set<String> REPLAYABLE = Set.of(
      "nav", "click", "type", "select", "check", "uncheck", "submit", "key", "hover");
   private static final Set<String> DESKTOP_PROVIDERS = Set.of("cdp", "w3c");
   private static final Set<String> RECORDING_KINDS = Set.of("record", "live");

   private final Workspace workspace;
   private final String flowId;
   private final String caseId;
   private final String approvedCaseDigest;
   private final String approvedTarget;
   private final CaseApprovalRequest.ExecutionPolicy policy;

   public RunStoreRecordingCatalog(Workspace workspace, String flowId, String caseId,
                                   String approvedCaseDigest, String approvedTarget,
                                   CaseApprovalRequest.ExecutionPolicy policy) {
      this.workspace = workspace;
      this.flowId = flowId;
      this.caseId = caseId;
      this.approvedCaseDigest = approvedCaseDigest;
      this.approvedTarget = approvedTarget;
      this.policy = policy;
   }

   @Override
   public Optional<RecordingEvidence> find(String recordingRunId) {
      if (recordingRunId == null || !RUN_ID.matcher(recordingRunId).matches()
         || recordingRunId.contains("..")) {
         return Optional.empty();
      }
      try {
         Path metaPath = workspace.resolve("runs/" + recordingRunId + "/meta.json");
         Path transcriptPath = workspace.resolve("runs/" + recordingRunId + "/transcript.jsonl");
         Path catalogPath = workspace.resolve("runs/" + recordingRunId + "/" + CATALOG_FILE);
         if (!Files.isRegularFile(metaPath) || !Files.isRegularFile(transcriptPath)
            || !Files.isRegularFile(catalogPath)) {
            return Optional.empty();
         }
         byte[] metaBytes = Files.readAllBytes(metaPath);
         byte[] transcriptBytes = Files.readAllBytes(transcriptPath);
         byte[] catalogBytes = Files.readAllBytes(catalogPath);
         Map<String, Object> meta = parse(metaBytes);
         Map<String, Object> catalog = parse(catalogBytes);
         if (!recordingRunId.equals(text(meta.get("runId")))
            || !recordingRunId.equals(text(catalog.get("runId")))
            || !CATALOG_SCHEMA.equals(text(catalog.get("schema")))
            || !CATALOG_PRODUCER.equals(text(catalog.get("producer")))
            || !recordingKind(meta)
            || !stoppedRecording(catalog)
            || !binding(catalog, meta)
            || !metaDigest(catalog, meta)) {
            return Optional.empty();
         }
         String provider = lower(text(catalog.get("provider")));
         if (!DESKTOP_PROVIDERS.contains(provider)
            || (!text(meta.get("provider")).isBlank()
               && !provider.equals(lower(text(meta.get("provider")))))) {
            return Optional.empty();
         }
         Map<String, Object> transcript = map(catalog.get("transcript"));
         if (!Sha256.a(transcriptBytes).equals(text(transcript.get("sha256")))
            || !(transcript.get("size") instanceof Number size)
            || size.longValue() != transcriptBytes.length) {
            return Optional.empty();
         }
         Actions actions = actions(transcriptBytes);
         if (!actions.valid()
            || !(catalog.get("replayableActions") instanceof Number declared)
            || declared.intValue() != actions.replayable()
            || actions.replayable() == 0
            || actions.stableLocators() == 0) {
            return Optional.empty();
         }
         if (meta.get("replayableActions") instanceof Number metaActions
            && metaActions.intValue() != actions.replayable()) {
            return Optional.empty();
         }
         String target = text(catalog.get("startUrl"));
         if (target.isBlank()) {
            target = actions.navigationTarget();
         }
         if (!approvedTarget.equals(target)
            || (!text(meta.get("target")).isBlank()
               && !target.equals(text(meta.get("target"))))
            || (!text(meta.get("startUrl")).isBlank()
               && !target.equals(text(meta.get("startUrl"))))
            || actions.urls().stream().anyMatch(url -> !urlAllowed(url))) {
            return Optional.empty();
         }
         String recordingStatus = text(catalog.get("recordingStatus"));
         return Optional.of(new RecordingEvidence(recordingRunId,
            text(catalog.get("flowId")), text(catalog.get("caseId")),
            text(catalog.get("approvedCaseDigest")), provider, target, recordingStatus,
            transcriptBytes, metaBytes, catalogBytes, Sha256.a(catalogBytes),
            Sha256.a(metaBytes), actions.replayable(), actions.stableLocators(),
            actions.urls(), actions.actions()));
      } catch (IOException | RuntimeException e) {
         return Optional.empty();
      }
   }

   private boolean stoppedRecording(Map<String, Object> catalog) {
      String recordingStatus = text(catalog.get("recordingStatus"));
      boolean stopped = STATUS_STOPPED.equals(recordingStatus)
         || STATUS_STOPPED.equals(text(catalog.get("status")));
      return stopped && (catalog.get("stoppedMs") instanceof Number)
         && (STATUS_STOPPED.equals(recordingStatus) || STATUS_STOPPED.equals(
            text(catalog.get("status"))));
   }

   /**
    * The recording-stop marker binds the run metadata projection, not only the flow/case/digest
    * fields. A legitimately settled parent run may rewrite status/finishedMs after the stop, but
    * any change to the recorded projection (including non-binding fields such as schema, mode,
    * started time, name, target, provider or replayable-action count) invalidates the marker.
    */
   private boolean metaDigest(Map<String, Object> catalog, Map<String, Object> meta) {
      Map<String, Object> declared = map(catalog.get("meta"));
      String expected = text(declared.get(RecordingMetadata.BINDING_SHA256));
      return !expected.isBlank() && expected.equals(RecordingMetadata.bindingSha256(meta));
   }

   /**
    * The marker and harness meta must both bind the exact flow/case/approved digest. A generic
    * recording that never declared a TestFlow binding is not authorizable.
    */
   private boolean binding(Map<String, Object> catalog, Map<String, Object> meta) {
      return binding(catalog) && binding(meta)
         && flowId.equals(text(catalog.get("flowId")))
         && flowId.equals(text(meta.get("flowId")))
         && caseId.equals(text(catalog.get("caseId")))
         && caseId.equals(text(meta.get("caseId")))
         && approvedCaseDigest.equals(text(catalog.get("approvedCaseDigest")))
         && approvedCaseDigest.equals(text(meta.get("approvedCaseDigest")))
         && DIGEST.matcher(approvedCaseDigest).matches();
   }

   private static boolean binding(Map<String, Object> record) {
      return !text(record.get("flowId")).isBlank()
         && !text(record.get("caseId")).isBlank()
         && DIGEST.matcher(text(record.get("approvedCaseDigest"))).matches();
   }

   private boolean recordingKind(Map<String, Object> meta) {
      return RECORDING_KINDS.contains(text(meta.get("kind")))
         || RECORDING_KINDS.contains(text(meta.get("mode")));
   }

   private Actions actions(byte[] transcript) {
      int replayable = 0;
      int stable = 0;
      String navigation = "";
      boolean valid = true;
      List<String> urls = new ArrayList<>();
      List<RecordingPlan.Action> plan = new ArrayList<>();
      for (String line : new String(transcript, StandardCharsets.UTF_8).split("\\R")) {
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
         String url = text(event.get("url")).trim();
         if ("nav".equals(action)) {
            if (url.isEmpty()) {
               valid = false;
               continue;
            }
            urls.add(url);
            navigation = url;
            plan.add(new RecordingPlan.Action("nav", "", "", "", url));
            replayable++;
            continue;
         }
         if (locator.isEmpty() || !stableLocator(locator)) {
            valid = false;
            continue;
         }
         if (!url.isEmpty()) {
            urls.add(url);
         }
         plan.add(new RecordingPlan.Action(action, locator,
            text(event.get("value")), text(event.get("key")), url));
         replayable++;
         stable++;
      }
      return new Actions(replayable, stable, navigation, List.copyOf(urls), List.copyOf(plan),
         valid);
   }

   private boolean urlAllowed(String url) {
      Matcher matcher = ABSOLUTE_WEB_URL.matcher(url);
      return matcher.find() && hostAllowed(host(matcher.group(2)), policy.allowedHosts())
         && protocolAllowed(matcher.group(1));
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

   private static Map<String, Object> parse(byte[] bytes) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException("recording run evidence must be a JSON object");
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, value) -> copy.put(String.valueOf(key), value));
      return copy;
   }

   private static Map<String, Object> map(Object value) {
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

   private record Actions(int replayable, int stableLocators, String navigationTarget,
                          List<String> urls, List<RecordingPlan.Action> actions, boolean valid) {
   }
}
