package io.karatelabs.ext.testflow.skills;

import java.nio.file.Path;
import java.util.Map;
import org.junit.Test;

import static org.junit.Assert.fail;

/** Read-only release check. The full-cohort reader authenticates the journal and its descendants. */
public class LiveReleaseGateIT {

   @Test public void sealedV24EvidencePassesRelease() {
      Path module = Path.of(System.getProperty("basedir", ".")).toAbsolutePath().normalize();
      Path root = Path.of(System.getProperty("test.flow.skill.evidenceRoot", module.getParent().toString()));
      verify(root);
   }

   static void verify(Path root) {
      try {
         IndependentCohort.V24.verifyPriorAccounting(root);
         var result = ControlledEvaluationCohort.inspectIndependent(IndependentCohort.V24, root, null);
         requireLivePass(result);
         // Pin the authorized run independently of the evidence directory supplied to CI.
         String expected = journalPin();
         if (!expected.equals(result.get("authenticatedJournalSha256"))) fail("v24 LIVE journal differs from the sealed release");
      } catch (RuntimeException | java.io.IOException invalid) {
         fail("v24 LIVE evidence missing or inconsistent: " + invalid.getMessage());
      }
   }

   private static String journalPin() throws java.io.IOException {
      try (var in = LiveReleaseGateIT.class.getResourceAsStream("/test-flow-behaviors/v24-journal.sha256")) {
         if (in == null) throw new java.io.IOException("missing release journal pin");
         return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.US_ASCII).trim();
      }
   }

   static void requireLivePass(Map<String, Object> inspected) {
      if (!IndependentCohort.V24.operation.equals(inspected.get("operationVersion"))
         || !Boolean.TRUE.equals(inspected.get("currentGateComplete"))
         || !"PASS".equals(inspected.get("status")) || !"PASS".equals(inspected.get("liveAcceptance"))) {
         fail("v24 LIVE release gate rejected evidence: operation=" + inspected.get("operationVersion")
            + ", status=" + inspected.get("status") + ", liveAcceptance=" + inspected.get("liveAcceptance")
            + ", complete=" + inspected.get("currentGateComplete") + ", reason=" + inspected.get("reason"));
      }
   }
}
