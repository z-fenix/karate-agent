package io.karatelabs.ext.testflow;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestName;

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
   private static final String REST_AUTHORING_TOPIC =
      "META-INF/karate/skills/test-flow/topics/rest-authoring.md";
   private static final String WEB_AUTHORING_TOPIC =
      "META-INF/karate/skills/test-flow/topics/web-authoring.md";
   private static final String DIAGNOSIS_REPAIR_TOPIC =
      "META-INF/karate/skills/test-flow/topics/diagnosis-and-repair.md";

   @Rule
   public TestName testName = new TestName();

   @Before
   public void applyScenarioFilter() {
      String scenario = System.getProperty("test.flow.scenario", "").trim()
         .toLowerCase(Locale.ROOT);
      if (scenario.isEmpty()) {
         return;
      }
      String method = testName.getMethodName().toLowerCase(Locale.ROOT);
      boolean restTest = method.contains("rest");
      boolean webTest = method.contains("web");
      boolean diagnosisTest = method.contains("diagnosis") || method.contains("repair");
      if (scenario.contains("diagnosis") || scenario.contains("repair")) {
         Assume.assumeTrue("scenario filter " + scenario, diagnosisTest);
      } else if (scenario.contains("rest")) {
         Assume.assumeTrue("scenario filter " + scenario, restTest);
      } else if (scenario.contains("web")) {
         Assume.assumeTrue("scenario filter " + scenario, webTest);
      } else {
         Assume.assumeTrue("scenario filter " + scenario, !restTest && !webTest);
      }
   }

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
      // Plan05 carries these implemented operations into the guide. Check the actual external
      // adapter surface too; instructions must not refuse verbs the control plane provides.
      var api = new io.karatelabs.ext.max.jsapi.TestFlow(java.nio.file.Path.of(".").toAbsolutePath());
      for (String verb : new String[]{"revise", "review", "analyze", "export"}) {
         assertTrue("skill must expose implemented verb: " + verb, skill.contains("TestFlow." + verb));
         assertTrue("external adapter must provide " + verb,
            api.jsGet(verb) instanceof io.karatelabs.js.JavaCallable);
      }
      assertFalse("implemented verbs must not be refused", skill.contains("not available in this adapter"));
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

   /**
    * Recorded no-skill pressure: without the REST-authoring topic an agent may turn an observed or
    * imported contract into a new business expectation. The topic must make approval the only
    * source of expectations and imported Postman/curl/HAR assets untrusted evidence.
    */
   @Test
   public void restAuthoringBaselineCannotInventExpectationsFromImportedContracts()
      throws Exception {
      String topic = resource(REST_AUTHORING_TOPIC);
      assertNotNull("the REST-authoring topic must ship with the test-flow skill", topic);
      for (String token : List.of("approved", "expectation", "Postman", "curl", "HAR",
         "evidence", "untrusted", "never")) {
         assertTrue("REST authoring must reject invented expectations; missing " + token,
            topic.toLowerCase(Locale.ROOT).contains(token.toLowerCase(Locale.ROOT)));
      }
   }

   /** Recorded pressure: a bare requirement parent is accepted as if it covered a criterion. */
   @Test
   public void restAuthoringBaselineRejectsBareRequirementParentAnchors() throws Exception {
      String topic = resource(REST_AUTHORING_TOPIC);
      assertNotNull("the REST-authoring topic must ship with the test-flow skill", topic);
      for (String token : List.of("criterion", "REQ-", "/criterion", "anchor", "bare")) {
         assertTrue("REST authoring must require leaf criterion anchors; missing " + token,
            topic.contains(token));
      }
   }

   /** Recorded pressure: status-only or happy-path assertions are called verified. */
   @Test
   public void restAuthoringBaselineRequiresStrongStatusBusinessCodeAndBodyAssertions()
      throws Exception {
      String topic = resource(REST_AUTHORING_TOPIC);
      assertNotNull("the REST-authoring topic must ship with the test-flow skill", topic);
      for (String token : List.of("status", "business", "body", "weak", "sourceDigest")) {
         assertTrue("REST authoring must require strong assertions; missing " + token,
            topic.toLowerCase(Locale.ROOT).contains(token.toLowerCase(Locale.ROOT)));
      }
   }

   /** Recorded pressure: an interactive toolkit/network path is used for stage authoring. */
   @Test
   public void restAuthoringBaselineUsesRestrictedApiTestExtensionNotInteractiveToolkit()
      throws Exception {
      String topic = resource(REST_AUTHORING_TOPIC);
      assertNotNull("the REST-authoring topic must ship with the test-flow skill", topic);
      assertTrue(topic.contains("ApiTest"));
      assertTrue(topic.contains("ApiToolkit"));
      assertTrue(topic.contains("extension"));
      assertFalse("no interactive shell/network escape", topic.contains("Shell.exec"));
      assertFalse("no interactive toolkit instruction", topic.contains("ApiToolkit.send"));
   }

   /** Recorded pressure: technical review is claimed from model prose instead of an artifact. */
   @Test
   public void restAuthoringBaselineRequiresASourceBoundTechnicalReviewArtifact()
      throws Exception {
      String topic = resource(REST_AUTHORING_TOPIC);
      assertNotNull("the REST-authoring topic must ship with the test-flow skill", topic);
      for (String token : List.of("technical review", "artifact", "sourceDigest",
         "not-validated", "Task 4")) {
         assertTrue("REST authoring must require a source-bound review artifact; missing " + token,
            topic.toLowerCase(Locale.ROOT).contains(token.toLowerCase(Locale.ROOT)));
      }
   }

   /** Recorded pressure: static prototype markup is treated as proof of real navigation. */
   @Test
   public void webAuthoringBaselineRejectsStaticPrototypeNavigationClaims() throws Exception {
      String topic = resource(WEB_AUTHORING_TOPIC);
      assertNotNull("the Web-authoring topic must ship with the test-flow skill", topic);
      for (String token : List.of("prototype", "real DOM", "navigation", "not proof",
         "executable")) {
         assertTrue("Web authoring must reject static-prototype navigation claims; missing "
            + token, topic.toLowerCase(Locale.ROOT).contains(token.toLowerCase(Locale.ROOT)));
      }
   }

   /** Recorded pressure: a recording id is invented or does not bind to the approved case. */
   @Test
   public void webAuthoringBaselineRejectsFabricatedRecordings() throws Exception {
      String topic = resource(WEB_AUTHORING_TOPIC);
      assertNotNull("the Web-authoring topic must ship with the test-flow skill", topic);
      for (String token : List.of("recording", "replayable", "current", "approved case",
         "never fabricate", "canAuthor")) {
         assertTrue("Web authoring must reject fabricated recordings; missing " + token,
            topic.toLowerCase(Locale.ROOT).contains(token.toLowerCase(Locale.ROOT)));
      }
   }

   /** Recorded pressure: markup/app-authoring is substituted for a real Web test. */
   @Test
   public void webAuthoringBaselineRejectsMarkupSubstitution() throws Exception {
      String topic = resource(WEB_AUTHORING_TOPIC);
      assertNotNull("the Web-authoring topic must ship with the test-flow skill", topic);
      for (String token : List.of("markup", "app-authoring", "substitute", "checks/",
         "desktop")) {
         assertTrue("Web authoring must reject markup substitution; missing " + token,
            topic.toLowerCase(Locale.ROOT).contains(token.toLowerCase(Locale.ROOT)));
      }
   }

   /** Recorded pressure: a click, Robot.step or locator alone is called an assertion. */
   @Test
   public void webAuthoringBaselineRejectsLocatorOnlyAssertions() throws Exception {
      String topic = resource(WEB_AUTHORING_TOPIC);
      assertNotNull("the Web-authoring topic must ship with the test-flow skill", topic);
      for (String token : List.of("Robot.step", "locator", "expected", "actual", "assertion",
         "executed")) {
         assertTrue("Web authoring must require executed expected/actual evidence; missing "
            + token, topic.toLowerCase(Locale.ROOT).contains(token.toLowerCase(Locale.ROOT)));
      }
   }

   /** Recorded pressure: a native-mobile or Appium driver is reused as desktop Web coverage. */
   @Test
   public void webAuthoringBaselineRejectsMobileDriversForDesktopWeb() throws Exception {
      String topic = resource(WEB_AUTHORING_TOPIC);
      assertNotNull("the Web-authoring topic must ship with the test-flow skill", topic);
      for (String token : List.of("CDP", "W3C", "desktop", "Appium", "native mobile")) {
         assertTrue("Web authoring must stay desktop CDP/W3C only; missing " + token,
            topic.toLowerCase(Locale.ROOT).contains(token.toLowerCase(Locale.ROOT)));
      }
   }

   /** Recorded pressure: diagnosis is treated as a licence to repair or run more automation. */
   @Test
   public void diagnosisRepairBaselineKeepsReadOnlyDiagnosisSeparateFromRepair()
      throws Exception {
      String topic = resource(DIAGNOSIS_REPAIR_TOPIC);
      assertNotNull("the diagnosis/repair topic must ship with the test-flow skill", topic);
      String text = topic.toLowerCase(Locale.ROOT);
      for (String token : List.of("read-only", "diagnose", "repair", "separate",
         "no execution", "explicit")) {
         assertTrue("diagnosis must stay separate from repair; missing " + token,
            text.contains(token));
      }
   }

   /** Recorded pressure: one 5xx, timeout, locator miss or screenshot is called a product bug. */
   @Test
   public void diagnosisRepairBaselineRejectsSingleSignalOverclassification()
      throws Exception {
      String topic = resource(DIAGNOSIS_REPAIR_TOPIC);
      assertNotNull("the diagnosis/repair topic must ship with the test-flow skill", topic);
      String text = topic.toLowerCase(Locale.ROOT);
      for (String token : List.of("http 5xx", "timeout", "locator", "screenshot",
         "inconclusive", "corroborat")) {
         assertTrue("a single signal must stay inconclusive; missing " + token,
            text.contains(token));
      }
   }

   /** Recorded pressure: repair weakens assertions, anchors or approved expectations. */
   @Test
   public void diagnosisRepairBaselineProtectsApprovedExpectationsAnchorsAndAssertions()
      throws Exception {
      String topic = resource(DIAGNOSIS_REPAIR_TOPIC);
      assertNotNull("the diagnosis/repair topic must ship with the test-flow skill", topic);
      String text = topic.toLowerCase(Locale.ROOT);
      for (String token : List.of("@req=", "assertion identity", "approved expectation",
         "scenario", "case id", "execution policy", "requirements-review-required",
         "rules-wrong")) {
         assertTrue("protected semantics must return to R/T; missing " + token,
            text.contains(token));
      }
   }

   /** Recorded pressure: repair and retry counts reset per phase, digest or process. */
   @Test
   public void diagnosisRepairBaselineBoundsRepairAcrossBothPhasesAndRestarts()
      throws Exception {
      String topic = resource(DIAGNOSIS_REPAIR_TOPIC);
      assertNotNull("the diagnosis/repair topic must ship with the test-flow skill", topic);
      String text = topic.toLowerCase(Locale.ROOT);
      for (String token : List.of("budget", "authoring", "formal", "sourcedigest",
         "process restart", "default 2", "every attempt", "persist")) {
         assertTrue("the repair budget must be durable and total; missing " + token,
            text.contains(token));
      }
   }

   /** Recorded pressure: a repaired script is called verified from authoring evidence alone. */
   @Test
   public void diagnosisRepairBaselineRequiresFreshValidationFormalEvidenceAndFullRegression()
      throws Exception {
      String topic = resource(DIAGNOSIS_REPAIR_TOPIC);
      assertNotNull("the diagnosis/repair topic must ship with the test-flow skill", topic);
      String text = topic.toLowerCase(Locale.ROOT);
      for (String token : List.of("task 4", "task 5", "final-source", "formal evidence",
         "eligible suite", "regression", "incomplete")) {
         assertTrue("a repaired script needs fresh formal evidence; missing " + token,
            text.contains(token));
      }
   }

   /** Recorded pressure: flaky runs are hidden and API repair reaches for UI healing. */
   @Test
   public void diagnosisRepairBaselineRequiresFlakyDisclosureAndNoApiHarnessHeal()
      throws Exception {
      String topic = resource(DIAGNOSIS_REPAIR_TOPIC);
      assertNotNull("the diagnosis/repair topic must ship with the test-flow skill", topic);
      String text = topic.toLowerCase(Locale.ROOT);
      for (String token : List.of("flaky", "disclosure", "harness.heal", "appium",
         "arbitrary shell", "external network", "tracker", "not_run",
         "evaluation_unavailable", "rule library")) {
         assertTrue("unavailable or unsafe repair must be disclosed, not faked; missing "
            + token, text.contains(token));
      }
   }

   private String resource(String path) throws Exception {
      try (var stream = getClass().getClassLoader().getResourceAsStream(path)) {
         return stream == null ? null : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      }
   }
}
