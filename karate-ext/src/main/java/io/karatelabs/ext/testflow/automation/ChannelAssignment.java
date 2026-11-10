package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.util.Objects;

/**
 * Result of deterministic routing for one approved case.
 *
 * <p>Either {@code channel} is present and {@code blockReason} is null, or the case is blocked and
 * carries a reason plus an unimplemented manifest. A blocked assignment never silently falls back
 * to another channel.</p>
 */
public record ChannelAssignment(
   CanonicalCase testCase,
   AutomationChannel channel,
   AutomationManifest manifest,
   String blockReason
) {

   public ChannelAssignment {
      Objects.requireNonNull(testCase, "testCase");
      Objects.requireNonNull(manifest, "manifest");
      blockReason = blockReason == null || blockReason.isBlank() ? null : blockReason;
      if (channel == null && blockReason == null) {
         throw new IllegalArgumentException("a blocked assignment needs a block reason");
      }
      if (channel != null && blockReason != null) {
         throw new IllegalArgumentException("an assigned case cannot carry a block reason");
      }
   }

   public static ChannelAssignment assigned(CanonicalCase testCase, AutomationChannel channel,
                                            AutomationManifest manifest) {
      return new ChannelAssignment(testCase, Objects.requireNonNull(channel, "channel"), manifest,
         null);
   }

   public static ChannelAssignment blocked(CanonicalCase testCase, String blockReason,
                                           AutomationManifest manifest) {
      return new ChannelAssignment(testCase, null, manifest, blockReason);
   }

   public boolean blocked() {
      return blockReason != null;
   }
}
