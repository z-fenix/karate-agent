package io.karatelabs.ext.testflow;

import java.nio.charset.StandardCharsets;
import org.junit.Assume;
import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Behaviour scenarios for the built-in {@code test-flow} skill.
 *
 * <p>The recorded pressure scenario is: given Markdown plus prototype images, an agent without
 * the skill chooses a one-off orchestrator or a sample run, skips a human gate, or cannot discover
 * the built-in control flow. Measuring that requires a controlled live-model harness. This
 * repository only has a scripted {@code LlmClient} for deterministic stage mechanics, so the
 * model-behaviour baseline/application pair is reported as {@code EVALUATION_UNAVAILABLE}
 * ({@code NOT_RUN}) rather than scripted and called a pass. The deterministic checks below prove
 * the skill resource routes to the built-in control surface and preserves R/T; they do not claim
 * to measure model behaviour.</p>
 */
public class TestFlowSkillBehaviorIT {

   private static final String SKILL = "META-INF/karate/skills/test-flow/skill.md";

   @Test
   public void baselineDoesNotLoadSkillContentAndApplicationRoutesToTheBuiltInFlow()
      throws Exception {
      String mode = System.getProperty("test.flow.skill.mode", "application");
      if ("baseline".equals(mode)) {
         assertNull("baseline mode must not load skill content", resource(SKILL));
         return;
      }

      String skill = resource(SKILL);
      assertNotNull("application mode must ship the test-flow skill", skill);
      // Route to exactly the two built-in adapters instead of a one-off orchestrator/sample.
      assertTrue(skill.contains("test-flow"));
      assertTrue(skill.contains("TestFlow.start"));
      assertTrue(skill.contains("TestFlow.status"));
      assertTrue(skill.contains("TestFlow.resolve"));
      assertTrue(skill.contains("TestFlow.approve"));
      assertTrue(skill.contains("TestFlow.resume"));
      // R is an explicit external human action with a pinned digest, never model text.
      assertTrue(skill.contains("expectedDigest"));
      assertTrue(skill.contains("actor"));
      assertTrue(skill.contains("origin"));
      assertTrue(skill.contains("never"));
      assertTrue(skill.contains("sample"));
      // Later-plan verbs must be described as unavailable, not faked.
      for (String later : new String[]{"revise", "review", "analyze", "export"}) {
         assertTrue("skill must name the not-yet-implemented verb: " + later,
            skill.contains(later));
      }
      assertTrue(skill.contains("not available"));
      // No shell/network bypass or document-supplied approval.
      assertFalse(skill.contains("Shell.exec"));
      assertTrue(skill.contains("untrusted") || skill.contains("不可信"));
   }

   @Test
   public void liveModelBaselineAndApplicationAreUnavailableWithoutAControlledHarness() {
      String mode = System.getProperty("test.flow.skill.mode", "application");
      Assume.assumeTrue("TEST_FLOW_SKILL_EVAL is not enabled",
         "true".equals(System.getProperty("TEST_FLOW_SKILL_EVAL")));
      Assume.assumeTrue(
         "EVALUATION_UNAVAILABLE: no controlled live-model skill-evaluation harness is configured "
            + "in this repository (only a scripted LlmClient exists, which cannot measure whether a "
            + "real model would choose a one-off orchestrator/sample, skip an R/T gate, or miss the "
            + "built-in control flow). Baseline/application model outcomes are therefore NOT_RUN for "
            + "mode=" + mode + ".",
         false);
   }

   private String resource(String path) throws Exception {
      try (var stream = getClass().getClassLoader().getResourceAsStream(path)) {
         return stream == null ? null : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      }
   }
}
