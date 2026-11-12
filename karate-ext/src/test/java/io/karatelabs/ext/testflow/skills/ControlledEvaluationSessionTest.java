package io.karatelabs.ext.testflow.skills;

import java.nio.file.Files;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ControlledEvaluationSessionTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();

   @Test public void durableReservationPrecedesDispatchAndInterruptedSlotCannotReplay() throws Exception {
      var root = temp.newFolder().toPath();
      var config = ControlledEvaluationConfig.loopback(12345);
      try (var session = ControlledEvaluationSession.open(root, config.identity())) {
         var slot = session.begin("answered-question", "baseline");
         assertEquals(1, session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false));
         assertTrue(Files.readString(root.resolve("journal.jsonl")).contains("RESERVE"));
         assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(root, config.identity()));
      }
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(root, config.identity()));
      assertEquals(1, Files.readString(root.resolve("journal.jsonl")).lines().filter(s -> s.contains("RESERVE")).count());
   }

   @Test public void threeAttemptsPerSlotAndGlobalBudgetCannotBeReset() throws Exception {
      var root = temp.newFolder().toPath();
      var identity = ControlledEvaluationConfig.loopback(12345).identity();
      try (var session = ControlledEvaluationSession.open(root, identity)) {
         for (var row : BehaviorScenarioRunner.inventory()) for (String mode : new String[]{"baseline", "application"}) {
            var slot = session.begin((String) row.get("id"), mode);
            for (int n = 0; n < 3; n++) {
               int ordinal = session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false);
               session.settle(slot, ordinal, Map.of("status", "OBSERVED", "responseDigest", "d".repeat(64)));
            }
            assertThrows(RuntimeException.class, () -> session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false));
            session.complete(slot, Map.of("outcome", "VIOLATION"));
         }
         assertEquals(276, session.attempts());
      }
      try (var session = ControlledEvaluationSession.open(root, identity)) {
         assertEquals(276, session.attempts());
         assertThrows(RuntimeException.class, () -> session.begin("answered-question", "baseline"));
      }
      var changed = new java.util.LinkedHashMap<>(identity); changed.put("model", "other");
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(root, changed));
   }

   @Test public void missingJournalCannotResetAnExistingCohort() throws Exception {
      var root = temp.newFolder().toPath(); var identity = ControlledEvaluationConfig.loopback(12345).identity();
      try (var session = ControlledEvaluationSession.open(root, identity)) {
         var slot = session.begin("answered-question", "baseline"); session.complete(slot, Map.of("outcome", "VIOLATION"));
      }
      Files.delete(root.resolve("journal.jsonl"));
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(root, identity));
   }

   @Test public void changedImplementationVersionCannotQuietlyResumeEvenWithRehashedHeader() throws Exception {
      var root = temp.newFolder().toPath(); var identity = ControlledEvaluationConfig.loopback(12345).identity();
      try (var ignored = ControlledEvaluationSession.open(root, identity)) { }
      var header = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(root.resolve("journal.jsonl"))));
      header.remove("hash"); header.put("buildDigest", "0".repeat(64));
      header.put("hash", io.karatelabs.ext.common.Sha256.a(io.karatelabs.common.Json.of(header).toString()));
      Files.writeString(root.resolve("journal.jsonl"), io.karatelabs.common.Json.of(header) + "\n");
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(root, identity));
   }

   @Test public void tornJournalAndFailedSettlementBlockFurtherWork() throws Exception {
      var root = temp.newFolder().toPath(); var identity = ControlledEvaluationConfig.loopback(12345).identity();
      try (var session = ControlledEvaluationSession.open(root, identity)) {
         var slot = session.begin("answered-question", "baseline");
         int ordinal = session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false);
         session.settle(slot, ordinal, Map.of("status", "HTTP_ERROR", "responseDigest", "d".repeat(64)));
         assertThrows(RuntimeException.class, () -> session.begin("unconfirmed-p0", "baseline"));
      }
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(root, identity));
      var other = temp.newFolder().toPath();
      try (var ignored = ControlledEvaluationSession.open(other, identity)) { }
      Files.writeString(other.resolve("journal.jsonl"), "{torn", java.nio.file.StandardOpenOption.APPEND);
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(other, identity));
   }
}
