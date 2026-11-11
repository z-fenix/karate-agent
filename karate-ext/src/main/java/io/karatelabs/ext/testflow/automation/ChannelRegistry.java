package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Pure deterministic eligibility routing from approved case {@code protocol/surface} to a
 * registered channel.
 *
 * <p>Routing is not authorization: it performs no I/O, does not read approvals and does not
 * permit writes or execution. It also never substitutes one channel for another. Native mobile is
 * reserved for a future {@value #NATIVE_MOBILE_CHANNEL_ID} channel and remains
 * {@code deferred-mobile}; performance is reserved for an independent
 * {@value #PERFORMANCE_CHANNEL_ID} channel and otherwise remains {@code notMeasured}. Approved
 * cases without any eligible channel remain blocked and are reported as {@code not_implemented}, so
 * they stay in the denominator.</p>
 */
public final class ChannelRegistry {

   public static final String BLOCK_NOT_APPROVED = "not-approved";
   public static final String BLOCK_UNKNOWN_CHANNEL = "unknown-channel";
   public static final String BLOCK_DEFERRED_MOBILE = "deferred-mobile";
   public static final String BLOCK_NOT_MEASURED = "notMeasured";
   public static final String BLOCK_CANDIDATE_BLOCKED = "automation-candidate-blocked";
   public static final String BLOCK_CANDIDATE_NO = "automation-candidate-no";
   public static final String BLOCK_CANDIDATE_NOT_YES = "automation-candidate-not-yes";

   /** Reserved id for the future independent performance engine/channel. */
   public static final String PERFORMANCE_CHANNEL_ID = "performance";
   /** Reserved id for the future native-mobile channel. No Appium/driver is added here. */
   public static final String NATIVE_MOBILE_CHANNEL_ID = "native-mobile";

   private static final Set<String> MOBILE_PROTOCOLS = Set.of("mobile", "appium");
   private static final Set<String> MOBILE_SURFACES = Set.of(
      "mobile", "native", "native-mobile", "appium", "ios", "android");

   private final List<AutomationChannel> channels;

   public ChannelRegistry(List<AutomationChannel> channels) {
      List<AutomationChannel> copy = new ArrayList<>(
         Objects.requireNonNull(channels, "channels"));
      Set<String> ids = new LinkedHashSet<>();
      for (AutomationChannel channel : copy) {
         Objects.requireNonNull(channel, "channel");
         String id = channel.id();
         if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("channel id must not be blank");
         }
         if (!ids.add(id)) {
            throw new IllegalArgumentException("duplicate automation channel id: " + id);
         }
      }
      this.channels = List.copyOf(copy);
   }

   /** Production inventory; missing addons remain explicit channels with capability blockers. */
   public static ChannelRegistry standard() {
      return new ChannelRegistry(List.of(new io.karatelabs.ext.testflow.automation.api.RestApiChannel(),
         new io.karatelabs.ext.testflow.automation.web.WebBrowserChannel(),
         new io.karatelabs.ext.testflow.automation.grpc.GrpcAutomationChannel(),
         new io.karatelabs.ext.testflow.automation.kafka.KafkaAutomationChannel(),
         new io.karatelabs.ext.testflow.automation.websocket.WebSocketAutomationChannel()));
   }

   /** One assignment per input case, in the same order. */
   public List<ChannelAssignment> route(List<CanonicalCase> cases) {
      List<CanonicalCase> input = Objects.requireNonNull(cases, "cases");
      List<ChannelAssignment> assignments = new ArrayList<>(input.size());
      for (CanonicalCase testCase : input) {
         assignments.add(routeOne(Objects.requireNonNull(testCase, "case")));
      }
      return List.copyOf(assignments);
   }

   private ChannelAssignment routeOne(CanonicalCase testCase) {
      if (!testCase.formal()) {
         return blocked(testCase, BLOCK_NOT_APPROVED,
            "only T-approved formal cases can be routed to an automation channel");
      }

      AutomationChannel channel = eligibleChannel(testCase);
      String candidate = automationCandidate(testCase);
      boolean candidateEligible = "yes".equals(candidate);
      if (channel != null && candidateEligible) {
         return ChannelAssignment.assigned(testCase, channel,
            AutomationManifest.forCase(testCase));
      }
      if (isPerformance(testCase) && channel == null) {
         return blocked(testCase, BLOCK_NOT_MEASURED,
            "Performance execution requires an approved performance channel; notMeasured");
      }
      if (isNativeMobile(testCase) && channel == null) {
         return blocked(testCase, BLOCK_DEFERRED_MOBILE,
            "Native mobile is deferred; a desktop Web channel is not a substitute");
      }
      if ("blocked".equals(candidate)) {
         return blocked(testCase, BLOCK_CANDIDATE_BLOCKED,
            "The approved case is marked automation.candidate=blocked and must not be automated");
      }
      if ("no".equals(candidate)) {
         return blocked(testCase, BLOCK_CANDIDATE_NO,
            "The approved case is marked automation.candidate=no and must not be automated");
      }
      if (!candidateEligible) {
         return blocked(testCase, BLOCK_CANDIDATE_NOT_YES,
            "Automation requires the explicit approved automation.candidate=yes value, not '"
               + candidate + "'");
      }
      return blocked(testCase, BLOCK_UNKNOWN_CHANNEL,
         "No automation channel supports protocol '" + testCase.metadataText("protocol")
            + "' and surface '" + testCase.metadataText("surface") + "'");
   }

   private AutomationChannel eligibleChannel(CanonicalCase testCase) {
      boolean performance = isPerformance(testCase);
      boolean nativeMobile = isNativeMobile(testCase);
      for (AutomationChannel channel : channels) {
         if (performance && !PERFORMANCE_CHANNEL_ID.equals(channel.id())) {
            continue;
         }
         if (nativeMobile && !NATIVE_MOBILE_CHANNEL_ID.equals(channel.id())) {
            continue;
         }
         if (channel.supports(testCase)) {
            return channel;
         }
      }
      return null;
   }

   private static ChannelAssignment blocked(CanonicalCase testCase, String reason,
                                            String limitation) {
      return ChannelAssignment.blocked(testCase, reason,
         AutomationManifest.notImplemented(testCase, limitation));
   }

   private static boolean isPerformance(CanonicalCase testCase) {
      return "performance".equals(lower(testCase.metadataText("caseType")))
         || "performance".equals(lower(automationLayer(testCase)));
   }

   private static boolean isNativeMobile(CanonicalCase testCase) {
      return MOBILE_PROTOCOLS.contains(lower(testCase.metadataText("protocol")))
         || MOBILE_SURFACES.contains(lower(testCase.metadataText("surface")))
         || MOBILE_SURFACES.contains(lower(automationLayer(testCase)));
   }

   private static String automationLayer(CanonicalCase testCase) {
      Object layer = testCase.metadataMap("automation").get("layer");
      return layer instanceof String text ? text : "";
   }

   private static String automationCandidate(CanonicalCase testCase) {
      Object candidate = testCase.metadataMap("automation").get("candidate");
      return candidate instanceof String text ? text : "";
   }

   private static String lower(String value) {
      return value == null ? "" : value.toLowerCase(Locale.ROOT);
   }
}
