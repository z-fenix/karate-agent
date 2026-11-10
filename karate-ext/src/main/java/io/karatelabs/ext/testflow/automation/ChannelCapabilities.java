package io.karatelabs.ext.testflow.automation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Declared capabilities of one automation channel.
 *
 * <p>{@code requiredExtension} is empty when the channel is built in. Extension availability is
 * supplied explicitly through {@link ChannelContext}; it is never inferred from the filesystem or
 * environment. A phase that needs an unavailable extension is exposed through
 * {@link #readyForExecution()}, not silently downgraded to another channel.</p>
 */
public record ChannelCapabilities(
   String channelId,
   String protocol,
   List<String> surfaces,
   String requiredExtension,
   boolean extensionAvailable,
   boolean authoring,
   boolean validation,
   boolean execution,
   boolean evidence,
   boolean coverage,
   boolean repair
) {

   public ChannelCapabilities {
      channelId = required("channelId", channelId);
      protocol = required("protocol", protocol);
      List<String> copy = new ArrayList<>(Objects.requireNonNull(surfaces, "surfaces"));
      if (copy.isEmpty()) {
         throw new IllegalArgumentException("surfaces must not be empty");
      }
      for (String surface : copy) {
         required("surface", surface);
      }
      surfaces = List.copyOf(copy);
      requiredExtension = requiredExtension == null ? "" : requiredExtension;
   }

   /** True only when the phase is supported and any required extension is available. */
   public boolean readyForExecution() {
      return execution && extensionAvailable;
   }

   private static String required(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
      return value;
   }
}
