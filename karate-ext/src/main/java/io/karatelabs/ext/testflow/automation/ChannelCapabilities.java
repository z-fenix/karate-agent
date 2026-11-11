package io.karatelabs.ext.testflow.automation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Declared capabilities of one automation channel.
 *
 * <p>{@code requiredExtension} is empty when the channel is built in. A channel may verify addon
 * installation without initializing it. {@link ChannelContext} provides eligibility hints, never
 * authorization or real-provider proof. Unsupported phases and prerequisites are disclosed in
 * {@link #limitations()} and {@link #readyForExecution()}, not silently downgraded.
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
   boolean repair,
   boolean persistentDeclaredCoverage,
   java.util.Map<String, String> limitations
) {

   /** Source-compatible constructor for existing channel clients. */
   public ChannelCapabilities(String channelId, String protocol, List<String> surfaces,
                              String requiredExtension, boolean extensionAvailable,
                              boolean authoring, boolean validation, boolean execution,
                              boolean evidence, boolean coverage, boolean repair) {
      this(channelId, protocol, surfaces, requiredExtension, extensionAvailable, authoring,
         validation, execution, evidence, coverage, repair, coverage, java.util.Map.of());
   }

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
      limitations = java.util.Map.copyOf(Objects.requireNonNull(limitations, "limitations"));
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
