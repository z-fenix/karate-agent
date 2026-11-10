package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.ext.testflow.automation.AuthoringContext;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.Workspace;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Validates that a recording is a trusted stopped recording bound to the approved flow/case/digest
 * and policy.
 *
 * <p>The default catalog ({@link RunStoreRecordingCatalog}) reads only the reserved product run
 * store and the recording flow's own marker. There is no public self-binding seam: a
 * caller-authored transcript/meta pair without the recording-stop marker is rejected.</p>
 */
public final class RecordingAuthoringAdapter {

   private static final Pattern STABLE_LOCATOR = Pattern.compile(
      "#[A-Za-z_][A-Za-z0-9_-]*|\\[[A-Za-z_][A-Za-z0-9_-]*(?:=|\\*=)\\s*[\"']?[^\\]\"'\\s]+[\"']?\\]");
   private static final Pattern ABSOLUTE_WEB_URL =
      Pattern.compile("(?i)^(https?)://([^/\\s?#]+)");
   private static final Set<String> DESKTOP_PROVIDERS = Set.of("cdp", "w3c");

   private final Workspace workspace;
   private final String flowId;
   private final String caseId;
   private final String approvedCaseDigest;
   private final String approvedTarget;
   private final CaseApprovalRequest.ExecutionPolicy policy;
   private final RecordingCatalog catalog;

   public RecordingAuthoringAdapter(Workspace workspace, String flowId, String caseId,
                                    String approvedCaseDigest, String approvedTarget,
                                    CaseApprovalRequest.ExecutionPolicy policy,
                                    RecordingCatalog catalog) {
      this.workspace = Objects.requireNonNull(workspace, "workspace");
      this.flowId = Objects.requireNonNull(flowId, "flowId");
      this.caseId = Objects.requireNonNull(caseId, "caseId");
      this.approvedCaseDigest = Objects.requireNonNull(approvedCaseDigest, "approvedCaseDigest");
      this.approvedTarget = Objects.requireNonNull(approvedTarget, "approvedTarget");
      this.policy = Objects.requireNonNull(policy, "policy");
      this.catalog = Objects.requireNonNull(catalog, "catalog");
   }

   public static RecordingAuthoringAdapter of(AuthoringContext context) {
      Workspace workspace = context.workspace();
      return new RecordingAuthoringAdapter(workspace, workspace.flowId(),
         context.testCase().caseId(), context.approvedCaseDigest(),
         context.testCase().metadataText("target"), context.executionPolicy(),
         new RunStoreRecordingCatalog(workspace, workspace.flowId(),
            context.testCase().caseId(), context.approvedCaseDigest(),
            context.testCase().metadataText("target"), context.executionPolicy()));
   }

   /**
    * True only for a stopped recording that yields a validated action/locator plan bound to the
    * current approved flow/case/digest/target/policy. Never throws.
    */
   public boolean canAuthor(String recordingRunId) {
      return plan(recordingRunId) != null;
   }

   /**
    * The validated replayable plan for the recording, or {@code null} when the recording is not a
    * completed trusted TestFlow-bound recording, its metadata marker digest is stale/tampered, or
    * any replayable action uses an unstable locator or a target outside the approved policy.
    *
    * <p>This is authorization plus the exact actions the channel must replay; callers must never
    * treat the recording transcript as an oracle of its own.</p>
    */
   public RecordingPlan plan(String recordingRunId) {
      try {
         RecordingCatalog.RecordingEvidence evidence = catalog.find(recordingRunId).orElse(null);
         if (evidence == null || !binds(evidence) || evidence.actions().isEmpty()) {
            return null;
         }
         for (RecordingPlan.Action action : evidence.actions()) {
            if (action.navigation()) {
               if (action.url().isBlank() || !approvedTarget.equals(action.url())
                  || !urlAllowed(action.url())) {
                  return null;
               }
               continue;
            }
            if (!stableLocator(action.locator())) {
               return null;
            }
            if (!action.url().isBlank()
               && (!approvedTarget.equals(action.url()) || !urlAllowed(action.url()))) {
               return null;
            }
         }
         return new RecordingPlan(evidence.runId(), evidence.flowId(), evidence.caseId(),
            evidence.approvedCaseDigest(), evidence.provider(), evidence.target(),
            evidence.catalogSha256(), evidence.metaSha256(), evidence.actions());
      } catch (RuntimeException e) {
         return null;
      }
   }

   private boolean binds(RecordingCatalog.RecordingEvidence evidence) {
      return workspace.flowId().equals(evidence.flowId())
         && flowId.equals(evidence.flowId())
         && caseId.equals(evidence.caseId())
         && approvedCaseDigest.equals(evidence.approvedCaseDigest())
         && approvedTarget.equals(evidence.target())
         && DESKTOP_PROVIDERS.contains(evidence.provider().toLowerCase(Locale.ROOT))
         && evidence.replayableActions() > 0
         && evidence.stableLocators() > 0;
   }

   private static boolean stableLocator(String locator) {
      return locator != null && STABLE_LOCATOR.matcher(locator).matches();
   }

   private boolean urlAllowed(String url) {
      Matcher matcher = ABSOLUTE_WEB_URL.matcher(url);
      if (!matcher.find()) {
         return false;
      }
      String host = lower(matcher.group(2));
      int colon = host.indexOf(':');
      if (colon >= 0) {
         host = host.substring(0, colon);
      }
      boolean hostAllowed = false;
      for (String allowed : policy.allowedHosts()) {
         String value = lower(allowed);
         if (value.equals(host)
            || (value.startsWith("*.") && host.endsWith(value.substring(1))
            && host.length() > value.length() - 1)) {
            hostAllowed = true;
         }
      }
      if (!hostAllowed) {
         return false;
      }
      for (String allowed : policy.protocols()) {
         String value = lower(allowed);
         if (value.equals(lower(matcher.group(1))) || "web".equals(value)) {
            return true;
         }
      }
      return false;
   }

   private static String lower(String value) {
      return value == null ? "" : value.toLowerCase(Locale.ROOT);
   }
}
