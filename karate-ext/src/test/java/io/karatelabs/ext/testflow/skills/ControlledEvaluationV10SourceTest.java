package io.karatelabs.ext.testflow.skills;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import static org.junit.Assert.*;

/** Historical inference bytes are an owning resource, not a rendering of today's contract. */
public class ControlledEvaluationV10SourceTest {
   static Map<String, Object> original(Map<String, Object> row, String mode) {
      try {
         return (Map<String, Object>) BehaviorScenarioRunner.class.getDeclaredMethod("originalV10InputProfile", Map.class, String.class).invoke(null, row, mode);
      } catch (NoSuchMethodException absent) { fail("closed v10 requires an independent frozen input profile"); return null;
      } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
   }
   @Test public void approvedOriginalSourceAuthenticatesAllTwoHundredFortyEightOriginsWithoutLocksOrWrites() throws Exception {
      String worktree = System.getProperty("test.flow.v10.readOnlyWorktree");
      Assume.assumeNotNull(worktree); // Explicit offline historical audit only; regular tests use owned fixtures.
      Object source;
      try { source = ControlledEvaluationSession.class.getDeclaredMethod("approvedV10Source", Path.class).invoke(null, Path.of(worktree)); }
      catch (NoSuchMethodException absent) { fail("approved closed-v10 read-only adapter is missing"); return; }
      var validate = source.getClass().getDeclaredMethod("validate"); validate.setAccessible(true);
      var typed = (ControlledEvaluationSession.V10Source) source;
      var before = ControlledEvaluationFormatTest.snapshot(typed.root()); byte[] claim = Files.readAllBytes(typed.claim());
      var beforeV9 = ControlledEvaluationFormatTest.snapshot(typed.previous().root());
      try (var channel = java.nio.channels.FileChannel.open(typed.root().resolve("cohort.lock"), StandardOpenOption.WRITE);
           var held = channel.lock();
           var channelV9 = java.nio.channels.FileChannel.open(typed.previous().root().resolve("cohort.lock"), StandardOpenOption.WRITE);
           var heldV9 = channelV9.lock();
           var view = (ControlledEvaluationSession) validate.invoke(source)) {
         assertTrue(held.isValid()); assertTrue(heldV9.isValid());
         assertEquals(266, view.attempts()); assertEquals(217, view.inheritedAttempts()); assertEquals(49, view.newAttempts()); assertEquals(48, view.records().size());
         var summary = ControlledEvaluationCohort.inspectHost(ControlledEvaluationSession.approvedV9Source(ControlledEvaluationSession.approvedContractPredecessor(Path.of(worktree))));
         assertEquals("FAIL", summary.get("status")); assertEquals(44, summary.get("carriedRecordCount")); assertEquals(92, summary.get("currentRecordCount"));
         assertEquals(6, ((List<?>) summary.get("currentApplicationViolations")).size());
         assertEquals(200, summary.get("historicalRecordCount"));
      }
      ControlledEvaluationFormatTest.assertSnapshot(before, typed.root()); ControlledEvaluationFormatTest.assertSnapshot(beforeV9, typed.previous().root());
      assertArrayEquals(claim, Files.readAllBytes(typed.claim()));
   }
   @Test public void frozenInferenceOptionsAreDeeplyImmutable() {
      var row = BehaviorScenarioRunner.inventory().getFirst(); var profile = original(row, "baseline");
      var request = BehaviorScenarioRunner.object(profile.get("requestProfile"));
      var keys = (List<Object>) request.get("requestKeys");
      try { assertThrows(UnsupportedOperationException.class, () -> keys.add("attacker-option")); }
      finally { if (keys.contains("attacker-option")) keys.remove("attacker-option"); }
      var thinking = BehaviorScenarioRunner.object(BehaviorScenarioRunner.object(request.get("soleAdditionalOption")).get("thinking"));
      try { assertThrows(UnsupportedOperationException.class, () -> thinking.put("type", "enabled")); }
      finally { if (!"disabled".equals(thinking.get("type"))) thinking.put("type", "disabled"); }
      assertEquals(profile, original(row, "baseline"));
   }
   @Test public void frozenOwningInputsRetainActualTaskSystemResourceAndBothFieldRevisions() throws Exception {
      // Replacing the historical profile with current contract rendering must break the exact observed-byte assertions.
      Map<String, Object> frozen;
      try (var stream = getClass().getResourceAsStream("/test-flow-behaviors/frozen-host-composition-v10.json")) {
         assertNotNull(stream); byte[] bytes = stream.readAllBytes(); assertEquals(873112, bytes.length);
         assertEquals("bd84dddb20eae11462cfb55f64d0ed185539ec03ccadae9dbe14826260edd05c", Sha256.a(bytes));
         frozen = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(new String(bytes, StandardCharsets.UTF_8)));
      }
      for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) {
         var stored = BehaviorScenarioRunner.object(BehaviorScenarioRunner.object(frozen.get("profiles")).get(row.get("id")));
         var actual = original(row, mode); assertEquals(stored.get("task"), actual.get("task"));
         assertEquals(stored.get(mode), Sha256.a((String) actual.get("system")));
         assertEquals(stored.get("decisionContractRevision"), actual.get("decisionContractRevision"));
         assertEquals(mode.equals("application") ? stored.get("resources") : List.of(), actual.get("resourceOrder"));
         var assets = BehaviorScenarioRunner.object(frozen.get("assets")); var selected = BehaviorScenarioRunner.object(actual.get("renderedResources"));
         for (String path : selected.keySet()) assertEquals(assets.get(path), selected.get(path));
         assertEquals(stored.get("requestProfile"), actual.get("requestProfile"));
         String id = (String) row.get("id");
         assertEquals(id.equals("api-replaces-general") ? "format-v9/general-methods-applicability@2" : id.equals("prompt-version-overwrite") ? "format-v9/version-preservation-plan@2" : "format-v9", actual.get("decisionContractRevision"));
         assertThrows(UnsupportedOperationException.class, () -> actual.put("task", "forged"));
      }
   }
}
