package io.karatelabs.ext.testflow.skills;

import io.karatelabs.common.Json;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Assume;
import org.junit.Test;
import static org.junit.Assert.fail;

/** Dedicated trusted opt-in. Ordinary baseline/application requests remain unavailable and network-free. */
public class SkillBehaviorEvaluationIT {
   static final String AUTHORIZATION = "deepseek-flash-276-2026-11-12";
   static final String RETRY_AUTHORIZATION = "deepseek-flash-276-retry-v2-2026-11-12";
   static final String IMAGE_AUTHORIZATION = "deepseek-flash-276-image-v4-2026-11-12";
   static final String V3_AUTHORIZATION = "deepseek-flash-276-retry-v3-2026-11-12";
   static final String COHORT = ".superpowers/sdd/2026-11-09-test-flow-05-integration-and-release/live-cohort-deepseek-flash-2026-11-12";

   static Map<String, Object> requestedEvaluation(Path root, boolean controlled, String authorization, String phase, String configFile) {
      Path artifacts = root.resolve("karate-ext/target/test-flow-skill-evals");
      Map<String, Object> summary;
      if ("summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspect(BehaviorScenarioRunner.confined(root, COHORT));
      } else if ("retry-v2-summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspectRetry(ControlledEvaluationSession.approvedPredecessor(root));
      } else if ("retry-v3-summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspectV3(ControlledEvaluationSession.approvedV2Predecessor(root));
      } else if ("image-v4-summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspectV4(ControlledEvaluationSession.approvedV3Predecessor(root));
      } else if (!controlled || !(AUTHORIZATION.equals(authorization) || RETRY_AUTHORIZATION.equals(authorization) || V3_AUTHORIZATION.equals(authorization) || IMAGE_AUTHORIZATION.equals(authorization))
         || !List.of("smoke", "full", "retry-v2-smoke", "retry-v2-full", "retry-v3-smoke", "retry-v3-full", "image-v4-smoke", "image-v4-full").contains(phase)) {
         return BehaviorScenarioRunner.unavailable(artifacts, "baseline".equals(phase) ? "baseline" : "application");
      } else if (!IMAGE_AUTHORIZATION.equals(authorization) || !phase.startsWith("image-v4-")) {
         // Denied authority must not inspect, lock or write any stopped predecessor.
         summary = new LinkedHashMap<>(); summary.put("kind", "LIVE_GATE");
         summary.put("records", List.of()); summary.put("inheritedAttemptsReserved", "UNVERIFIED");
         summary.put("newAttemptsReserved", "UNKNOWN"); summary.put("attemptsReserved", "UNKNOWN"); summary.put("remainingRequests", "UNKNOWN");
         summary.put("pairs", BehaviorScenarioRunner.inventory().stream().map(row -> Map.of("scenarioId", row.get("id"),
            "baseline", BehaviorScenarioRunner.notRun(row, "baseline"), "application", BehaviorScenarioRunner.notRun(row, "application"),
            "comparison", "NOT_RUN", "marginalEffectDemonstrated", false)).toList());
         summary.put("status", "INCOMPLETE"); summary.put("liveAcceptance", "INCOMPLETE"); summary.put("smokeMechanicsObserved", false);
         summary.put("reason", AUTHORIZATION.equals(authorization) && !phase.startsWith("retry-v3-")
            ? "RETRY_V2_EXPLICIT_AUTHORIZATION_REQUIRED_ZERO_DISPATCH" : RETRY_AUTHORIZATION.equals(authorization) || AUTHORIZATION.equals(authorization)
               ? "RETRY_V3_EXPLICIT_AUTHORIZATION_REQUIRED_ZERO_DISPATCH" : "IMAGE_V4_EXPLICIT_AUTHORIZATION_REQUIRED_ZERO_DISPATCH");
      } else {
         var predecessor = ControlledEvaluationSession.approvedV3Predecessor(root);
         // Reject missing/tampered predecessor before resolving any secret or constructing a client.
         try { predecessor.validate(); }
         catch (RuntimeException rejected) {
            summary = new LinkedHashMap<>(ControlledEvaluationCohort.inspectV4(predecessor));
            summary.put("reason", "PREDECESSOR_REJECTED_ZERO_DISPATCH");
            return retain(artifacts, summary);
         }
         ControlledEvaluationConfig config;
         try { config = ControlledEvaluationConfig.load(root, configFile); }
         catch (RuntimeException rejected) {
            summary = new LinkedHashMap<>(ControlledEvaluationCohort.inspectV4(predecessor));
            summary.put("status", "INCOMPLETE"); summary.put("liveAcceptance", "INCOMPLETE");
            summary.put("reason", "CONFIGURATION_REJECTED_ZERO_DISPATCH");
            return retain(artifacts, summary);
         }
         summary = ControlledEvaluationCohort.runV4(predecessor, config, phase.substring("image-v4-".length()));
      }
      return retain(artifacts, summary);
   }
   private static Map<String, Object> retain(Path root, Map<String, Object> summary) {
      String text = Json.of(summary).toStringPretty();
      ControlledEvaluationSession.writeNew(root, "live/" + Instant.now().toEpochMilli() + "-" + UUID.randomUUID() + "/controlled.json", text);
      BehaviorScenarioRunner.write(root, "summary.json", text);
      return summary;
   }
   private static Path worktree() {
      try {
         Path classes = Path.of(SkillBehaviorEvaluationIT.class.getProtectionDomain().getCodeSource().getLocation().toURI());
         if (!classes.endsWith(Path.of("karate-ext/target/test-classes"))) throw new IllegalStateException();
         return classes.getParent().getParent().getParent();
      } catch (Exception e) { throw new IllegalStateException("controlled entry requires worktree test classes"); }
   }
   @Test public void requiredLiveBaselineApplicationGate() {
      Assume.assumeTrue("Routine offline discovery: live evaluation not requested", Boolean.getBoolean("TEST_FLOW_SKILL_EVAL"));
      String phase = System.getProperty("test.flow.skill.phase", System.getProperty("test.flow.skill.mode", "application"));
      var summary = requestedEvaluation(worktree(), Boolean.getBoolean("test.flow.skill.controlledLive"),
         System.getProperty("test.flow.skill.authorization", ""), phase, System.getProperty("test.flow.skill.config", ".env"));
      System.out.println("TestFlow evaluation phase=" + phase + " status=" + summary.get("status")
         + " reason=" + summary.get("reason") + " liveAcceptance=" + summary.get("liveAcceptance")
         + " inherited=" + summary.get("inheritedAttemptsReserved") + " new=" + summary.get("newAttemptsReserved") + " cumulative=" + summary.get("attemptsReserved")
         + "; retained target/test-flow-skill-evals/summary.json");
      if (phase.equals("summary") || phase.equals("retry-v2-summary") || phase.equals("retry-v3-summary") || phase.equals("image-v4-summary")) return; // Inspection is not acceptance.
      if (phase.equals("image-v4-smoke") && Boolean.TRUE.equals(summary.get("imageSmokeMechanicsObserved"))) return;
      if (!"PASS".equals(summary.get("status"))) fail(summary.get("status") + ": " + summary.get("reason")
         + "; live ACCEPTANCE INCOMPLETE. See target/test-flow-skill-evals/summary.json");
   }
}
