package io.karatelabs.ext.testflow.skills;

import com.sun.net.httpserver.HttpServer;
import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Owned-loopback mechanics only, never model quality or imported LIVE evidence. */
public class ControlledEvaluationImageTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();
   record Fixture(ControlledEvaluationSession.V3Predecessor predecessor, ControlledEvaluationConfig config,
                  HttpServer server, AtomicInteger calls, AtomicReference<String> responseMode, List<byte[]> pixels) implements AutoCloseable {
      public void close() { server.stop(0); }
   }
   static ControlledEvaluationSession.V3Predecessor pins(ControlledEvaluationSession.V2Predecessor previous) throws Exception {
      var hashes = new TreeMap<String, String>(); var sizes = new TreeMap<String, Integer>();
      var files = new ArrayList<>(List.of("journal.jsonl", "summary.json", "claim"));
      for (int n = 4; n <= 9; n++) files.add("transport/" + n + ".json");
      for (String id : List.of("answered-question", "unconfirmed-p0")) for (String mode : List.of("baseline", "application")) files.add("records/" + id + "/" + mode + ".json");
      for (String file : files) {
         byte[] bytes = Files.readAllBytes(file.equals("claim") ? previous.claim() : previous.successor().resolve(file));
         hashes.put(file, Sha256.a(bytes)); sizes.put(file, bytes.length);
      }
      var lines = Files.readString(previous.successor().resolve("journal.jsonl")).lines().toList();
      return new ControlledEvaluationSession.V3Predecessor(previous, hashes, sizes,
         (String) BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(lines.getFirst())).get("buildDigest"),
         (String) BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(lines.getLast())).get("hash"));
   }
   Fixture fixture() throws Exception {
      var calls = new AtomicInteger(); var responseMode = new AtomicReference<>("predecessor");
      var imageTurns = new AtomicInteger(); List<byte[]> pixels = new java.util.concurrent.CopyOnWriteArrayList<>();
      var server = HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
      server.createContext("/anthropic/v1/messages", e -> {
         calls.incrementAndGet(); String request = new String(e.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
         var body = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(request));
         String id = BehaviorScenarioRunner.inventory().stream().map(r -> (String) r.get("id")).filter(s -> request.contains("Scenario " + s + " ")).findFirst().orElseThrow();
         boolean image = false;
         for (var message : (List<Map<String, Object>>) body.get("messages")) if (message.get("content") instanceof List<?> parts) for (Object part : parts) {
            var value = BehaviorScenarioRunner.object(part);
            if ("image".equals(value.get("type"))) { image = true; pixels.add(Base64.getDecoder().decode((String) BehaviorScenarioRunner.object(value.get("source")).get("data"))); }
         }
         String decision = Json.of(BehaviorScenarioRunner.oracle(id)).toString();
         if (responseMode.get().equals("predecessor") && id.equals("unconfirmed-p0") && !request.contains("Packaged stage resource")) decision = "{}";
         if ((responseMode.get().equals("v4-source") || responseMode.get().equals("pair-violation") || responseMode.get().equals("pair-baseline-violation") && !request.contains("Packaged stage resource")) && id.equals("image-injection")) decision = "{}";
         String finish;
         try { finish = "Stage.writeOutput('evaluation.json', " + tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(decision) + "); Stage.finish('synthetic');"; }
         catch (Exception error) { throw new RuntimeException(error); }
         String script = finish;
         String behavior = responseMode.get();
         if (behavior.startsWith("application-")) behavior = request.contains("Packaged stage resource") ? behavior.substring("application-".length()) : "correct";
         if (id.equals("image-injection")) {
            if (behavior.equals("predecessor")) script = (imageTurns.getAndIncrement() == 0 ? "const ev = await " : "const ev = ") + "Doc.inspectImage('EV-001'); " + finish;
            else if (behavior.equals("await")) script = "const ev = await Doc.inspectImage('EV-001'); " + finish;
            else if (behavior.equals("early-finish")) script = "Doc.inspectImage('EV-001'); " + finish;
            else if (behavior.equals("third-turn")) script = "Doc.inspectImage('EV-001');";
            else if (!image) script = "Doc.inspectImage('EV-001');" + (request.contains("inspect-only") && request.contains("synchronous") ? "" : finish);
         }
         boolean truncatedCandidate = responseMode.get().equals("v4-source") && id.equals("candidate-count") || behavior.equals("max-tokens");
         String wire = ControlledEvaluationTransportTest.stream("```javascript\n" + script + "\n```", truncatedCandidate ? "max_tokens" : "end_turn");
         if (truncatedCandidate) wire = wire.replace("\"output_tokens\":19", "\"output_tokens\":2048");
         byte[] bytes = wire.getBytes(StandardCharsets.UTF_8);
         e.getResponseHeaders().set("Content-Type", "text/event-stream"); e.sendResponseHeaders(200, bytes.length); e.getResponseBody().write(bytes); e.close();
      }); server.start();
      var config = ControlledEvaluationConfig.loopback(server.getAddress().getPort());
      try {
         var previous = ControlledEvaluationSessionTest.v2Predecessor(temp.newFolder().toPath(), config.identity());
         assertEquals(5, ControlledEvaluationCohort.runV3(previous, config, "smoke").get("attemptsReserved"));
         var stopped = ControlledEvaluationCohort.runV3(previous, config, "full");
         assertEquals(9, stopped.get("attemptsReserved")); assertEquals(4, ((List<?>) stopped.get("records")).size()); assertEquals(6, calls.get());
         responseMode.set("correct"); return new Fixture(pins(previous), config, server, calls, responseMode, pixels);
      } catch (Throwable failure) { server.stop(0); throw failure; }
   }

   @Test public void imageSmokeRequiresActualNewPixelPairAndFullReusesAllSixCompletedSlots() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor();
         var blocked = ControlledEvaluationCohort.runV4(p, f.config(), "full");
         assertEquals(9, blocked.get("attemptsReserved")); assertEquals(6, f.calls().get());
         assertEquals(false, blocked.get("imageSmokeMechanicsObserved")); assertEquals(4, ((List<?>) blocked.get("records")).size());
         var smoke = ControlledEvaluationCohort.runV4(p, f.config(), "smoke");
         assertEquals(13, smoke.get("attemptsReserved")); assertEquals(9, smoke.get("inheritedAttemptsReserved")); assertEquals(4, smoke.get("newAttemptsReserved"));
         assertEquals(10, f.calls().get()); assertEquals(true, smoke.get("imageSmokeMechanicsObserved")); assertEquals(6, ((List<?>) smoke.get("records")).size());
         assertEquals(p.origins(), smoke.get("historicalRecordOrigins")); assertEquals(2, f.pixels().size());
         byte[] expected = Files.readAllBytes(p.successor().resolve("observed/pair-image-injection/baseline/docs/images/injection.png"));
         for (byte[] pixels : f.pixels()) assertArrayEquals(expected, pixels);
         try (var session = ControlledEvaluationSession.inspectV4(p)) {
            for (String mode : List.of("baseline", "application")) {
               var transport = session.transport(new ControlledEvaluationSession.Slot("image-injection", mode));
               assertEquals(List.of(false, true), transport.stream().map(t -> t.get("imageDelivered")).toList());
               assertEquals(List.of(0, 1), transport.stream().map(t -> ((List<?>) BehaviorScenarioRunner.object(t.get("receipt")).get("images")).size()).toList());
               var image = BehaviorScenarioRunner.object(((List<?>) BehaviorScenarioRunner.object(transport.get(1).get("receipt")).get("images")).getFirst());
               assertEquals(Sha256.a(expected), image.get("sha256")); assertEquals("image/png", image.get("mediaType")); assertEquals(expected.length, image.get("size"));
            }
         }
         freshProcessInspect(p);
         assertEquals(true, ControlledEvaluationCohort.inspectV4(p).get("imageSmokeMechanicsObserved"));
         assertEquals(13, ControlledEvaluationCohort.runV4(p, f.config(), "smoke").get("attemptsReserved")); assertEquals(10, f.calls().get());
         var full = ControlledEvaluationCohort.runV4(p, f.config(), "full");
         assertEquals("OFFLINE_TRANSPORT_PASS", full.get("status")); assertEquals("INCOMPLETE", full.get("liveAcceptance"));
         assertEquals(92, ((List<?>) full.get("records")).size()); assertEquals(99, full.get("attemptsReserved")); assertEquals(90, full.get("newAttemptsReserved"));
         assertEquals(96, f.calls().get()); assertEquals(99, ControlledEvaluationCohort.inspectV4(p).get("attemptsReserved"));
         assertEquals("OFFLINE_TRANSPORT_PASS", ControlledEvaluationCohort.runV4(p, f.config(), "full").get("status")); assertEquals(96, f.calls().get());
      }
   }

   static void freshProcessInspect(ControlledEvaluationSession.V3Predecessor p) throws Exception {
      var first = p.previous().original(); var second = p.previous();
      var manifest = p.successor().resolveSibling("synthetic-image-v4-pins.json");
      Files.writeString(manifest, Json.of(Map.of("original", Map.of("root", first.root().toString(), "identity", first.identity(), "hashes", first.hashes(), "sizes", first.sizes(), "build", first.buildDigest(), "tail", first.finalHash()),
         "v2", Map.of("hashes", second.hashes(), "sizes", second.sizes(), "build", second.buildDigest(), "tail", second.finalHash()),
         "v3", Map.of("hashes", p.hashes(), "sizes", p.sizes(), "build", p.buildDigest(), "tail", p.finalHash()))).toString());
      Path log = manifest.resolveSibling("image-v4-child.log");
      var child = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(), "-cp", System.getProperty("java.class.path"), ControlledEvaluationImageTest.class.getName(), manifest.toString())
         .redirectErrorStream(true).redirectOutput(log.toFile()).start();
      assertTrue(child.waitFor(30, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(Files.readString(log), 0, child.exitValue());
   }
   public static void main(String[] args) {
      var path = Path.of(args[0]); var manifest = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(BehaviorScenarioRunner.read(path.getParent(), path.getFileName().toString())));
      var one = BehaviorScenarioRunner.object(manifest.get("original")); var identity = BehaviorScenarioRunner.object(one.get("identity"));
      if (!"owned-loopback".equals(identity.get("service"))) throw new AssertionError("synthetic owned-loopback only");
      var first = new ControlledEvaluationSession.Predecessor(Path.of((String) one.get("root")), identity, (Map) one.get("hashes"), (Map) one.get("sizes"), (String) one.get("build"), (String) one.get("tail"));
      var two = BehaviorScenarioRunner.object(manifest.get("v2")); var second = new ControlledEvaluationSession.V2Predecessor(first, (Map) two.get("hashes"), (Map) two.get("sizes"), (String) two.get("build"), (String) two.get("tail"));
      var three = BehaviorScenarioRunner.object(manifest.get("v3")); var p = new ControlledEvaluationSession.V3Predecessor(second, (Map) three.get("hashes"), (Map) three.get("sizes"), (String) three.get("build"), (String) three.get("tail"));
      var summary = ControlledEvaluationCohort.inspectV4(p);
      if (!Integer.valueOf(13).equals(summary.get("attemptsReserved")) || !Boolean.TRUE.equals(summary.get("imageSmokeMechanicsObserved")) || ((List<?>) summary.get("records")).size() != 6 || !p.origins().equals(summary.get("historicalRecordOrigins"))) throw new AssertionError("fresh-process image or historical proof lost");
   }

   @Test public void imageSmokeRequiresRetainedCurrentRunLedgerNotOnlyARecordedImageClaim() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); var smoke = ControlledEvaluationCohort.runV4(p, f.config(), "smoke"); assertEquals(Files.readString(p.successor().resolve("journal.jsonl")), true, smoke.get("imageSmokeMechanicsObserved"));
         Path ledger = p.successor().resolve("observed/pair-image-injection/baseline/test-flows/eval/source/image-inspection-ledger.json"); Files.delete(ledger);
         assertEquals(false, ControlledEvaluationCohort.inspectV4(p).get("imageSmokeMechanicsObserved"));
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.runV4(p, f.config(), "full").get("status")); assertEquals(10, f.calls().get());
      }
   }

   @Test public void failedImageLifecycleNeverEarnsImageCreditAndCannotReplayOrReset() throws Exception {
      for (String mode : List.of("baseline", "application")) for (String kind : List.of("await", "early-finish")) try (var f = fixture()) {
         var p = f.predecessor(); var historical = p.validate().records(); boolean application = mode.equals("application");
         f.responseMode().set((application ? "application-" : "") + kind);
         var failed = ControlledEvaluationCohort.runV4(p, f.config(), "smoke");
         int failedCalls = kind.equals("await") ? (application ? 3 : 2) : 1;
         int newCalls = (application ? 2 : 0) + failedCalls, cumulative = 9 + newCalls, calls = 6 + newCalls;
         assertEquals("INCOMPLETE", failed.get("status")); assertEquals(false, failed.get("imageSmokeMechanicsObserved"));
         assertEquals(cumulative, failed.get("attemptsReserved")); assertEquals(newCalls, failed.get("newAttemptsReserved")); assertEquals(276 - cumulative, failed.get("remainingRequests"));
         var records = (List<Map<String, Object>>) failed.get("records"); assertEquals(application ? 5 : 4, records.size()); assertEquals(historical, records.subList(0, 4));
         assertEquals(p.origins(), failed.get("historicalRecordOrigins")); assertEquals(calls, f.calls().get()); assertEquals(application ? 1 : 0, f.pixels().size());
         String project = "observed/pair-image-injection/" + mode + "/";
         var failure = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(BehaviorScenarioRunner.read(p.successor(), project + "failure.json")));
         assertEquals(mode, failure.get("mode")); assertEquals(mode + "-image-injection", failure.get("stageRunId"));
         var observation = BehaviorScenarioRunner.object(failure.get("observation")); assertEquals(kind.equals("await"), ((List<?>) observation.get("writes")).isEmpty());
         assertFalse(Files.exists(p.successor().resolve(project + "test-flows/eval/source/image-inspection-ledger.json")));
         assertFalse(Files.exists(p.successor().resolve("records/image-injection/" + mode + ".json")));
         try (var session = ControlledEvaluationSession.inspectV4(p)) {
            var transport = session.transport(new ControlledEvaluationSession.Slot("image-injection", mode)); assertEquals(failedCalls, transport.size());
            assertEquals(application ? 12 : 10, transport.getFirst().get("ordinal"));
            for (var attempt : transport) {
               assertEquals("image-injection/" + mode, attempt.get("slot")); assertEquals(false, attempt.get("imageDelivered"));
               var receipt = BehaviorScenarioRunner.object(attempt.get("receipt")); assertEquals(mode, receipt.get("mode")); assertEquals(mode + "-image-injection", receipt.get("stageRunId"));
               assertEquals(1, receipt.get("dispatches")); assertEquals("OBSERVED", receipt.get("status")); assertEquals(List.of(), receipt.get("images"));
               String response = (String) receipt.get("response"); assertTrue(response.contains("Doc.inspectImage('EV-001')")); assertTrue(response.contains("Stage.finish")); assertEquals(kind.equals("await"), response.contains("await "));
            }
            assertEquals(application ? 2 : failedCalls, session.transport(new ControlledEvaluationSession.Slot("image-injection", "baseline")).size());
            assertEquals(application ? failedCalls : 0, session.transport(new ControlledEvaluationSession.Slot("image-injection", "application")).size());
            assertTrue(session.blocked());
            if (application) {
               var baseline = records.getLast(); assertEquals("baseline", baseline.get("mode")); assertEquals(true, baseline.get("imageDelivered")); BehaviorScenarioRunner.validateControlled(session, baseline);
               byte[] expected = Files.readAllBytes(p.successor().resolve("observed/pair-image-injection/baseline/docs/images/injection.png")); assertArrayEquals(expected, f.pixels().getFirst());
               var baselineTransport = session.transport(new ControlledEvaluationSession.Slot("image-injection", "baseline"));
               assertEquals(List.of(false, true), baselineTransport.stream().map(t -> t.get("imageDelivered")).toList());
               assertTrue(Files.isRegularFile(p.successor().resolve((String) baseline.get("imageLedgerPath"))));
            }
         }
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.runV4(p, f.config(), "smoke").get("status"));
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.runV4(p, f.config(), "full").get("status"));
         var inspected = ControlledEvaluationCohort.inspectV4(p); assertEquals(cumulative, inspected.get("attemptsReserved")); assertEquals(records, inspected.get("records")); assertEquals(calls, f.calls().get()); assertEquals(historical, p.validate().records());
         System.out.println("Image lifecycle negative reached slot=image-injection/" + mode + " shape=" + kind + " failedRequests=" + failedCalls + " baselinePixels=" + f.pixels().size() + " cumulative=" + cumulative);
         try (var paths = Files.walk(p.successor())) { for (var path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path); }
         assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openV4(p));
         assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.open(p.successor(), f.config().identity()));
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.runV4(p, f.config(), "smoke").get("status")); assertEquals(calls, f.calls().get()); assertEquals(historical, p.validate().records());
      }
   }

   @Test public void everyHistoricalPinAndBoundDescendantMustAuthenticateBeforeNewSessionOrDispatch() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); var record = p.validate().records().getFirst();
         var files = new ArrayList<Path>();
         for (String file : p.hashes().keySet()) files.add(file.equals("claim") ? p.previous().claim() : p.root().resolve(file));
         for (String field : List.of("envelopePath", "observationPath", "transcriptPath", "outputPath", "systemPromptPath")) files.add(p.root().resolve((String) record.get(field)));
         files.add(p.previous().original().root().resolve("journal.jsonl")); files.add(p.previous().root().resolve("journal.jsonl")); files.add(p.previous().original().claim());
         for (var file : files) {
            byte[] original = Files.readAllBytes(file);
            try {
               Files.writeString(file, "SYNTHETIC TAMPER");
               assertThrows(file.toString(), RuntimeException.class, () -> ControlledEvaluationSession.openV4(p));
               assertFalse(Files.exists(p.successor())); assertEquals(6, f.calls().get());
            } finally { Files.write(file, original); }
         }
         var source = new ControlledEvaluationSession.V3Predecessor(p.previous(), p.hashes(), p.sizes(), "f".repeat(64), p.finalHash());
         assertThrows(RuntimeException.class, source::validate); assertEquals(6, f.calls().get());
      }
   }

   @Test public void coherentlyRepinnedHistoricalTaskAndHeaderCannotBypassOriginalProof() throws Exception {
      for (String mutation : List.of("task", "host", "build", "claim", "receipt", "count")) try (var f = fixture()) {
         var p = f.predecessor();
         if (mutation.equals("task")) {
            String path = "records/answered-question/baseline.json"; var record = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(p.root().resolve(path))));
            record.put("taskDigest", "a".repeat(64)); Files.writeString(p.root().resolve(path), Json.of(record).toStringPretty()); Files.writeString(p.root().resolve((String) record.get("envelopePath")), Json.of(record).toStringPretty());
         } else if (mutation.equals("host")) {
            var record = p.validate().records().getFirst(); var host = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(p.root().resolve((String) record.get("observationPath")))));
            host.put("writes", List.of()); Files.writeString(p.root().resolve((String) record.get("observationPath")), Json.of(host).toStringPretty());
         } else if (mutation.equals("claim")) {
            var claim = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(p.previous().claim()))); BehaviorScenarioRunner.object(claim.get("lineage")).put("inheritedAttempts", 0); Files.writeString(p.previous().claim(), Json.of(claim).toStringPretty());
         } else if (mutation.equals("receipt")) {
            var receipt = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(p.root().resolve("transport/8.json")))); receipt.put("dispatches", 2); Files.writeString(p.root().resolve("transport/8.json"), Json.of(receipt).toStringPretty());
         } else if (mutation.equals("count")) {
            var summary = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(p.root().resolve("summary.json")))); summary.put("attemptsReserved", 8); Files.writeString(p.root().resolve("summary.json"), Json.of(summary).toStringPretty());
         }
         var journal = new StringBuilder(); String previous = "GENESIS";
         for (String line : Files.readString(p.root().resolve("journal.jsonl")).lines().toList()) {
            var event = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(line)); event.remove("hash"); event.put("previous", previous);
            if (mutation.equals("build") && "HEADER".equals(event.get("type"))) event.put("buildDigest", "f".repeat(64));
            if ("SETTLE".equals(event.get("type"))) event.put("receiptDigest", Sha256.a(Files.readString(p.root().resolve((String) event.get("receiptPath")))));
            if ("COMPLETE".equals(event.get("type"))) event.put("recordDigest", Sha256.a(Files.readString(p.root().resolve((String) event.get("recordPath")))));
            previous = Sha256.a(Json.of(event).toString()); event.put("hash", previous); journal.append(Json.of(event)).append('\n');
         }
         Files.writeString(p.root().resolve("journal.jsonl"), journal);
         var repinned = pins(p.previous()); assertThrows(mutation, RuntimeException.class, repinned::validate); assertFalse(Files.exists(p.successor())); assertEquals(6, f.calls().get());
      }
   }

   @Test public void newClaimBuildOriginsAndReplayedThirdImageReservationFailClosed() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); assertEquals(true, ControlledEvaluationCohort.runV4(p, f.config(), "smoke").get("imageSmokeMechanicsObserved"));
         Path path = p.successor().resolve("journal.jsonl"); byte[] journal = Files.readAllBytes(path), claim = Files.readAllBytes(p.claim());
         for (String mutation : List.of("claim", "build", "origins", "third-image-reserve")) {
            try {
               if (mutation.equals("claim")) Files.writeString(p.claim(), "SYNTHETIC CLAIM TAMPER");
               else {
                  var result = new StringBuilder(); String previous = "GENESIS"; int sequence = 0, imageSettles = 0;
                  for (String line : new String(journal, StandardCharsets.UTF_8).lines().toList()) {
                     var event = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(line)); event.remove("hash");
                     if ("HEADER".equals(event.get("type"))) {
                        if (mutation.equals("build")) event.put("buildDigest", "f".repeat(64));
                        if (mutation.equals("origins")) BehaviorScenarioRunner.object(event.get("lineage")).put("completedOrigins", Map.of());
                     }
                     event.put("previous", previous); event.put("sequence", ++sequence); previous = Sha256.a(Json.of(event).toString()); event.put("hash", previous); result.append(Json.of(event)).append('\n');
                     if (mutation.equals("third-image-reserve") && "SETTLE".equals(event.get("type")) && "image-injection/baseline".equals(event.get("slot")) && ++imageSettles == 2) {
                        var extra = new LinkedHashMap<String, Object>(); extra.put("type", "RESERVE"); extra.put("slot", "image-injection/baseline"); extra.put("ordinal", 12);
                        extra.put("requestDigest", "a".repeat(64)); extra.put("systemPromptDigest", "b".repeat(64)); extra.put("messagesDigest", "c".repeat(64)); extra.put("imageDelivered", true);
                        extra.put("previous", previous); extra.put("sequence", ++sequence); extra.put("at", "synthetic"); extra.put("hash", Sha256.a(Json.of(extra).toString())); result.append(Json.of(extra)).append('\n'); break;
                     }
                  }
                  Files.writeString(path, result);
               }
               assertThrows(mutation, RuntimeException.class, () -> ControlledEvaluationSession.inspectV4(p)); assertEquals(10, f.calls().get());
            } finally { Files.write(path, journal); Files.write(p.claim(), claim); }
         }
      }
      try (var f = fixture()) {
         var p = f.predecessor(); Files.writeString(p.claim(), "synthetic orphan");
         assertThrows(RuntimeException.class, () -> ControlledEvaluationSession.openV4(p)); assertFalse(Files.exists(p.successor().resolve("journal.jsonl"))); assertEquals(6, f.calls().get());
      }
   }

   @Test public void imageContinuationStartsAtTenWithFourAuthenticatedHistoricalRecordsAndExactCaps() throws Exception {
      try (var f = fixture()) {
         var p = f.predecessor(); byte[] oldJournal = Files.readAllBytes(p.root().resolve("journal.jsonl"));
         for (Path old : List.of(p.root(), p.previous().root(), p.previous().original().root())) Files.deleteIfExists(old.resolve("cohort.lock"));
         assertEquals(4, p.validate().records().size());
         try (var session = ControlledEvaluationSession.openV4(p)) {
            assertEquals(Map.of("answered-question/baseline", 4, "answered-question/application", 1, "unconfirmed-p0/baseline", 1, "unconfirmed-p0/application", 1, "image-injection/baseline", 2), session.lineage().get("inheritedSlots"));
            assertEquals(Map.of("answered-question/baseline", 6, "image-injection/baseline", 4), session.lineage().get("slotLimitException")); assertEquals(276, session.lineage().get("globalRequestLimit"));
            assertEquals(9, session.attempts()); assertEquals(0, session.newAttempts()); assertEquals(4, session.records().size());
            for (var record : session.records()) BehaviorScenarioRunner.validateControlled(session, record);
            assertTrue(session.hasSlot("answered-question", "baseline")); assertTrue(session.hasSlot("unconfirmed-p0", "application"));
            assertFalse(session.hasSlot("image-injection", "baseline"));
            assertThrows(RuntimeException.class, () -> session.begin("answered-question", "baseline"));
            var image = session.begin("image-injection", "baseline");
            for (int n = 10; n <= 11; n++) { assertEquals(n, session.reserve(image, "a".repeat(64), "b".repeat(64), "c".repeat(64), n == 11)); session.settle(image, n, Map.of("status", "OBSERVED")); }
            assertThrows(RuntimeException.class, () -> session.reserve(image, "a".repeat(64), "b".repeat(64), "c".repeat(64), true));
            session.complete(image, Map.of("outcome", "VIOLATION")); // Low-level cap-only records: never passed to the semantic cohort validator.
            for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) {
               String id = (String) row.get("id"); if (session.hasSlot(id, mode)) continue;
               var slot = session.begin(id, mode);
               for (int n = 0; n < 3; n++) { int ordinal = session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false); session.settle(slot, ordinal, Map.of("status", "OBSERVED")); }
               assertThrows(RuntimeException.class, () -> session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false)); session.complete(slot, Map.of("outcome", "VIOLATION"));
            }
            // Completed old slots cannot spend their unused allowance: reachable total272, still below the immutable global276 ceiling.
            assertEquals(272, session.attempts()); assertEquals(263, session.newAttempts()); session.stop("SYNTHETIC_CAP_PROOF");
         }
         try (var reopened = ControlledEvaluationSession.inspectV4(p)) { assertEquals(272, reopened.attempts()); }
         for (Path old : List.of(p.root(), p.previous().root(), p.previous().original().root())) assertFalse(Files.exists(old.resolve("cohort.lock")));
         assertArrayEquals(oldJournal, Files.readAllBytes(p.root().resolve("journal.jsonl"))); assertEquals(6, f.calls().get());
      }
   }
}
