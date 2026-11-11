package io.karatelabs.ext.testflow.analysis.bug;

import java.util.List;

/**
 * One persisted historical Bug used only as a similarity/hypothesis reference.
 *
 * <p>{@code rootCause} is a historical hypothesis. It may be shown as a {@code 待验证假设} but is
 * never copied into a current actual/expected/root-cause fact. {@code risk} uses the historical
 * Bug' risk vocabulary and is separate from current risk and Bug severity.</p>
 */
public record HistoricalBug(
   String bugId,
   String title,
   List<String> symptomTags,
   List<String> modules,
   String logSignature,
   String rootCause,
   String risk
) {

   public HistoricalBug {
      symptomTags = symptomTags == null ? List.of() : List.copyOf(symptomTags);
      modules = modules == null ? List.of() : List.copyOf(modules);
   }

   public java.util.Map<String, Object> toMap() {
      java.util.Map<String, Object> value = new java.util.LinkedHashMap<>();
      value.put("bugId", bugId);
      value.put("title", title);
      value.put("symptomTags", symptomTags);
      value.put("modules", modules);
      value.put("logSignature", logSignature);
      value.put("rootCause", rootCause);
      value.put("risk", risk);
      return value;
   }
}
