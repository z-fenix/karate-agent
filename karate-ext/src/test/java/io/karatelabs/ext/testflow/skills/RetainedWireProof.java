package io.karatelabs.ext.testflow.skills;

import io.karatelabs.ext.agent.llm.SecretRedactor;
import io.karatelabs.ext.common.Sha256;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import tools.jackson.core.JsonToken;

/** V23 proof for redacted integer usage counters. All other observed wire bytes must match exactly. */
final class RetainedWireProof {
   private static final Set<String> COUNTERS = Set.of("thinking_tokens", "safety_tokens");
   private static final String POINTER = "/usage/output_tokens_details/";
   private static final String MASK = "\"" + SecretRedactor.MASKED_TOKEN + "\"";
   // Match String.lines() in the SSE decoder: only CR, LF and CRLF delimit events.
   private static final Pattern DATA = Pattern.compile("(?:\\A|(?<=[\\r\\n]))data:([^\\r\\n]*)");

   enum Format {
      ORIGINAL_WIRE_V1, MASKED_COUNTERS_V2;

      Map<String, Object> observedFields(String raw, String retained) {
         return switch (this) {
            case ORIGINAL_WIRE_V1 -> Map.of();
            case MASKED_COUNTERS_V2 -> Map.of("maskedUsageCounters", capture(raw, retained));
         };
      }

      Map<String, Object> retainedFields(String retained) {
         return switch (this) {
            case ORIGINAL_WIRE_V1 -> Map.of("wireResponse", retained);
            case MASKED_COUNTERS_V2 -> Map.of("wireResponse", retained, "retainedWireResponseDigest", Sha256.a(retained));
         };
      }

      String originalWire(Map<String, Object> receipt, String retained) {
         return switch (this) {
            case ORIGINAL_WIRE_V1 -> {
               require(!receipt.containsKey("maskedUsageCounters") && !receipt.containsKey("retainedWireResponseDigest"));
               yield retained;
            }
            case MASKED_COUNTERS_V2 -> verify(receipt, retained);
         };
      }
   }

   private RetainedWireProof() {}

   static Map<String, Object> capture(String raw, String retained) {
      if (raw.equals(retained)) return Map.of();
      var counters = new LinkedHashMap<String, Object>();
      for (String line : raw.lines().toList()) {
         if (!line.startsWith("data:")) continue;
         var event = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(line.substring(5)));
         if (!"message_delta".equals(event.get("type"))) continue;
         var usage = BehaviorScenarioRunner.object(event.get("usage"));
         if (usage.get("output_tokens_details") instanceof Map<?, ?> details) {
            for (String name : COUNTERS) {
               if (details.get(name) instanceof Integer count && count >= 0 && count <= 2048) counters.put(name, count);
            }
         }
      }
      var used = new LinkedHashMap<String, Object>();
      String rebuilt = rebuild(retained, counters, used);
      require(raw.equals(rebuilt));
      return Map.copyOf(used);
   }

   static String verify(Map<String, Object> receipt, String retained) {
      require(Sha256.a(retained).equals(receipt.get("retainedWireResponseDigest")));
      var counters = BehaviorScenarioRunner.object(receipt.get("maskedUsageCounters"));
      var used = new LinkedHashMap<String, Object>();
      String original = counters.isEmpty() ? retained : rebuild(retained, counters, used);
      require(used.equals(counters));
      byte[] bytes = original.getBytes(StandardCharsets.UTF_8);
      String digest = Sha256.a(bytes);
      require(digest.equals(receipt.get("wireBytesDigest")) && digest.equals(receipt.get("wireResponseDigest"))
         && Integer.valueOf(bytes.length).equals(receipt.get("wireBytes")) && Integer.valueOf(bytes.length).equals(receipt.get("wireBytesReceived")));
      return original;
   }

   private static String rebuild(String retained, Map<String, Object> counters, Map<String, Object> used) {
      var original = new StringBuilder(retained.length());
      var lines = DATA.matcher(retained);
      int cursor = 0;
      while (lines.find()) {
         String json = lines.group(1);
         if (!json.contains(MASK)) continue;
         var event = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(json));
         if (!"message_delta".equals(event.get("type"))) continue;
         try (var parser = BehaviorScenarioRunner.JSON.createParser(json)) {
            while (parser.nextToken() != null) {
               if (parser.currentToken() != JsonToken.VALUE_STRING || !SecretRedactor.MASKED_TOKEN.equals(parser.getString())) continue;
               String name = parser.currentName();
               if (name == null || !COUNTERS.contains(name) || !(POINTER + name).equals(parser.streamReadContext().pathAsPointer().toString())) continue;
               Object value = counters.get(name);
               require(value instanceof Integer count && count >= 0 && count <= 2048 && used.putIfAbsent(name, count) == null);
               int position = lines.start(1) + Math.toIntExact(parser.currentTokenLocation().getCharOffset());
               require(retained.startsWith(MASK, position));
               original.append(retained, cursor, position).append(value);
               cursor = position + MASK.length();
            }
         }
      }
      return original.append(retained, cursor, retained.length()).toString();
   }

   private static void require(boolean condition) {
      if (!condition) throw new IllegalArgumentException("retained SSE does not reproduce the observed wire bytes");
   }
}
