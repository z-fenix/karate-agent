package io.karatelabs.ext.testflow.execution;

import io.karatelabs.common.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Channel-owned formal observation for a real local REST runner execution.
 *
 * <p>The adapter is constructed inside the trusted production boundary with the exact expected
 * source digest, approved-case digest and authorized environment. It never copies request target
 * or provider metadata. It reads the runner's persisted event stream and requires the feature
 * {@code sourceHash} to equal the exact expected source digest, then extracts the actual HTTP
 * exchange recorded by the runner (request URL/method and response status). No recorded exchange,
 * a source hash mismatch, or a host outside the authorized range fails closed as
 * {@link RunObservation#unsupported()}.</p>
 */
final class RunnerFormalObservationAdapter implements RunObservation.Adapter {

   private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
   private static final Set<String> METHODS = Set.of(
      "GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");

   private final Path projectRoot;
   private final String expectedSourceDigest;
   private final String approvedCaseDigest;
   private final String environment;
   private final String provider;
   private final List<String> allowedHosts;
   private final List<String> allowedProtocols;
   private final String expectedUrl;
   private final String origin;
   private final String mode;

   RunnerFormalObservationAdapter(Path projectRoot, String expectedSourceDigest,
                                  String approvedCaseDigest, String environment,
                                  String provider, List<String> allowedHosts,
                                  List<String> allowedProtocols, String expectedUrl) {
      this(projectRoot, expectedSourceDigest, approvedCaseDigest, environment, provider,
         allowedHosts, allowedProtocols, expectedUrl, RunEvidence.ORIGIN_FORMAL,
         SuiteRequest.MODE_FORMAL);
   }

   RunnerFormalObservationAdapter(Path projectRoot, String expectedSourceDigest,
                                  String approvedCaseDigest, String environment,
                                  String provider, List<String> allowedHosts,
                                  List<String> allowedProtocols, String expectedUrl,
                                  String origin, String mode) {
      this.projectRoot = Objects.requireNonNull(projectRoot, "projectRoot");
      this.expectedSourceDigest = expectedSourceDigest == null ? "" : expectedSourceDigest;
      this.approvedCaseDigest = approvedCaseDigest == null ? "" : approvedCaseDigest;
      this.environment = environment == null ? "" : environment;
      this.provider = provider == null ? "" : provider;
      this.allowedHosts = List.copyOf(Objects.requireNonNull(allowedHosts, "allowedHosts"));
      this.allowedProtocols =
         List.copyOf(Objects.requireNonNull(allowedProtocols, "allowedProtocols"));
      this.expectedUrl = expectedUrl == null ? "" : expectedUrl;
      this.origin = origin == null ? "" : origin;
      this.mode = mode == null ? "" : mode;
   }

   @Override
   public RunObservation observe(SuiteRequest request, String runId, String sourceDigest) {
      if (expectedSourceDigest.isBlank() || !expectedSourceDigest.equals(sourceDigest)) {
         return RunObservation.unsupported();
      }
      Path events = projectRoot.resolve("runs").resolve(runId)
         .resolve("karate-json").resolve("karate-events.jsonl");
      if (!Files.isRegularFile(events)) {
         return RunObservation.unsupported();
      }
      Exchange exchange;
      try {
         exchange = exchange(events);
      } catch (RuntimeException e) {
         return RunObservation.unsupported();
      }
      if (exchange == null || exchange.url().isBlank()) {
         return RunObservation.unsupported();
      }
      if (!expectedUrl.isBlank() && !expectedUrl.equals(exchange.url())) {
         return RunObservation.unsupported();
      }
      if (!allowed(exchange.url())) {
         return RunObservation.unsupported();
      }
      return RunObservation.observed(origin, mode, approvedCaseDigest, exchange.url(),
         provider, environment, true, exchange.url(), true);
   }

   private boolean allowed(String url) {
      java.net.URI uri;
      try {
         uri = java.net.URI.create(url);
      } catch (RuntimeException e) {
         return false;
      }
      if (!allowedHosts.isEmpty()) {
         String host = uri.getHost() == null ? "" : uri.getHost();
         boolean hostAllowed = false;
         for (String allowed : allowedHosts) {
            if (allowed != null && !allowed.isBlank() && allowed.equalsIgnoreCase(host)) {
               hostAllowed = true;
               break;
            }
         }
         if (!hostAllowed) {
            return false;
         }
      }
      if (!allowedProtocols.isEmpty()) {
         String protocol = uri.getScheme() == null ? ""
            : uri.getScheme().toLowerCase(java.util.Locale.ROOT);
         boolean protocolAllowed = false;
         for (String allowed : allowedProtocols) {
            if (allowed != null && !allowed.isBlank() && allowed.equalsIgnoreCase(protocol)) {
               protocolAllowed = true;
               break;
            }
         }
         if (!protocolAllowed) {
            return false;
         }
      }
      return true;
   }

   /**
    * Returns the single complete HTTP exchange recorded by the FEATURE_EXIT whose source hash
    * equals the exact expected source bytes. Zero or multiple exchanges fail closed.
    */
   private Exchange exchange(Path events) {
      List<String> lines;
      try {
         lines = Files.readAllLines(events, StandardCharsets.UTF_8);
      } catch (IOException e) {
         return null;
      }
      List<String> urls = new java.util.ArrayList<>();
      boolean matchedSource = false;
      for (String line : lines) {
         if (line.isBlank() || !line.contains("\"FEATURE_EXIT\"")) {
            continue;
         }
         Object parsed;
         try {
            parsed = Json.parseStrict(line);
         } catch (RuntimeException e) {
            continue;
         }
         if (!(parsed instanceof Map<?, ?> event)
            || !"FEATURE_EXIT".equals(text(event.get("type")))
            || !(event.get("data") instanceof Map<?, ?> data)
            || !(data.get("scenarioResults") instanceof List<?> scenarios)) {
            continue;
         }
         String sourceHash = text(data.get("sourceHash"));
         if (!DIGEST.matcher(sourceHash).matches()
            || !sourceHash.equals(expectedSourceDigest)) {
            continue;
         }
         matchedSource = true;
         collectExchanges(scenarios, urls);
      }
      if (!matchedSource || urls.size() != 1) {
         return null;
      }
      return new Exchange(urls.get(0));
   }

   private static void collectExchanges(List<?> scenarios, List<String> urls) {
      for (Object value : scenarios) {
         if (!(value instanceof Map<?, ?> scenario) || truth(scenario.get("skipped"))) {
            continue;
         }
         if (!(scenario.get("stepResults") instanceof List<?> steps)) {
            continue;
         }
         for (Object stepValue : steps) {
            if (!(stepValue instanceof Map<?, ?> step)
               || !(step.get("embeds") instanceof List<?> embeds)) {
               continue;
            }
            for (Object embedValue : embeds) {
               if (!(embedValue instanceof Map<?, ?> embed)
                  || !"http-exchange".equals(text(embed.get("name")))
                  || !(embed.get("parts") instanceof List<?> parts)) {
                  continue;
               }
               for (Object partValue : parts) {
                  if (!(partValue instanceof Map<?, ?> part)) {
                     continue;
                  }
                  Map<String, Object> exchange = decode(text(part.get("data")));
                  if (exchange == null) {
                     continue;
                  }
                  Map<String, Object> request = map(exchange.get("request"));
                  Map<String, Object> response = map(exchange.get("response"));
                  String url = text(request.get("url"));
                  String method = text(request.get("method")).toUpperCase(java.util.Locale.ROOT);
                  if (!url.isBlank() && METHODS.contains(method) && !response.isEmpty()) {
                     urls.add(url);
                  }
               }
            }
         }
      }
   }

   private static Map<String, Object> decode(String base64) {
      if (base64 == null || base64.isBlank()) {
         return null;
      }
      try {
         byte[] bytes = Base64.getDecoder().decode(base64);
         Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
         if (parsed instanceof Map<?, ?> map) {
            Map<String, Object> copy = new java.util.LinkedHashMap<>();
            map.forEach((key, value) -> copy.put(String.valueOf(key), value));
            return copy;
         }
      } catch (RuntimeException ignored) {
         // A malformed embed is not observation proof.
      }
      return null;
   }

   private static Map<String, Object> map(Object value) {
      Map<String, Object> copy = new java.util.LinkedHashMap<>();
      if (value instanceof Map<?, ?> map) {
         map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      }
      return copy;
   }

   private static boolean truth(Object value) {
      return Boolean.TRUE.equals(value)
         || (value instanceof String text && "true".equalsIgnoreCase(text.trim()));
   }

   private static String text(Object value) {
      return value == null ? "" : String.valueOf(value);
   }

   private record Exchange(String url) {
   }
}
