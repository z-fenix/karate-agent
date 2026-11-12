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
final class RunnerFormalObservationAdapter implements RunObservation.Adapter, io.karatelabs.core.RunListener {

   private io.karatelabs.core.Suite nativeSuite;
   private io.karatelabs.core.ScenarioRuntime attemptedRuntime;
   private String attemptedUrl = "", attemptedMethod = "", nativeSource = "", scenarioId = "", clientClass = "";
   private int stepLine, attempts, responses, errors;
   private boolean exited, invalid;
   private final List<String> causeTypes = new java.util.ArrayList<>();
   private final List<String> sequence = new java.util.ArrayList<>();
   private Map<String, Object> approvalBinding = Map.of();

   void bindApproval(io.karatelabs.ext.testflow.core.Workspace workspace) {
      var approvals = new io.karatelabs.ext.testflow.core.ApprovalService(workspace.projectRoot());
      var approval = approvals.casesApproval(workspace.flowId());
      if (approval == null || !approvals.isCurrentCasesReadOnly(approval)) throw new SecurityException("native capture requires current R/T");
      var snapshot = io.karatelabs.ext.testflow.automation.ApprovedAuthoring.snapshot(workspace, approval);
      approvalBinding = Map.of("flowId", workspace.flowId(), "approvalId", approval.approvalId(),
         "approvalSnapshot", approval.snapshot().sha256(), "selectedCaseIds", snapshot.get("selectedCaseIds"));
   }


   @Override public synchronized boolean onEvent(io.karatelabs.core.RunEvent event) {
      if (exited) { invalid = true; return true; } // A capture is scoped to exactly one native Suite.
      if (event instanceof io.karatelabs.core.SuiteRunEvent e && e.getType() == io.karatelabs.core.RunEventType.SUITE_ENTER) {
         if (nativeSuite != null) invalid = true;
         nativeSuite = e.source();
      } else if (event instanceof io.karatelabs.core.HttpRunEvent e) {
         if (e.scenarioRuntime().getFeatureRuntime().getSuite() != nativeSuite) invalid = true;
         if (e.getType() == io.karatelabs.core.RunEventType.HTTP_ENTER) {
            // HTTP_ENTER precedes the actual client invocation. Enforce this on every ordinary
            // TestFlow REST request (including saved source and authoring validation), rather
            // than trusting a template or inspecting a redirected response after the hop.
            // configure() immediately applies the setting to this scenario's native client.
            e.scenarioRuntime().configure("followRedirects", false);
            attempts++;
            attemptedRuntime = e.scenarioRuntime(); attemptedUrl = e.request().getUrlAndPath();
            attemptedMethod = e.request().getMethod(); stepLine = e.getCurrentStep().getLine();
            clientClass = e.scenarioRuntime().getHttp().getClient().getClass().getName();
            scenarioId = attemptedRuntime.getScenario().getTagsEffective().stream().map(t -> t.getText())
               .filter(t -> t.startsWith("scenario=")).map(t -> t.substring(9)).findFirst().orElse("");
            sequence.add("HTTP_ENTER");
         } else { responses++; sequence.add("HTTP_EXIT"); }
      } else if (event instanceof io.karatelabs.core.ErrorRunEvent e) {
         errors++;
         if (attemptedRuntime != e.scenarioRuntime() || e.scenarioRuntime().getCurrentStep().getLine() != stepLine) invalid = true;
         Throwable cause = e.error();
         for (int depth = 0; cause != null && depth < 8; depth++, cause = cause.getCause()) causeTypes.add(cause.getClass().getName());
         if (cause != null) invalid = true; // Truncated/cyclic chains cannot hide a contradictory cause.
         sequence.add("ERROR");
      } else if (event instanceof io.karatelabs.core.FeatureRunEvent e && e.getType() == io.karatelabs.core.RunEventType.FEATURE_EXIT) {
         if (e.source().getSuite() != nativeSuite || !nativeSource.isBlank()) invalid = true;
         nativeSource = String.valueOf(e.result().toJson().get("sourceHash")); sequence.add("FEATURE_EXIT");
      } else if (event instanceof io.karatelabs.core.SuiteRunEvent e && e.getType() == io.karatelabs.core.RunEventType.SUITE_EXIT) {
         exited = e.source() == nativeSuite; sequence.add("SUITE_EXIT");
      }
      return true;
   }

   synchronized Map<String, Object> transportReceipt(SuiteRequest request, String runId, byte[] source) {
      if (attempts == 0 || io.karatelabs.ext.testflow.automation.ChannelContext.containsRawSecret(attemptedUrl)) return Map.of();
      java.net.URI target;
      try { target = java.net.URI.create(attemptedUrl); } catch (RuntimeException invalidTarget) { return Map.of(); }
      if (target.getUserInfo() != null) return Map.of();
      var parsed = ProductionFormalRunner.parseRequests(source);
      boolean exact = !parsed.unresolved() && parsed.requests().size() == 1
         && parsed.requests().getFirst().url().equals(attemptedUrl) && parsed.requests().getFirst().method().equals(attemptedMethod);
      boolean refused = connectionRefusedCause(causeTypes);
      boolean supported = !invalid && exited && attempts == 1 && responses == 0 && errors == 1 && exact
         && nativeSource.equals(expectedSourceDigest) && allowed(attemptedUrl) && refused && !scenarioId.isBlank()
         && "io.karatelabs.http.ApacheHttpClient".equals(clientClass)
         && Set.of("127.0.0.1", "localhost", "[::1]", "::1").contains(target.getHost())
         && (expectedUrl.isBlank() || expectedUrl.equals(attemptedUrl))
         && sequence.equals(List.of("HTTP_ENTER", "ERROR", "FEATURE_EXIT", "SUITE_EXIT"));
      Map<String, Object> receipt = new java.util.LinkedHashMap<>(approvalBinding);
      receipt.put("schema", "karate-test-flow-native-transport/v1"); receipt.put("runId", runId);
      receipt.put("condition", supported ? "connection-refused" : "unsupported");
      receipt.put("purpose", request.origin()); receipt.put("caseId", request.caseId());
      receipt.put("sourceDigest", nativeSource); receipt.put("approvedCaseDigest", approvedCaseDigest);
      receipt.put("configVersion", request.configVersion()); receipt.put("environment", environment);
      receipt.put("provider", provider); receipt.put("httpClientClass", clientClass); receipt.put("url", attemptedUrl); receipt.put("method", attemptedMethod);
      receipt.put("scenarioId", scenarioId); receipt.put("stepLine", stepLine); receipt.put("causeTypes", List.copyOf(causeTypes));
      receipt.put("sequence", List.copyOf(sequence)); receipt.put("businessObserved", false);
      return receipt;
   }

   /** Only the complete typed native shape actually supported by this bounded producer. */
   static boolean connectionRefusedCause(List<String> types) {
      return types.equals(List.of("java.lang.RuntimeException", "org.apache.hc.client5.http.HttpHostConnectException"));
   }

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
