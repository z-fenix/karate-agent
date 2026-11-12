package io.karatelabs.ext.testflow.skills;

import io.karatelabs.ext.agent.llm.SecretRedactor;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** Literal, confined test-harness configuration. Never searches environment, parents or registries. */
final class ControlledEvaluationConfig {
   static final String ENDPOINT = "https://api.deepseek.com/anthropic/v1/messages";
   static final String MODEL = "deepseek-flash";
   private final URI endpoint;
   private final String secret;
   private final boolean loopback;
   private final SecretRedactor redactor;

   private ControlledEvaluationConfig(URI endpoint, String secret, boolean loopback) {
      this.endpoint = endpoint; this.secret = secret; this.loopback = loopback;
      redactor = new SecretRedactor(() -> Map.of("ANTHROPIC_API_KEY", secret));
   }

   static ControlledEvaluationConfig load(Path root, String relative) {
      try {
         Path path = BehaviorScenarioRunner.confined(root, relative);
         require(Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && Files.size(path) <= 16384);
         byte[] bytes;
         try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) { bytes = input.readNBytes(16385); }
         require(bytes.length <= 16384);
         String source = StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
         Map<String, String> values = new LinkedHashMap<>();
         Set<String> credentials = Set.of("ANTHROPIC_API_KEY", "OPENAI_API_KEY", "OPENROUTER_API_KEY", "OLLAMA_API_KEY");
         Set<String> allowed = Set.of("ANTHROPIC_API_KEY", "OPENAI_API_KEY", "OPENROUTER_API_KEY", "OLLAMA_API_KEY",
            "KARATE_LLM_MODEL", "KARATE_LLM_ENDPOINT");
         for (String line : source.split("\\r?\\n", -1)) {
            if (line.isBlank() || line.stripLeading().startsWith("#")) continue;
            require(line.matches("[A-Z_][A-Z0-9_]*=.*"));
            int equals = line.indexOf('='); String name = line.substring(0, equals), value = line.substring(equals + 1);
            require(allowed.contains(name) && !values.containsKey(name));
            if (value.startsWith("\"") || value.startsWith("'")) {
               require(value.length() >= 2 && value.charAt(value.length() - 1) == value.charAt(0));
               value = value.substring(1, value.length() - 1);
            }
            // No expansion, escapes, comments, shell metacharacters, whitespace or ambiguous quoting.
            require(value.length() <= 4096 && (value.isEmpty() ? credentials.contains(name) : value.matches("[A-Za-z0-9_./:+,=@%!?~-]+")));
            values.put(name, value);
         }
         // Validate the complete non-secret scope and conflicting credentials before resolving the selected reference.
         for (String credential : credentials) if (!credential.equals("ANTHROPIC_API_KEY")) require(values.getOrDefault(credential, "").isEmpty());
         require(MODEL.equals(values.get("KARATE_LLM_MODEL")));
         String endpoint = values.get("KARATE_LLM_ENDPOINT");
         require(endpoint != null && Set.of("https://api.deepseek.com/anthropic", "https://api.deepseek.com/anthropic/", ENDPOINT).contains(endpoint));
         String secret = values.get("ANTHROPIC_API_KEY");
         require(secret != null && secret.length() >= 16 && secret.matches("[A-Za-z0-9_.~-]+"));
         return new ControlledEvaluationConfig(URI.create(ENDPOINT), secret, false);
      } catch (Exception e) {
         // Do not chain parser/URI/path errors containing caller-supplied config or secrets.
         throw new IllegalArgumentException("invalid confined literal evaluation configuration");
      }
   }

   /** Owned server seam, structurally distinct provenance. Cannot select an external service. */
   static ControlledEvaluationConfig loopback(int port) {
      require(port > 0 && port <= 65535);
      return new ControlledEvaluationConfig(URI.create("http://127.0.0.1:" + port + "/anthropic/v1/messages"),
         "FakeKey-OnlyForLoopback123", true);
   }

   URI endpoint() { return endpoint; }
   String secret() { return secret; }
   boolean isLoopback() { return loopback; }
   SecretRedactor redactor() { return redactor; }
   Map<String, Object> identity() {
      return Map.of("service", loopback ? "owned-loopback" : "deepseek", "wireProtocol", "anthropic-compatible",
         "clientEnum", "ANTHROPIC", "model", MODEL, "endpoint", endpoint.toString(),
         "maxTokens", 2048, "maxRequests", 276, "maxRequestsPerSlot", 3, "deadlineMillis", 60000);
   }
   private static void require(boolean ok) { if (!ok) throw new IllegalArgumentException("invalid evaluation configuration"); }
}
