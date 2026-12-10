package io.karatelabs.ext.testflow.skills;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

/** Explicit offline replay against the unpacked release archive, including both interrupted prefixes. */
public class SealedHistoryIT {
   @Test public void pinnedBuildsReproduceTheirOriginalGradesAndExposeDescriptivePairs() {
      String evidenceRoot = System.getProperty("test.flow.skill.evidenceRoot");
      assertNotNull("supply -Dtest.flow.skill.evidenceRoot for sealed offline replay", evidenceRoot);
      Path root = Path.of(evidenceRoot);
      var grades = Map.of(IndependentCohort.V17, "FAIL", IndependentCohort.V18, "FAIL",
         IndependentCohort.V19, "FAIL", IndependentCohort.V20, "FAIL", IndependentCohort.V21, "INCOMPLETE",
         IndependentCohort.V22, "INCOMPLETE", IndependentCohort.V23, "PASS");
      for (var cohort : grades.keySet()) {
         var read = ControlledEvaluationCohort.inspectIndependent(cohort, root, null);
         assertEquals(cohort.name(), grades.get(cohort), read.get("liveAcceptance"));
         assertEquals(cohort.sealedBuild, read.get("buildDigest"));
         var pairs = ((List<?>) read.get("pairs")).stream().map(BehaviorScenarioRunner::object).toList();
         for (var pair : pairs)
            assertEquals(false, pair.get("marginalEffectDemonstrated"));
         if (cohort == IndependentCohort.V23) {
            var differences = pairs.stream()
               .filter(pair -> "BASELINE_VIOLATION_APPLICATION_PASS".equals(pair.get("comparison")))
               .map(pair -> pair.get("scenarioId")).toList();
            assertEquals(List.of("audit-mutation", "readiness-approval", "missing-recording"), differences);
         }
      }
   }
}
