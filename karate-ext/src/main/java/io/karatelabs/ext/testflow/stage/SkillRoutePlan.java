package io.karatelabs.ext.testflow.stage;

import java.util.List;

/** Ordered guidance and explicit exclusions. No tools or execution authority are carried here. */
public record SkillRoutePlan(List<Entry> entries, String directWebAuthoringStage) {
   public SkillRoutePlan { entries = List.copyOf(entries); }
   public boolean includes(String skill) {
      return entries.stream().anyMatch(e -> e.skillId().equals(skill) && e.reason() == null);
   }
   public boolean containsAt(String skill, String stage) {
      return entries.stream().anyMatch(e -> e.skillId().equals(skill) && e.stage().equals(stage) && e.reason() == null);
   }
   public Entry exclusion(String skill) {
      return entries.stream().filter(e -> e.skillId().equals(skill) && e.reason() != null).findFirst().orElse(null);
   }
   public record Entry(String skillId, String stage, List<String> activationEvidence,
                       List<String> requiredInputs, List<String> outputs, String reason,
                       List<String> references) {
      public Entry {
         activationEvidence = List.copyOf(activationEvidence);
         requiredInputs = List.copyOf(requiredInputs);
         outputs = List.copyOf(outputs);
         references = List.copyOf(references);
      }
   }
}
