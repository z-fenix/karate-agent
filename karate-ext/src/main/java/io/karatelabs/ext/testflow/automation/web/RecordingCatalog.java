package io.karatelabs.ext.testflow.automation.web;

import java.util.List;
import java.util.Optional;

/**
 * Channel-owned source of trusted, completed recording runs.
 *
 * <p>The production implementation reads the real run store: the recording flow writes a
 * {@code recording-catalog.json} marker after a successful stop, and only a run with matching
 * harness meta, transcript bytes and that marker is returned. A caller-authored transcript/meta
 * pair without the marker is not authorizable.</p>
 */
public interface RecordingCatalog {

   Optional<RecordingEvidence> find(String recordingRunId);

   record RecordingEvidence(
      String runId,
      String provider,
      String target,
      byte[] transcriptBytes,
      byte[] metaBytes,
      byte[] catalogBytes,
      int replayableActions,
      int stableLocators,
      List<String> actionUrls
   ) {

      public RecordingEvidence {
         actionUrls = List.copyOf(actionUrls);
      }
   }
}
