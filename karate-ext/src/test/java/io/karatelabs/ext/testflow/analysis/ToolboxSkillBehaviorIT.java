package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestName;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Paired behaviour scenarios for the {@code ai-test-workflow-toolbox-skill} common envelope.
 *
 * <p>Task 1 owns only the common-envelope/review pair. Tasks 2–7 add their own typed-projection
 * scenario pairs and must preserve this one.</p>
 *
 * <p>The no-skill baseline is recorded deterministically: a naive envelope that fabricates formal
 * provenance, omits run linkage, drops parent evidence and assumes review state produces the
 * exact violation codes asserted below. A real model-behaviour baseline/application comparison
 * requires a controlled live-model harness that this repository does not provide, so that outcome
 * is recorded as {@code EVALUATION_UNAVAILABLE}/{@code NOT_RUN} rather than a scripted pass.</p>
 */
public class ToolboxSkillBehaviorIT {

   private static final String SKILL =
      "META-INF/karate/skills/ai-test-workflow-toolbox-skill/skill.md";
   private static final String SCHEMA =
      "META-INF/karate/test-flow/analysis-envelope.schema.json";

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
      Assume.assumeTrue("scenario filter " + scenario, method.contains(scenario));
   }

   /**
    * Recorded no-skill pressure: fabricated formal provenance, no bound run, a derived item with
    * no parent links, an assumed review state and copied library values. Every violation below is
    * a real deterministic violation of the common contract, not an invented failure.
    */
   @Test
   public void envelopeBaselineRecordsTheActualCommonEnvelopeViolations() {
      Assume.assumeTrue("baseline mode",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      List<String> codes = codes(new AnalysisEnvelopeValidator()
         .validate(AnalysisFixtures.naiveBaselineEnvelope()));

      assertTrue(codes.toString(), codes.contains("workflow.version.missing"));
      assertTrue(codes.toString(), codes.contains("formal.runId.missing"));
      assertTrue(codes.toString(), codes.contains("verification.status.invalid"));
      assertTrue(codes.toString(), codes.contains("review.reviewer.missing"));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("evidence.origin.invalid:copied")));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("evidence.derived.parents.missing:derived")));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("library.version.missing")));
   }

   /**
    * Application mode ships the common envelope and digest-bound review rules. The deterministic
    * validator still accepts a valid mixed-origin envelope and rejects the naive baseline.
    */
   @Test
   public void envelopeApplicationShipsTheCommonEnvelopeAndDigestBoundReviewContract()
      throws Exception {
      Assume.assumeFalse("baseline mode deliberately has no skill content",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      String skill = resource(SKILL);
      assertNotNull("application mode must ship the toolbox skill", skill);
      for (String token : List.of("workflowKind", "workflowVersion", "triggerOrigin",
         "formal_run", "user_supplied", "derived", "library", "parentEvidenceRefs",
         "verificationStatus", "unreviewed", "reviewed", "canExecute", "canPublish",
         "tracker", "SQL", "network", "model", "untrusted", "approval", "evidenceRefs",
         "libraryMatches", "reviewStatus", "caseIds", "NOT_RUN", "EVALUATION_UNAVAILABLE",
         "business verdict", "release")) {
         assertTrue("the toolbox skill must contain " + token,
            skill.contains(token));
      }
      assertTrue(skill.contains("TestFlow.analyze") || skill.contains("test-flow analyze"));
      assertTrue(skill.contains("TestFlow.review") || skill.contains("test-flow review"));
      assertFalse("no shell escape is offered", skill.contains("Shell.exec"));

      String schemaText = resource(SCHEMA);
      assertNotNull("application mode must ship the envelope schema", schemaText);
      Object parsed = Json.parseStrict(schemaText);
      assertTrue(parsed instanceof Map<?, ?>);
      Map<?, ?> schema = (Map<?, ?>) parsed;
      assertNotNull(schema.get("properties"));
      Map<?, ?> properties = (Map<?, ?>) schema.get("properties");
      for (String required : List.of("workflow", "workflowVersion", "triggerOrigin",
         "evidenceRefs", "verificationStatus", "reviewStatus", "libraryMatches", "caseIds")) {
         assertTrue("schema must pin " + required, properties.containsKey(required));
      }

      AnalysisEnvelopeValidator validator = new AnalysisEnvelopeValidator();
      assertTrue(validator.validate(
         AnalysisFixtures.formalFailureWithUserLogAndLibraryMatch()).isEmpty());
      assertFalse(validator.validate(AnalysisFixtures.naiveBaselineEnvelope()).isEmpty());
   }

   /** No controlled live-model harness exists; record the unavailable evaluation honestly. */
   @Test
   public void envelopeLiveModelBaselineAndApplicationAreUnavailable() {
      Assume.assumeTrue("TEST_FLOW_SKILL_EVAL is not enabled",
         "true".equals(System.getProperty("TEST_FLOW_SKILL_EVAL")));
      Assume.assumeTrue(
         "EVALUATION_UNAVAILABLE: no controlled live-model skill-evaluation harness is configured "
            + "in this repository (only a scripted LlmClient exists). Whether a real model would "
            + "fabricate origins, omit parent links, claim review state or imply a release "
            + "decision is NOT_RUN for mode="
            + System.getProperty("test.flow.skill.mode", "application") + ".",
         false);
   }

   private static List<String> codes(List<ValidationIssue> issues) {
      List<String> codes = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         codes.add(issue.code());
      }
      return codes;
   }

   private String resource(String path) throws Exception {
      try (var stream = getClass().getClassLoader().getResourceAsStream(path)) {
         return stream == null ? null : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      }
   }
}
