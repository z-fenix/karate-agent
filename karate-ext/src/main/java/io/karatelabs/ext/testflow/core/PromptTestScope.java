package io.karatelabs.ext.testflow.core;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Optional T-approval Prompt-test scope: audited sample matrix, provider/model, independent run
 * count and budget. It is part of the canonical T definition and therefore of the T approval
 * digest, and the T snapshot's nested {@code requirementsApproval} still binds the exact R identity.
 */
public record PromptTestScope(
   List<String> sampleMatrix,
   String provider,
   String model,
   int independentRuns,
   long budget
) {

   public PromptTestScope {
      sampleMatrix = sampleMatrix == null ? List.of() : List.copyOf(sampleMatrix);
      if (independentRuns < 0) {
         throw new IllegalArgumentException("independentRuns must not be negative");
      }
      if (budget < 0) {
         throw new IllegalArgumentException("budget must not be negative");
      }
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("sampleMatrix", sampleMatrix);
      value.put("provider", provider);
      value.put("model", model);
      value.put("independentRuns", independentRuns);
      value.put("budget", budget);
      return value;
   }

   public static PromptTestScope fromMap(Object raw) {
      if (!(raw instanceof Map<?, ?> map)) {
         return null;
      }
      List<String> matrix = new ArrayList<>();
      Object rawMatrix = map.get("sampleMatrix");
      if (rawMatrix instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof String text) {
               matrix.add(text);
            }
         }
      }
      return new PromptTestScope(matrix, string(map.get("provider")),
         string(map.get("model")), intValue(map.get("independentRuns")),
         longValue(map.get("budget")));
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static int intValue(Object value) {
      return value instanceof Number number ? number.intValue() : 0;
   }

   private static long longValue(Object value) {
      return value instanceof Number number ? number.longValue() : 0L;
   }
}
