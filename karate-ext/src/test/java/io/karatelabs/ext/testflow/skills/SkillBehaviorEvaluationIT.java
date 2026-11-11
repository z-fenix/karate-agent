package io.karatelabs.ext.testflow.skills;

import java.nio.file.Path;
import org.junit.Assume;
import org.junit.Test;
import static org.junit.Assert.fail;

/** Explicit live gate. No provider discovery or transport is reachable from this entry point. */
public class SkillBehaviorEvaluationIT {
   @Test public void requiredLiveBaselineApplicationGate() {
      Assume.assumeTrue("Routine offline discovery: live evaluation not requested",
         Boolean.getBoolean("TEST_FLOW_SKILL_EVAL"));
      String mode = System.getProperty("test.flow.skill.mode", "application");
      var summary = BehaviorScenarioRunner.unavailable(Path.of("target/test-flow-skill-evals"), mode);
      fail(summary.get("status") + ": " + summary.get("reason")
         + " All 46 baseline/application pairs NOT_RUN; live ACCEPTANCE INCOMPLETE. See target/test-flow-skill-evals/summary.json");
   }
}
