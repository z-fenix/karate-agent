package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.core.ArtifactRef;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Result shared by recording-backed and direct-Web authoring.
 *
 * <p>{@code manifest} describes the exact saved source; {@code artifacts} are the written
 * workspace artifacts; {@code usedRecording} discloses which Web path produced them; and
 * {@code automationCandidate} remains the approved case's {@code automation.candidate} value
 * ({@code yes/no/blocked/unassessed}). Authoring never mutates the approved canonical case.</p>
 */
public record AuthoringResult(
   AutomationManifest manifest,
   List<ArtifactRef> artifacts,
   boolean usedRecording,
   String automationCandidate
) {

   public static final String CANDIDATE_YES = "yes";
   public static final String CANDIDATE_NO = "no";
   public static final String CANDIDATE_BLOCKED = "blocked";
   public static final String CANDIDATE_UNASSESSED = "unassessed";
   public static final Set<String> AUTOMATION_CANDIDATES = Set.of(
      CANDIDATE_YES, CANDIDATE_NO, CANDIDATE_BLOCKED, CANDIDATE_UNASSESSED);

   public AuthoringResult {
      Objects.requireNonNull(manifest, "manifest");
      List<ArtifactRef> copy = List.copyOf(Objects.requireNonNull(artifacts, "artifacts"));
      if (!AUTOMATION_CANDIDATES.contains(automationCandidate)) {
         throw new IllegalArgumentException(
            "automationCandidate must be one of " + AUTOMATION_CANDIDATES);
      }
      artifacts = copy;
   }
}
