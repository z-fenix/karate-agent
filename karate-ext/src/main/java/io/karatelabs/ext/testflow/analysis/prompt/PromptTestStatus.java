package io.karatelabs.ext.testflow.analysis.prompt;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Read-only status of the latest Prompt pointer, partial run disclosure and failure data. */
public record PromptTestStatus(
   String flowId,
   Map<String, Object> pointer,
   Map<String, Object> partial,
   Map<String, Object> error,
   String reportStatus,
   String conclusion,
   List<String> runIds
) {

   public PromptTestStatus {
      pointer = pointer == null ? null : Map.copyOf(pointer);
      partial = partial == null ? null : Map.copyOf(partial);
      error = error == null ? null : Map.copyOf(error);
      runIds = runIds == null ? List.of() : List.copyOf(runIds);
   }

   public Map<String, Object> toMap() {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("flowId", flowId);
      value.put("pointer", pointer);
      value.put("partial", partial);
      value.put("error", error);
      value.put("reportStatus", reportStatus);
      value.put("conclusion", conclusion);
      value.put("runIds", runIds);
      return value;
   }

   static List<String> runIds(Map<String, Object> pointer) {
      List<String> values = new ArrayList<>();
      if (pointer != null && pointer.get("runIds") instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof String text) {
               values.add(text);
            }
         }
      }
      return values;
   }
}
