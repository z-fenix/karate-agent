package io.karatelabs.ext.testflow.execution;

import io.karatelabs.ext.testflow.core.ArtifactRef;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Raw record of one settled suite run.
 *
 * <p>It keeps the run id/type, requested configuration (origin/mode, target/provider/environment,
 * configuration version, mock and browser/protocol qualifiers), exact verified source digest,
 * settled terminal state and the raw artifact references. Target/provider/environment here are
 * requested configuration, not observed proof; observed facts live in {@link RunEvidence} and may
 * only be supplied by a channel-owned {@link RunObservation.Adapter}. The record deliberately
 * carries no business execution result: joining formal evidence to a business result belongs to a
 * later stage.</p>
 */
public record RunRecord(
   String runId,
   String runType,
   String origin,
   String mode,
   String target,
   String provider,
   String environment,
   String configVersion,
   String mockPolicy,
   String browser,
   String protocol,
   String sourceDigest,
   boolean settled,
   String terminalStatus,
   boolean dryRun,
   int passed,
   int failed,
   int total,
   List<ArtifactRef> artifacts,
   Map<String, Object> attributes
) {

   public static final String TYPE_SUITE = "suite";

   private static final String DIGEST = "[0-9a-f]{64}";

   public RunRecord {
      runId = required("runId", runId);
      runType = required("runType", runType);
      origin = required("origin", origin);
      mode = text(mode);
      target = text(target);
      provider = text(provider);
      environment = text(environment);
      configVersion = text(configVersion);
      mockPolicy = text(mockPolicy);
      browser = text(browser);
      protocol = text(protocol);
      sourceDigest = digest("sourceDigest", sourceDigest);
      terminalStatus = required("terminalStatus", terminalStatus);
      if (!RunEvidence.TERMINAL_STATUSES.contains(terminalStatus)) {
         throw new IllegalArgumentException(
            "terminalStatus must be one of " + RunEvidence.TERMINAL_STATUSES);
      }
      if (passed < 0 || failed < 0 || total < 0) {
         throw new IllegalArgumentException("run counts must not be negative");
      }
      List<ArtifactRef> artifactCopy = new ArrayList<>(
         Objects.requireNonNull(artifacts, "artifacts"));
      for (ArtifactRef artifact : artifactCopy) {
         Objects.requireNonNull(artifact, "artifacts must not contain null references");
      }
      artifacts = List.copyOf(artifactCopy);
      Map<String, Object> attributeCopy = new LinkedHashMap<>();
      Objects.requireNonNull(attributes, "attributes").forEach((key, value) -> {
         if (key == null || key.isBlank()) {
            throw new IllegalArgumentException("attribute keys must not be blank");
         }
         attributeCopy.put(key, value);
      });
      attributes = Map.copyOf(attributeCopy);
   }

   /** True only for a settled terminal passed/failed run. */
   public boolean terminal() {
      return settled && Set.of(RunEvidence.STATUS_PASSED, RunEvidence.STATUS_FAILED)
         .contains(terminalStatus);
   }

   private static String required(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
      return value;
   }

   private static String text(String value) {
      return value == null ? "" : value;
   }

   private static String digest(String name, String value) {
      String text = text(value);
      if (!text.isEmpty() && !text.matches(DIGEST)) {
         throw new IllegalArgumentException(name + " must be 64 lowercase hexadecimal characters");
      }
      return text;
   }
}
