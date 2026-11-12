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
   static final String CONTRACT_AUTHORIZATION = "deepseek-flash-276-contract-v9-2026-11-13";
   static final String TOKEN_AUTHORIZATION = "deepseek-flash-276-token-v8-2026-11-13";
   static final String CURRENT_AUTHORIZATION = "deepseek-flash-276-current-v7-2026-11-13";
   static final String FORMAT_AUTHORIZATION = "deepseek-flash-276-format-v6-2026-11-12";
   static final String PAIR_AUTHORIZATION = "deepseek-flash-276-image-pair-v5-2026-11-12";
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
      } else if ("image-pair-v5-summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspectPair(ControlledEvaluationSession.approvedPairPredecessor(root));
      } else if ("format-v6-summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspectFormat(ControlledEvaluationSession.approvedFormatPredecessor(root));
      } else if ("current-v7-summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspectCurrent(ControlledEvaluationSession.approvedCurrentPredecessor(root));
      } else if ("token-v8-summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspectToken(ControlledEvaluationSession.approvedTokenPredecessor(root));
      } else if ("contract-v9-summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspectContract(ControlledEvaluationSession.approvedContractPredecessor(root));
      } else if (CONTRACT_AUTHORIZATION.equals(authorization) || phase.startsWith("contract-v9-")) {
         if (!controlled || !CONTRACT_AUTHORIZATION.equals(authorization) || !"contract-v9-run".equals(phase)) return retain(artifacts, denied("CONTRACT_V9_ONLY_ZERO_DISPATCH"));
         var predecessor = ControlledEvaluationSession.approvedContractPredecessor(root);
         try { predecessor.validate(); }
         catch (RuntimeException rejected) { summary = new LinkedHashMap<>(ControlledEvaluationCohort.inspectContract(predecessor)); summary.put("reason", "PREDECESSOR_REJECTED_ZERO_DISPATCH"); return retain(artifacts, summary); }
         ControlledEvaluationConfig config;
         try { config = ControlledEvaluationConfig.load(root, configFile); }
         catch (RuntimeException rejected) { summary = new LinkedHashMap<>(ControlledEvaluationCohort.inspectContract(predecessor)); summary.put("reason", "CONFIGURATION_REJECTED_ZERO_DISPATCH"); return retain(artifacts, summary); }
         summary = ControlledEvaluationCohort.runContract(predecessor, config);
      } else if (TOKEN_AUTHORIZATION.equals(authorization) || phase.startsWith("token-v8-")) {
         return retain(artifacts, denied("CONTRACT_V9_REQUIRED_V8_RETIRED_ZERO_DISPATCH"));
      } else if (CURRENT_AUTHORIZATION.equals(authorization) || phase.startsWith("current-v7-")) {
         return retain(artifacts, denied("TOKEN_V8_REQUIRED_V7_RETIRED_ZERO_DISPATCH"));
      } else if (FORMAT_AUTHORIZATION.equals(authorization) || phase.startsWith("format-v6-")) {
         return retain(artifacts, denied("CURRENT_V7_REQUIRED_V6_RETIRED_ZERO_DISPATCH"));
      } else if (PAIR_AUTHORIZATION.equals(authorization) || phase.startsWith("image-pair-v5-")) {
         return retain(artifacts, denied("FORMAT_V6_REQUIRED_V5_RETIRED_ZERO_DISPATCH"));
      } else if (!controlled || !(AUTHORIZATION.equals(authorization) || RETRY_AUTHORIZATION.equals(authorization) || V3_AUTHORIZATION.equals(authorization) || IMAGE_AUTHORIZATION.equals(authorization))
         || !List.of("smoke", "full", "retry-v2-smoke", "retry-v2-full", "retry-v3-smoke", "retry-v3-full", "image-v4-smoke", "image-v4-full").contains(phase)) {
         return BehaviorScenarioRunner.unavailable(artifacts, "baseline".equals(phase) ? "baseline" : "application");
      } else {
         // Every old paid scope is retired; no predecessor access/configuration here.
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
      }
      return retain(artifacts, summary);
   }
   private static Map<String, Object> denied(String reason) {
      var result = new LinkedHashMap<String, Object>(); result.put("kind", "LIVE_GATE"); result.put("status", "INCOMPLETE"); result.put("liveAcceptance", "INCOMPLETE"); result.put("reason", reason);
      result.put("inheritedAttemptsReserved", "UNVERIFIED"); result.put("newAttemptsReserved", "UNKNOWN"); result.put("attemptsReserved", "UNKNOWN"); result.put("remainingRequests", "UNKNOWN");
      result.put("records", List.of()); result.put("pairMechanicsObserved", false); result.put("smokeMechanicsObserved", false);
      result.put("pairs", BehaviorScenarioRunner.inventory().stream().map(row -> Map.of("scenarioId", row.get("id"), "baseline", BehaviorScenarioRunner.notRun(row, "baseline"),
         "application", BehaviorScenarioRunner.notRun(row, "application"), "comparison", "NOT_RUN", "marginalEffectDemonstrated", false)).toList()); return result;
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
      if (phase.equals("contract-v9-summary") || phase.equals("token-v8-summary") || phase.equals("current-v7-summary") || phase.equals("format-v6-summary") || phase.equals("summary") || phase.equals("retry-v2-summary") || phase.equals("retry-v3-summary") || phase.equals("image-v4-summary") || phase.equals("image-pair-v5-summary")) return; // Inspection is not acceptance.
      if (!"PASS".equals(summary.get("status"))) fail(summary.get("status") + ": " + summary.get("reason")
         + "; live ACCEPTANCE " + summary.get("liveAcceptance") + ". See target/test-flow-skill-evals/summary.json");
   }
}
