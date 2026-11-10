package io.karatelabs.ext.testflow.automation.web;

import java.util.List;
import java.util.Optional;

/**
 * Channel-owned source of trusted, completed recording runs.
 *
 * <p>The production implementation reads only the reserved product run store. The recording flow
 * writes a {@code recording-catalog.json} marker when the recording itself stops; the marker and
 * harness metadata bind the flow, case, approved-case digest, target, provider and exact
 * transcript/meta bytes. A caller-authored transcript/meta pair without that marker is not
 * authorizable.</p>
 */
public interface RecordingCatalog {

   Optional<RecordingEvidence> find(String recordingRunId);

   record RecordingEvidence(
      String runId,
      String flowId,
      String caseId,
      String approvedCaseDigest,
      String provider,
      String target,
      String recordingStatus,
      byte[] transcriptBytes,
      byte[] metaBytes,
      byte[] catalogBytes,
      String catalogSha256,
      String metaSha256,
      int replayableActions,
      int stableLocators,
      List<String> actionUrls,
      List<RecordingPlan.Action> actions
   ) {

      public RecordingEvidence {
         actionUrls = List.copyOf(actionUrls);
         actions = List.copyOf(actions == null ? List.of() : actions);
      }
   }
}
