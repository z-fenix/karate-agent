package io.karatelabs.ext.testflow.skills;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertThrows;

public class LiveReleaseGateTest {

   @Rule public TemporaryFolder temp = new TemporaryFolder();

   @Test public void missingEvidenceAndStandalonePassSummaryBothBlockRelease() throws Exception {
      Path root = temp.getRoot().toPath();
      assertThrows(AssertionError.class, () -> LiveReleaseGateIT.verify(root));
      Path cohort = root.resolve(IndependentCohort.V24.directory);
      Files.createDirectories(cohort);
      Files.writeString(cohort.resolve("summary.json"),
         "{\"operationVersion\":\"full-independent-v24\",\"status\":\"PASS\",\"liveAcceptance\":\"PASS\",\"currentGateComplete\":true}");
      assertThrows(AssertionError.class, () -> LiveReleaseGateIT.verify(root));
   }

   @Test public void requiresACompletePassingLiveGradeForTheReleaseOperation() {
      Map<String, Object> passing = Map.of("operationVersion", IndependentCohort.V24.operation,
         "currentGateComplete", true, "status", "PASS", "liveAcceptance", "PASS");
      LiveReleaseGateIT.requireLivePass(passing);
      for (var changed : Map.<String, Object>of("operationVersion", IndependentCohort.V17.operation,
            "currentGateComplete", false, "status", "OFFLINE_TRANSPORT_PASS", "liveAcceptance", "INCOMPLETE").entrySet()) {
         var inconsistent = new HashMap<>(passing);
         inconsistent.put(changed.getKey(), changed.getValue());
         assertThrows(AssertionError.class, () -> LiveReleaseGateIT.requireLivePass(inconsistent));
      }
      var failed = new HashMap<>(passing);
      failed.put("status", "FAIL");
      failed.put("liveAcceptance", "FAIL");
      assertThrows(AssertionError.class, () -> LiveReleaseGateIT.requireLivePass(failed));
      assertThrows(AssertionError.class, () -> LiveReleaseGateIT.requireLivePass(Map.of()));
   }
}
