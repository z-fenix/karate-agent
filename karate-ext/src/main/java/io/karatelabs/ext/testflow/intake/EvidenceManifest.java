package io.karatelabs.ext.testflow.intake;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic evidence inventory. Every image reference keeps its state; gap states are exposed
 * explicitly instead of being filtered out.
 */
public record EvidenceManifest(String schema, String flowId, List<EvidenceReference> evidence) {

   public static final String SCHEMA = "karate-test-flow-evidence/v1";

   public EvidenceManifest {
      requireNonBlank("schema", schema);
      requireNonBlank("flowId", flowId);
      evidence = List.copyOf(evidence == null ? List.of() : evidence);
      Set<String> ids = new HashSet<>();
      for (EvidenceReference reference : evidence) {
         if (!ids.add(reference.evidenceId())) {
            throw new IllegalArgumentException("duplicate evidence id: " + reference.evidenceId());
         }
      }
   }

   public EvidenceReference byId(String evidenceId) {
      for (EvidenceReference reference : evidence) {
         if (reference.evidenceId().equals(evidenceId)) {
            return reference;
         }
      }
      return null;
   }

   public List<EvidenceReference> gaps() {
      return evidence.stream().filter(reference -> reference.state().isGap()).toList();
   }

   public Set<String> gapKinds() {
      Set<String> kinds = new LinkedHashSet<>();
      for (EvidenceReference reference : evidence) {
         if (reference.state().isGap()) {
            kinds.add(reference.state().wire());
         }
      }
      return kinds;
   }

   public Set<String> inspectedEvidenceIds() {
      Set<String> ids = new LinkedHashSet<>();
      for (EvidenceReference reference : evidence) {
         if (reference.state() == EvidenceReference.State.INSPECTED) {
            ids.add(reference.evidenceId());
         }
      }
      return ids;
   }

   public Map<String, Object> toMap() {
      Map<String, Object> map = new LinkedHashMap<>();
      map.put("schema", schema);
      map.put("flowId", flowId);
      map.put("evidence", evidence.stream().map(EvidenceReference::toMap).toList());
      return map;
   }

   private static void requireNonBlank(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " must not be blank");
      }
   }
}
