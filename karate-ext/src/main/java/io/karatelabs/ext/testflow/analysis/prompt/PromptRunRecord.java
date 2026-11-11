package io.karatelabs.ext.testflow.analysis.prompt;

import io.karatelabs.common.Json;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One complete, independently saved fresh-context run record (§9.10.5).
 *
 * <p>It records the sample/run id, exact timestamp, prompt version, fresh-context identity and
 * explanation, the exact input combination, the complete raw output, a quick evaluation and the
 * diff from the previous run. {@code quickEvaluation} contains the structured comparison surface:
 * stability is judged on core fields, risk and structure, never on identical prose.</p>
 */
public record PromptRunRecord(
   String runId,
   String sampleId,
   String timestamp,
   String promptVersion,
   String freshContextIdentity,
   String freshContextExplanation,
   Map<String, Object> inputCombination,
   String rawOutput,
   QuickEvaluation quickEvaluation,
   String diffFromPrior,
   String provider,
   String model,
   long budgetConsumed,
   boolean conversationHistoryReused,
   int conversationHistoryEntries
) {

   public PromptRunRecord {
      inputCombination = inputCombination == null
         ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(inputCombination));
   }

   /** Structured quick evaluation: the deterministic comparison surface for stability. */
   public record QuickEvaluation(
      Map<String, String> coreFields,
      String risk,
      List<String> structure,
      boolean contradictionHandled,
      boolean hallucinationRestraint,
      String summary
   ) {

      public QuickEvaluation {
         Map<String, String> fields = new LinkedHashMap<>();
         if (coreFields != null) {
            coreFields.forEach((key, value) -> {
               if (key != null) {
                  fields.put(key, value == null ? "" : value);
               }
            });
         }
         coreFields = java.util.Collections.unmodifiableMap(fields);
         structure = structure == null ? List.of() : List.copyOf(structure);
         summary = summary == null ? "" : summary;
      }

      public Map<String, Object> toMap() {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("coreFields", coreFields);
         value.put("risk", risk);
         value.put("structure", structure);
         value.put("contradictionHandled", contradictionHandled);
         value.put("hallucinationRestraint", hallucinationRestraint);
         value.put("summary", summary);
         return value;
      }

      public static QuickEvaluation fromMap(Map<String, Object> value) {
         if (value == null) {
            return null;
         }
         Map<String, String> fields = new LinkedHashMap<>();
         Object rawFields = value.get("coreFields");
         if (rawFields instanceof Map<?, ?> map) {
            map.forEach((key, field) -> fields.put(String.valueOf(key),
               field == null ? "" : String.valueOf(field)));
         }
         List<String> structure = new ArrayList<>();
         Object rawStructure = value.get("structure");
         if (rawStructure instanceof List<?> list) {
            for (Object element : list) {
               if (element instanceof String text) {
                  structure.add(text);
               }
            }
         }
         return new QuickEvaluation(fields, string(value.get("risk")), structure,
            Boolean.TRUE.equals(value.get("contradictionHandled")),
            Boolean.TRUE.equals(value.get("hallucinationRestraint")),
            string(value.get("summary")));
      }
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("runId", runId);
      value.put("sampleId", sampleId);
      value.put("timestamp", timestamp);
      value.put("promptVersion", promptVersion);
      value.put("freshContextIdentity", freshContextIdentity);
      value.put("freshContextExplanation", freshContextExplanation);
      value.put("inputCombination", inputCombination);
      value.put("rawOutput", rawOutput);
      value.put("quickEvaluation", quickEvaluation == null ? null : quickEvaluation.toMap());
      value.put("diffFromPrior", diffFromPrior);
      value.put("provider", provider);
      value.put("model", model);
      value.put("budgetConsumed", budgetConsumed);
      value.put("conversationHistoryReused", conversationHistoryReused);
      value.put("conversationHistoryEntries", conversationHistoryEntries);
      return value;
   }

   public static PromptRunRecord fromMap(Map<String, Object> value) {
      if (value == null) {
         return null;
      }
      Map<String, Object> combination = new LinkedHashMap<>();
      Object rawCombination = value.get("inputCombination");
      if (rawCombination instanceof Map<?, ?> map) {
         map.forEach((key, item) -> combination.put(String.valueOf(key),
            Json.copy(item, true, false)));
      }
      Map<String, Object> evaluation = null;
      Object rawEvaluation = value.get("quickEvaluation");
      if (rawEvaluation instanceof Map<?, ?> map) {
         Map<String, Object> copy = new LinkedHashMap<>();
         map.forEach((key, item) -> copy.put(String.valueOf(key), item));
         evaluation = copy;
      }
      return new PromptRunRecord(string(value.get("runId")), string(value.get("sampleId")),
         string(value.get("timestamp")), string(value.get("promptVersion")),
         string(value.get("freshContextIdentity")), string(value.get("freshContextExplanation")),
         combination, string(value.get("rawOutput")), QuickEvaluation.fromMap(evaluation),
         string(value.get("diffFromPrior")), string(value.get("provider")),
         string(value.get("model")), number(value.get("budgetConsumed")),
         Boolean.TRUE.equals(value.get("conversationHistoryReused")),
         (int) number(value.get("conversationHistoryEntries")));
   }

   PromptRunRecord withDiff(String diff) {
      return new PromptRunRecord(runId, sampleId, timestamp, promptVersion, freshContextIdentity,
         freshContextExplanation, inputCombination, rawOutput, quickEvaluation, diff, provider,
         model, budgetConsumed, conversationHistoryReused, conversationHistoryEntries);
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static long number(Object value) {
      return value instanceof Number number ? number.longValue() : 0L;
   }
}
