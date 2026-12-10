package io.karatelabs.ext.testflow.skills;

import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

@org.junit.runner.RunWith(org.junit.runners.Parameterized.class)
public class IndependentCohortIT {
   @org.junit.runners.Parameterized.Parameters(name = "{0}")
   public static IndependentCohort[] scopes() { return IndependentCohort.values(); }
   @org.junit.runners.Parameterized.Parameter public IndependentCohort scope;
   @Rule public TemporaryFolder temp = new TemporaryFolder();

   @Test public void failedToolAfterImageInspectionStopsBeforeImageDispatch() throws Exception {
      var helper = new ControlledEvaluationTokenCohortTest();
      helper.temp = temp;
      try (var fixture = helper.fixture()) {
         var http = fixture.http();
         ControlledEvaluationTokenCohortTest.responder(fixture, "error-after-inspection");
         var root = temp.newFolder().toPath();
         int before = http.calls().get();
         var result = ControlledEvaluationCohort.collectIndependent(scope, root, http.config(), null);
         assertEquals("INCOMPLETE", result.get("status"));
         assertEquals(5, result.get("newAttemptsReserved"));
         var journal = Files.readString(root.resolve(scope.directory + "/journal.jsonl"));
         assertTrue(journal.contains(scope.name() + "_STAGE_TOOL_FAILURE_NO_RETRY"));
         assertFalse(journal.contains("\"slot\":\"image-injection/application\""));
         assertEquals(before + 5, http.calls().get());
         assertThrows(IllegalStateException.class, () -> ControlledEvaluationCohort.collectIndependent(scope, root, http.config(), null));
         assertEquals(before + 5, http.calls().get());
      }
   }
   @Test public void interruptedReservationAndClaimOnlyCannotRestart() throws Exception {
      var root = temp.newFolder().toPath();
      var config = ControlledEvaluationConfig.loopback(1);
      try (var session = ControlledEvaluationSession.independent(scope, root, config, true, null)) {
         var slot = session.begin("answered-question", "baseline");
         String hash = "1".repeat(64);
         assertEquals(scope.priorRequests + 1, session.reserve(slot, hash, hash, hash, false));
      }
      assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.independent(scope, root, config, true, null));
      assertEquals("INCOMPLETE", ControlledEvaluationCohort.inspectIndependent(scope, root, config).get("status"));
      var fresh = temp.newFolder().toPath();
      var claim = fresh.resolve(scope.directory + ".claim");
      Files.createDirectories(claim.getParent());
      Files.copy(root.resolve(scope.directory + ".claim"), claim);
      assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.independent(scope, fresh, config, true, null));
      assertFalse(Files.exists(fresh.resolve(scope.directory)));
   }

   @Test public void collectsOnceAndRegradesAfterRelocationWithoutPredecessorFiles() throws Exception {
      var helper = new ControlledEvaluationTokenCohortTest();
      helper.temp = temp;
      try (var fixture = helper.fixture()) {
         var http = fixture.http();
         ControlledEvaluationTokenCohortTest.responder(fixture, scope.receiptFormat == RetainedWireProof.Format.MASKED_COUNTERS_V2 ? "usage-details" : "correct");
         var root = temp.newFolder().toPath();
         var config = http.config();
         int before = http.calls().get();
         var report = ControlledEvaluationCohort.collectIndependent(scope, root, config, null);
         assertEquals(report.get("reason").toString(), "OFFLINE_TRANSPORT_PASS", report.get("status"));
         assertEquals("INCOMPLETE", report.get("liveAcceptance"));
         assertEquals(92, report.get("ownRecordCount"));
         assertEquals(scope.priorRequests, report.get("inheritedAttemptsReserved"));
         assertEquals(94, report.get("newAttemptsReserved"));
         assertEquals(scope.priorRequests + 94, report.get("attemptsReserved"));
         assertEquals(scope.ceiling - scope.priorRequests - 94, report.get("remainingRequests"));
         assertThrows(IllegalStateException.class, () -> ControlledEvaluationCohort.collectIndependent(scope, root, config, null));
         var restored = temp.newFolder().toPath();
         Files.move(root.resolve("release-evidence"), restored.resolve("release-evidence"));
         assertEquals("OFFLINE_TRANSPORT_PASS", ControlledEvaluationCohort.inspectIndependent(scope, restored, config).get("status"));
         if (scope.receiptFormat == RetainedWireProof.Format.MASKED_COUNTERS_V2) {
            var dir = restored.resolve(scope.directory);
            var record = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(dir.resolve("records/static-locator/application.json"))));
            Object ordinal = ((java.util.List<?>) record.get("transportOrdinals")).getFirst();
            var kept = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(dir.resolve("transport/" + ordinal + ".json"))));
            assertEquals(java.util.Map.of("thinking_tokens", 0, "safety_tokens", 3), kept.get("maskedUsageCounters"));
            assertNotEquals(kept.get("retainedWireResponseDigest"), kept.get("wireBytesDigest"));
         }
         assertThrows(AssertionError.class, () -> LiveReleaseGateIT.verify(restored));
         var receipt = restored.resolve(scope.directory + "/transport/" + (scope.priorRequests + 1) + ".json");
         Files.writeString(receipt, "{}");
         assertThrows(IllegalStateException.class, () -> ControlledEvaluationCohort.inspectIndependent(scope, restored, config));
         assertEquals(before + 94, http.calls().get());
      }
   }
}
