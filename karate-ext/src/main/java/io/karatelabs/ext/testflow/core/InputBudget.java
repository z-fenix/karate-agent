package io.karatelabs.ext.testflow.core;

import java.util.*;

/** Pre-materialization budget for inert JSON-shaped data, including cyclic/deep container rejection. */
public final class InputBudget {
   private static final Set<Class<?>> NUMBERS = Set.of(Byte.class, Short.class, Integer.class, Long.class,
      Float.class, Double.class, java.math.BigInteger.class, java.math.BigDecimal.class);
   private InputBudget() { }
   public static void check(Object value, ArtifactLimits limits) {
      new Counter(limits).visit(value, 0);
   }
   public static Object parseJson(byte[] bytes, ArtifactLimits limits) {
      if (bytes.length > limits.maxStageOutputBytes()) throw new IllegalArgumentException("JSON input byte limit");
      var factory = tools.jackson.core.json.JsonFactory.builder()
         .enable(tools.jackson.core.StreamReadFeature.STRICT_DUPLICATE_DETECTION)
         .streamReadConstraints(tools.jackson.core.StreamReadConstraints.builder().maxNestingDepth(64)
            .maxTokenCount((long) limits.maxFiles() * 32).maxStringLength((int) limits.maxStageOutputBytes()).build()).build();
      try (var parser = factory.createParser(bytes)) {
         while (parser.nextToken() != null) { /* Streaming count/depth/duplicates before tree allocation. */ }
      } catch (RuntimeException e) { throw new IllegalArgumentException("JSON input is malformed or exceeds structural limits", e); }
      return io.karatelabs.common.Json.parseStrict(new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
   }

   private static final class Counter {
      private final ArtifactLimits limits;
      private final Set<Object> active = Collections.newSetFromMap(new IdentityHashMap<>());
      private long bytes, nodes;
      Counter(ArtifactLimits limits) { this.limits = limits; }
      void add(long count) {
         bytes += count;
         if (bytes > limits.maxStageOutputBytes()) throw new IllegalArgumentException("input exceeds configured byte limit");
      }
      void visit(Object value, int depth) {
         if (depth > 64 || ++nodes > (long) limits.maxFiles() * 32)
            throw new IllegalArgumentException("input exceeds structural depth/count limit");
         if (value instanceof Number && !NUMBERS.contains(value.getClass()))
            throw new IllegalArgumentException("input numeric values must have exact trusted immutable classes");
         if (value instanceof String text) {
            add(2);
            for (int index=0;index<text.length();) {
               int cp = text.codePointAt(index); index += Character.charCount(cp);
               add(cp < 32 ? 6 : cp == '"' || cp == '\\' ? 2 : cp < 128 ? 1 : cp < 2048 ? 2 : cp < 65536 ? 3 : 4);
            }
         } else if (value instanceof Map<?, ?> map) {
            if (map.size() > limits.maxFiles() || !active.add(map)) throw new IllegalArgumentException("input container count/cycle limit");
            add(2);
            for (var entry : map.entrySet()) {
               if (!(entry.getKey() instanceof String key)) throw new IllegalArgumentException("input keys must be strings");
               if ((key.equals("attachments") || key.equals("evidenceRefs")) && entry.getValue() instanceof List<?> refs
                  && refs.size() > limits.maxAttachments()) throw new IllegalArgumentException("input attachment count limit");
               visit(entry.getKey(), depth+1); add(2); visit(entry.getValue(), depth+1);
            }
            active.remove(map);
         } else if (value instanceof List<?> list) {
            if (list.size() > limits.maxFiles() || !active.add(list)) throw new IllegalArgumentException("input container count/cycle limit");
            add(2);
            for (Object item : list) { add(1); visit(item, depth+1); }
            active.remove(list);
         } else if (value instanceof java.math.BigInteger integer) {
            add((long) integer.bitLength() * 30103 / 100000 + 2);
         } else if (value instanceof java.math.BigDecimal decimal) {
            add((long) decimal.unscaledValue().bitLength() * 30103 / 100000 + 18);
         } else if (value instanceof Byte || value instanceof Short || value instanceof Integer || value instanceof Long) {
            add(value.toString().length());
         } else if (value instanceof Double number && Double.isFinite(number)) {
            add(number.toString().length());
         } else if (value instanceof Float number && Float.isFinite(number)) {
            add(number.toString().length());
         } else if (value == null || value instanceof Boolean) add(5);
         else throw new IllegalArgumentException("input must contain inert JSON values");
      }
   }
}
