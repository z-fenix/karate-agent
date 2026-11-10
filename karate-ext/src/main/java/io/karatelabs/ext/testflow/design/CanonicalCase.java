package io.karatelabs.ext.testflow.design;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Immutable canonical test case shared by design, audit, grouping and every export.
 *
 * <p>The first seven fields are the definition; {@code executionResult} is an independent
 * execution projection. {@code caseSet} is either {@code formal} or {@code candidate}; candidate
 * cases carry a nonempty {@code gap}. {@code metadata} is deeply frozen so a caller cannot mutate
 * evidence, tracing or automation data after validation.</p>
 */
public record CanonicalCase(
   String caseId,
   String module,
   String title,
   String preconditions,
   String steps,
   String expectedResult,
   String priority,
   String executionResult,
   String caseSet,
   String gap,
   Map<String, Object> metadata
) {

   public static final String FORMAL = "formal";
   public static final String CANDIDATE = "candidate";

   public CanonicalCase {
      caseId = required("caseId", caseId);
      module = required("module", module);
      title = required("title", title);
      preconditions = required("preconditions", preconditions);
      steps = required("steps", steps);
      expectedResult = required("expectedResult", expectedResult);
      priority = required("priority", priority);
      executionResult = required("executionResult", executionResult);
      caseSet = required("caseSet", caseSet);
      metadata = freezeMap(Objects.requireNonNull(metadata, "metadata"));
   }

   public boolean formal() {
      return FORMAL.equals(caseSet);
   }

   public boolean candidate() {
      return CANDIDATE.equals(caseSet);
   }

   public String metadataText(String key) {
      Object value = metadata.get(key);
      return value instanceof String text ? text : "";
   }

   public List<String> metadataStrings(String key) {
      Object value = metadata.get(key);
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<String> result = new ArrayList<>();
      for (Object item : list) {
         if (item instanceof String text) {
            result.add(text);
         }
      }
      return List.copyOf(result);
   }

   public Map<String, Object> metadataMap(String key) {
      Object value = metadata.get(key);
      if (!(value instanceof Map<?, ?> map)) {
         return Map.of();
      }
      Map<String, Object> result = new LinkedHashMap<>();
      for (Map.Entry<?, ?> entry : map.entrySet()) {
         result.put(String.valueOf(entry.getKey()), entry.getValue());
      }
      return Collections.unmodifiableMap(result);
   }

   private static String required(String name, String value) {
      return Objects.requireNonNull(value, name);
   }

   private static Map<String, Object> freezeMap(Map<String, Object> input) {
      Map<String, Object> copy = new LinkedHashMap<>();
      for (Map.Entry<String, Object> entry : input.entrySet()) {
         copy.put(Objects.requireNonNull(entry.getKey(), "metadata key"),
            freeze(entry.getValue()));
      }
      return Collections.unmodifiableMap(copy);
   }

   private static Object freeze(Object value) {
      if (value instanceof Map<?, ?> map) {
         Map<String, Object> copy = new LinkedHashMap<>();
         for (Map.Entry<?, ?> entry : map.entrySet()) {
            copy.put(String.valueOf(entry.getKey()), freeze(entry.getValue()));
         }
         return Collections.unmodifiableMap(copy);
      }
      if (value instanceof List<?> list) {
         List<Object> copy = new ArrayList<>();
         for (Object item : list) {
            copy.add(freeze(item));
         }
         return Collections.unmodifiableList(copy);
      }
      return value;
   }
}
