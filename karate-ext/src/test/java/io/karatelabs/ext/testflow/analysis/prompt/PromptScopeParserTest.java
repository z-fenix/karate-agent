package io.karatelabs.ext.testflow.analysis.prompt;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

public class PromptScopeParserTest {

   @Test
   public void validScopesRoundTrip() {
      Map<String, Object> requirement = new LinkedHashMap<>();
      requirement.put("prompt", "prompt");
      requirement.put("promptVersion", "v1");
      requirement.put("goals", PromptFixtures.completeGoals().answers());
      requirement.put("samples", List.of(PromptFixtures.samples().get(0).toMap()));

      assertEquals("prompt", PromptScopeParser.parseRequirementScope(requirement).prompt());
      assertEquals(3, PromptScopeParser.parseTestScope(Map.of(
         "sampleMatrix", List.of("s1"),
         "provider", "p",
         "model", "m",
         "independentRuns", 3,
         "budget", 100)).independentRuns());
   }

   @Test
   public void emptySamplesBlankSampleInputAndEmptyMatrixAreClientErrors() {
      Map<String, Object> requirement = new LinkedHashMap<>();
      requirement.put("prompt", "prompt");
      requirement.put("promptVersion", "v1");
      requirement.put("goals", PromptFixtures.completeGoals().answers());
      requirement.put("samples", List.of());
      assertThrows(IllegalArgumentException.class,
         () -> PromptScopeParser.parseRequirementScope(requirement));

      Map<String, Object> blankInput = new LinkedHashMap<>(requirement);
      blankInput.put("samples", List.of(Map.of(
         "sampleId", "s1", "input", " ", "dimensions", List.of("boundary"),
         "required", true)));
      assertThrows(IllegalArgumentException.class,
         () -> PromptScopeParser.parseRequirementScope(blankInput));

      assertThrows(IllegalArgumentException.class, () -> PromptScopeParser.parseTestScope(
         Map.of("sampleMatrix", List.of(), "provider", "p", "model", "m",
            "independentRuns", 3, "budget", 100)));
   }

   @Test
   public void unknownOrMissingFieldsAreClientErrors() {
      assertThrows(IllegalArgumentException.class, () -> PromptScopeParser.parseTestScope(
         Map.of("sampleMatrix", List.of("s1"), "provider", "p", "model", "m",
            "independentRuns", 3, "budget", 100, "unknown", true)));
      assertThrows(IllegalArgumentException.class, () -> PromptScopeParser.parseTestScope(
         Map.of("sampleMatrix", List.of("s1"), "provider", "p", "model", "m",
            "independentRuns", 3)));
   }
}
