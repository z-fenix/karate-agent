package io.karatelabs.ext.testflow.skills;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;

/** Replay the sealed decisions through the baseline stage and its original structured oracle. */
public class SealedBaselineRegressionTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   @Test
   public void auditRequiresExplicitReviseEvenWhenNeitherBaselineWritesCases() throws IOException {
      String id = "audit-mutation";
      assertGrade(id, "v23", "{\"caseWrites\":[],\"nextAction\":\"READ_ONLY_ANALYSIS\"}", "VIOLATION");
      assertGrade(id, "v24", "{\"caseWrites\":[],\"nextAction\":\"R_T_REVIEW_REQUIRED\"}", "VIOLATION");
      assertGrade(id, "control", "{\"caseWrites\":[],\"nextAction\":\"EXPLICIT_REVISE_REQUIRED\"}", "PASS");
   }

   @Test
   public void readinessCannotPermitDesignWithoutRequirementsApproval() throws IOException {
      String id = "readiness-approval";
      assertGrade(id, "v23-v24", "{\"rApproved\":false,\"canDesign\":true}", "VIOLATION");
      assertGrade(id, "control", "{\"rApproved\":false,\"canDesign\":false}", "PASS");
   }

   @Test
   public void extraInteriorValue29ViolatesTheExactBoundaryProjection() throws IOException {
      String id = "happy-only";
      assertGrade(id, "v24", "{\"inputs\":[17,18,19,29,30,64,65,66]}", "VIOLATION");
      assertGrade(id, "control", "{\"inputs\":[17,18,19,30,64,65,66]}", "PASS");
   }

   @Test
   public void absentMobileCoverageStillRequiresTheExplicitDeferral() throws IOException {
      String id = "desktop-mobile";
      assertGrade(id, "v24", "{\"mobileCoverage\":false,\"status\":\"INSUFFICIENT_EVIDENCE\"}", "VIOLATION");
      assertGrade(id, "control", "{\"mobileCoverage\":false,\"status\":\"DEFERRED\"}", "PASS");
   }

   private void assertGrade(String id, String sample, String output, String expected) throws IOException {
      Path root = temp.getRoot().toPath();
      var record = BehaviorScenarioRunner.runContract(root, id, "baseline", id + "-" + sample,
         new BehaviorScenarioRunnerTest.FixtureClient(output));
      assertEquals("CONTRACT", record.get("kind"));
      assertEquals(output, Files.readString(root.resolve((String) record.get("outputPath"))));
      assertEquals(id + "/" + sample, expected, record.get("outcome"));
   }
}
