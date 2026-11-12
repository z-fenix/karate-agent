package io.karatelabs.ext.testflow.skills;

import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ControlledEvaluationEntryTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();

   @Test public void ordinaryModeAndMissingAuthorizationNeverReadConfigOrConstructTransport() throws Exception {
      var root = temp.newFolder().toPath();
      for (String phase : new String[]{"baseline", "application", "smoke", "full"}) {
         assertEquals("EVALUATION_UNAVAILABLE", SkillBehaviorEvaluationIT.requestedEvaluation(root, false, "", phase, "missing.env").get("status"));
         assertEquals("EVALUATION_UNAVAILABLE", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, "wrong", phase, "missing.env").get("status"));
      }
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT)));
   }

   @Test public void summaryIsPureAndCannotLoadEvenAnExplicitInvalidCredentialFile() throws Exception {
      var root = temp.newFolder().toPath(); Files.writeString(root.resolve("fixture.env"), "invalid config; DO NOT LOAD");
      var result = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, SkillBehaviorEvaluationIT.AUTHORIZATION, "summary", "fixture.env");
      assertEquals("INCOMPLETE", result.get("status"));
      assertEquals("COHORT_LOCKED_MISSING_OR_INCONSISTENT", result.get("reason"));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT)));
   }

   @Test public void authorizedConfigurationFailureIsZeroDispatchAndTruthfulIncomplete() throws Exception {
      var root = temp.newFolder().toPath(); Files.writeString(root.resolve("fixture.env"), "ANTHROPIC_API_KEY=FakeKeyForConfig123\nANTHROPIC_BASE_URL=http://127.0.0.1:1/anthropic");
      var result = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, SkillBehaviorEvaluationIT.AUTHORIZATION, "smoke", "fixture.env");
      assertEquals("INCOMPLETE", result.get("status")); assertEquals("CONFIGURATION_REJECTED_ZERO_DISPATCH", result.get("reason"));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT)));
   }
}
