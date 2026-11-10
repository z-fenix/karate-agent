package io.karatelabs.ext.testflow.execution;

import java.util.Objects;

/**
 * Channel-owned observed facts for one settled run.
 *
 * <p>A {@link SuiteRequest} carries execution configuration only. Target, provider, environment,
 * navigation, clean-reset, origin and approved-case binding are proof fields and may only be
 * supplied by a channel-owned {@link Adapter} that observes the actual run. When no adapter (or
 * an adapter that could not observe the run) supplies them, {@link #unsupported()} keeps every
 * proof field blank/false so technical validation fails closed instead of manufacturing green
 * from caller-supplied request metadata.</p>
 */
public record RunObservation(
   boolean observed,
   String origin,
   String mode,
   String approvedCaseDigest,
   String target,
   String provider,
   String environment,
   boolean navigationReached,
   String reachedUrl,
   boolean cleanReset
) {

   public static final String UNSUPPORTED_ORIGIN = "unsupported";

   private static final String DIGEST = "[0-9a-f]{64}";

   /** Typed channel boundary that observes the real target/provider/navigation/reset facts. */
   public interface Adapter {
      RunObservation observe(SuiteRequest request, String runId, String sourceDigest);
   }

   public RunObservation {
      if (observed) {
         origin = required("origin", origin);
         approvedCaseDigest = digest("approvedCaseDigest", approvedCaseDigest);
         target = required("target", target);
         provider = required("provider", provider);
         environment = required("environment", environment);
         reachedUrl = text(reachedUrl);
      } else {
         origin = UNSUPPORTED_ORIGIN;
         mode = "";
         approvedCaseDigest = "";
         target = "";
         provider = "";
         environment = "";
         navigationReached = false;
         reachedUrl = "";
         cleanReset = false;
      }
      mode = text(mode);
   }

   public static RunObservation unsupported() {
      return new RunObservation(false, UNSUPPORTED_ORIGIN, "", "", "", "", "", false, "",
         false);
   }

   public static RunObservation observed(String origin, String mode, String approvedCaseDigest,
                                         String target, String provider, String environment,
                                         boolean navigationReached, String reachedUrl,
                                         boolean cleanReset) {
      return new RunObservation(true, origin, mode, approvedCaseDigest, target, provider,
         environment, navigationReached, reachedUrl, cleanReset);
   }

   public static RunObservation from(Adapter adapter, SuiteRequest request, String runId,
                                     String sourceDigest) {
      Objects.requireNonNull(adapter, "adapter");
      RunObservation observation = adapter.observe(request, runId, sourceDigest);
      return observation == null ? unsupported() : observation;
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
      if (value == null || !value.matches(DIGEST)) {
         throw new IllegalArgumentException(
            name + " must be 64 lowercase hexadecimal characters");
      }
      return value;
   }
}
