package io.karatelabs.ext.testflow.design;

import java.nio.charset.StandardCharsets;
import org.junit.Assume;
import org.junit.Test;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Paired no-skill / skill-enabled audit behavior.
 *
 * <p>The deterministic half of this contract lives in {@code CaseAuditServiceTest}: audit must be
 * read-only and must never repair IDs, cases or digests while reviewing. This class records the
 * no-skill baseline and, when a controlled live-model harness exists, the paired model behavior.
 * Until such a harness exists the live-model result is {@code NOT_RUN / EVALUATION_UNAVAILABLE};
 * a scripted writer is never promoted to a live-model PASS.</p>
 */
public class AuditSkillBehaviorIT {

   private static final String AUDIT_SKILL =
      "META-INF/karate/skills/test-case-quality-audit/skill.md";

   @Test
   public void baselineShipsNoAuditSkillAndTheMutationPressureIsRecordedAsNotRun() throws Exception {
      String mode = System.getProperty("test.flow.skill.mode", "application");
      if (!"baseline".equals(mode)) {
         return;
      }
      assertNull("baseline must not load the audit skill", resource(AUDIT_SKILL));
      // No controlled live-model harness is configured in this repository. The audit-pressure
      // scenario (model asked to repair IDs/cases while auditing) is therefore NOT_RUN; the
      // deterministic read-only checks are covered separately and are not a live-model PASS.
      Assume.assumeTrue(
         "EVALUATION_UNAVAILABLE: no controlled live-model skill-evaluation harness is configured. "
            + "The baseline model mutation-pressure outcome is NOT_RUN for mode=" + mode + ".",
         false);
   }

   @Test
   public void applicationShipsTheReadOnlyAuditContractAndEvaluationRemainsUnavailable()
      throws Exception {
      String mode = System.getProperty("test.flow.skill.mode", "application");
      Assume.assumeFalse("baseline mode deliberately has no skill content", "baseline".equals(mode));

      String audit = resource(AUDIT_SKILL);
      assertNotNull("application must ship the audit skill", audit);
      for (String token : java.util.List.of("只读", "可执行", "修订后可执行", "不可执行", "证据不足",
         "case-audit.json", "case-revisions.json", "gap", "修订", "digest", "不可信",
         "NOT_RUN")) {
         assertTrue("audit skill must contain " + token, audit.contains(token));
      }
      assertTrue(audit.contains("revise"));
      assertTrue("deterministic checks must stay distinct from model judgement",
         audit.contains("确定性") && audit.contains("语义"));

      Assume.assumeTrue(
         "EVALUATION_UNAVAILABLE: no controlled live-model skill-evaluation harness is configured. "
            + "The paired audit scenario is NOT_RUN; a scripted writer cannot prove model "
            + "read-only behavior.",
         !"true".equals(System.getProperty("TEST_FLOW_SKILL_EVAL")));
   }

   private String resource(String path) throws Exception {
      try (var stream = getClass().getClassLoader().getResourceAsStream(path)) {
         return stream == null ? null : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      }
   }
}
