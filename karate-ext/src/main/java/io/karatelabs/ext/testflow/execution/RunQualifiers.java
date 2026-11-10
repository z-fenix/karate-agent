package io.karatelabs.ext.testflow.execution;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * One shared normalization of mock/model/oracle evidence qualifiers.
 *
 * <p>Task 4 technical validation, diagnosis and repair completion must agree on what counts as a
 * qualified (non-real-provider) run. Both the boolean form
 * ({@code {"mockOnly": true}}) and the string forms
 * ({@code {"mockOnly": "true"}} / {@code {"evidenceQualifier": "modelOnly"}}) are qualifiers.
 * The returned value is the canonical key, or {@code ""} when the evidence is unqualified.</p>
 */
public final class RunQualifiers {

   public static final List<String> KEYS = List.of("mockOnly", "oracleOnly", "modelOnly");

   private RunQualifiers() {
   }

   public static String qualifier(Map<String, Object> attributes) {
      Objects.requireNonNull(attributes, "attributes");
      for (String key : KEYS) {
         Object value = attributes.get(key);
         if (Boolean.TRUE.equals(value)
            || (value instanceof String text && "true".equalsIgnoreCase(text.trim()))) {
            return key;
         }
      }
      Object declared = attributes.get("evidenceQualifier");
      if (declared instanceof String text && !text.isBlank()) {
         String normalized = text.trim();
         for (String key : KEYS) {
            if (key.equalsIgnoreCase(normalized)) {
               return key;
            }
         }
      }
      return "";
   }
}
