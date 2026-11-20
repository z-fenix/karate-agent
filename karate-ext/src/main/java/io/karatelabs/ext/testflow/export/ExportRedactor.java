package io.karatelabs.ext.testflow.export;

import io.karatelabs.ext.testflow.bug.BugDraftService;
import java.util.*;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;

/** Owning-host presentation policy. Never apply it to canonical/native evidence bytes. */
public final class ExportRedactor {
   private static final Pattern REFERENCES = Pattern.compile("secret://[A-Za-z0-9._~:/@+-]+");
   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private final UnaryOperator<String> configured;

   public ExportRedactor(UnaryOperator<String> configured) {
      this.configured = Objects.requireNonNull(configured, "configured redactor");
   }

   public String text(String value) {
      if (value == null) return null;
      var refs = REFERENCES.matcher(value);
      StringBuilder out = new StringBuilder(); int start = 0;
      while (refs.find()) {
         out.append(BugDraftService.redact(configured.apply(value.substring(start,refs.start()))));
         out.append(refs.group()); start = refs.end();
      }
      return out.append(BugDraftService.redact(configured.apply(value.substring(start)))).toString();
   }

   /** Checks the configured masking policy without applying generic text heuristics. */
   public boolean hasConfiguredSecret(String value) {
      return value != null && !value.equals(configured.apply(value));
   }

   public Object value(Object value) {
      if (value instanceof String text) return text(text);
      if (value instanceof Map<?,?> map) {
         Map<String,Object> copy = new LinkedHashMap<>();
         map.forEach((key,item) -> copy.put(text(String.valueOf(key)),value(item)));
         return copy;
      }
      if (value instanceof List<?> list) return list.stream().map(this::value).toList();
      return value;
   }

   /** Internal immutable presentation records are copied before format-specific escaping. */
   public <T> T presentation(T record, Class<T> type) {
      return MAPPER.convertValue(value(MAPPER.convertValue(record,Map.class)),type);
   }
}
