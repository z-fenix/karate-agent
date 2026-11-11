package io.karatelabs.ext.testflow.compat;

import java.util.*;
import tools.jackson.databind.json.JsonMapper;

/** Test-only semantic observations. Unknown checks and missing observations fail closed. */
public record CompatibilityResult(Map<String,Object> expected, Map<String,Object> actual,
                                  Map<String,String> differences, List<String> currentFacts,
                                  List<FixtureRef> fixtureInputs) {
   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   public CompatibilityResult {
      expected = Collections.unmodifiableMap(new LinkedHashMap<>(expected));
      actual = Collections.unmodifiableMap(new LinkedHashMap<>(actual));
      differences = Map.copyOf(differences);
      currentFacts = List.copyOf(currentFacts);
      fixtureInputs = List.copyOf(fixtureInputs);
   }
   public boolean matches(String... names) {
      for (String name : names) {
         if (!expected.containsKey(name) || !actual.containsKey(name)
            || !MAPPER.valueToTree(expected.get(name)).equals(MAPPER.valueToTree(actual.get(name)))) return false;
      }
      return names.length > 0;
   }
   public boolean allMatch() { return matches(expected.keySet().toArray(String[]::new)); }
   public String intentionalDifference(String name) { return differences.get(name); }
   public record FixtureRef(String path, boolean fixture, String origin) { }
}
