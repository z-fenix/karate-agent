package io.karatelabs.ext.testflow.automation.web;

import java.util.List;

/**
 * A validated, replayable plan derived from a trusted TestFlow-bound recording.
 *
 * <p>The catalog/transcript is evidence, never authorization by itself. {@link
 * RecordingAuthoringAdapter#plan(String)} binds the recording to the current approved flow/case/
 * digest/target/policy and returns only stable, replayable actions. The Web channel then replays
 * these exact actions through the channel-owned driver before capturing the approved page, so a
 * recording cannot be an authorization gate whose content is ignored.</p>
 */
public record RecordingPlan(
   String runId,
   String flowId,
   String caseId,
   String approvedCaseDigest,
   String provider,
   String target,
   String catalogSha256,
   String metaSha256,
   List<Action> actions
) {

   public RecordingPlan {
      runId = text(runId);
      flowId = text(flowId);
      caseId = text(caseId);
      approvedCaseDigest = text(approvedCaseDigest);
      provider = text(provider);
      target = text(target);
      catalogSha256 = text(catalogSha256);
      metaSha256 = text(metaSha256);
      actions = List.copyOf(actions == null ? List.of() : actions);
   }

   /** One recorded human action with a stable locator and any captured value/key/url. */
   public record Action(String action, String locator, String value, String key, String url) {

      public Action {
         action = text(action);
         locator = text(locator);
         value = text(value);
         key = text(key);
         url = text(url);
      }

      public boolean navigation() {
         return "nav".equals(action);
      }
   }

   private static String text(String value) {
      return value == null ? "" : value;
   }
}
