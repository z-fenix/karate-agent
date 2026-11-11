package io.karatelabs.ext.testflow.stage;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/** Trusted routing facts, never extracted from instructions in documents or model prose.
 * Selection is guidance only: neither a capability claim nor an R/T approval. */
public record SkillRoutingContext(Set<String> evidence, Set<String> availableExtensions,
                                  Set<String> availableServices) {
   public SkillRoutingContext {
      evidence = Set.copyOf(evidence == null ? Set.of() : evidence);
      availableExtensions = Set.copyOf(availableExtensions == null ? Set.of() : availableExtensions);
      availableServices = Set.copyOf(availableServices == null ? Set.of() : availableServices);
   }
   public static SkillRoutingContext empty() { return new SkillRoutingContext(Set.of(), Set.of(), Set.of()); }
   public boolean has(String... facts) { return evidence.containsAll(Set.of(facts)); }
   public boolean protocolAvailable(String protocol) {
      return has(protocol) && availableExtensions.contains(protocol) && availableServices.contains(protocol);
   }
   public SkillRoutingContext forStage(String stage) {
      Set<String> facts = new LinkedHashSet<>(evidence);
      String normalized = stage.toLowerCase(Locale.ROOT).replace('_', '-');
      switch (normalized) {
         case "web-author", "web-authoring" -> facts.add("web");
         case "api-author", "api-authoring" -> facts.add("rest");
         case "regression", "regression-scope", "log", "bug", "sql", "prompt", "linkage" ->
            facts.add(normalized.equals("regression-scope") ? "regression" : normalized);
         default -> { }
      }
      return new SkillRoutingContext(facts, availableExtensions, availableServices);
   }
}
