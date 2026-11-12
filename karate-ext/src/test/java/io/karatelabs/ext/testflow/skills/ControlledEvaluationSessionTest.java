package io.karatelabs.ext.testflow.skills;

import java.nio.file.Files;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ControlledEvaluationSessionTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();

   static ControlledEvaluationSession.Predecessor predecessor(java.nio.file.Path parent, Map<String, Object> identity) throws Exception {
      var root = Files.createDirectory(parent.resolve("predecessor"));
      String oldBuild = "e".repeat(64), previous = "GENESIS"; var journal = new StringBuilder();
      var receipt = Map.<String, Object>ofEntries(Map.entry("status", "TRANSPORT_FAILURE"), Map.entry("ordinal", 1),
         Map.entry("scenarioId", "answered-question"), Map.entry("mode", "baseline"), Map.entry("stageRunId", "baseline-answered-question"),
         Map.entry("identity", identity), Map.entry("dispatches", 1), Map.entry("requestObserved", true), Map.entry("httpStatus", 200),
         Map.entry("requestBytes", 3126), Map.entry("observedBytes", 3126), Map.entry("method", "POST"), Map.entry("endpoint", identity.get("endpoint")),
         Map.entry("requestDigest", "a".repeat(64)), Map.entry("request", Map.of("max_tokens", 2048, "model", "deepseek-flash", "stream", true)),
         Map.entry("settlement", "UNCERTAIN_SPENT_DO_NOT_REPLAY"));
      Files.createDirectory(root.resolve("transport"));
      String receiptText = io.karatelabs.common.Json.of(receipt).toStringPretty(); Files.writeString(root.resolve("transport/1.json"), receiptText);
      var events = java.util.List.of(
         Map.<String, Object>of("type", "HEADER", "identity", identity, "version", "controlled-cohort-v1", "buildDigest", oldBuild),
         Map.<String, Object>of("type", "BEGIN", "slot", "answered-question/baseline"),
         Map.<String, Object>of("type", "RESERVE", "slot", "answered-question/baseline", "ordinal", 1, "requestDigest", "a".repeat(64), "systemPromptDigest", "b".repeat(64), "messagesDigest", "c".repeat(64), "imageDelivered", false),
         Map.<String, Object>of("type", "SETTLE", "slot", "answered-question/baseline", "ordinal", 1, "receiptPath", "transport/1.json", "receiptDigest", io.karatelabs.ext.common.Sha256.a(receiptText), "status", "TRANSPORT_FAILURE"));
      int sequence = 0;
      for (var fields : events) {
         var event = new java.util.LinkedHashMap<String, Object>(fields); event.put("sequence", ++sequence); event.put("previous", previous); event.put("at", "synthetic");
         previous = io.karatelabs.ext.common.Sha256.a(io.karatelabs.common.Json.of(event).toString()); event.put("hash", previous);
         journal.append(io.karatelabs.common.Json.of(event)).append('\n');
      }
      Files.writeString(root.resolve("journal.jsonl"), journal);
      Files.writeString(root.resolve("summary.json"), io.karatelabs.common.Json.of(Map.of("status", "INCOMPLETE", "liveAcceptance", "INCOMPLETE", "attemptsReserved", 1, "records", java.util.List.of())).toString());
      return pins(root, identity, oldBuild, previous);
   }
   private static ControlledEvaluationSession.Predecessor pins(java.nio.file.Path root, Map<String, Object> identity, String build, String tail) throws Exception {
      var hashes = new java.util.LinkedHashMap<String, String>(); var sizes = new java.util.LinkedHashMap<String, Integer>();
      for (String file : java.util.List.of("journal.jsonl", "transport/1.json", "summary.json")) {
         byte[] bytes = Files.readAllBytes(root.resolve(file)); hashes.put(file, io.karatelabs.ext.common.Sha256.a(bytes)); sizes.put(file, bytes.length);
      }
      return new ControlledEvaluationSession.Predecessor(root, identity, hashes, sizes, build, tail);
   }

   @Test public void retryV2InheritsOriginalBudgetAndSlotLimitsAcrossRestartWithoutReset() throws Exception {
      var identity = ControlledEvaluationConfig.loopback(12345).identity();
      var predecessor = predecessor(temp.newFolder().toPath(), identity);
      byte[] original = Files.readAllBytes(predecessor.root().resolve("journal.jsonl"));
      try (var session = ControlledEvaluationSession.openRetry(predecessor)) {
         assertEquals(1, session.attempts()); assertEquals(0, session.newAttempts());
         var slot = session.begin("answered-question", "baseline");
         assertEquals(2, session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false));
         session.settle(slot, 2, Map.of("status", "OBSERVED"));
         assertEquals(3, session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false));
         session.settle(slot, 3, Map.of("status", "OBSERVED"));
         assertThrows(RuntimeException.class, () -> session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false));
         session.complete(slot, Map.of("outcome", "VIOLATION"));
         for (var row : BehaviorScenarioRunner.inventory()) for (String mode : new String[]{"baseline", "application"}) {
            if (row.get("id").equals("answered-question") && mode.equals("baseline")) continue;
            var next = session.begin((String) row.get("id"), mode);
            for (int n = 0; n < 3; n++) {
               int ordinal = session.reserve(next, "a".repeat(64), "b".repeat(64), "c".repeat(64), false);
               session.settle(next, ordinal, Map.of("status", "OBSERVED"));
            }
            session.complete(next, Map.of("outcome", "VIOLATION"));
         }
         assertEquals(276, session.attempts()); assertEquals(275, session.newAttempts());
      }
      try (var session = ControlledEvaluationSession.openRetry(predecessor)) {
         assertEquals(276, session.attempts()); assertThrows(RuntimeException.class, () -> session.begin("answered-question", "baseline"));
      }
      assertArrayEquals(original, Files.readAllBytes(predecessor.root().resolve("journal.jsonl")));
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(predecessor.successor(), identity));
      Files.delete(predecessor.successor().resolve("journal.jsonl"));
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openRetry(predecessor));
   }

   @Test public void retryV2RejectsTamperedPredecessorAndMissingOrDuplicateClaimBeforeReservation() throws Exception {
      var identity = ControlledEvaluationConfig.loopback(12345).identity();
      for (String file : java.util.List.of("journal.jsonl", "transport/1.json", "summary.json")) {
         var p = predecessor(temp.newFolder().toPath(), identity);
         Files.writeString(p.root().resolve(file), "tampered");
         assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openRetry(p));
         assertFalse(Files.exists(p.successor().resolve("journal.jsonl")));
      }
      var p = predecessor(temp.newFolder().toPath(), identity);
      try (var session = ControlledEvaluationSession.openRetry(p)) {
         assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openRetry(p));
      }
      var claim = p.successor().resolveSibling(p.successor().getFileName() + ".claim"); Files.delete(claim);
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openRetry(p));
      var q = predecessor(temp.newFolder().toPath(), identity);
      try (var session = ControlledEvaluationSession.openRetry(q)) {
         var slot = session.begin("answered-question", "baseline"); session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false);
      }
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openRetry(q));
   }

   @Test public void retryV2RejectsRehashedIncoherenceDifferentIdentityAndOrphanFence() throws Exception {
      var identity = ControlledEvaluationConfig.loopback(12345).identity();
      for (String mutation : java.util.List.of("receipt-dispatch", "receipt-ordinal", "old-build", "slot", "total", "chain")) {
         var p = predecessor(temp.newFolder().toPath(), identity);
         if (mutation.startsWith("receipt")) {
            var receipt = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(p.root().resolve("transport/1.json"))));
            receipt.put(mutation.equals("receipt-dispatch") ? "dispatches" : "ordinal", 2);
            Files.writeString(p.root().resolve("transport/1.json"), io.karatelabs.common.Json.of(receipt).toStringPretty());
         }
         var source = Files.readString(p.root().resolve("journal.jsonl"));
         if (mutation.equals("old-build")) source = source.replace("e".repeat(64), "f".repeat(64));
         if (mutation.equals("slot")) source = source.replace("answered-question/baseline", "answered-question/application");
         if (mutation.equals("chain")) source = source.replace("GENESIS", "wrong");
         var result = new StringBuilder(); String previous = "GENESIS";
         for (String line : source.lines().toList()) {
            var event = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(line)); event.remove("hash");
            if (!mutation.equals("chain")) event.put("previous", previous);
            if (mutation.startsWith("receipt") && event.get("type").equals("SETTLE"))
               event.put("receiptDigest", io.karatelabs.ext.common.Sha256.a(Files.readString(p.root().resolve("transport/1.json"))));
            previous = io.karatelabs.ext.common.Sha256.a(io.karatelabs.common.Json.of(event).toString()); event.put("hash", previous); result.append(io.karatelabs.common.Json.of(event)).append('\n');
         }
         Files.writeString(p.root().resolve("journal.jsonl"), result);
         if (mutation.equals("total")) Files.writeString(p.root().resolve("summary.json"), "{\"status\":\"INCOMPLETE\",\"liveAcceptance\":\"INCOMPLETE\",\"attemptsReserved\":0,\"records\":[]}");
         var mutated = pins(p.root(), identity, p.buildDigest(), previous);
         assertThrows(mutation, RuntimeException.class, () -> ControlledEvaluationSession.openRetry(mutated));
         assertFalse(Files.exists(p.successor().resolve("journal.jsonl")));
      }
      var p = predecessor(temp.newFolder().toPath(), identity);
      var different = new java.util.LinkedHashMap<>(identity); different.put("model", "other");
      var changed = new ControlledEvaluationSession.Predecessor(p.root(), different, p.hashes(), p.sizes(), p.buildDigest(), p.finalHash());
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openRetry(changed));
      Files.writeString(p.claim(), "orphan fence");
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openRetry(p));
   }

   @Test public void deletedSuccessorCannotBeRecreatedAsFreshCohortWhileFenceRemains() throws Exception {
      var identity = ControlledEvaluationConfig.loopback(12345).identity(); var p = predecessor(temp.newFolder().toPath(), identity);
      try (var session = ControlledEvaluationSession.openRetry(p)) { }
      try (var files = Files.walk(p.successor())) {
         for (var file : files.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(file);
      }
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(p.successor(), identity));
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openRetry(p));
   }

   static ControlledEvaluationSession.V2Predecessor v2Predecessor(java.nio.file.Path parent, Map<String, Object> identity) throws Exception {
      var original = predecessor(parent, identity);
      try (var session = ControlledEvaluationSession.openRetry(original)) {
         var slot = session.begin("answered-question", "baseline");
         for (int n = 2; n <= 3; n++) {
            int ordinal = session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false);
            var receipt = new java.util.LinkedHashMap<>(BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(original.root().resolve("transport/1.json")))));
            receipt.put("ordinal", ordinal); receipt.put("status", "OBSERVED"); receipt.put("settlement", "RESPONSE_OBSERVED");
            receipt.put("finishReason", "end_turn"); receipt.put("model", "deepseek-flash"); receipt.put("inputTokens", 17); receipt.put("outputTokens", 19);
            receipt.put("cacheReadTokens", 0); receipt.put("cacheCreationTokens", 0);
            String response = n == 2 ? "<DSML>synthetic inert final text</DSML>" : "```javascript\nStage.writeOutput('evaluation.json','{}');\n```";
            receipt.put("response", response); receipt.put("responseDigest", io.karatelabs.ext.common.Sha256.a(response)); session.settle(slot, ordinal, receipt);
         }
         session.stop("SYNTHETIC_PROTOCOL_NOT_FINISHED");
      }
      Files.writeString(original.successor().resolve("summary.json"), io.karatelabs.common.Json.of(Map.ofEntries(Map.entry("status", "INCOMPLETE"), Map.entry("liveAcceptance", "INCOMPLETE"),
         Map.entry("identity", identity), Map.entry("attemptsReserved", 3), Map.entry("inheritedAttemptsReserved", 1), Map.entry("newAttemptsReserved", 2), Map.entry("records", java.util.List.of()),
         Map.entry("remainingRequests", 273), Map.entry("smokeMechanicsObserved", false), Map.entry("lineage", original.binding()), Map.entry("cohortRoot", original.successor().toString()))).toString());
      Files.writeString(original.successor().resolve("evaluation.json"), "{\"synthetic\":\"uncompleted-intermediate\"}");
      String journal = Files.readString(original.successor().resolve("journal.jsonl"));
      var lines = journal.lines().toList();
      return v2Pins(original, (String) BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(lines.getFirst())).get("buildDigest"),
         (String) BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(lines.getLast())).get("hash"));
   }
   private static ControlledEvaluationSession.V2Predecessor v2Pins(ControlledEvaluationSession.Predecessor original, String build, String tail) throws Exception {
      var hashes = new java.util.LinkedHashMap<String, String>(); var sizes = new java.util.LinkedHashMap<String, Integer>();
      for (String file : java.util.List.of("journal.jsonl", "transport/2.json", "transport/3.json", "summary.json", "claim")) {
         byte[] bytes = Files.readAllBytes(file.equals("claim") ? original.claim() : original.successor().resolve(file));
         hashes.put(file, io.karatelabs.ext.common.Sha256.a(bytes)); sizes.put(file, bytes.length);
      }
      return new ControlledEvaluationSession.V2Predecessor(original, hashes, sizes, build, tail);
   }

   @Test public void retryV3InheritsThreeAndOnlyNamedBaselineHasSixAcrossLineage() throws Exception {
      var p = v2Predecessor(temp.newFolder().toPath(), ControlledEvaluationConfig.loopback(12345).identity());
      var original = Files.readAllBytes(p.original().root().resolve("journal.jsonl")); var v2 = Files.readAllBytes(p.root().resolve("journal.jsonl"));
      try (var session = ControlledEvaluationSession.openV3(p)) {
         assertEquals(3, session.attempts()); assertEquals(0, session.newAttempts()); assertTrue(session.records().isEmpty());
         assertEquals(Map.of("answered-question/baseline", 6), session.lineage().get("slotLimitException"));
         var baseline = session.begin("answered-question", "baseline");
         for (int n = 4; n <= 6; n++) {
            assertEquals(n, session.reserve(baseline, "a".repeat(64), "b".repeat(64), "c".repeat(64), false)); session.settle(baseline, n, Map.of("status", "OBSERVED"));
         }
         assertThrows(RuntimeException.class, () -> session.reserve(baseline, "a".repeat(64), "b".repeat(64), "c".repeat(64), false)); session.complete(baseline, Map.of("outcome", "VIOLATION"));
         outer: for (var row : BehaviorScenarioRunner.inventory()) for (String mode : new String[]{"baseline", "application"}) {
            if (session.attempts() == 276) break outer;
            if (row.get("id").equals("answered-question") && mode.equals("baseline")) continue;
            var slot = session.begin((String) row.get("id"), mode);
            for (int n = 0; n < 3; n++) {
               int ordinal = session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false); session.settle(slot, ordinal, Map.of("status", "OBSERVED"));
            }
            assertThrows(RuntimeException.class, () -> session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false)); session.complete(slot, Map.of("outcome", "VIOLATION"));
         }
         assertEquals(276, session.attempts()); assertEquals(273, session.newAttempts());
      }
      try (var session = ControlledEvaluationSession.openV3(p)) {
         assertEquals(276, session.attempts());
         var row = BehaviorScenarioRunner.inventory().getLast(); var remaining = session.begin((String) row.get("id"), "application");
         assertThrows(RuntimeException.class, () -> session.reserve(remaining, "a".repeat(64), "b".repeat(64), "c".repeat(64), false));
      }
      assertArrayEquals(original, Files.readAllBytes(p.original().root().resolve("journal.jsonl"))); assertArrayEquals(v2, Files.readAllBytes(p.root().resolve("journal.jsonl")));
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openRetry(p.original()));
   }

   @Test public void retryV3RejectsEveryPinnedPredecessorOrClaimTamperAndDeletedSuccessor() throws Exception {
      for (String file : java.util.List.of("original", "journal.jsonl", "transport/2.json", "transport/3.json", "summary.json", "claim")) {
         var p = v2Predecessor(temp.newFolder().toPath(), ControlledEvaluationConfig.loopback(12345).identity());
         var path = file.equals("original") ? p.original().root().resolve("journal.jsonl") : file.equals("claim") ? p.original().claim() : p.root().resolve(file);
         Files.writeString(path, "tampered"); assertThrows(file, RuntimeException.class, () -> ControlledEvaluationSession.openV3(p));
         assertFalse(Files.exists(p.successor().resolve("journal.jsonl")));
      }
      var p = v2Predecessor(temp.newFolder().toPath(), ControlledEvaluationConfig.loopback(12345).identity());
      try (var ignored = ControlledEvaluationSession.openV3(p)) { assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openV3(p)); }
      try (var paths = Files.walk(p.successor())) { for (var path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(path); }
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openV3(p));
      assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(p.successor(), p.original().identity()));
   }

   @Test public void retryV3RejectsRehashedV2ClaimHeaderReceiptAndCountIncoherence() throws Exception {
      for (String mutation : java.util.List.of("claim", "header", "receipt", "summary", "summary-lineage", "chain", "stop")) {
         var p = v2Predecessor(temp.newFolder().toPath(), ControlledEvaluationConfig.loopback(12345).identity());
         if (mutation.equals("receipt")) {
            var receipt = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(p.root().resolve("transport/2.json")))); receipt.put("dispatches", 2);
            Files.writeString(p.root().resolve("transport/2.json"), io.karatelabs.common.Json.of(receipt).toStringPretty());
         }
         if (mutation.equals("summary") || mutation.equals("summary-lineage")) {
            var summary = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(p.root().resolve("summary.json"))));
            if (mutation.equals("summary")) summary.put("inheritedAttemptsReserved", 0); else summary.put("lineage", Map.of());
            Files.writeString(p.root().resolve("summary.json"), io.karatelabs.common.Json.of(summary).toStringPretty());
         }
         var result = new StringBuilder(); String previous = "GENESIS";
         for (String line : Files.readString(p.root().resolve("journal.jsonl")).lines().toList()) {
            var event = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(line)); event.remove("hash"); event.put("previous", previous);
            if (event.get("type").equals("HEADER")) {
               if (mutation.equals("chain")) event.put("previous", "wrong");
               if (mutation.equals("header")) BehaviorScenarioRunner.object(event.get("lineage")).put("inheritedAttempts", 0);
               if (mutation.equals("header") || mutation.equals("claim")) {
                  var claim = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(p.original().claim())));
                  if (mutation.equals("header")) claim.put("lineage", event.get("lineage"));
                  else BehaviorScenarioRunner.object(claim.get("lineage")).put("inheritedAttempts", 0);
                  Files.writeString(p.original().claim(), io.karatelabs.common.Json.of(claim).toStringPretty());
               }
            }
            if (event.get("type").equals("SETTLE")) event.put("receiptDigest", io.karatelabs.ext.common.Sha256.a(Files.readString(p.root().resolve((String) event.get("receiptPath")))));
            if (mutation.equals("stop") && event.get("type").equals("STOP")) event.put("type", "COMPLETE");
            previous = io.karatelabs.ext.common.Sha256.a(io.karatelabs.common.Json.of(event).toString()); event.put("hash", previous); result.append(io.karatelabs.common.Json.of(event)).append('\n');
         }
         Files.writeString(p.root().resolve("journal.jsonl"), result);
         var repinned = v2Pins(p.original(), p.buildDigest(), previous);
         assertThrows(mutation, RuntimeException.class, () -> ControlledEvaluationSession.openV3(repinned)); assertFalse(Files.exists(p.successor().resolve("journal.jsonl")));
      }
   }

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
