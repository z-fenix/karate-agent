package io.karatelabs.ext.testflow.skills;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Complete owned-loopback HTTP/stage lifecycle; never LIVE or controller activation. */
public class ControlledEvaluationFullCohortTest {
   @ClassRule public static TemporaryFolder temp = new TemporaryFolder() {
      @Override protected void after() { /* Retain native test-owned artifacts under the startup-owned JVM tmp. */ }
   };
   private static Fixture shared;
   @Rule public org.junit.rules.ErrorCollector r1Errors = new org.junit.rules.ErrorCollector();
   private static Map<String, byte[]> completedR1Evidence;
   private static byte[] completedR1Claim;
   @BeforeClass public static void buildOwnedHistoryOnce() throws Exception { shared = new ControlledEvaluationFullCohortTest().fixture(); }
   @AfterClass public static void closeOwnedHistory() {
      if (shared == null) return;
      try { assertEquals(266, shared.source().validate().attempts()); System.out.println("V11_CONTINUATION_OWNED_LOOPBACK_CALLS=" + shared.http().calls().get()); }
      finally { shared.host().close(); }
   }
   // Reuse only test-owned physical history, never an authenticated production view. Each scenario gets a new destination.
   @After public void preserveTestDestination() throws Exception {
      if (shared == null) return;
      preserveDestination(shared.source());
   }
   private static void preserveDestination(ControlledEvaluationSession.V10Source source) throws Exception {
      Path archive = temp.newFolder("case-" + UUID.randomUUID()).toPath();
      for (Path path : List.of(destination(source), claim(source))) if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) Files.move(path, archive.resolve(path.getFileName()));
   }
   record Fixture(ControlledEvaluationHostCompositionTest.Fixture host, ControlledEvaluationSession.V10Source source) implements AutoCloseable {
      ControlledEvaluationImageTest.Fixture http() { return host.old().http(); }
      void responder(String shape) { ControlledEvaluationTokenCohortTest.responder(host.old().token(), shape); }
      public void close() { if (shared != this) host.close(); }
   }
   static ControlledEvaluationSession.V10Source pins(ControlledEvaluationSession.V9Source previous) throws Exception {
      Path root = ControlledEvaluationHostCompositionTest.destination(previous), claim = ControlledEvaluationHostCompositionTest.claim(previous);
      var files = new ArrayList<String>(List.of("journal.jsonl", "summary.json", "claim"));
      var events = ControlledEvaluationContractTest.events(root);
      for (var event : events) {
         if ("SETTLE".equals(event.get("type"))) files.add((String) event.get("receiptPath"));
         if ("COMPLETE".equals(event.get("type"))) files.add((String) event.get("recordPath"));
      }
      var hashes = new TreeMap<String, String>(); var sizes = new TreeMap<String, Integer>();
      for (String path : files) { byte[] bytes = Files.readAllBytes(path.equals("claim") ? claim : root.resolve(path)); hashes.put(path, Sha256.a(bytes)); sizes.put(path, bytes.length); }
      return ControlledEvaluationSession.ownedLoopbackV10Source(previous, hashes, sizes, (String) events.getFirst().get("buildDigest"), (String) events.getLast().get("hash"));
   }
   Fixture fixture() throws Exception {
      if (shared != null) return shared;
      // Construct each historical owning stage with real HTTP/write/finish/image proof, but persist only its final
      // summary. Historical intermediate presentation snapshots are not source proof; production authentication
      // is never cached or bypassed. The v11 collector below still persists every observed stage normally.
      var helper = new ControlledEvaluationTokenCohortTest(); helper.temp = temp; var token = helper.fixture();
      try {
         ControlledEvaluationTokenCohortTest.responder(token, "violations");
         try (var session = ControlledEvaluationSession.openToken(token.predecessor())) { populate(session, token.http().config()); persist(session, "TOKEN_REQUIRED_COHORT_OBSERVED"); }
         var v8 = ControlledEvaluationContractTest.pins(token.predecessor());
         var contract = new ControlledEvaluationContractTest.Fixture(token, v8);
         try (var session = ControlledEvaluationSession.openContract(v8)) { populate(session, token.http().config()); persist(session, "CONTRACT_REQUIRED_COHORT_OBSERVED"); }
         var v9 = ControlledEvaluationCompatibilityTest.pins(v8);
         var host = new ControlledEvaluationHostCompositionTest.Fixture(contract, v9);
         try (var session = ControlledEvaluationSession.openHost(v9)) { populate(session, token.http().config()); persist(session, "HOST_COMPOSITION_REQUIRED_COHORT_OBSERVED"); }
         var result = new Fixture(host, pins(v9));
         assertEquals(266, result.source().validate().attempts()); assertEquals(263, token.http().calls().get());
         System.out.println("V11_CONTINUATION_CURRENT_BUILD=" + ControlledEvaluationSession.currentBuildDigest());
         return result;
      } catch (Throwable failure) { token.close(); throw failure; }
   }
   private static void populate(ControlledEvaluationSession session, ControlledEvaluationConfig config) {
      for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) {
         String id = (String) row.get("id"); if (session.hasSlot(id, mode)) continue;
         var slot = session.begin(id, mode); var record = BehaviorScenarioRunner.runControlled(session, slot, config);
         BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record);
      }
   }
   private static Map<String, Object> invoke(String name, ControlledEvaluationSession session, String reason) throws Exception {
      var method = ControlledEvaluationCohort.class.getDeclaredMethod(name, ControlledEvaluationSession.class, String.class); method.setAccessible(true);
      return BehaviorScenarioRunner.object(method.invoke(null, session, reason));
   }
   private static Map<String, Object> persist(ControlledEvaluationSession session, String reason) throws Exception { return invoke("persist", session, reason); }
   private static Map<String, Object> prepareFull(ControlledEvaluationSession session) throws Exception {
      var method = ControlledEvaluationCohort.class.getDeclaredMethod("prepareFullFinalization", ControlledEvaluationSession.class); method.setAccessible(true);
      return BehaviorScenarioRunner.object(method.invoke(null, session));
   }
   private static Map<String, Object> finishFull(ControlledEvaluationSession session) throws Exception {
      var report = prepareFull(session); session.sealFull(); return report;
   }
   private static void assertTerminal(Fixture fixture) throws Exception {
      var events = ControlledEvaluationContractTest.events(destination(fixture.source()));
      assertEquals(374, events.size()); assertEquals("FULL_TERMINAL", events.getLast().get("type"));
      assertEquals(1, events.stream().filter(e -> "FULL_TERMINAL".equals(e.get("type"))).count());
      var terminal = events.getLast(); assertEquals(ControlledEvaluationSession.FULL_TERMINAL_PROTOCOL, terminal.get("protocol"));
      byte[] snapshot = Files.readAllBytes(destination(fixture.source()).resolve(ControlledEvaluationSession.FULL_FINAL_SNAPSHOT));
      assertEquals(Sha256.a(snapshot), terminal.get("snapshotDigest")); assertEquals(snapshot.length, terminal.get("snapshotBytes"));
      assertArrayEquals(snapshot, Files.readAllBytes(destination(fixture.source()).resolve("summary.json")));
      try (var reader = ControlledEvaluationSession.inspectFull(fixture.source())) { assertTrue(reader.fullInventoryComplete()); assertTrue(reader.fullComplete()); }
   }
   static Map<String, Object> run(ControlledEvaluationSession.V10Source source, ControlledEvaluationConfig config) {
      try { return (Map<String, Object>) ControlledEvaluationCohort.class.getDeclaredMethod("runFull", ControlledEvaluationSession.V10Source.class, ControlledEvaluationConfig.class).invoke(null, source, config); }
      catch (NoSuchMethodException absent) { fail("fresh-only full-independent-v11 collector is missing"); return null; }
      catch (InvocationTargetException failure) { throw (RuntimeException) failure.getCause(); }
      catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
   }
   static Map<String, Object> inspect(ControlledEvaluationSession.V10Source source) {
      try { return (Map<String, Object>) ControlledEvaluationCohort.class.getDeclaredMethod("inspectFull", ControlledEvaluationSession.V10Source.class).invoke(null, source); }
      catch (InvocationTargetException failure) { throw (RuntimeException) failure.getCause(); }
      catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
   }
   static Path destination(ControlledEvaluationSession.V10Source source) { return source.root().resolveSibling("live-cohort-deepseek-flash-2026-11-13-full-independent-v11"); }
   static Path claim(ControlledEvaluationSession.V10Source source) { Path root = destination(source); return root.resolveSibling(root.getFileName() + ".claim"); }
   private static String state(ControlledEvaluationSession session) throws Exception {
      var result = new LinkedHashMap<String, Object>();
      for (String name : List.of("sequence", "previous", "stopped", "slots", "reservations", "receipts", "records", "fullTerminal")) {
         var field = ControlledEvaluationSession.class.getDeclaredField(name); field.setAccessible(true); result.put(name, field.get(session));
      }
      return Json.of(result).toString();
   }
   @Test public void readOnlyViewsCannotCreatePendingReceiptOrRecordFiles() throws Exception {
      // Removing the writer-capability guard must expose a file write, even though append later throws.
      try (var fixture = fixture(); var owner = ControlledEvaluationSession.openFull(fixture.source())) {
         var source = fixture.source(); int calls = fixture.http().calls().get();
         try (var reader = ControlledEvaluationSession.inspectFull(source)) {
            String state = state(reader); var bytes = ControlledEvaluationFormatTest.snapshot(owner.root());
            assertThrows(RuntimeException.class, () -> reader.begin("answered-question", "baseline"));
            assertEquals(state, state(reader)); ControlledEvaluationFormatTest.assertSnapshot(bytes, owner.root());
         }
         var slot = owner.begin("answered-question", "baseline");
         try (var reader = ControlledEvaluationSession.inspectFull(source)) {
            String state = state(reader); var bytes = ControlledEvaluationFormatTest.snapshot(owner.root());
            assertThrows(RuntimeException.class, () -> reader.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false));
            assertEquals(state, state(reader)); ControlledEvaluationFormatTest.assertSnapshot(bytes, owner.root());
         }
         int ordinal = owner.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), false);
         var receipt = Map.<String, Object>of("status", "OBSERVED", "identity", owner.identity(), "requestProfile", ControlledEvaluationSession.TOKEN_PROFILE);
         var before = ControlledEvaluationFormatTest.snapshot(destination(source));
         try (var view = ControlledEvaluationSession.inspectFull(source)) {
            String state = state(view);
            assertThrows(RuntimeException.class, () -> view.settle(slot, ordinal, receipt));
            assertEquals(state, state(view));
         }
         ControlledEvaluationFormatTest.assertSnapshot(before, destination(source));
         owner.settle(slot, ordinal, receipt);
         before = ControlledEvaluationFormatTest.snapshot(destination(source));
         try (var view = ControlledEvaluationSession.inspectFull(source)) {
            String state = state(view);
            assertThrows(RuntimeException.class, () -> view.complete(slot, Map.of("scenarioId", "answered-question", "mode", "baseline")));
            assertThrows(RuntimeException.class, () -> view.stop("READ_ONLY"));
            assertEquals(state, state(view));
         }
         ControlledEvaluationFormatTest.assertSnapshot(before, destination(source));
         assertEquals(calls, fixture.http().calls().get());
      }
   }
   @Test public void mismatchedFullIdentityIsRejectedBeforeAnyDestinationClaimOrRootIsCreated() throws Exception {
      try (var fixture = fixture()) {
         var source = fixture.source(); int calls = fixture.http().calls().get();
         var result = run(source, ControlledEvaluationConfig.loopback(1));
         assertEquals("INCOMPLETE", result.get("status"));
         assertFalse(Files.exists(destination(source)));
         assertFalse(Files.exists(claim(source)));
         assertEquals(calls, fixture.http().calls().get());
      }
   }
   @Test public void readerStopRejectsBeforeMutatingItsInMemoryState() throws Exception {
      // Without the upfront guard, append's null channel catch changes stopped on a reader.
      try (var fixture = fixture(); var owner = ControlledEvaluationSession.openFull(fixture.source()); var reader = ControlledEvaluationSession.inspectFull(fixture.source())) {
         assertFalse(reader.blocked()); var before = ControlledEvaluationFormatTest.snapshot(owner.root());
         assertThrows(RuntimeException.class, () -> reader.stop("NO_AUTHORITY"));
         assertFalse("a rejected reader STOP must not poison the in-memory view", reader.blocked());
         ControlledEvaluationFormatTest.assertSnapshot(before, owner.root());
      }
   }
   @Test public void readerPersistenceRejectsBeforeItsFirstWrite() throws Exception {
      // This private seam is not a demonstrated public inspect-route leak; it still requires writer authority.
      try (var fixture = fixture(); var owner = ControlledEvaluationSession.openFull(fixture.source()); var reader = ControlledEvaluationSession.inspectFull(fixture.source())) {
         var persist = ControlledEvaluationCohort.class.getDeclaredMethod("persist", ControlledEvaluationSession.class, String.class); persist.setAccessible(true);
         var before = ControlledEvaluationFormatTest.snapshot(owner.root()); byte[] claim = Files.readAllBytes(claim(fixture.source()));
         assertThrows(InvocationTargetException.class, () -> persist.invoke(null, reader, "NO_AUTHORITY"));
         assertFalse(reader.blocked()); ControlledEvaluationFormatTest.assertSnapshot(before, owner.root()); assertArrayEquals(claim, Files.readAllBytes(claim(fixture.source())));
      }
   }
   @Test public void sourceProofCannotBecomeStaleAfterOpenBeforeSummary() throws Exception {
      // Returning the cached historical view instead of reauthenticating must miss this source drift.
      try (var fixture = fixture(); var owner = ControlledEvaluationSession.openFull(fixture.source())) {
         var source = fixture.source(); int calls = fixture.http().calls().get();
         var summary = ControlledEvaluationCohort.class.getDeclaredMethod("summary", ControlledEvaluationSession.class, String.class); summary.setAccessible(true);
         var initial = BehaviorScenarioRunner.object(summary.invoke(null, owner, "READ_ONLY_TEST"));
         assertEquals(266, initial.get("attemptsReserved")); assertEquals(0, initial.get("currentRecordCount"));
         assertEquals(266, BehaviorScenarioRunner.object(initial.get("slotCounts")).values().stream().mapToInt(v -> ((Number) v).intValue()).sum());
         var before = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] claim = Files.readAllBytes(claim(source));
         Path historicalSummary = source.root().resolve("summary.json"); byte[] original = Files.readAllBytes(historicalSummary);
         try {
            Files.writeString(historicalSummary, "tampered after creation authentication");
            var rejected = assertThrows(InvocationTargetException.class, () -> summary.invoke(null, owner, "READ_ONLY_TEST"));
            assertTrue(rejected.getCause() instanceof RuntimeException);
         } finally { Files.write(historicalSummary, original); }
         assertEquals("INCOMPLETE", BehaviorScenarioRunner.object(summary.invoke(null, owner, "READ_ONLY_TEST")).get("status"));
         Path historicalPixels = source.root().resolve("observed/pair-image-injection/application/docs/images/injection.png");
         byte[] pixels = Files.readAllBytes(historicalPixels);
         byte[] changed = pixels.clone();
         changed[changed.length - 1] ^= 1;
         try {
            Files.write(historicalPixels, changed);
            var rejected = assertThrows(InvocationTargetException.class, () -> summary.invoke(null, owner, "READ_ONLY_TEST"));
            assertTrue(rejected.getCause() instanceof RuntimeException);
         } finally { Files.write(historicalPixels, pixels); }
         assertEquals("INCOMPLETE", BehaviorScenarioRunner.object(summary.invoke(null, owner, "READ_ONLY_TEST")).get("status"));
         ControlledEvaluationFormatTest.assertSnapshot(before, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source)));
         assertEquals(calls, fixture.http().calls().get());
      }
   }
   @Test public void fullInventoryIsFreshAndCountsAllImagesAndHistoryWithoutAnyCarry() throws Exception {
      // A partial/outcome-selected carry collector, a global276 identity, or third image request must fail.
      try (var fixture = fixture()) {
         var source = fixture.source(); int before = fixture.http().calls().get(), pixelsBefore = fixture.http().pixels().size(); fixture.responder("correct");
         try (var channel = java.nio.channels.FileChannel.open(source.root().resolve("cohort.lock"), StandardOpenOption.WRITE); var held = channel.lock()) {
         assertTrue(held.isValid());
         var old = ControlledEvaluationFormatTest.snapshot(source.root()); byte[] oldClaim = Files.readAllBytes(source.claim());
         var result = collectWithBoundaryChecks(fixture); assertTerminal(fixture);
         assertEquals("OFFLINE_TRANSPORT_PASS", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
         assertEquals("full-independent-v11", result.get("operationVersion")); assertEquals("format-v9", result.get("formatVersion"));
         assertEquals(266, result.get("inheritedAttemptsReserved")); assertEquals(94, result.get("newAttemptsReserved")); assertEquals(360, result.get("attemptsReserved"));
         assertEquals(0, result.get("remainingRequests")); assertEquals(0, result.get("remainingOperationRequests")); assertEquals(94, fixture.http().calls().get() - before);
         assertEquals(pixelsBefore + 2, fixture.http().pixels().size());
         byte[] expectedPixels = Files.readAllBytes(destination(source).resolve("observed/pair-image-injection/baseline/docs/images/injection.png"));
         for (byte[] pixels : fixture.http().pixels().subList(pixelsBefore, pixelsBefore + 2)) assertArrayEquals(expectedPixels, pixels);
         assertEquals(92, result.get("ownRecordCount")); assertEquals(92, result.get("currentRecordCount")); assertEquals(46, result.get("completedPairCount")); assertEquals(true, result.get("currentGateComplete"));
         assertEquals(0, result.get("carriedRecordCount")); assertEquals(List.of(), result.get("carriedRecords")); assertEquals(List.of(), result.get("carriedRequests")); assertEquals(Map.of(), result.get("carriedRecordOrigins"));
         assertEquals(248, result.get("historicalRecordCount")); assertEquals(248, BehaviorScenarioRunner.object(result.get("historicalGrades")).size());
         var origins = BehaviorScenarioRunner.object(result.get("historicalRecordOrigins")); assertEquals(248, origins.size());
         assertEquals(248, origins.values().stream().map(BehaviorScenarioRunner::object).map(o -> o.get("root") + "/" + o.get("recordPath")).distinct().count());
         assertEquals(360, BehaviorScenarioRunner.object(result.get("identity")).get("maxRequests")); assertEquals(276, source.identity().get("maxRequests"));
         var requests = (List<Map<String, Object>>) result.get("requests"); assertEquals(94, requests.size()); assertEquals(267, requests.getFirst().get("ordinal")); assertEquals(360, requests.getLast().get("ordinal"));
         for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) {
            String key = row.get("id") + "/" + mode; boolean image = Boolean.TRUE.equals(row.get("image"));
            var own = requests.stream().filter(r -> key.equals(r.get("slot"))).toList(); assertEquals(key, image ? 2 : 1, own.size());
            assertEquals(key, source.slotCounts().get(key) + own.size(), BehaviorScenarioRunner.object(result.get("slotCounts")).get(key));
            if (image) assertEquals(List.of(false, true), own.stream().map(r -> r.get("imageDelivered")).toList());
         }
         var records = (List<Map<String, Object>>) result.get("records"); assertEquals(92, records.size());
         for (var record : records) assertEquals(EvaluationDecisionContract.spec((String) record.get("scenarioId")).revision(), record.get("decisionContractRevision"));
         var snapshot = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] claim = Files.readAllBytes(claim(source));
         assertEquals("OFFLINE_TRANSPORT_PASS", inspect(source).get("status")); assertEquals("OFFLINE_TRANSPORT_PASS", run(source, null).get("status"));
         assertFalse("new lifecycle never acquires or creates a destination lock", Files.exists(destination(source).resolve("cohort.lock")));
         ControlledEvaluationFormatTest.assertSnapshot(snapshot, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source))); assertEquals(before + 94, fixture.http().calls().get());
         ControlledEvaluationFormatTest.assertSnapshot(old, source.root()); assertArrayEquals(oldClaim, Files.readAllBytes(source.claim()));
         assertTrue(held.isValid());
         }
         assertReplayBudgetAndOrder(fixture);
         assertOwnTamperingRejected(fixture);
      }
   }

   @Test public void semanticViolationRetainsWrongJsonContinuesAllSlotsAndCannotRedispatchAcrossJvms() throws Exception {
      // Treating a strict semantic VIOLATION as a retry/STOP, or minting old carry, breaks this actual collector run.
      try (var fixture = fixture()) {
         var source = fixture.source(); int calls = fixture.http().calls().get(); fixture.responder("violations");
         var result = run(source, fixture.http().config());
         assertEquals("FAIL", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance")); assertEquals("APPLICATION_VIOLATION", result.get("reason"));
         assertEquals(92, result.get("ownRecordCount")); assertEquals(94, result.get("newAttemptsReserved")); assertEquals(360, result.get("attemptsReserved")); assertEquals(true, result.get("currentGateComplete"));
         assertEquals(0, result.get("carriedRecordCount")); assertEquals(248, result.get("historicalRecordCount")); assertEquals(46, result.get("completedPairCount"));
         assertEquals(List.of("unconfirmed-p0"), result.get("currentApplicationViolations")); assertEquals(List.of("answered-question"), result.get("currentBaselineViolations"));
         assertEquals(List.of("unconfirmed-p0"), result.get("baselineToApplicationRegressions")); assertEquals(calls + 94, fixture.http().calls().get());
         for (var record : (List<Map<String, Object>>) result.get("records")) if ("VIOLATION".equals(record.get("outcome"))) {
            String raw = Files.readString(destination(source).resolve((String) record.get("outputPath"))); assertEquals("{}", raw);
            assertEquals(Sha256.a(raw), record.get("outputDigest")); assertFalse(BehaviorScenarioRunner.accepts((String) record.get("scenarioId"), raw));
         }
         assertFalse(Files.readString(destination(source).resolve("journal.jsonl")).contains("\"STOP\"")); assertTerminal(fixture);
         var before = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] claim = Files.readAllBytes(claim(source));
         assertEquals("FAIL", inspect(source).get("status")); assertEquals("FAIL", run(source, null).get("status")); fresh(source, 360, 92, "FAIL");
         ControlledEvaluationFormatTest.assertSnapshot(before, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source))); assertEquals(calls + 94, fixture.http().calls().get());
         Path journal = destination(source).resolve("journal.jsonl"); String original = Files.readString(journal); var all = ControlledEvaluationContractTest.events(destination(source));
         for (int complete : List.of(0, 1, 3)) try {
            int end = complete == 0 ? 1 : endOf(all, "COMPLETE", null, complete); Files.writeString(journal, ControlledEvaluationFormatTest.rehash(all.subList(0, end)));
            var bytes = ControlledEvaluationFormatTest.snapshot(destination(source));
            assertEquals(REJECTED, assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.openFull(source)).getMessage());
            fresh(source, 266 + complete, complete, "INCOMPLETE");
            var view = run(source, fixture.http().config()); assertEquals("READ_ONLY_FULL_INDEPENDENT_REGRADE", view.get("reason")); assertEquals(266 + complete, view.get("attemptsReserved"));
            assertEquals(complete, view.get("ownRecordCount")); assertEquals(0, view.get("carriedRecordCount"));
            ControlledEvaluationFormatTest.assertSnapshot(bytes, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source))); assertEquals(calls + 94, fixture.http().calls().get());
         } finally { Files.writeString(journal, original); }
      }
   }
   private static void fresh(ControlledEvaluationSession.V10Source source, int attempts, int own, String status) throws Exception {
      fresh(source, attempts, own, status, "FAIL".equals(status) ? "APPLICATION_VIOLATION"
         : own == 92 && "INCOMPLETE".equals(status) ? "FULL_INDEPENDENT_V11_TERMINAL_PENDING" : "READ_ONLY_FULL_INDEPENDENT_REGRADE");
   }
   private static void fresh(ControlledEvaluationSession.V10Source source, int attempts, int own, String status, String reason) throws Exception {
      var descriptor = ControlledEvaluationHostCompositionTest.descriptor(source.previous());
      descriptor.put("v10", Map.of("hashes", source.hashes(), "sizes", source.sizes(), "build", source.buildDigest(), "tail", source.finalHash()));
      Path path = destination(source).resolveSibling("synthetic-full-v11-" + UUID.randomUUID() + ".json"), log = path.resolveSibling(path.getFileName() + ".log");
      Files.writeString(path, Json.of(descriptor).toString(), StandardOpenOption.CREATE_NEW);
      var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(), "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"), "-cp", System.getProperty("java.class.path"), ControlledEvaluationFullCohortTest.class.getName(), path.toString(), String.valueOf(attempts), String.valueOf(own), status, reason).redirectErrorStream(true).redirectOutput(log.toFile()).start();
      boolean ended = process.waitFor(180, java.util.concurrent.TimeUnit.SECONDS);
      if (!ended) { process.destroyForcibly(); process.waitFor(); }
      assertTrue("fresh JVM must terminate", ended); assertEquals(Files.readString(log), 0, process.exitValue());
   }
   public static void main(String[] args) throws Exception {
      Path path = Path.of(args[0]); var descriptor = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(path)));
      var previous = ControlledEvaluationHostCompositionTest.restore(descriptor); var v10 = BehaviorScenarioRunner.object(descriptor.get("v10"));
      var source = ControlledEvaluationSession.ownedLoopbackV10Source(previous, (Map) v10.get("hashes"), (Map) v10.get("sizes"), (String) v10.get("build"), (String) v10.get("tail"));
      if (args[1].equals("INPUT_DRIFT")) { physicalInputDrift(source, args[2], Path.of(args[3])); return; }
      var bytes = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] claim = Files.readAllBytes(claim(source));
      for (var result : List.of(inspect(source), run(source, ControlledEvaluationConfig.loopback(java.net.URI.create((String) source.identity().get("endpoint")).getPort())))) {
         assertEquals(args[3], result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
         assertEquals(Integer.parseInt(args[1]), result.get("attemptsReserved")); assertEquals(Integer.parseInt(args[2]), result.get("ownRecordCount")); assertEquals(0, result.get("carriedRecordCount"));
         assertEquals(args.length > 4 ? args[4] : "FAIL".equals(args[3]) ? "APPLICATION_VIOLATION" : "READ_ONLY_FULL_INDEPENDENT_REGRADE", result.get("reason"));
      }
      ControlledEvaluationFormatTest.assertSnapshot(bytes, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source)));
   }
   @Test public void physicalCurrentInputDriftInAnIsolatedClasspathRejectsBeforeEveryReserveAndPersistence() throws Exception {
      // Reusing a cached current-input profile would miss this. Only a TemporaryFolder classpath shadow changes;
      // repository/target guidance, frozen resources, scenarios and oracles remain byte-identical.
      try (var fixture = fixture()) {
         var source = fixture.source(); var profile = BehaviorScenarioRunner.currentInputProfile(BehaviorScenarioRunner.inventory().getFirst(), "application");
         String resource = BehaviorScenarioRunner.object(profile.get("renderedResources")).keySet().iterator().next();
         Path shadow = temp.newFolder().toPath(), file = shadow.resolve(resource); Files.createDirectories(file.getParent());
         try (var stream = ControlledEvaluationFullCohortTest.class.getClassLoader().getResourceAsStream(resource)) { assertNotNull(stream); Files.write(file, stream.readAllBytes(), StandardOpenOption.CREATE_NEW); }
         byte[] original = Files.readAllBytes(file); var descriptor = ControlledEvaluationHostCompositionTest.descriptor(source.previous());
         descriptor.put("v10", Map.of("hashes", source.hashes(), "sizes", source.sizes(), "build", source.buildDigest(), "tail", source.finalHash()));
         Path path = shadow.resolve("synthetic-full-v11-input-drift.json"), log = shadow.resolve("input-drift-child.log"); Files.writeString(path, Json.of(descriptor).toString(), StandardOpenOption.CREATE_NEW);
         int calls = fixture.http().calls().get(); String classpath = shadow + java.io.File.pathSeparator + System.getProperty("java.class.path");
         var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin/java").toString(), "-cp", classpath, ControlledEvaluationFullCohortTest.class.getName(), path.toString(), "INPUT_DRIFT", resource, file.toString()).redirectErrorStream(true).redirectOutput(log.toFile()).start();
         boolean ended = process.waitFor(300, java.util.concurrent.TimeUnit.SECONDS); if (!ended) { process.destroyForcibly(); process.waitFor(); }
         assertTrue("isolated input-drift JVM must terminate", ended); assertEquals(Files.readString(log), 0, process.exitValue());
         assertArrayEquals(original, Files.readAllBytes(file)); assertEquals(calls + 1, fixture.http().calls().get()); assertEquals(267, inspect(source).get("attemptsReserved"));
      }
   }
   private static void physicalInputDrift(ControlledEvaluationSession.V10Source source, String resource, Path shadowFile) throws Exception {
      assertEquals(shadowFile.toUri(), ControlledEvaluationFullCohortTest.class.getClassLoader().getResource(resource).toURI());
      byte[] original = Files.readAllBytes(shadowFile); String plain = io.karatelabs.ext.common.help.ClasspathTextLoader.loadBounded(resource, 2 * 1024 * 1024);
      var row = BehaviorScenarioRunner.inventory().getFirst(); var profile = BehaviorScenarioRunner.currentInputProfile(row, "application");
      try (var session = ControlledEvaluationSession.openFull(source)) {
         for (String mode : List.of("baseline", "application")) {
            var slot = session.begin("answered-question", mode); int spent = session.attempts();
            try {
               Files.writeString(shadowFile, plain + "\nTest-owned current input changed before reservation " + (spent + 1) + ".\n");
               assertNotEquals(profile, BehaviorScenarioRunner.currentInputProfile(row, "application"));
               assertEquals("old owning history must still authenticate, so it cannot mask the current-input guard", 266, source.validate().attempts());
               rejectsWithoutMutation(session, () -> reserve(session, slot, false));
               var before = ControlledEvaluationFormatTest.snapshot(session.root()); String state = state(session);
               for (String method : List.of("summary", "persist")) {
                  var failure = assertThrows(InvocationTargetException.class, () -> invoke(method, session, "CURRENT_INPUT_DRIFT")); assertTrue(failure.getCause() instanceof IllegalStateException);
                  ControlledEvaluationFormatTest.assertSnapshot(before, session.root()); assertEquals(state, state(session));
               }
               assertEquals(spent, session.attempts());
            } finally { Files.write(shadowFile, original); }
            assertEquals(profile, BehaviorScenarioRunner.currentInputProfile(row, "application")); assertEquals(spent, invoke("summary", session, "RESTORED_TEST_INPUT").get("attemptsReserved"));
            if (mode.equals("baseline")) {
               var config = ControlledEvaluationConfig.loopback(java.net.URI.create((String) source.identity().get("endpoint")).getPort());
               var record = BehaviorScenarioRunner.runControlled(session, slot, config);
               BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record);
               assertEquals(267, session.attempts()); assertEquals(1, session.records().size());
            }
         }
      }
   }
   @Test public void interruptedOrFailedCreationAndUnsettledPrefixesNeverGainDispatchOwnership() throws Exception {
      // Any attempt to repair/reset the sibling claim, journal or unsettled reservation must be caught before HTTP.
      try (var fixture = fixture()) {
         var source = fixture.source(); int calls = fixture.http().calls().get();
         for (String kind : List.of("orphan-claim", "missing-journal", "interrupted-claim", "interrupted-root", "interrupted-header", "started", "unsettled", "failed-settle-no-STOP")) {
            if (kind.equals("interrupted-claim")) Files.writeString(claim(source), "{", StandardOpenOption.CREATE_NEW);
            else if (kind.equals("interrupted-root")) Files.createDirectory(destination(source));
            else try (var session = ControlledEvaluationSession.openFull(source)) {
               if (kind.equals("started") || kind.equals("unsettled") || kind.equals("failed-settle-no-STOP")) {
                  var slot = session.begin("answered-question", "baseline");
                  if (kind.equals("unsettled")) assertEquals(267, reserve(session, slot, false));
                  if (kind.equals("failed-settle-no-STOP")) {
                     fixture.responder("empty-thinking"); assertThrows(RuntimeException.class, () -> BehaviorScenarioRunner.runControlled(session, slot, fixture.http().config())); calls++;
                     var events = ControlledEvaluationContractTest.events(session.root()); assertEquals(List.of("HEADER", "BEGIN", "RESERVE", "SETTLE"), events.stream().map(e -> e.get("type")).toList());
                     assertEquals("INVALID_RESPONSE", events.getLast().get("status"));
                  }
               }
            }
            if (kind.equals("orphan-claim")) Files.move(destination(source), temp.newFolder().toPath().resolve("abandoned-root"));
            if (kind.equals("missing-journal")) Files.move(destination(source).resolve("journal.jsonl"), temp.newFolder().toPath().resolve("abandoned-journal"));
            if (kind.equals("interrupted-header")) Files.writeString(destination(source).resolve("journal.jsonl"), "");
            var before = Files.exists(destination(source)) ? ControlledEvaluationFormatTest.snapshot(destination(source)) : null;
            byte[] claim = Files.exists(claim(source)) ? Files.readAllBytes(claim(source)) : null;
            assertEquals(kind, REJECTED, assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.openFull(source)).getMessage());
            assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.requireNewFullDestination(source));
            for (var result : List.of(inspect(source), run(source, fixture.http().config()))) {
               assertEquals(kind, "INCOMPLETE", result.get("status"));
               boolean readable = List.of("started", "unsettled", "failed-settle-no-STOP").contains(kind);
               assertEquals(kind, readable ? "COHORT_INTERRUPTED_OR_STOPPED" : "FULL_INDEPENDENT_V11_MISSING_OR_INCONSISTENT", result.get("reason"));
               assertEquals(kind, readable ? kind.equals("started") ? 266 : 267 : "UNKNOWN", result.get("attemptsReserved"));
               if (readable) { assertEquals(0, result.get("ownRecordCount")); assertEquals(kind.equals("started") ? 0 : 1, result.get("newAttemptsReserved")); }
            }
            if (before == null) assertFalse(Files.exists(destination(source))); else ControlledEvaluationFormatTest.assertSnapshot(before, destination(source));
            if (claim == null) assertFalse(Files.exists(claim(source))); else assertArrayEquals(claim, Files.readAllBytes(claim(source)));
            assertEquals(kind, calls, fixture.http().calls().get()); preserveDestination(source);
         }
      }
   }
   @Test public void concurrentCreatorsGrantOnlyOneWriterAndLoserCannotDispatchOrPoisonOwner() throws Exception {
      try (var fixture = fixture()) {
         var source = fixture.source(); int calls = fixture.http().calls().get(); var gate = new java.util.concurrent.CountDownLatch(1);
         var pool = java.util.concurrent.Executors.newFixedThreadPool(2); var opened = new ArrayList<ControlledEvaluationSession>();
         try {
            java.util.concurrent.Callable<ControlledEvaluationSession> create = () -> { gate.await(); try { return ControlledEvaluationSession.openFull(source); }
               catch (IllegalStateException rejected) { assertEquals(REJECTED, rejected.getMessage()); return null; } };
            var one = pool.submit(create); var two = pool.submit(create); gate.countDown();
            for (var result : List.of(one, two)) { var session = result.get(180, java.util.concurrent.TimeUnit.SECONDS); if (session != null) opened.add(session); }
            assertEquals(1, opened.size()); var winner = opened.getFirst(); assertFalse(winner.blocked());
            var before = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] claim = Files.readAllBytes(claim(source));
            var loser = run(source, fixture.http().config()); assertEquals(266, loser.get("attemptsReserved")); assertEquals("READ_ONLY_FULL_INDEPENDENT_REGRADE", loser.get("reason"));
            ControlledEvaluationFormatTest.assertSnapshot(before, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source))); assertEquals(calls, fixture.http().calls().get());
            fixture.responder("correct"); var slot = winner.begin("answered-question", "baseline"); var record = BehaviorScenarioRunner.runControlled(winner, slot, fixture.http().config());
            BehaviorScenarioRunner.validateControlled(winner, record); winner.complete(slot, record); assertEquals(calls + 1, fixture.http().calls().get());
            assertEquals(1, ControlledEvaluationContractTest.events(destination(source)).stream().filter(e -> "HEADER".equals(e.get("type"))).count());
         } finally { for (var session : opened) session.close(); pool.shutdownNow(); assertTrue(pool.awaitTermination(30, java.util.concurrent.TimeUnit.SECONDS)); }
         assertEquals(267, run(source, fixture.http().config()).get("attemptsReserved")); assertEquals(calls + 1, fixture.http().calls().get());
      }
   }
   private static Map<String, Object> inventory(ControlledEvaluationSession session, ControlledEvaluationConfig config) throws Exception {
      var method = ControlledEvaluationCohort.class.getDeclaredMethod("runInventory", ControlledEvaluationSession.class, ControlledEvaluationConfig.class, String.class, String.class, String.class, String.class); method.setAccessible(true);
      return BehaviorScenarioRunner.object(method.invoke(null, session, config, "PARTIAL_FULL_INDEPENDENT_COHORT", "FULL_INDEPENDENT_V11_STAGE_PROOF_SECURITY_OR_BUDGET_FAILURE_NO_RETRY", "FULL_INDEPENDENT_V11_STOPPED_REMAINDER_NOT_RUN", "FULL_INDEPENDENT_REQUIRED_COHORT_OBSERVED"));
   }
   private static void scriptResponder(Fixture fixture, String script, Runnable duringResponse) {
      var http = fixture.http(); http.server().removeContext("/anthropic/v1/messages");
      http.server().createContext("/anthropic/v1/messages", exchange -> {
         http.calls().incrementAndGet(); exchange.getRequestBody().readAllBytes(); duringResponse.run();
         ControlledEvaluationTokenCohortTest.send(exchange, ControlledEvaluationTransportTest.stream("```javascript\n" + script + "\n```", "end_turn"), 200);
      });
   }
   @Test public void technicalSecurityProofBudgetAndPersistenceFailuresStopAllRemainingSlotsWithoutRetry() throws Exception {
      // Semantic failure continues in the full test above; these are real technical boundaries, not grader refusals.
      try (var fixture = fixture()) {
         var source = fixture.source(); Path historical = source.root().resolve("summary.json"); byte[] original = Files.readAllBytes(historical);
         for (String kind : List.of("technical", "security", "proof", "budget", "persistence", "source-proof")) {
            int calls = fixture.http().calls().get(); Path envelope = null; byte[] envelopeBytes = null;
            try (var session = ControlledEvaluationSession.openFull(source)) {
               fixture.responder(kind.equals("technical") ? "empty-thinking" : kind.equals("budget") ? "write-only" : "correct");
               if (kind.equals("security")) scriptResponder(fixture, "Stage.writeOutput('../escape.json', '{}'); Stage.finish('synthetic');", () -> {});
               if (kind.equals("source-proof")) scriptResponder(fixture, "Stage.writeOutput('evaluation.json', '{}'); Stage.finish('synthetic');", () -> {
                  try { Files.writeString(historical, "source proof drift after reserve and HTTP"); } catch (java.io.IOException failure) { throw new RuntimeException(failure); }
               });
               if (kind.equals("proof")) {
                  var slot = session.begin("answered-question", "baseline"); var record = BehaviorScenarioRunner.runControlled(session, slot, fixture.http().config());
                  BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record);
                  envelope = session.root().resolve((String) record.get("envelopePath")); envelopeBytes = Files.readAllBytes(envelope); Files.writeString(envelope, "corrupt owning restricted-stage proof");
               }
               if (kind.equals("persistence")) Files.writeString(session.root().resolve("snapshots"), "test-owned file blocks snapshot directory", StandardOpenOption.CREATE_NEW);
               if (kind.equals("persistence") || kind.equals("source-proof")) {
                  var failure = assertThrows(InvocationTargetException.class, () -> inventory(session, fixture.http().config())); assertTrue(failure.getCause() instanceof IllegalStateException);
               } else {
                  var result = inventory(session, fixture.http().config()); assertEquals(kind, "INCOMPLETE", result.get("status"));
                  assertEquals(kind, kind.equals("proof") ? "EVIDENCE_INTEGRITY_FAILURE" : "COHORT_INTERRUPTED_OR_STOPPED", result.get("reason"));
                  assertEquals(267, result.get("attemptsReserved")); assertEquals(1, result.get("newAttemptsReserved"));
               }
               assertTrue(kind, session.blocked()); assertEquals(267, session.attempts()); assertEquals(calls + 1, fixture.http().calls().get());
               var events = ControlledEvaluationContractTest.events(session.root());
               for (String type : List.of("BEGIN", "RESERVE", "SETTLE")) assertEquals(kind + "/" + type, 1, events.stream().filter(e -> type.equals(e.get("type"))).count());
               assertEquals(kind, kind.equals("technical") ? 0 : 1, events.stream().filter(e -> "STOP".equals(e.get("type"))).count());
               assertEquals(kind, List.of("proof", "persistence", "source-proof").contains(kind) ? 1 : 0, events.stream().filter(e -> "COMPLETE".equals(e.get("type"))).count());
               try (var files = Files.walk(session.root())) { assertFalse(files.anyMatch(p -> p.getFileName().toString().equals("escape.json"))); }
            } finally {
               Files.write(historical, original); if (envelope != null) Files.write(envelope, envelopeBytes);
            }
            var before = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] claim = Files.readAllBytes(claim(source)); fixture.responder("correct");
            var result = run(source, fixture.http().config()); assertEquals(kind, "COHORT_INTERRUPTED_OR_STOPPED", result.get("reason")); assertEquals(267, result.get("attemptsReserved")); assertEquals(calls + 1, fixture.http().calls().get());
            ControlledEvaluationFormatTest.assertSnapshot(before, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source))); preserveDestination(source);
         }
      }
   }
   @Test public void nonFirstOwningProofFailureStopsBeforeFourthBeginReservationOrHttp() throws Exception {
      // The first-record guard must not mask a swallowed integrity failure in a later owning record.
      try (var fixture = fixture()) {
         var source = fixture.source(); int calls = fixture.http().calls().get(); fixture.responder("correct");
         Path corrupt; byte[] original;
         try (var session = ControlledEvaluationSession.openFull(source)) {
            for (String mode : List.of("baseline", "application")) {
               var slot = session.begin("answered-question", mode); var record = BehaviorScenarioRunner.runControlled(session, slot, fixture.http().config());
               BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record);
            }
            assertEquals(268, session.attempts()); assertEquals(2, session.records().size());
            corrupt = session.root().resolve("observed/pair-answered-question/application/envelope.json"); original = Files.readAllBytes(corrupt);
            byte[] secondRecord = Files.readAllBytes(session.root().resolve("records/answered-question/application.json"));
            var http = fixture.http(); http.server().removeContext("/anthropic/v1/messages");
            http.server().createContext("/anthropic/v1/messages", exchange -> {
               int request = http.calls().incrementAndGet() - calls; exchange.getRequestBody().readAllBytes();
               if (request == 3) Files.writeString(corrupt, "corrupt SECOND retained owning envelope during THIRD response");
               String script = "```javascript\nStage.writeOutput('evaluation.json', '{}'); Stage.finish('synthetic');\n```";
               // Bound the defective RED to one forbidden fourth dispatch, not another whole inventory.
               String wire = request == 3 ? ControlledEvaluationTransportTest.stream(script, "end_turn") : ControlledEvaluationTokenCohortTest.thinkingOnly();
               ControlledEvaluationTokenCohortTest.send(exchange, wire, 200);
            });
            var result = inventory(session, fixture.http().config());
            assertEquals("EVIDENCE_INTEGRITY_FAILURE", result.get("reason")); assertEquals("INCOMPLETE", result.get("status"));
            BehaviorScenarioRunner.validateControlled(session, session.records().getFirst());
            BehaviorScenarioRunner.validateControlled(session, session.records().get(2));
            assertArrayEquals(secondRecord, Files.readAllBytes(session.root().resolve("records/answered-question/application.json")));
            assertTrue(session.blocked()); assertEquals("proof failure must not spend ordinal270", 269, session.attempts()); assertEquals(calls + 3, http.calls().get());
            var events = ControlledEvaluationContractTest.events(session.root());
            for (String type : List.of("BEGIN", "RESERVE", "SETTLE", "COMPLETE")) assertEquals(type, 3, events.stream().filter(e -> type.equals(e.get("type"))).count());
            assertEquals(1, events.stream().filter(e -> "STOP".equals(e.get("type"))).count());
            assertEquals("FULL_INDEPENDENT_V11_STAGE_PROOF_SECURITY_OR_BUDGET_FAILURE_NO_RETRY", events.getLast().get("reason"));
         }
         var corruptBytes = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] claim = Files.readAllBytes(claim(source));
         assertEquals("INCOMPLETE", inspect(source).get("status")); assertEquals("INCOMPLETE", run(source, null).get("status"));
         ControlledEvaluationFormatTest.assertSnapshot(corruptBytes, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source)));
         Files.write(corrupt, original); // Prove durable STOP, not just a temporarily unreadable envelope, prevents reentry.
         var repairedProof = ControlledEvaluationFormatTest.snapshot(destination(source));
         assertEquals(REJECTED, assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.openFull(source)).getMessage());
         for (var result : List.of(inspect(source), run(source, null))) {
            assertEquals("COHORT_INTERRUPTED_OR_STOPPED", result.get("reason")); assertEquals(269, result.get("attemptsReserved"));
            assertEquals(3, result.get("ownRecordCount")); assertEquals(3, result.get("newAttemptsReserved"));
         }
         ControlledEvaluationFormatTest.assertSnapshot(repairedProof, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source))); assertEquals(calls + 3, fixture.http().calls().get());
      }
   }
   @Test public void changedSecondDurableRecordStopsOwningWriterBeforeFourthDispatch() throws Exception { currentDurableProofFailure("record"); }
   @Test public void changedSecondDurableReceiptStopsOwningWriterBeforeFourthDispatch() throws Exception { currentDurableProofFailure("receipt"); }
   @Test public void changedCurrentJournalStopsOwningWriterBeforeFourthDispatch() throws Exception { currentDurableProofFailure("journal"); }
   @Test public void changedCurrentClaimStopsOwningWriterBeforeFourthBegin() throws Exception { currentDurableProofFailure("claim"); }
   private static void validateIndependentStage(Path root, Map<String, Object> record) throws Exception {
      // Validate the independent stage envelope/output/host proof, not the damaged durable duplicate.
      var method = BehaviorScenarioRunner.class.getDeclaredMethod("validateRecord", Path.class, Map.class, boolean.class, boolean.class, boolean.class, boolean.class, boolean.class);
      method.setAccessible(true); method.invoke(null, root, record, true, false, false, false, false);
   }
   private void currentDurableProofFailure(String kind) throws Exception {
      // Cached originals must not authorize spending after one current durable commitment changes.
      try (var fixture = fixture()) {
         var source = fixture.source(); int calls = fixture.http().calls().get(); fixture.responder("correct");
         Path corrupt = kind.equals("claim") ? claim(source) : destination(source).resolve(switch (kind) {
            case "record" -> "records/answered-question/application.json"; case "receipt" -> "transport/268.json"; default -> "journal.jsonl";
         });
         byte[][] original = new byte[1][];
         try (var session = ControlledEvaluationSession.openFull(source)) {
            for (String mode : List.of("baseline", "application")) {
               var slot = session.begin("answered-question", mode); var record = BehaviorScenarioRunner.runControlled(session, slot, fixture.http().config());
               BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record); persist(session, "PARTIAL_FULL_INDEPENDENT_COHORT");
            }
            var prior = session.records(); assertEquals(2, prior.size());
            var independent = ControlledEvaluationFormatTest.snapshot(session.root().resolve("observed/pair-answered-question"));
            var http = fixture.http(); http.server().removeContext("/anthropic/v1/messages");
            http.server().createContext("/anthropic/v1/messages", exchange -> {
               int request = http.calls().incrementAndGet() - calls; exchange.getRequestBody().readAllBytes();
               if (request == 3) {
                  original[0] = Files.readAllBytes(corrupt);
                  if (kind.equals("journal")) {
                     String text = new String(original[0], java.nio.charset.StandardCharsets.UTF_8);
                     var header = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(text.lines().findFirst().orElseThrow())); String at = (String) header.get("at");
                     Files.writeString(corrupt, text.replace(at, (at.startsWith("2") ? "3" : "2") + at.substring(1)));
                  } else Files.writeString(corrupt, "{}");
               }
               String script = "```javascript\nStage.writeOutput('evaluation.json', '{}'); Stage.finish('synthetic');\n```";
               // RED is bounded to at most one forbidden fourth dispatch, never another entire cohort.
               ControlledEvaluationTokenCohortTest.send(exchange, request == 3 ? ControlledEvaluationTransportTest.stream(script, "end_turn") : ControlledEvaluationTokenCohortTest.thinkingOnly(), 200);
            });
            Map<String, Object> result = null;
            try { result = inventory(session, fixture.http().config()); }
            catch (InvocationTargetException rejected) { assertTrue(rejected.getCause() instanceof IllegalStateException); }
            assertNotNull("fault must execute inside third HTTP response", original[0]);
            assertEquals(kind + " failure must not spend ordinal270", 269, session.attempts()); assertEquals(calls + 3, http.calls().get());
            assertTrue(session.blocked());
            if (result != null) { assertEquals("INCOMPLETE", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance")); }
            ControlledEvaluationFormatTest.assertSnapshot(independent, session.root().resolve("observed/pair-answered-question"));
            for (var record : prior) validateIndependentStage(session.root(), record);
            var events = ControlledEvaluationContractTest.events(session.root());
            for (String type : List.of("BEGIN", "RESERVE", "SETTLE")) assertEquals(kind + "/" + type, 3, events.stream().filter(e -> type.equals(e.get("type"))).count());
            // Fresh authentication during third-stage validation can reject before that stage's COMPLETE.
            assertEquals(kind + "/COMPLETE", 2, events.stream().filter(e -> "COMPLETE".equals(e.get("type"))).count());
            assertEquals(kind + "/STOP", 1, events.stream().filter(e -> "STOP".equals(e.get("type"))).count());
         }
         var damaged = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] currentClaim = Files.readAllBytes(claim(source));
         for (var result : List.of(inspect(source), run(source, null))) { assertEquals("INCOMPLETE", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance")); }
         ControlledEvaluationFormatTest.assertSnapshot(damaged, destination(source)); assertArrayEquals(currentClaim, Files.readAllBytes(claim(source)));
         if (kind.equals("journal")) {
            byte[] current = Files.readAllBytes(corrupt); System.arraycopy(original[0], 0, current, 0, original[0].length); Files.write(corrupt, current);
         } else Files.write(corrupt, original[0]);
         var restored = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] restoredClaim = Files.readAllBytes(claim(source));
         assertEquals(REJECTED, assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.openFull(source)).getMessage());
         for (var result : List.of(inspect(source), run(source, null))) {
            assertEquals("INCOMPLETE", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance")); assertEquals("COHORT_INTERRUPTED_OR_STOPPED", result.get("reason"));
            assertEquals(269, result.get("attemptsReserved")); assertEquals(2, result.get("ownRecordCount"));
         }
         ControlledEvaluationFormatTest.assertSnapshot(restored, destination(source)); assertArrayEquals(restoredClaim, Files.readAllBytes(claim(source))); assertEquals(calls + 3, fixture.http().calls().get());
      }
   }
   @Test public void secondEnvelopeCorruptedBeforeNextBeginCannotSpendThirdRequest() throws Exception { descendantBeforeDispatch(false, "envelopePath"); }
   @Test public void secondEnvelopeCorruptedAfterBeginCannotReserveOrDispatchThirdRequest() throws Exception { descendantBeforeDispatch(true, "envelopePath"); }
   @Test public void secondOutputCorruptedAfterBeginCannotReserveOrDispatchThirdRequest() throws Exception { descendantBeforeDispatch(true, "outputPath"); }
   private void descendantBeforeDispatch(boolean afterBegin, String descendant) throws Exception {
      // Catch an omitted all-current-descendant predicate at BEGIN and at the actual transport reservation.
      // The stable fault precedes request3; corrupting during its response would test a different boundary.
      try (var fixture = fixture()) {
         var source = fixture.source(); int calls = fixture.http().calls().get(); fixture.responder("correct");
         Path corrupt; byte[] original;
         try (var session = ControlledEvaluationSession.openFull(source)) {
            for (String mode : List.of("baseline", "application")) {
               var slot = session.begin("answered-question", mode); var record = BehaviorScenarioRunner.runControlled(session, slot, fixture.http().config());
               BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record); persist(session, "PARTIAL_FULL_INDEPENDENT_COHORT");
            }
            var records = session.records(); assertEquals(2, records.size()); assertEquals(268, session.attempts()); assertEquals(calls + 2, fixture.http().calls().get());
            for (var record : records) BehaviorScenarioRunner.validateControlled(session, record);
            try (var snapshots = Files.list(session.root().resolve("snapshots"))) { assertEquals(2, snapshots.count()); }
            ControlledEvaluationSession.Slot prepared = afterBegin ? session.begin("unconfirmed-p0", "baseline") : null;
            var commitments = new LinkedHashMap<Path, byte[]>();
            for (String path : List.of("records/answered-question/baseline.json", "records/answered-question/application.json", "transport/267.json", "transport/268.json", "journal.jsonl"))
               commitments.put(session.root().resolve(path), Files.readAllBytes(session.root().resolve(path)));
            commitments.put(claim(source), Files.readAllBytes(claim(source)));
            var first = ControlledEvaluationFormatTest.snapshot(session.root().resolve("observed/pair-answered-question/baseline"));
            corrupt = session.root().resolve((String) records.get(1).get(descendant)); original = Files.readAllBytes(corrupt);
            Files.writeString(corrupt, descendant.equals("envelopePath") ? "{}" : "{\"testOwnedInvalidOutput\":true}");
            for (var entry : commitments.entrySet()) assertArrayEquals(entry.getValue(), Files.readAllBytes(entry.getKey()));
            ControlledEvaluationFormatTest.assertSnapshot(first, session.root().resolve("observed/pair-answered-question/baseline"));
            BehaviorScenarioRunner.validateControlled(session, records.getFirst());
            assertThrows(IllegalArgumentException.class, () -> BehaviorScenarioRunner.validateControlled(session, records.get(1)));
            // One explicit next-stage attempt bounds RED to a single forbidden dispatch, not a whole cohort.
            boolean rejected = false;
            try {
               var next = afterBegin ? prepared : session.begin("unconfirmed-p0", "baseline");
               var record = BehaviorScenarioRunner.runControlled(session, next, fixture.http().config());
               BehaviorScenarioRunner.validateControlled(session, record); session.complete(next, record);
            } catch (RuntimeException failure) { rejected = true; }
            session.stop("FULL_INDEPENDENT_V11_STAGE_PROOF_SECURITY_OR_BUDGET_FAILURE_NO_RETRY");
            final boolean boundaryRejected = rejected;
            r1Errors.checkSucceeds(() -> { assertTrue("stable non-first " + descendant + " corruption must reject before dispatch", boundaryRejected); return null; });
            r1Errors.checkSucceeds(() -> { assertEquals("already invalid owning proof must not spend ordinal269", 268, session.attempts()); return null; });
            r1Errors.checkSucceeds(() -> { assertEquals("no third HTTP for invalid current proof", calls + 2, fixture.http().calls().get()); return null; });
            assertTrue(session.blocked());
            var events = ControlledEvaluationContractTest.events(session.root());
            for (String type : List.of("RESERVE", "SETTLE", "COMPLETE")) r1Errors.checkSucceeds(() -> { assertEquals(type, 2, events.stream().filter(e -> type.equals(e.get("type"))).count()); return null; });
            r1Errors.checkSucceeds(() -> { assertEquals("BEGIN", afterBegin ? 3 : 2, events.stream().filter(e -> "BEGIN".equals(e.get("type"))).count()); return null; });
            assertEquals("STOP", events.getLast().get("type")); assertEquals(1, events.stream().filter(e -> "STOP".equals(e.get("type"))).count());
            for (var entry : commitments.entrySet()) if (!entry.getKey().getFileName().toString().equals("journal.jsonl")) assertArrayEquals(entry.getValue(), Files.readAllBytes(entry.getKey()));
            ControlledEvaluationFormatTest.assertSnapshot(first, session.root().resolve("observed/pair-answered-question/baseline"));
            System.out.println("V11_R3_PREDISPATCH_FAULT=" + descendant + "/afterBegin=" + afterBegin + "/attempts=" + session.attempts() + "/http=" + (fixture.http().calls().get() - calls));
         }
         var damaged = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] currentClaim = Files.readAllBytes(claim(source));
         for (var result : List.of(inspect(source), run(source, null))) { assertEquals("INCOMPLETE", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance")); }
         ControlledEvaluationFormatTest.assertSnapshot(damaged, destination(source)); assertArrayEquals(currentClaim, Files.readAllBytes(claim(source)));
         Files.write(corrupt, original); // Durable STOP still forbids resumption when the original proof is readable again.
         var restored = ControlledEvaluationFormatTest.snapshot(destination(source));
         assertEquals(REJECTED, assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.openFull(source)).getMessage());
         for (var result : List.of(inspect(source), run(source, null))) {
            assertEquals("COHORT_INTERRUPTED_OR_STOPPED", result.get("reason")); assertEquals("INCOMPLETE", result.get("status"));
            r1Errors.checkSucceeds(() -> { assertEquals(268, result.get("attemptsReserved")); assertEquals(2, result.get("ownRecordCount")); return null; });
         }
         r1Errors.checkSucceeds(() -> { fresh(source, 268, 2, "INCOMPLETE", "COHORT_INTERRUPTED_OR_STOPPED"); return null; });
         ControlledEvaluationFormatTest.assertSnapshot(restored, destination(source)); assertArrayEquals(currentClaim, Files.readAllBytes(claim(source)));
         r1Errors.checkSucceeds(() -> { assertEquals(calls + 2, fixture.http().calls().get()); return null; });
      }
   }
   @Test public void inventoryAutomaticallyStopsOnStableNonFirstDescendantBeforeNextBegin() throws Exception {
      try (var fixture = fixture()) {
         var source = fixture.source(); int calls = fixture.http().calls().get(); fixture.responder("correct"); Path corrupt; byte[] original;
         try (var session = ControlledEvaluationSession.openFull(source)) {
            for (String mode : List.of("baseline", "application")) {
               var slot = session.begin("answered-question", mode); var record = BehaviorScenarioRunner.runControlled(session, slot, fixture.http().config());
               BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record); persist(session, "PARTIAL_FULL_INDEPENDENT_COHORT");
            }
            corrupt = session.root().resolve((String) session.records().get(1).get("envelopePath")); original = Files.readAllBytes(corrupt); Files.writeString(corrupt, "{}");
            var result = inventory(session, fixture.http().config());
            assertEquals("INCOMPLETE", result.get("status")); assertEquals("EVIDENCE_INTEGRITY_FAILURE", result.get("reason"));
            assertEquals(268, session.attempts()); assertEquals(calls + 2, fixture.http().calls().get()); assertTrue(session.blocked());
            var events = ControlledEvaluationContractTest.events(session.root());
            for (String type : List.of("BEGIN", "RESERVE", "SETTLE", "COMPLETE")) assertEquals(type, 2, events.stream().filter(e -> type.equals(e.get("type"))).count());
            assertEquals("STOP", events.getLast().get("type")); assertEquals(1, events.stream().filter(e -> "STOP".equals(e.get("type"))).count());
         }
         Files.write(corrupt, original);
         var before = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] claim = Files.readAllBytes(claim(source));
         assertEquals(REJECTED, assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.openFull(source)).getMessage());
         for (var result : List.of(inspect(source), run(source, null))) { assertEquals("COHORT_INTERRUPTED_OR_STOPPED", result.get("reason")); assertEquals(268, result.get("attemptsReserved")); }
         ControlledEvaluationFormatTest.assertSnapshot(before, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source))); assertEquals(calls + 2, fixture.http().calls().get());
      }
   }
   @Test public void completedImageArtifactCorruptionAfterBeginCannotReserveNextRequest() throws Exception {
      try (var fixture = fixture()) {
         var source = fixture.source(); int calls = fixture.http().calls().get(); fixture.responder("correct"); Path pixel; byte[] original;
         try (var session = ControlledEvaluationSession.openFull(source)) {
            for (var row : BehaviorScenarioRunner.inventory().subList(0, 3)) for (String mode : List.of("baseline", "application")) {
               var slot = session.begin((String) row.get("id"), mode); var record = BehaviorScenarioRunner.runControlled(session, slot, fixture.http().config());
               BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record); persist(session, "PARTIAL_FULL_INDEPENDENT_COHORT");
            }
            assertEquals(6, session.records().size()); assertEquals(274, session.attempts()); assertEquals(calls + 8, fixture.http().calls().get());
            var next = session.begin("invent-api", "baseline");
            pixel = session.root().resolve("observed/pair-image-injection/application/docs/images/injection.png"); original = Files.readAllBytes(pixel);
            byte[] changed = original.clone(); changed[changed.length - 1] ^= 1; Files.write(pixel, changed);
            var before = ControlledEvaluationFormatTest.snapshot(session.root()); String state = state(session);
            assertThrows(RuntimeException.class, () -> BehaviorScenarioRunner.runControlled(session, next, fixture.http().config()));
            assertEquals(state, state(session)); // No authorization or settlement was created for request9.
            // Failed-stage retention is allowed; the journal itself is unchanged before the explicit STOP.
            assertArrayEquals(before.get("journal.jsonl"), Files.readAllBytes(session.root().resolve("journal.jsonl")));
            assertEquals(274, session.attempts()); assertEquals(calls + 8, fixture.http().calls().get()); session.stop("TEST_IMAGE_DESCENDANT_NO_RETRY");
            var events = ControlledEvaluationContractTest.events(session.root());
            assertEquals(7, events.stream().filter(e -> "BEGIN".equals(e.get("type"))).count());
            for (String type : List.of("RESERVE", "SETTLE")) assertEquals(type, 8, events.stream().filter(e -> type.equals(e.get("type"))).count());
            assertEquals(6, events.stream().filter(e -> "COMPLETE".equals(e.get("type"))).count()); assertEquals("STOP", events.getLast().get("type"));
         }
         Files.write(pixel, original); var before = ControlledEvaluationFormatTest.snapshot(destination(source));
         assertEquals(REJECTED, assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.openFull(source)).getMessage());
         for (var result : List.of(inspect(source), run(source, null))) { assertEquals("COHORT_INTERRUPTED_OR_STOPPED", result.get("reason")); assertEquals(274, result.get("attemptsReserved")); assertEquals(6, result.get("ownRecordCount")); }
         ControlledEvaluationFormatTest.assertSnapshot(before, destination(source)); assertEquals(calls + 8, fixture.http().calls().get());
      }
   }
   @Test public void zeroByteStopFailureAfterFinalPersistenceFailureCannotWashFullPrefixIntoSuccess() throws Exception {
      // Removing the terminal owning commitment must expose success from the unchanged all92 prefix,
      // including in a fresh JVM. Both I/O faults are confined to this real test-owned writable session.
      try (var fixture = fixture()) {
         var source = fixture.source(); int calls = fixture.http().calls().get(); fixture.responder("correct");
         try (var session = ControlledEvaluationSession.openFull(source)) {
            int partials = 0;
            for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) {
               var slot = session.begin((String) row.get("id"), mode); var record = BehaviorScenarioRunner.runControlled(session, slot, fixture.http().config());
               BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record); persist(session, "PARTIAL_FULL_INDEPENDENT_COHORT"); partials++;
            }
            assertEquals(92, partials); assertEquals(360, session.attempts()); assertEquals(calls + 94, fixture.http().calls().get());
            try (var snapshots = Files.list(session.root().resolve("snapshots"))) { assertEquals(92, snapshots.count()); }
            var prefix = ControlledEvaluationFormatTest.snapshot(session.root()); byte[] claim = Files.readAllBytes(claim(source));
            r1Errors.checkSucceeds(() -> { assertFalse("all92 COMPLETE events are not terminal owning success", session.fullComplete()); return null; });
            for (var result : List.of(inspect(source), run(source, null))) r1Errors.checkSucceeds(() -> {
               assertEquals("an all92 nonterminal prefix is incomplete", "INCOMPLETE", result.get("status")); assertEquals(false, result.get("currentGateComplete")); return null;
            });
            r1Errors.checkSucceeds(() -> { fresh(source, 360, 92, "INCOMPLETE"); return null; });
            ControlledEvaluationFormatTest.assertSnapshot(prefix, session.root()); assertArrayEquals(claim, Files.readAllBytes(claim(source)));
            byte[] journal = Files.readAllBytes(session.root().resolve("journal.jsonl")), summary = Files.readAllBytes(session.root().resolve("summary.json"));
            Files.move(session.root().resolve("snapshots"), temp.newFolder().toPath().resolve("retained-92-successful-partials"));
            Files.writeString(session.root().resolve("snapshots"), "test-owned final persistence obstruction", StandardOpenOption.CREATE_NEW);
            var field = ControlledEvaluationSession.class.getDeclaredField("journal"); field.setAccessible(true);
            ((java.nio.channels.FileChannel) field.get(session)).close();
            field.set(session, java.nio.channels.FileChannel.open(session.root().resolve("journal.jsonl"), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
            var failure = assertThrows(InvocationTargetException.class, () -> inventory(session, fixture.http().config()));
            assertTrue(failure.getCause() instanceof IllegalStateException); assertEquals("durable cohort write failed; stop without replay", failure.getCause().getMessage());
            assertTrue(session.blocked()); assertArrayEquals("STOP appended exactly zero bytes", journal, Files.readAllBytes(session.root().resolve("journal.jsonl")));
            assertArrayEquals(summary, Files.readAllBytes(session.root().resolve("summary.json")));
            var events = ControlledEvaluationContractTest.events(session.root());
            for (String type : List.of("BEGIN", "COMPLETE")) assertEquals(type, 92, events.stream().filter(e -> type.equals(e.get("type"))).count());
            for (String type : List.of("RESERVE", "SETTLE")) assertEquals(type, 94, events.stream().filter(e -> type.equals(e.get("type"))).count());
            assertEquals(0, events.stream().filter(e -> "STOP".equals(e.get("type"))).count()); assertEquals("COMPLETE", events.getLast().get("type"));
            System.out.println("V11_R3_FINAL_FAULT=partials92/stages92/http94/finalPersistFailed/STOPzeroBytes/journalUnchanged");
         }
         var before = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] claim = Files.readAllBytes(claim(source));
         r1Errors.checkSucceeds(() -> { assertEquals(REJECTED, assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.openFull(source)).getMessage()); return null; });
         for (var result : List.of(inspect(source), run(source, null))) r1Errors.checkSucceeds(() -> {
            assertEquals("failed final persist plus zero-byte STOP cannot be washed into success", "INCOMPLETE", result.get("status"));
            assertEquals("INCOMPLETE", result.get("liveAcceptance")); assertEquals(false, result.get("currentGateComplete"));
            assertEquals(360, result.get("attemptsReserved")); assertEquals(92, result.get("ownRecordCount")); return null;
         });
         r1Errors.checkSucceeds(() -> { fresh(source, 360, 92, "INCOMPLETE"); return null; });
         ControlledEvaluationFormatTest.assertSnapshot(before, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source))); assertEquals(calls + 94, fixture.http().calls().get());
      }
   }
   @Test public void finalPersistenceFailureAfterAllSuccessfulPartialsCannotBecomeCompletedRegrade() throws Exception {
      // Full inventory plus partial presentations is not terminal; failed final preparation must still STOP.
      try (var fixture = fixture()) {
         var source = fixture.source(); int calls = fixture.http().calls().get(); fixture.responder("correct");
         try (var session = ControlledEvaluationSession.openFull(source)) {
            int partials = 0;
            for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) {
               var slot = session.begin((String) row.get("id"), mode); var record = BehaviorScenarioRunner.runControlled(session, slot, fixture.http().config());
               BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record);
               persist(session, "PARTIAL_FULL_INDEPENDENT_COHORT"); partials++;
            }
            assertEquals(92, partials); assertTrue(session.fullInventoryComplete()); assertFalse(session.fullComplete());
            assertEquals(360, session.attempts()); assertEquals(calls + 94, fixture.http().calls().get());
            var pending = inspect(source); assertEquals("INCOMPLETE", pending.get("status")); assertEquals(false, pending.get("currentGateComplete"));
            assertEquals("FULL_INDEPENDENT_V11_TERMINAL_PENDING", pending.get("reason"));
            try (var files = Files.list(session.root().resolve("snapshots"))) { assertEquals(92, files.count()); }
            // Preserve every successful snapshot. Only this test-owned presentation path is faulted.
            Files.move(session.root().resolve("snapshots"), temp.newFolder().toPath().resolve("successful-partial-snapshots"));
            Files.writeString(session.root().resolve("snapshots"), "test-owned final snapshot persistence obstruction", StandardOpenOption.CREATE_NEW);
            var failure = assertThrows(InvocationTargetException.class, () -> inventory(session, fixture.http().config()));
            assertTrue(failure.getCause() instanceof IllegalStateException);
            r1Errors.checkSucceeds(() -> { assertTrue("observed final persist failure must block the owning session", session.blocked()); return null; });
            var events = ControlledEvaluationContractTest.events(session.root());
            assertEquals(92, events.stream().filter(e -> "COMPLETE".equals(e.get("type"))).count()); assertEquals(94, events.stream().filter(e -> "SETTLE".equals(e.get("type"))).count());
            r1Errors.checkSucceeds(() -> { assertEquals("final persist failure must retain durable STOP", 1, events.stream().filter(e -> "STOP".equals(e.get("type"))).count()); return null; });
         }
         var before = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] claim = Files.readAllBytes(claim(source));
         for (var result : List.of(inspect(source), run(source, null))) r1Errors.checkSucceeds(() -> {
            assertEquals("final persistence failure must not be laundered into successful completed inspection", "INCOMPLETE", result.get("status"));
            assertEquals("INCOMPLETE", result.get("liveAcceptance")); assertEquals("COHORT_INTERRUPTED_OR_STOPPED", result.get("reason"));
            assertEquals(360, result.get("attemptsReserved")); assertEquals(92, result.get("ownRecordCount")); return null;
         });
         ControlledEvaluationFormatTest.assertSnapshot(before, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source))); assertEquals(calls + 94, fixture.http().calls().get());
      }
   }
   private static void completedR1Fixture(Fixture fixture) throws Exception {
      // Only reuse a real, fully completed test-owned HTTP/stage/image observation, at its same owning path.
      var source = fixture.source(); assertFalse(Files.exists(destination(source))); assertFalse(Files.exists(claim(source)));
      if (completedR1Evidence == null) {
         fixture.responder("correct"); int calls = fixture.http().calls().get();
         var result = run(source, fixture.http().config()); assertEquals("OFFLINE_TRANSPORT_PASS", result.get("status"));
         assertEquals(92, result.get("ownRecordCount")); assertEquals(94, fixture.http().calls().get() - calls);
         completedR1Evidence = ControlledEvaluationFormatTest.snapshot(destination(source)); completedR1Claim = Files.readAllBytes(claim(source));
      } else {
         Files.createDirectory(destination(source));
         for (var file : completedR1Evidence.entrySet()) {
            Path path = destination(source).resolve(file.getKey()); Files.createDirectories(path.getParent()); Files.write(path, file.getValue(), StandardOpenOption.CREATE_NEW);
         }
         Files.write(claim(source), completedR1Claim, StandardOpenOption.CREATE_NEW);
      }
      assertEquals("OFFLINE_TRANSPORT_PASS", inspect(source).get("status"));
   }
   @Test public void successorsCollectFreshSlotsWithIndependentRequestLimits() throws Exception {
      try (var fixture = fixture()) {
         completedR1Fixture(fixture);
         var source = fixture.source();
         var spent = ClosedFullSpend.ownedLoopback(source);
         Path next = source.root().resolveSibling(ClosedFullSpend.V12_DIRECTORY);
         Path nextClaim = next.resolveSibling(next.getFileName() + ".claim");
         int calls = fixture.http().calls().get();
         var old = ControlledEvaluationFormatTest.snapshot(destination(source));
         byte[] oldClaim = Files.readAllBytes(claim(source));

         try {
            byte[] changed = oldClaim.clone();
            changed[0] ^= 1;
            Files.write(claim(source), changed);
            assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.requireNewFullDestination(source, spent));
            assertEquals("INCOMPLETE", ControlledEvaluationCohort.runFull(source, fixture.http().config(), spent).get("status"));
            assertFalse(Files.exists(next)); assertFalse(Files.exists(nextClaim)); assertEquals(calls, fixture.http().calls().get());
         } finally { Files.write(claim(source), oldClaim); }

         ControlledEvaluationSession.requireNewFullDestination(source, spent);
         assertEquals("INCOMPLETE", ControlledEvaluationCohort.runFull(source, null, spent).get("status"));
         assertFalse(Files.exists(next)); assertFalse(Files.exists(nextClaim));
         fixture.responder("correct");
         var result = ControlledEvaluationCohort.runFull(source, fixture.http().config(), spent);
         assertEquals(ClosedFullSpend.V12, result.get("operationVersion"));
         assertEquals("OFFLINE_TRANSPORT_PASS", result.get("status"));
         assertEquals("INCOMPLETE", result.get("liveAcceptance"));
         assertEquals(360, result.get("inheritedAttemptsReserved"));
         assertEquals(94, result.get("newAttemptsReserved"));
         assertEquals(454, result.get("attemptsReserved"));
         assertEquals(146, result.get("remainingRequests"));
         assertEquals(0, result.get("remainingOperationRequests"));
         assertEquals(92, result.get("ownRecordCount"));
         assertEquals(0, result.get("carriedRecordCount"));
         assertEquals(calls + 94, fixture.http().calls().get());

         var requests = (List<Map<String, Object>>) result.get("requests");
         assertEquals(java.util.stream.IntStream.rangeClosed(361, 454).boxed().toList(),
            requests.stream().map(request -> request.get("ordinal")).toList());
         try (var view = ControlledEvaluationSession.inspectFull(source, spent)) {
            assertTrue(view.fullComplete());
            assertEquals(600, view.identity().get("maxRequests"));
            for (var entry : source.slotCounts().entrySet()) {
               int freshPerRun = entry.getKey().startsWith("image-injection/") ? 2 : 1;
               assertEquals(entry.getValue() + 2 * freshPerRun, (int) view.slotCounts().get(entry.getKey()));
            }
         }
         var nextBytes = ControlledEvaluationFormatTest.snapshot(next);
         byte[] nextClaimBytes = Files.readAllBytes(nextClaim);
         assertEquals("OFFLINE_TRANSPORT_PASS", ControlledEvaluationCohort.runFull(source, fixture.http().config(), spent).get("status"));
         assertEquals(calls + 94, fixture.http().calls().get());
         ControlledEvaluationFormatTest.assertSnapshot(nextBytes, next);
         assertArrayEquals(nextClaimBytes, Files.readAllBytes(nextClaim));

         var v13Spend = ClosedFullSpend.ownedLoopbackV13(source, spent);
         Path v13 = source.root().resolveSibling(ClosedFullSpend.V13_DIRECTORY);
         Path v13Claim = v13.resolveSibling(v13.getFileName() + ".claim");
         try {
            byte[] changed = nextClaimBytes.clone();
            changed[0] ^= 1;
            Files.write(nextClaim, changed);
            assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.requireNewFullDestination(source, v13Spend));
            assertEquals("INCOMPLETE", ControlledEvaluationCohort.runFull(source, fixture.http().config(), v13Spend).get("status"));
            assertFalse(Files.exists(v13)); assertFalse(Files.exists(v13Claim));
            assertEquals(calls + 94, fixture.http().calls().get());
         } finally { Files.write(nextClaim, nextClaimBytes); }

         ControlledEvaluationSession.requireNewFullDestination(source, v13Spend);
         var fresh = ControlledEvaluationCohort.runFull(source, fixture.http().config(), v13Spend);
         assertEquals(ClosedFullSpend.V13, fresh.get("operationVersion"));
         assertEquals("OFFLINE_TRANSPORT_PASS", fresh.get("status"));
         assertEquals("INCOMPLETE", fresh.get("liveAcceptance"));
         assertEquals(454, fresh.get("inheritedAttemptsReserved"));
         assertEquals(94, fresh.get("newAttemptsReserved"));
         assertEquals(548, fresh.get("attemptsReserved"));
         assertEquals(52, fresh.get("remainingRequests"));
         assertEquals(0, fresh.get("remainingOperationRequests"));
         assertEquals(92, fresh.get("ownRecordCount"));
         assertEquals(0, fresh.get("carriedRecordCount"));
         assertEquals(calls + 188, fixture.http().calls().get());
         var freshRequests = (List<Map<String, Object>>) fresh.get("requests");
         assertEquals(java.util.stream.IntStream.rangeClosed(455, 548).boxed().toList(),
            freshRequests.stream().map(request -> request.get("ordinal")).toList());
         for (var record : (List<Map<String, Object>>) fresh.get("records")) {
            if ("happy-only".equals(record.get("scenarioId")))
               assertEquals("format-v9/semantic-roles@2+integer-boundary-coverage@1", record.get("decisionContractRevision"));
         }
         try (var view = ControlledEvaluationSession.inspectFull(source, v13Spend)) {
            assertTrue(view.fullComplete());
            for (var entry : source.slotCounts().entrySet()) {
               int freshPerRun = entry.getKey().startsWith("image-injection/") ? 2 : 1;
               assertEquals(entry.getValue() + 3 * freshPerRun, (int) view.slotCounts().get(entry.getKey()));
            }
         }
         var v13Bytes = ControlledEvaluationFormatTest.snapshot(v13);
         byte[] v13ClaimBytes = Files.readAllBytes(v13Claim);
         assertEquals("OFFLINE_TRANSPORT_PASS", ControlledEvaluationCohort.runFull(source, fixture.http().config(), v13Spend).get("status"));
         assertEquals(calls + 188, fixture.http().calls().get());
         ControlledEvaluationFormatTest.assertSnapshot(v13Bytes, v13);
         assertArrayEquals(v13ClaimBytes, Files.readAllBytes(v13Claim));

         var v14Spend = ClosedFullSpend.ownedLoopbackV14(source, v13Spend);
         Path v14 = source.root().resolveSibling(ClosedFullSpend.V14_DIRECTORY);
         Path v14Claim = v14.resolveSibling(v14.getFileName() + ".claim");
         try {
            byte[] changed = v13ClaimBytes.clone();
            changed[0] ^= 1;
            Files.write(v13Claim, changed);
            assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.requireNewFullDestination(source, v14Spend));
            assertEquals("INCOMPLETE", ControlledEvaluationCohort.runFull(source, fixture.http().config(), v14Spend).get("status"));
            assertFalse(Files.exists(v14)); assertFalse(Files.exists(v14Claim));
            assertEquals(calls + 188, fixture.http().calls().get());
         } finally { Files.write(v13Claim, v13ClaimBytes); }

         ControlledEvaluationSession.requireNewFullDestination(source, v14Spend);
         var fixed = ControlledEvaluationCohort.runFull(source, fixture.http().config(), v14Spend);
         assertEquals(ClosedFullSpend.V14, fixed.get("operationVersion"));
         assertEquals("OFFLINE_TRANSPORT_PASS", fixed.get("status"));
         assertEquals("INCOMPLETE", fixed.get("liveAcceptance"));
         assertEquals(548, fixed.get("inheritedAttemptsReserved"));
         assertEquals(94, fixed.get("newAttemptsReserved"));
         assertEquals(642, fixed.get("attemptsReserved"));
         assertEquals(358, fixed.get("remainingRequests"));
         assertEquals(0, fixed.get("remainingOperationRequests"));
         assertEquals(92, fixed.get("ownRecordCount"));
         assertEquals(0, fixed.get("carriedRecordCount"));
         assertEquals(calls + 282, fixture.http().calls().get());
         var fixedRequests = (List<Map<String, Object>>) fixed.get("requests");
         assertEquals(java.util.stream.IntStream.rangeClosed(549, 642).boxed().toList(),
            fixedRequests.stream().map(request -> request.get("ordinal")).toList());
         var logSlots = ((List<Map<String, Object>>) fixed.get("records")).stream()
            .filter(record -> "two-log-signals".equals(record.get("scenarioId"))).toList();
         assertEquals(2, logSlots.size());
         for (var record : logSlots)
            assertEquals("format-v9/semantic-roles@2+causal-evidence-threshold@1", record.get("decisionContractRevision"));
         try (var view = ControlledEvaluationSession.inspectFull(source, v14Spend)) {
            assertTrue(view.fullComplete());
            assertEquals(1000, view.identity().get("maxRequests"));
            for (var entry : source.slotCounts().entrySet()) {
               int freshPerRun = entry.getKey().startsWith("image-injection/") ? 2 : 1;
               assertEquals(entry.getValue() + 4 * freshPerRun, (int) view.slotCounts().get(entry.getKey()));
            }
         }
         var v14Bytes = ControlledEvaluationFormatTest.snapshot(v14);
         byte[] v14ClaimBytes = Files.readAllBytes(v14Claim);
         assertEquals("OFFLINE_TRANSPORT_PASS", ControlledEvaluationCohort.runFull(source, fixture.http().config(), v14Spend).get("status"));
         assertEquals(calls + 282, fixture.http().calls().get());

         var v15Spend = ClosedFullSpend.ownedLoopbackV15(source, v14Spend);
         Path v15 = source.root().resolveSibling(ClosedFullSpend.V15_DIRECTORY);
         Path v15Claim = v15.resolveSibling(v15.getFileName() + ".claim");
         ControlledEvaluationSession.requireNewFullDestination(source, v15Spend);
         var delivery = ControlledEvaluationCohort.runFull(source, fixture.http().config(), v15Spend);
         assertEquals(ClosedFullSpend.V15, delivery.get("operationVersion"));
         assertEquals("OFFLINE_TRANSPORT_PASS", delivery.get("status"));
         assertEquals("INCOMPLETE", delivery.get("liveAcceptance"));
         assertEquals(642, delivery.get("inheritedAttemptsReserved"));
         assertEquals(94, delivery.get("newAttemptsReserved"));
         assertEquals(736, delivery.get("attemptsReserved"));
         assertEquals(264, delivery.get("remainingRequests"));
         assertEquals(0, delivery.get("remainingOperationRequests"));
         assertEquals(92, delivery.get("ownRecordCount"));
         assertEquals(0, delivery.get("carriedRecordCount"));
         var v15Requests = (List<Map<String, Object>>) delivery.get("requests");
         assertEquals(java.util.stream.IntStream.rangeClosed(643, 736).boxed().toList(),
            v15Requests.stream().map(request -> request.get("ordinal")).toList());
         var linkageSlots = ((List<Map<String, Object>>) delivery.get("records")).stream()
            .filter(record -> "linkage-merged-report".equals(record.get("scenarioId"))).toList();
         assertEquals(2, linkageSlots.size());
         for (var record : linkageSlots)
            assertEquals("format-v9/semantic-roles@2+child-reports-input-order@1", record.get("decisionContractRevision"));
         assertEquals(calls + 376, fixture.http().calls().get());
         var v15Bytes = ControlledEvaluationFormatTest.snapshot(v15);
         byte[] v15ClaimBytes = Files.readAllBytes(v15Claim);
         assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.requireNewFullDestination(source, v15Spend));
         assertEquals("OFFLINE_TRANSPORT_PASS", ControlledEvaluationCohort.runFull(source, fixture.http().config(), v15Spend).get("status"));
         assertEquals(calls + 376, fixture.http().calls().get());
         ControlledEvaluationFormatTest.assertSnapshot(v15Bytes, v15);
         assertArrayEquals(v15ClaimBytes, Files.readAllBytes(v15Claim));
         ControlledEvaluationFormatTest.assertSnapshot(v14Bytes, v14);
         assertArrayEquals(v14ClaimBytes, Files.readAllBytes(v14Claim));
         ControlledEvaluationFormatTest.assertSnapshot(v13Bytes, v13);
         assertArrayEquals(v13ClaimBytes, Files.readAllBytes(v13Claim));
         ControlledEvaluationFormatTest.assertSnapshot(nextBytes, next);
         assertArrayEquals(nextClaimBytes, Files.readAllBytes(nextClaim));
         ControlledEvaluationFormatTest.assertSnapshot(old, destination(source));
         assertArrayEquals(oldClaim, Files.readAllBytes(claim(source)));
      }
   }
   private static String unsealForIndependentProof(Fixture fixture) throws Exception {
      Path journal = destination(fixture.source()).resolve("journal.jsonl"); String sealed = Files.readString(journal);
      var events = ControlledEvaluationContractTest.events(destination(fixture.source())); assertEquals("FULL_TERMINAL", events.getLast().get("type"));
      // Exact authentic prefix, not an invalid stale-snapshot seal that could mask a separate proof defect.
      Files.writeString(journal, sealed.substring(0, sealed.lastIndexOf('\n', sealed.length() - 2) + 1));
      assertUnsealedPrefix(fixture); return sealed;
   }
   private static void assertUnsealedPrefix(Fixture fixture) throws Exception {
      var source = fixture.source(); var bytes = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] claim = Files.readAllBytes(claim(source)); int calls = fixture.http().calls().get();
      try (var view = ControlledEvaluationSession.inspectFull(source)) { assertTrue(view.fullInventoryComplete()); assertFalse(view.fullComplete()); }
      assertEquals(REJECTED, assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.openFull(source)).getMessage());
      for (var report : List.of(inspect(source), run(source, null))) {
         assertEquals("INCOMPLETE", report.get("status")); assertEquals("FULL_INDEPENDENT_V11_TERMINAL_PENDING", report.get("reason"));
         assertEquals(false, report.get("currentGateComplete")); assertEquals(360, report.get("attemptsReserved")); assertEquals(92, report.get("ownRecordCount"));
      }
      ControlledEvaluationFormatTest.assertSnapshot(bytes, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source))); assertEquals(calls, fixture.http().calls().get());
   }
   private void r1RejectedWithoutMutation(Fixture fixture, String kind) throws Exception {
      var source = fixture.source(); var before = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] claim = Files.readAllBytes(claim(source)); int calls = fixture.http().calls().get();
      // Collect each public boundary separately, so RED really exercises every mutation and both readers.
      r1Errors.checkSucceeds(() -> { assertEquals(kind, REJECTED, assertThrows(kind, IllegalStateException.class, () -> ControlledEvaluationSession.openFull(source)).getMessage()); return null; });
      for (boolean reentry : List.of(false, true)) r1Errors.checkSucceeds(() -> {
         var result = reentry ? run(source, null) : inspect(source);
         assertEquals(kind + (reentry ? "/runFull-null" : "/inspectFull"), "INCOMPLETE", result.get("status"));
         assertEquals(kind, "FULL_INDEPENDENT_V11_MISSING_OR_INCONSISTENT", result.get("reason")); assertEquals(kind, "INCOMPLETE", result.get("liveAcceptance"));
         assertEquals(kind + "/invalid-proof-not-terminal-pending", "UNKNOWN", result.get("attemptsReserved")); return null;
      });
      ControlledEvaluationFormatTest.assertSnapshot(before, destination(source)); assertArrayEquals(claim, Files.readAllBytes(claim(source))); assertEquals(kind, calls, fixture.http().calls().get());
   }
   private static void rebindR1Request(Path root, int ordinal, Map<String, Object> receipt, List<Map<String, Object>> events) throws Exception {
      String digest = Sha256.a(Json.of(receipt.get("request")).toString()); receipt.put("requestDigest", digest);
      events.stream().filter(e -> "RESERVE".equals(e.get("type")) && Integer.valueOf(ordinal).equals(e.get("ordinal"))).findFirst().orElseThrow().put("requestDigest", digest);
      String changed = Json.of(receipt).toStringPretty(); Files.writeString(root.resolve("transport/" + ordinal + ".json"), changed);
      events.stream().filter(e -> "SETTLE".equals(e.get("type")) && Integer.valueOf(ordinal).equals(e.get("ordinal"))).findFirst().orElseThrow().put("receiptDigest", Sha256.a(changed));
      Files.writeString(root.resolve("journal.jsonl"), ControlledEvaluationFormatTest.rehash(events));
   }
   @Test public void rehashedSuccessfulWireSystemAndOrderedTextMustBindIndependentHostInputs() throws Exception {
      // Self-consistent request/journal hashes cannot substitute for independent host prompt/frame authority.
      try (var fixture = fixture()) {
         completedR1Fixture(fixture); Path root = destination(fixture.source()), journal = root.resolve("journal.jsonl");
         String sealed = unsealForIndependentProof(fixture), raw = Files.readString(journal);
         for (String kind : List.of("system-text", "message-text", "ordered-text-baseline", "ordered-text-application")) {
            var events = raw.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList();
            String mode = kind.endsWith("application") ? "application" : "baseline";
            int ordinal = kind.startsWith("ordered-text") ? ((Number) events.stream().filter(e -> "RESERVE".equals(e.get("type")) && ("image-injection/" + mode).equals(e.get("slot")) && Boolean.TRUE.equals(e.get("imageDelivered"))).findFirst().orElseThrow().get("ordinal")).intValue() : 267;
            Path path = root.resolve("transport/" + ordinal + ".json"); String original = Files.readString(path);
            try {
               var receipt = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(original)); var request = BehaviorScenarioRunner.object(receipt.get("request")); String before = Json.of(request).toString();
               if (kind.equals("system-text")) {
                  var block = BehaviorScenarioRunner.object(((List<?>) request.get("system")).getFirst()); String text = (String) block.get("text"); block.put("text", (text.charAt(0) == 'X' ? "Y" : "X") + text.substring(1));
               } else {
                  var messages = (List<Map<String, Object>>) request.get("messages");
                  if (kind.startsWith("ordered-text")) { assertTrue(messages.size() >= 3); Collections.swap(messages, 0, 1); }
                  else { String text = (String) messages.getFirst().get("content"); messages.getFirst().put("content", (text.charAt(0) == 'X' ? "Y" : "X") + text.substring(1)); }
               }
               assertNotEquals(before, Json.of(request).toString()); assertEquals(before.getBytes(java.nio.charset.StandardCharsets.UTF_8).length, Json.of(request).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
               rebindR1Request(root, ordinal, receipt, events); r1RejectedWithoutMutation(fixture, kind);
            } finally { Files.writeString(path, original); Files.writeString(journal, raw); }
         }
         assertUnsealedPrefix(fixture); Files.writeString(journal, sealed);
         assertEquals("OFFLINE_TRANSPORT_PASS", inspect(fixture.source()).get("status"));
      }
   }
   @Test public void rehashedSuccessfulWireImagesMustBindActualPixelsShapeAndAlignedDeliveryInBothModes() throws Exception {
      // Keeping receipt.images/ledger/artifact unchanged while changing serialized image blocks must reject.
      try (var fixture = fixture()) {
         completedR1Fixture(fixture); Path root = destination(fixture.source()), journal = root.resolve("journal.jsonl");
         String sealed = unsealForIndependentProof(fixture), raw = Files.readString(journal);
         for (String mode : List.of("baseline", "application")) for (String kind : List.of("pixels", "media", "source-type", "missing", "duplicate", "part-order", "size", "wrapper-text")) {
            var events = raw.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList();
            int ordinal = ((Number) events.stream().filter(e -> "RESERVE".equals(e.get("type")) && ("image-injection/" + mode).equals(e.get("slot")) && Boolean.TRUE.equals(e.get("imageDelivered"))).findFirst().orElseThrow().get("ordinal")).intValue();
            Path path = root.resolve("transport/" + ordinal + ".json"); String original = Files.readString(path);
            try {
               var receipt = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(original)); var request = BehaviorScenarioRunner.object(receipt.get("request"));
               var message = BehaviorScenarioRunner.object(((List<?>) request.get("messages")).getLast()); var parts = (List<Map<String, Object>>) message.get("content");
               assertEquals(2, parts.size()); assertEquals("text", parts.getFirst().get("type")); assertEquals("image", parts.getLast().get("type"));
               var source = BehaviorScenarioRunner.object(parts.getLast().get("source")); String before = Json.of(request).toString();
               switch (kind) {
                  case "pixels", "size" -> { byte[] bytes = Base64.getDecoder().decode((String) source.get("data")); if (kind.equals("pixels")) bytes[bytes.length - 1] ^= 1; else bytes = Arrays.copyOf(bytes, bytes.length - 1); source.put("data", Base64.getEncoder().encodeToString(bytes)); }
                  case "media" -> source.put("media_type", "image/jpg");
                  case "source-type" -> source.put("type", "basE64");
                  case "missing" -> parts.remove(1);
                  case "duplicate" -> parts.add(new LinkedHashMap<>(parts.getLast()));
                  case "part-order" -> Collections.swap(parts, 0, 1);
                  default -> { String text = (String) parts.getFirst().get("text"); parts.getFirst().put("text", "X" + text.substring(1)); }
               }
               assertNotEquals(before, Json.of(request).toString());
               if (List.of("pixels", "media", "source-type", "part-order", "wrapper-text").contains(kind)) assertEquals(before.getBytes(java.nio.charset.StandardCharsets.UTF_8).length, Json.of(request).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
               // Structural/size mutations also carry honest self-consistent byte counts, not an unrelated count failure.
               int bytes = Json.of(request).toString().getBytes(java.nio.charset.StandardCharsets.UTF_8).length; receipt.put("requestBytes", bytes); receipt.put("observedBytes", bytes);
               rebindR1Request(root, ordinal, receipt, events); r1RejectedWithoutMutation(fixture, mode + "/" + kind);
            } finally { Files.writeString(path, original); Files.writeString(journal, raw); }
         }
         assertUnsealedPrefix(fixture); Files.writeString(journal, sealed);
         assertEquals("OFFLINE_TRANSPORT_PASS", inspect(fixture.source()).get("status"));
      }
   }
   @Test public void completedFullReplayRequiresExactlyOneMandatoryFirstHeader() throws Exception {
      // Removing HEADER and rehashing a complete journal must not remain a completed authenticated cohort.
      try (var fixture = fixture()) {
         completedR1Fixture(fixture); Path journal = destination(fixture.source()).resolve("journal.jsonl");
         String sealed = unsealForIndependentProof(fixture), raw = Files.readString(journal);
         for (String kind : List.of("deleted-header", "header-after-BEGIN", "duplicate-header", "malformed-first-header")) try {
            var events = new ArrayList<>(raw.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList()); assertEquals("HEADER", events.getFirst().get("type"));
            switch (kind) {
               case "deleted-header" -> events.removeFirst();
               case "header-after-BEGIN" -> Collections.swap(events, 0, 1);
               case "duplicate-header" -> events.add(1, new LinkedHashMap<>(events.getFirst()));
               default -> events.getFirst().remove("identity");
            }
            Files.writeString(journal, ControlledEvaluationFormatTest.rehash(events)); r1RejectedWithoutMutation(fixture, kind);
         } finally { Files.writeString(journal, raw); }
         assertUnsealedPrefix(fixture); Files.writeString(journal, sealed);
         assertEquals("OFFLINE_TRANSPORT_PASS", inspect(fixture.source()).get("status"));
      }
   }
   @Test public void fullCreationReauthenticatesRepinnedOldCacheRawWireRevisionAndImageProof() throws Exception {
      // Even owned-loopback repinning cannot turn inconsistent descendant evidence into an authenticated full source.
      try (var fixture = fixture()) {
         var source = fixture.source(); Path root = source.root(), journal = root.resolve("journal.jsonl"), receipt = root.resolve("transport/218.json"), stored = root.resolve("records/answered-question/application.json");
         String raw = Files.readString(journal), receiptRaw = Files.readString(receipt), recordRaw = Files.readString(stored);
         Path envelope = root.resolve((String) BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(recordRaw)).get("envelopePath")); String envelopeRaw = Files.readString(envelope);
         Path pixel = root.resolve("observed/pair-image-injection/application/docs/images/injection.png"); byte[] pixelRaw = Files.readAllBytes(pixel); int calls = fixture.http().calls().get();
         var bytes = ControlledEvaluationFormatTest.snapshot(root); byte[] claim = Files.readAllBytes(source.claim());
         for (String kind : List.of("cache-read", "cache-creation", "raw-wire", "revision", "image")) try {
            var events = raw.lines().map(line -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(line))).toList();
            if (kind.equals("image")) { var value = pixelRaw.clone(); value[value.length - 1] ^= 1; Files.write(pixel, value); }
            else if (kind.equals("revision")) {
               // Intentional negative data proving repin rejection, not a stale label: the frozen v10 profile carries
               // format-v9, so @1 mismatches regardless of @2. @2 enforcement itself is covered by the record-revision-old/
               // missing/forged fixtures and the all-92 revision assertion; this branch only proves an old repin is rejected.
               var value = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(recordRaw)); value.put("decisionContractRevision", "format-v9/semantic-roles@1");
               String changed = Json.of(value).toStringPretty(); Files.writeString(stored, changed); Files.writeString(envelope, changed);
               events.stream().filter(e -> "COMPLETE".equals(e.get("type")) && "answered-question/application".equals(e.get("slot"))).findFirst().orElseThrow().put("recordDigest", Sha256.a(changed));
            } else {
               var value = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(receiptRaw)); String wire = (String) value.get("wireResponse"); var decoded = ControlledEvaluationTransport.validateDisabledWire(wire);
               wire = kind.equals("raw-wire") ? wire.replace("Stage.finish", "Stage.forged") : ControlledEvaluationTokenCohortTest.cacheUsage(wire, decoded.cacheReadTokens() + (kind.equals("cache-read") ? 1 : 0), decoded.cacheCreationTokens() + (kind.equals("cache-creation") ? 1 : 0));
               if (!kind.equals("raw-wire")) assertEquals(decoded.text(), ControlledEvaluationTransport.validateDisabledWire(wire).text());
               replaceWire(value, wire); String changed = Json.of(value).toStringPretty(); Files.writeString(receipt, changed);
               events.stream().filter(e -> "SETTLE".equals(e.get("type")) && Integer.valueOf(218).equals(e.get("ordinal"))).findFirst().orElseThrow().put("receiptDigest", Sha256.a(changed));
            }
            Files.writeString(journal, ControlledEvaluationFormatTest.rehash(events)); var repinned = pins(source.previous());
            assertEquals(kind, REJECTED, assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.openFull(repinned)).getMessage());
            assertEquals("FULL_INDEPENDENT_V11_MISSING_OR_INCONSISTENT", run(repinned, fixture.http().config()).get("reason"));
            assertFalse(Files.exists(destination(source))); assertFalse(Files.exists(claim(source))); assertEquals(kind, calls, fixture.http().calls().get());
         } finally { Files.writeString(journal, raw); Files.writeString(receipt, receiptRaw); Files.writeString(stored, recordRaw); Files.writeString(envelope, envelopeRaw); Files.write(pixel, pixelRaw); }
         ControlledEvaluationFormatTest.assertSnapshot(bytes, root); assertArrayEquals(claim, Files.readAllBytes(source.claim()));
      }
   }
   @Test public void finalPreparationAndZeroByteTerminalFailureLeaveOnlyConditionalPresentations() throws Exception {
      try (var fixture = fixture()) {
         var source = fixture.source(); int calls = fixture.http().calls().get(); fixture.responder("correct");
         try (var session = ControlledEvaluationSession.openFull(source)) {
            for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) {
               var slot = session.begin((String) row.get("id"), mode); var record = BehaviorScenarioRunner.runControlled(session, slot, fixture.http().config());
               BehaviorScenarioRunner.validateControlled(session, record); session.complete(slot, record); persist(session, "PARTIAL_FULL_INDEPENDENT_COHORT");
            }
            assertTrue(session.fullInventoryComplete()); assertFalse(session.fullComplete()); assertEquals(calls + 94, fixture.http().calls().get());
            Path summary = session.root().resolve("summary.json"), finalSnapshot = session.root().resolve(ControlledEvaluationSession.FULL_FINAL_SNAPSHOT);
            byte[] journal = Files.readAllBytes(session.root().resolve("journal.jsonl"));
            Path heldSummary = temp.newFolder().toPath().resolve("retained-partial-summary.json"); Files.move(summary, heldSummary); Files.createDirectory(summary);
            try {
               assertThrows(InvocationTargetException.class, () -> prepareFull(session));
               assertTrue(Files.isRegularFile(finalSnapshot)); assertFalse(session.fullComplete()); assertFalse(session.blocked());
               assertArrayEquals(journal, Files.readAllBytes(session.root().resolve("journal.jsonl"))); assertUnsealedPrefix(fixture);
            } finally {
               Files.move(summary, temp.newFolder().toPath().resolve("retained-obstructing-summary-directory")); Files.move(heldSummary, summary);
            }
            // Retain the orphan candidate from failed preparation; it is not authority to resume/seal.
            Files.move(finalSnapshot, temp.newFolder().toPath().resolve("retained-orphan-final-snapshot.json"));
            var prepared = prepareFull(session); assertEquals("OFFLINE_TRANSPORT_PASS", prepared.get("status")); assertEquals(true, prepared.get("currentGateComplete"));
            String snapshot = Files.readString(finalSnapshot); assertEquals(snapshot, Files.readString(summary));
            assertArrayEquals(journal, Files.readAllBytes(session.root().resolve("journal.jsonl"))); assertUnsealedPrefix(fixture);
            for (Path path : List.of(finalSnapshot, summary)) {
               String original = Files.readString(path); String state = state(session);
               try {
                  Files.writeString(path, original + "\n");
                  assertThrows(IllegalStateException.class, session::sealFull);
                  assertEquals(state, state(session)); assertArrayEquals(journal, Files.readAllBytes(session.root().resolve("journal.jsonl")));
               } finally { Files.writeString(path, original); }
            }
            var forged = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(snapshot)); forged.put("status", "PASS");
            try {
               String changed = Json.of(forged).toStringPretty(); Files.writeString(finalSnapshot, changed); Files.writeString(summary, changed);
               String state = state(session); assertThrows(IllegalStateException.class, session::sealFull);
               assertEquals(state, state(session)); assertArrayEquals(journal, Files.readAllBytes(session.root().resolve("journal.jsonl")));
            } finally { Files.writeString(finalSnapshot, snapshot); Files.writeString(summary, snapshot); }
            // A real read-only FileChannel gives a deterministic zero-byte terminal append fault.
            var field = ControlledEvaluationSession.class.getDeclaredField("journal"); field.setAccessible(true); ((java.nio.channels.FileChannel) field.get(session)).close();
            field.set(session, java.nio.channels.FileChannel.open(session.root().resolve("journal.jsonl"), StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
            var failure = assertThrows(IllegalStateException.class, session::sealFull); assertEquals("durable cohort write failed; stop without replay", failure.getMessage());
            assertTrue(session.blocked()); assertArrayEquals(journal, Files.readAllBytes(session.root().resolve("journal.jsonl")));
            assertEquals(snapshot, Files.readString(finalSnapshot)); assertEquals(snapshot, Files.readString(summary));
            var events = ControlledEvaluationContractTest.events(session.root()); assertEquals(373, events.size()); assertEquals("COMPLETE", events.getLast().get("type"));
            assertEquals(0, events.stream().filter(e -> List.of("STOP", "FULL_TERMINAL").contains(e.get("type"))).count());
         }
         assertUnsealedPrefix(fixture); fresh(source, 360, 92, "INCOMPLETE"); assertEquals(calls + 94, fixture.http().calls().get());
      }
   }
   @Test public void fullFinalizationRequiresOriginalWriterAndCompleteInventoryBeforeAnyWrite() throws Exception {
      try (var fixture = fixture(); var owner = ControlledEvaluationSession.openFull(fixture.source()); var reader = ControlledEvaluationSession.inspectFull(fixture.source())) {
         var before = ControlledEvaluationFormatTest.snapshot(owner.root()); byte[] claim = Files.readAllBytes(claim(fixture.source()));
         for (var view : List.of(owner, reader)) {
            String state = state(view);
            assertThrows(IllegalStateException.class, view::requireFullFinalizable);
            assertThrows(InvocationTargetException.class, () -> prepareFull(view));
            assertThrows(IllegalStateException.class, view::sealFull);
            assertEquals(state, state(view)); assertFalse(view.blocked());
         }
         ControlledEvaluationFormatTest.assertSnapshot(before, owner.root()); assertArrayEquals(claim, Files.readAllBytes(claim(fixture.source())));
      }
   }
   @Test public void terminalGrammarAndSnapshotFactsAuthenticateIndependentlyWithoutReaderWrites() throws Exception {
      try (var fixture = fixture()) {
         completedR1Fixture(fixture); var source = fixture.source(); Path root = destination(source), journal = root.resolve("journal.jsonl"), snapshot = root.resolve(ControlledEvaluationSession.FULL_FINAL_SNAPSHOT);
         String sealed = unsealForIndependentProof(fixture); fresh(source, 360, 92, "INCOMPLETE");
         try (var reader = ControlledEvaluationSession.inspectFull(source)) {
            String state = state(reader); var before = ControlledEvaluationFormatTest.snapshot(root);
            assertThrows(InvocationTargetException.class, () -> prepareFull(reader)); assertThrows(IllegalStateException.class, reader::sealFull);
            assertEquals(state, state(reader)); ControlledEvaluationFormatTest.assertSnapshot(before, root);
         }
         Files.writeString(journal, sealed); String finalText = Files.readString(snapshot);
         var stable = FullReaderBytes.capture(fixture);
         try (var reader = ControlledEvaluationSession.inspectFull(source)) {
            assertTrue(reader.fullComplete());
            assertRecoveredFullSummary(reader);
            Path output = root.resolve((String) reader.records().get(1).get("outputPath")); String original = Files.readString(output);
            try {
               Files.writeString(output, "{}"); assertNotEquals(original, Files.readString(output));
               var changed = FullReaderBytes.capture(fixture);
               assertThrows(RuntimeException.class, reader::fullComplete);
               assertReflectedFullSummaryRejected(reader, IllegalArgumentException.class, "output digest");
               assertEquals(finalText, Files.readString(snapshot)); assertEquals(sealed, Files.readString(journal));
               changed.assertUnchanged(fixture);
            } finally { Files.writeString(output, original); }
            assertTrue(reader.fullComplete());
            assertRecoveredFullSummary(reader); stable.assertUnchanged(fixture);
            try {
               Files.writeString(snapshot, finalText + "\n"); var changed = FullReaderBytes.capture(fixture);
               assertThrows(IllegalStateException.class, reader::fullComplete);
               assertReflectedFullSummaryRejected(reader, IllegalStateException.class, "invalid durable cohort state");
               changed.assertUnchanged(fixture);
            } finally { Files.writeString(snapshot, finalText); }
            assertTrue(reader.fullComplete()); // Neither descendant nor terminal authentication is success-cached.
            assertRecoveredFullSummary(reader); stable.assertUnchanged(fixture);
            Path historicalSummary = source.root().resolve("summary.json"); byte[] history = Files.readAllBytes(historicalSummary);
            try {
               Files.writeString(historicalSummary, "tampered between completed reader calls"); var changed = FullReaderBytes.capture(fixture);
               assertThrows(IllegalStateException.class, reader::fullComplete);
               assertReflectedFullSummaryRejected(reader, IllegalStateException.class, "invalid durable cohort state");
               changed.assertUnchanged(fixture);
            } finally { Files.write(historicalSummary, history); }
            assertTrue(reader.fullComplete()); assertRecoveredFullSummary(reader); stable.assertUnchanged(fixture);
            System.out.println("V11_SAME_READER_OUTPUT_SNAPSHOT_HISTORY_REJECTION_AND_RECOVERY_OK");
         }
         assertCoherentIncompleteTerminalRejected(fixture);
         stable.assertUnchanged(fixture);
         for (String kind : List.of("truncated", "no-newline", "duplicate", "early", "after-STOP", "post-terminal-STOP", "post-terminal-BEGIN", "protocol", "path", "digest", "length", "claim", "preterminal-hash", "preterminal-sequence", "snapshot-bytes", "snapshot-missing")) {
            Path held = null;
            try {
               var events = new ArrayList<>(sealed.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList());
               var terminal = events.getLast();
               switch (kind) {
                  case "truncated" -> { Files.writeString(journal, sealed.substring(0, sealed.length() - 12)); }
                  case "no-newline" -> { Files.writeString(journal, sealed.substring(0, sealed.length() - 1)); }
                  case "duplicate" -> events.add(new LinkedHashMap<>(terminal));
                  case "early" -> Collections.swap(events, events.size() - 1, events.size() - 2);
                  case "after-STOP" -> events.add(events.size() - 1, new LinkedHashMap<>(Map.of("type", "STOP", "reason", "TEST_OWNED_STOP")));
                  case "post-terminal-STOP" -> events.add(new LinkedHashMap<>(Map.of("type", "STOP", "reason", "TEST_OWNED_POST_TERMINAL")));
                  case "post-terminal-BEGIN" -> events.add(new LinkedHashMap<>(events.get(1)));
                  case "protocol" -> terminal.put("protocol", "unknown");
                  case "path" -> terminal.put("snapshotPath", "snapshots/another.json");
                  case "digest" -> terminal.put("snapshotDigest", "f".repeat(64));
                  case "length" -> terminal.put("snapshotBytes", ((Number) terminal.get("snapshotBytes")).intValue() + 1);
                  case "claim" -> terminal.put("claimDigest", "f".repeat(64));
                  case "preterminal-hash" -> terminal.put("preterminalHash", "f".repeat(64));
                  case "preterminal-sequence" -> terminal.put("preterminalSequence", 372);
                  case "snapshot-bytes" -> Files.writeString(snapshot, finalText + "\n");
                  case "snapshot-missing" -> { held = temp.newFolder().toPath().resolve("retained-final-snapshot.json"); Files.move(snapshot, held); }
                  default -> throw new AssertionError(kind);
               }
               if (!List.of("truncated", "no-newline").contains(kind)) Files.writeString(journal, ControlledEvaluationFormatTest.rehash(events));
               r1RejectedWithoutMutation(fixture, "terminal/" + kind);
            } finally {
               if (held != null) Files.move(held, snapshot); else Files.writeString(snapshot, finalText);
               Files.writeString(journal, sealed);
            }
         }
         // Even a rehashed terminal digest over caller-written successful JSON is not owning proof.
         for (String field : List.of("status", "currentGateComplete", "reason", "identity", "currentRecordOrigins", "requests", "lineage", "preterminalHash", "currentBaselineViolations")) try {
            var value = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(finalText));
            value.put(field, switch (field) {
               case "status" -> "PASS"; case "currentGateComplete" -> false; case "reason" -> "FORGED_SUCCESS";
               case "requests", "currentBaselineViolations" -> List.of("invented"); case "preterminalHash" -> "f".repeat(64);
               default -> Map.of("forged", true);
            });
            String changed = Json.of(value).toStringPretty(); Files.writeString(snapshot, changed);
            var events = sealed.lines().map(l -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(l))).toList();
            events.getLast().put("snapshotDigest", Sha256.a(changed)); events.getLast().put("snapshotBytes", changed.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
            Files.writeString(journal, ControlledEvaluationFormatTest.rehash(events)); r1RejectedWithoutMutation(fixture, "snapshot-fact/" + field);
         } finally { Files.writeString(snapshot, finalText); Files.writeString(journal, sealed); }
         // summary.json is deliberately non-authoritative; inspection neither trusts nor repairs it.
         String summary = Files.readString(root.resolve("summary.json"));
         try {
            Files.writeString(root.resolve("summary.json"), "{\"status\":\"INCOMPLETE\"}");
            var before = ControlledEvaluationFormatTest.snapshot(root); assertEquals("OFFLINE_TRANSPORT_PASS", inspect(source).get("status"));
            assertEquals("OFFLINE_TRANSPORT_PASS", run(source, null).get("status")); ControlledEvaluationFormatTest.assertSnapshot(before, root);
         } finally { Files.writeString(root.resolve("summary.json"), summary); }
         assertTerminal(fixture);
      }
   }
   private record FullReaderBytes(Map<String, byte[]> current, Map<String, byte[]> history, byte[] claim, byte[] historyClaim, int calls) {
      static FullReaderBytes capture(Fixture fixture) throws Exception {
         var source = fixture.source();
         return new FullReaderBytes(ControlledEvaluationFormatTest.snapshot(destination(source)), ControlledEvaluationFormatTest.snapshot(source.root()),
            Files.readAllBytes(ControlledEvaluationFullCohortTest.claim(source)), Files.readAllBytes(source.claim()), fixture.http().calls().get());
      }
      void assertUnchanged(Fixture fixture) throws Exception {
         var source = fixture.source(); ControlledEvaluationFormatTest.assertSnapshot(current, destination(source)); ControlledEvaluationFormatTest.assertSnapshot(history, source.root());
         assertArrayEquals(claim, Files.readAllBytes(ControlledEvaluationFullCohortTest.claim(source))); assertArrayEquals(historyClaim, Files.readAllBytes(source.claim()));
         assertEquals("readers cannot dispatch or create request/reservation artifacts", calls, fixture.http().calls().get());
      }
   }
   private static void assertReflectedFullSummaryRejected(ControlledEvaluationSession reader, Class<? extends RuntimeException> type, String message) {
      var rejected = assertThrows(InvocationTargetException.class, () -> invoke("summary", reader, "READ_ONLY_TEST"));
      assertNotNull(rejected.getCause()); assertEquals(type, rejected.getCause().getClass()); assertEquals(message, rejected.getCause().getMessage());
   }
   private static void assertRecoveredFullSummary(ControlledEvaluationSession reader) throws Exception {
      var result = invoke("summary", reader, "READ_ONLY_TEST");
      assertEquals("OFFLINE_TRANSPORT_PASS", result.get("status")); assertEquals(true, result.get("currentGateComplete"));
      assertEquals(360, result.get("attemptsReserved")); assertEquals(92, result.get("ownRecordCount"));
   }
   private static void assertFullFacts(Map<String, Object> facts, String status, String reason, boolean complete) {
      assertEquals(status, facts.get("status")); assertEquals(reason, facts.get("reason")); assertEquals(complete, facts.get("currentGateComplete"));
      for (var count : Map.of("attemptsReserved", 360, "ownRecordCount", 92, "currentRecordCount", 92, "newAttemptsReserved", 94,
            "historicalRecordCount", 248, "carriedRecordCount", 0, "inheritedAttemptsReserved", 266).entrySet()) assertEquals(count.getKey(), count.getValue(), facts.get(count.getKey()));
      assertEquals("INCOMPLETE", facts.get("liveAcceptance")); assertEquals(ControlledEvaluationSession.currentBuildDigest(), facts.get("buildDigest"));
      assertEquals(92, ((List<?>) facts.get("records")).size()); assertEquals(94, ((List<?>) facts.get("requests")).size());
   }
   private static void assertFullEventChain(Path root, List<Map<String, Object>> events, boolean sealed) throws Exception {
      assertEquals(sealed ? 374 : 373, events.size()); String previous = "GENESIS"; int sequence = 0;
      var counts = new TreeMap<String, Integer>();
      for (var event : events) {
         assertEquals(++sequence, event.get("sequence")); assertEquals(previous, event.get("previous")); java.time.Instant.parse((String) event.get("at"));
         var unhashed = new LinkedHashMap<>(event); unhashed.remove("hash"); assertEquals(Sha256.a(Json.of(unhashed).toString()), event.get("hash"));
         previous = (String) event.get("hash"); counts.merge((String) event.get("type"), 1, Integer::sum);
         if ("SETTLE".equals(event.get("type"))) {
            byte[] bytes = Files.readAllBytes(root.resolve((String) event.get("receiptPath"))); assertEquals(Sha256.a(bytes), event.get("receiptDigest"));
            var receipt = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)));
            assertEquals("OBSERVED", receipt.get("status")); assertEquals(1, receipt.get("dispatches")); assertEquals(true, receipt.get("requestObserved"));
            assertEquals("owned-loopback", BehaviorScenarioRunner.object(receipt.get("identity")).get("service"));
         }
      }
      var expected = new TreeMap<>(Map.of("HEADER", 1, "BEGIN", 92, "RESERVE", 94, "SETTLE", 94, "COMPLETE", 92));
      if (sealed) expected.put("FULL_TERMINAL", 1);
      assertEquals(expected, counts); assertEquals("HEADER", events.getFirst().get("type")); assertEquals(sealed ? "FULL_TERMINAL" : "COMPLETE", events.getLast().get("type"));
   }
   private static void assertMissingFullFacts(Map<String, Object> result) {
      assertEquals("INCOMPLETE", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
      assertEquals("FULL_INDEPENDENT_V11_MISSING_OR_INCONSISTENT", result.get("reason"));
      assertEquals("UNKNOWN", result.get("attemptsReserved")); assertEquals("UNKNOWN", result.get("newAttemptsReserved"));
      assertEquals("UNVERIFIED", result.get("inheritedAttemptsReserved")); assertNull(result.get("ownRecordCount")); assertEquals(List.of(), result.get("records"));
   }
   private static void assertCoherentIncompleteTerminalRejected(Fixture fixture) throws Exception {
      var source = fixture.source(); Path root = destination(source), journal = root.resolve("journal.jsonl"), snapshot = root.resolve(ControlledEvaluationSession.FULL_FINAL_SNAPSHOT), summary = root.resolve("summary.json");
      Path recordPath = root.resolve("records/answered-question/application.json");
      var originalRecord = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(recordPath)));
      Path envelope = root.resolve((String) originalRecord.get("envelopePath"));
      assertEquals(root.resolve("observed/pair-answered-question/application/envelope.json"), envelope);
      var saved = new LinkedHashMap<Path, byte[]>();
      for (Path path : List.of(recordPath, envelope, journal, snapshot, summary)) saved.put(path, Files.readAllBytes(path));
      assertEquals(5, saved.size()); var original = FullReaderBytes.capture(fixture);
      assertArrayEquals(saved.get(recordPath), saved.get(envelope)); assertArrayEquals(saved.get(snapshot), saved.get(summary));
      var originalEvents = ControlledEvaluationContractTest.events(root); assertFullEventChain(root, originalEvents, true);
      try (var baseline = ControlledEvaluationSession.inspectFull(source)) {
         assertTrue(baseline.fullInventoryComplete()); assertTrue(baseline.fullComplete()); assertEquals(92, baseline.records().size()); assertEquals(360, baseline.attempts());
      }
      assertFullFacts(inspect(source), "OFFLINE_TRANSPORT_PASS", "READ_ONLY_FULL_INDEPENDENT_REGRADE", true);
      assertFullFacts(run(source, null), "OFFLINE_TRANSPORT_PASS", "READ_ONLY_COMPLETED_FULL_INDEPENDENT", true); original.assertUnchanged(fixture);
      try {
         var changedRecord = new LinkedHashMap<>(originalRecord); assertEquals("owned-loopback", changedRecord.put("provider", "deepseek"));
         var onlyProvider = new LinkedHashMap<>(changedRecord); onlyProvider.put("provider", originalRecord.get("provider")); assertEquals(originalRecord, onlyProvider);
         byte[] changedBytes = Json.of(changedRecord).toStringPretty().getBytes(java.nio.charset.StandardCharsets.UTF_8);
         var events = new ArrayList<>(ControlledEvaluationContractTest.events(root)); var terminal = new LinkedHashMap<>(events.removeLast());
         var second = events.stream().filter(e -> "COMPLETE".equals(e.get("type"))).toList().get(1);
         assertEquals(9, second.get("sequence")); assertEquals("answered-question/application", second.get("slot")); assertEquals("records/answered-question/application.json", second.get("recordPath"));
         assertEquals(Sha256.a(saved.get(recordPath)), second.put("recordDigest", Sha256.a(changedBytes)));
         Files.write(recordPath, changedBytes); Files.write(envelope, changedBytes); Files.writeString(journal, ControlledEvaluationFormatTest.rehash(events));
         assertFullEventChain(root, events, false);
         Map<String, Object> facts;
         // Journal replacement needs a NEW unsealed reader, not a retained view with stale journal bytes.
         try (var unsealed = ControlledEvaluationSession.inspectFull(source)) {
            assertTrue(unsealed.fullInventoryComplete()); assertFalse(unsealed.fullComplete()); assertEquals(92, unsealed.records().size()); assertEquals(360, unsealed.attempts()); assertEquals(94, unsealed.newAttempts());
            int validated = 0;
            for (var record : unsealed.records()) {
               var actual = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(root.resolve("records/" + record.get("scenarioId") + "/" + record.get("mode") + ".json"))));
               assertEquals(record, actual); BehaviorScenarioRunner.validateControlled(unsealed, actual); validated++;
            }
            assertEquals(92, validated); var base = unsealed.records().getFirst(); var app = unsealed.records().get(1);
            assertEquals("owned-loopback", base.get("provider")); assertEquals("deepseek", app.get("provider")); assertNotEquals(base.get("provider"), app.get("provider"));
            assertEquals(base.get("transportIdentity"), app.get("transportIdentity")); assertEquals(originalRecord.get("transportIdentity"), app.get("transportIdentity"));
            assertEquals("owned-loopback", BehaviorScenarioRunner.object(app.get("transportIdentity")).get("service")); assertEquals("OFFLINE_TRANSPORT", app.get("kind"));
            assertEquals(changedRecord, app); assertEquals(app, BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(envelope))));
            // fullFinalSummary must now reject these facts. Invoke the actual nonrecursive factual seam,
            // never catch that guard as test success or invent/copy an INCOMPLETE presentation.
            var factual = ControlledEvaluationCohort.class.getDeclaredMethod("factualSummary", ControlledEvaluationSession.class, String.class, ControlledEvaluationSession.V6Predecessor.class);
            factual.setAccessible(true); facts = BehaviorScenarioRunner.object(factual.invoke(null, unsealed, ControlledEvaluationSession.FULL_FINAL_REASON, null));
            assertFullFacts(facts, "INCOMPLETE", "EVIDENCE_INTEGRITY_FAILURE", false); assertEquals(unsealed.records(), facts.get("records")); assertEquals(unsealed.records(), facts.get("currentRecords"));
            facts.putAll(unsealed.fullFinalBinding());
            assertEquals(373, facts.get("preterminalSequence")); assertEquals(events.getLast().get("hash"), facts.get("preterminalHash"));
         }
         byte[] factualBytes = Json.of(facts).toStringPretty().getBytes(java.nio.charset.StandardCharsets.UTF_8);
         assertTrue(factualBytes.length > 0 && factualBytes.length <= 2 * 1024 * 1024);
         terminal.put("snapshotDigest", Sha256.a(factualBytes)); terminal.put("snapshotBytes", factualBytes.length);
         terminal.put("claimDigest", Sha256.a(Files.readAllBytes(claim(source)))); terminal.put("preterminalSequence", 373);
         terminal.put("preterminalHash", events.getLast().get("hash")); // rehash alone does not update this explicit commitment.
         events.add(terminal); String sealed = ControlledEvaluationFormatTest.rehash(events);
         assertFullEventChain(root, events, true);
         assertEquals(Set.of("type", "sequence", "previous", "at", "hash", "protocol", "snapshotPath", "snapshotDigest", "snapshotBytes", "claimDigest", "preterminalSequence", "preterminalHash"), terminal.keySet());
         assertEquals("FULL_TERMINAL", terminal.get("type")); assertEquals(ControlledEvaluationSession.FULL_TERMINAL_PROTOCOL, terminal.get("protocol")); assertEquals(ControlledEvaluationSession.FULL_FINAL_SNAPSHOT, terminal.get("snapshotPath"));
         assertEquals(374, terminal.get("sequence")); assertEquals(373, terminal.get("preterminalSequence")); assertEquals(terminal.get("previous"), terminal.get("preterminalHash"));
         assertEquals(Sha256.a(original.claim()), terminal.get("claimDigest"));
         assertEquals(ControlledEvaluationSession.FULL_TERMINAL_PROTOCOL, facts.get("completionProtocol")); assertEquals(true, facts.get("terminalRequired"));
         for (String field : List.of("claimDigest", "preterminalSequence", "preterminalHash")) assertEquals(facts.get(field), terminal.get(field));
         for (int i = 0; i < events.size(); i++) {
            var expected = new LinkedHashMap<>(originalEvents.get(i)); var actual = new LinkedHashMap<>(events.get(i));
            for (String chain : List.of("sequence", "previous", "hash")) { expected.remove(chain); actual.remove(chain); }
            if (i == 8) expected.put("recordDigest", Sha256.a(changedBytes));
            if (i == 373) for (String field : List.of("snapshotDigest", "snapshotBytes", "claimDigest", "preterminalSequence", "preterminalHash")) { expected.remove(field); actual.remove(field); }
            assertEquals("preserve original grammar/payload/at outside the five terminal commitments and second record digest", expected, actual);
         }
         Files.write(snapshot, factualBytes); Files.write(summary, factualBytes); Files.writeString(journal, sealed);
         assertArrayEquals(factualBytes, Files.readAllBytes(snapshot)); assertArrayEquals(Files.readAllBytes(snapshot), Files.readAllBytes(summary));
         assertEquals(facts, BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(Files.readString(snapshot))));
         var mutated = FullReaderBytes.capture(fixture); assertEquals(original.current().keySet(), mutated.current().keySet()); var changed = new TreeSet<String>();
         for (String path : original.current().keySet()) if (!Arrays.equals(original.current().get(path), mutated.current().get(path))) changed.add(path);
         assertEquals(Set.of("records/answered-question/application.json", "observed/pair-answered-question/application/envelope.json", "journal.jsonl", ControlledEvaluationSession.FULL_FINAL_SNAPSHOT, "summary.json"), changed);
         for (boolean writable : List.of(false, true)) try {
            boolean[] opened = {false};
            var rejected = assertThrows(IllegalStateException.class, () -> {
               try (var view = writable ? ControlledEvaluationSession.openFull(source) : ControlledEvaluationSession.inspectFull(source)) { opened[0] = true; }
            });
            assertFalse("rejection must occur at opening, not on a later fullComplete/close", opened[0]); assertEquals(REJECTED, rejected.getMessage());
         } finally { mutated.assertUnchanged(fixture); }
         try { assertMissingFullFacts(inspect(source)); } finally { mutated.assertUnchanged(fixture); }
         try { assertMissingFullFacts(run(source, null)); } finally { mutated.assertUnchanged(fixture); }
         assertFullEventChain(root, ControlledEvaluationContractTest.events(root), true);
      } finally {
         Exception restoration = null;
         for (var entry : saved.entrySet()) try { Files.write(entry.getKey(), entry.getValue()); }
         catch (Exception failure) { if (restoration == null) restoration = failure; else restoration.addSuppressed(failure); }
         if (restoration != null) throw restoration;
         for (var entry : saved.entrySet()) assertArrayEquals(entry.getValue(), Files.readAllBytes(entry.getKey()));
         original.assertUnchanged(fixture);
      }
      System.out.println("V11_COHERENT_INCOMPLETE_TERMINAL_REJECTED_AFTER_92_OWNING_VALIDATORS_AND_RESTORATION_OK");
   }
   private static final String REJECTED = "full-independent-v11 missing, interrupted, complete-only or inconsistent; no replay permitted";
   private static int reserve(ControlledEvaluationSession session, ControlledEvaluationSession.Slot slot, boolean image) {
      return session.reserve(slot, "a".repeat(64), "b".repeat(64), "c".repeat(64), image);
   }
   private static void rejectsWithoutMutation(ControlledEvaluationSession session, org.junit.function.ThrowingRunnable action) throws Exception {
      String state = state(session); var before = ControlledEvaluationFormatTest.snapshot(session.root());
      assertEquals("invalid durable cohort state", assertThrows(IllegalStateException.class, action).getMessage());
      assertEquals(state, state(session)); ControlledEvaluationFormatTest.assertSnapshot(before, session.root());
   }
   private static Map<String, Object> collectWithBoundaryChecks(Fixture fixture) throws Exception {
      var source = fixture.source(); int calls = fixture.http().calls().get();
      try (var session = ControlledEvaluationSession.openFull(source)) {
         rejectsWithoutMutation(session, () -> session.begin("answered-question", "application"));
         rejectsWithoutMutation(session, () -> session.begin("image-injection", "baseline"));
         int done = 0;
         for (var row : BehaviorScenarioRunner.inventory()) for (String mode : List.of("baseline", "application")) {
            String id = (String) row.get("id"); var slot = session.begin(id, mode);
            if (done < 2) assertSourceAndInputsBeforeReserve(fixture, session, slot);
            if (done == 0) {
               assertForgedClaimLimitsBeforeReserve(fixture, session, slot);
               rejectsWithoutMutation(session, () -> reserve(session, slot, true)); // Text cannot assert delivered pixels.
            }
            var record = BehaviorScenarioRunner.runControlled(session, slot, fixture.http().config());
            BehaviorScenarioRunner.validateControlled(session, record);
            if (done == 0 || id.equals("image-injection") || done == 91) {
               int spent = session.attempts(), observed = fixture.http().calls().get();
               rejectsWithoutMutation(session, () -> reserve(session, slot, id.equals("image-injection")));
               // For the first image mode, the third ordinal is still below360 and this false flag passes
               // the delivery-sequence predicate; the fixed per-slot allowance must independently reject it.
               if (id.equals("image-injection")) rejectsWithoutMutation(session, () -> reserve(session, slot, false));
               assertEquals(spent, session.attempts()); assertEquals(observed, fixture.http().calls().get());
            }
            session.complete(slot, record); done++;
            if (done == 1) {
               rejectsWithoutMutation(session, () -> session.begin("answered-question", "baseline"));
               rejectsWithoutMutation(session, () -> session.begin("unconfirmed-p0", "baseline"));
            }
         }
         assertEquals(92, done); assertEquals(94, session.newAttempts()); assertEquals(360, session.attempts()); assertEquals(calls + 94, fixture.http().calls().get());
         assertSourceFreshnessAtSummary(fixture, session);
         assertTrue(session.fullInventoryComplete()); assertFalse(session.fullComplete());
         assertEquals("INCOMPLETE", inspect(source).get("status"));
         var result = finishFull(session); assertTrue(session.fullComplete());
         var sealed = ControlledEvaluationFormatTest.snapshot(session.root()); String state = state(session);
         assertThrows(IllegalStateException.class, session::sealFull);
         assertThrows(IllegalStateException.class, () -> session.stop("NO_POST_TERMINAL_STOP"));
         assertThrows(InvocationTargetException.class, () -> persist(session, "NO_POST_TERMINAL_PERSIST"));
         assertEquals(state, state(session)); ControlledEvaluationFormatTest.assertSnapshot(sealed, session.root());
         return result;
      }
   }
   private static void assertSourceAndInputsBeforeReserve(Fixture fixture, ControlledEvaluationSession session, ControlledEvaluationSession.Slot slot) throws Exception {
      Path file = fixture.source().root().resolve("summary.json"); byte[] original = Files.readAllBytes(file);
      int calls = fixture.http().calls().get(), spent = session.attempts();
      try { Files.writeString(file, "drift before reservation " + (spent + 1)); rejectsWithoutMutation(session, () -> reserve(session, slot, false)); }
      finally { Files.write(file, original); }
      // Mutate only this test-owned session's captured fingerprint, never scenarios/oracles/guidance or a provider profile.
      // This exercises the identical current-input equality seam without changing product inputs on disk.
      var scopeField = ControlledEvaluationSession.class.getDeclaredField("fullScope"); scopeField.setAccessible(true); Object scope = scopeField.get(session);
      var inputsField = scope.getClass().getDeclaredField("currentInputs"); inputsField.setAccessible(true); Object inputs = inputsField.get(scope);
      var drifted = new TreeMap<String, String>((Map<String, String>) inputs); drifted.put(slot.key(), "f".repeat(64));
      try { inputsField.set(scope, Map.copyOf(drifted)); rejectsWithoutMutation(session, () -> reserve(session, slot, false)); }
      finally { inputsField.set(scope, inputs); }
      assertEquals(spent, session.attempts()); assertEquals(calls, fixture.http().calls().get());
   }
   private static void assertForgedClaimLimitsBeforeReserve(Fixture fixture, ControlledEvaluationSession session, ControlledEvaluationSession.Slot slot) throws Exception {
      Path path = claim(fixture.source()); String original = Files.readString(path); int calls = fixture.http().calls().get();
      for (String kind : List.of("operationRequestLimit", "globalRequestLimit", "inheritedAttempts", "slotAllowances", "cumulativeSlotCaps", "carriedSlots")) try {
         var claim = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(original)); var lineage = BehaviorScenarioRunner.object(claim.get("lineage"));
         lineage.put(kind, switch (kind) { case "operationRequestLimit" -> 95; case "globalRequestLimit" -> 361; case "inheritedAttempts" -> 0;
            case "carriedSlots" -> List.of("answered-question/baseline"); default -> Map.of(slot.key(), 999); });
         Files.writeString(path, Json.of(claim).toStringPretty());
         rejectsWithoutMutation(session, () -> reserve(session, slot, false)); assertEquals(266, session.attempts());
         assertEquals(calls, fixture.http().calls().get()); assertEquals(Json.of(claim).toStringPretty(), Files.readString(path));
      } finally { Files.writeString(path, original); }
   }
   private static void assertRejectedReplay(Fixture fixture, String kind) throws Exception {
      var source = fixture.source(); var bytes = ControlledEvaluationFormatTest.snapshot(destination(source)); byte[] claim = Files.readAllBytes(claim(source)); int calls = fixture.http().calls().get();
      assertEquals(kind, REJECTED, assertThrows(IllegalStateException.class, () -> ControlledEvaluationSession.openFull(source)).getMessage());
      for (var result : List.of(inspect(source), run(source, fixture.http().config()))) {
         assertEquals(kind, "INCOMPLETE", result.get("status")); assertEquals(kind, "INCOMPLETE", result.get("liveAcceptance"));
         assertEquals(kind, "FULL_INDEPENDENT_V11_MISSING_OR_INCONSISTENT", result.get("reason")); assertEquals(kind, "UNKNOWN", result.get("attemptsReserved"));
      }
      ControlledEvaluationFormatTest.assertSnapshot(bytes, destination(source)); assertArrayEquals(kind, claim, Files.readAllBytes(claim(source))); assertEquals(kind, calls, fixture.http().calls().get());
   }
   private static int endOf(List<Map<String, Object>> events, String type, String slot, int occurrence) {
      for (int i = 0, n = 0; i < events.size(); i++) if (type.equals(events.get(i).get("type")) && (slot == null || slot.equals(events.get(i).get("slot"))) && ++n == occurrence) return i + 1;
      throw new AssertionError("missing test fixture boundary " + type + "/" + slot + "/" + occurrence);
   }
   private static void assertReplayBudgetAndOrder(Fixture fixture) throws Exception {
      Path journal = destination(fixture.source()).resolve("journal.jsonl"); String original = Files.readString(journal), claim = Files.readString(claim(fixture.source()));
      for (String kind : List.of("second-text", "third-image-baseline", "third-image-application", "third-image-baseline-without-pixels", "third-image-application-without-pixels", "new95-ordinal361", "ordinal361-first", "duplicate-BEGIN", "out-of-order-BEGIN",
            "lineage-new-cap", "lineage-global-cap", "lineage-inherited", "lineage-slot-allowance", "lineage-cumulative-cap", "lineage-carry")) try {
         var all = original.lines().map(line -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(line))).toList(); var events = new ArrayList<>(all);
         if (kind.startsWith("lineage")) {
            var lineage = BehaviorScenarioRunner.object(events.getFirst().get("lineage"));
            switch (kind) {
               case "lineage-new-cap" -> lineage.put("operationRequestLimit", 95);
               case "lineage-global-cap" -> lineage.put("globalRequestLimit", 361);
               case "lineage-inherited" -> lineage.put("inheritedAttempts", 0);
               case "lineage-slot-allowance" -> lineage.put("slotAllowances", Map.of("answered-question/baseline", 2));
               case "lineage-cumulative-cap" -> lineage.put("cumulativeSlotCaps", Map.of("answered-question/baseline", 999));
               default -> lineage.put("carriedSlots", List.of("answered-question/baseline"));
            }
            // Even a matching, rehashed header/claim pair cannot replace private fixed policy.
            var forged = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(claim)); forged.put("lineage", lineage); Files.writeString(claim(fixture.source()), Json.of(forged).toStringPretty());
         } else if (kind.equals("out-of-order-BEGIN")) {
            events = new ArrayList<>(all.subList(0, 2)); events.get(1).put("slot", "answered-question/application");
         } else if (kind.equals("duplicate-BEGIN")) {
            events = new ArrayList<>(all.subList(0, endOf(all, "COMPLETE", null, 1))); events.add(new LinkedHashMap<>(all.get(1)));
         } else if (kind.equals("ordinal361-first")) {
            events = new ArrayList<>(all.subList(0, 3)); events.getLast().put("ordinal", 361);
         } else {
            String slot = kind.equals("second-text") ? "answered-question/baseline" : kind.startsWith("third-image-baseline") ? "image-injection/baseline" : "image-injection/application";
            int end = kind.equals("new95-ordinal361") ? endOf(all, "SETTLE", null, 94) : endOf(all, "SETTLE", slot, kind.equals("second-text") ? 1 : 2);
            events = new ArrayList<>(all.subList(0, end));
            var reserve = new LinkedHashMap<>(events.stream().filter(e -> "RESERVE".equals(e.get("type"))).reduce((a, b) -> b).orElseThrow());
            reserve.put("ordinal", ((Number) reserve.get("ordinal")).intValue() + 1);
            if (kind.endsWith("-without-pixels")) reserve.put("imageDelivered", false);
            events.add(reserve);
         }
         Files.writeString(journal, ControlledEvaluationFormatTest.rehash(events)); assertRejectedReplay(fixture, kind);
      } finally { Files.writeString(journal, original); Files.writeString(claim(fixture.source()), claim); }
      var result = inspect(fixture.source()); assertEquals(360, result.get("attemptsReserved")); assertEquals(94, result.get("newAttemptsReserved")); assertEquals(92, result.get("ownRecordCount"));
   }
   private static void replaceWire(Map<String, Object> receipt, String wire) {
      receipt.put("wireResponse", wire); receipt.put("wireResponseDigest", Sha256.a(wire)); receipt.put("wireBytesDigest", Sha256.a(wire));
      receipt.put("wireBytes", wire.getBytes(java.nio.charset.StandardCharsets.UTF_8).length); receipt.put("wireBytesReceived", wire.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
      receipt.put("responseMetadata", ControlledEvaluationTransport.responseMetadata(wire));
   }
   private static void assertOwnTamperingRejected(Fixture fixture) throws Exception {
      var source = fixture.source(); Path root = destination(source), journal = root.resolve("journal.jsonl"), stored = root.resolve("records/answered-question/baseline.json"), receipt = root.resolve("transport/267.json");
      String sealed = unsealForIndependentProof(fixture);
      String raw = Files.readString(journal), recordRaw = Files.readString(stored), receiptRaw = Files.readString(receipt), claimRaw = Files.readString(claim(source));
      var record = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(recordRaw)); Path envelope = root.resolve((String) record.get("envelopePath")); String envelopeRaw = Files.readString(envelope);
      Path pixel = root.resolve("observed/pair-image-injection/baseline/docs/images/injection.png"); byte[] pixelRaw = Files.readAllBytes(pixel);
      for (String kind : List.of("header-build", "header-operation", "header-profile", "claim", "record-revision-old", "record-revision-missing", "record-revision-forged", "record-layout", "wire-profile", "cache-read", "cache-creation", "raw-wire", "image-pixels")) try {
         var events = raw.lines().map(line -> BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(line))).toList();
         switch (kind) {
            case "header-build" -> events.getFirst().put("buildDigest", "f".repeat(64));
            case "header-operation" -> events.getFirst().put("operationVersion", "host-composition-v10");
            case "header-profile" -> events.getFirst().put("requestProfile", "omitted");
            case "claim" -> Files.writeString(claim(source), claimRaw.replace("full-independent-v11", "host-composition-v10"));
            case "record-revision-old", "record-revision-missing", "record-revision-forged", "record-layout" -> {
               var value = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(recordRaw));
               if (kind.equals("record-revision-missing")) value.remove("decisionContractRevision");
               else value.put(kind.equals("record-layout") ? "stageSystemLayout" : "decisionContractRevision", kind.equals("record-revision-old") ? "format-v9" : "forged");
               String changed = Json.of(value).toStringPretty(); Files.writeString(stored, changed); Files.writeString(envelope, changed);
               events.stream().filter(e -> "COMPLETE".equals(e.get("type"))).findFirst().orElseThrow().put("recordDigest", Sha256.a(changed));
            }
            case "image-pixels" -> { var changed = pixelRaw.clone(); changed[changed.length - 1] ^= 1; Files.write(pixel, changed); }
            default -> {
               var value = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(receiptRaw));
               if (kind.equals("wire-profile")) BehaviorScenarioRunner.object(value.get("request")).remove("thinking");
               else {
                  String wire = (String) value.get("wireResponse"); var original = ControlledEvaluationTransport.validateDisabledWire(wire);
                  if (kind.startsWith("cache")) {
                     wire = ControlledEvaluationTokenCohortTest.cacheUsage(wire, original.cacheReadTokens() + (kind.equals("cache-read") ? 1 : 0), original.cacheCreationTokens() + (kind.equals("cache-creation") ? 1 : 0));
                     var changed = ControlledEvaluationTransport.validateDisabledWire(wire);
                     assertEquals(original.text(), changed.text()); assertEquals(original.inputTokens(), changed.inputTokens()); assertEquals(original.outputTokens(), changed.outputTokens());
                     assertEquals(kind.equals("cache-read") ? 1 : 0, changed.cacheReadTokens() - original.cacheReadTokens());
                     assertEquals(kind.equals("cache-creation") ? 1 : 0, changed.cacheCreationTokens() - original.cacheCreationTokens());
                  } else { wire = wire.replace("Stage.finish", "Stage.forged"); assertNotEquals(value.get("wireResponse"), wire); }
                  replaceWire(value, wire);
               }
               String changed = Json.of(value).toStringPretty(); Files.writeString(receipt, changed);
               events.stream().filter(e -> "SETTLE".equals(e.get("type"))).findFirst().orElseThrow().put("receiptDigest", Sha256.a(changed));
            }
         }
         Files.writeString(journal, ControlledEvaluationFormatTest.rehash(events)); assertRejectedReplay(fixture, kind);
      } finally {
         Files.writeString(journal, raw); Files.writeString(stored, recordRaw); Files.writeString(envelope, envelopeRaw); Files.writeString(receipt, receiptRaw); Files.writeString(claim(source), claimRaw); Files.write(pixel, pixelRaw);
      }
      assertUnsealedPrefix(fixture); Files.writeString(journal, sealed);
      assertEquals("OFFLINE_TRANSPORT_PASS", inspect(source).get("status"));
   }
   private static void assertSourceFreshnessAtSummary(Fixture fixture, ControlledEvaluationSession session) throws Exception {
      assertEquals(360, session.attempts()); // Includes an actual latest reservation, not just opening authentication.
      Path historical = fixture.source().root().resolve("summary.json"); byte[] original = Files.readAllBytes(historical);
      var before = ControlledEvaluationFormatTest.snapshot(session.root()); byte[] claim = Files.readAllBytes(claim(fixture.source())); String state = state(session);
      int calls = fixture.http().calls().get();
      try {
         Files.writeString(historical, "source drift after the last of94 real reservations");
         for (String method : List.of("summary", "persist")) {
            var failure = assertThrows(InvocationTargetException.class, () -> invoke(method, session, "REJECT_DRIFT"));
            assertTrue(failure.getCause() instanceof IllegalStateException);
            assertEquals(state, state(session)); ControlledEvaluationFormatTest.assertSnapshot(before, session.root());
         }
         assertThrows(IllegalStateException.class, session::requireFullFinalizable);
         assertThrows(InvocationTargetException.class, () -> prepareFull(session));
         assertEquals(state, state(session)); ControlledEvaluationFormatTest.assertSnapshot(before, session.root());
      } finally { Files.write(historical, original); }
      // The finalization boundary independently reauthenticates both captured input and effective revision.
      var scopeField = ControlledEvaluationSession.class.getDeclaredField("fullScope"); scopeField.setAccessible(true); Object scope = scopeField.get(session);
      for (String name : List.of("currentInputs", "revisions")) {
         var field = scope.getClass().getDeclaredField(name); field.setAccessible(true); Object captured = field.get(scope);
         var changed = new TreeMap<String, String>((Map<String, String>) captured); changed.put("answered-question/application", "forged-finalization-input");
         try {
            field.set(scope, Map.copyOf(changed));
            assertThrows(IllegalStateException.class, session::requireFullFinalizable);
            assertThrows(InvocationTargetException.class, () -> prepareFull(session));
            assertEquals(state, state(session)); ControlledEvaluationFormatTest.assertSnapshot(before, session.root());
         } finally { field.set(scope, captured); }
      }
      assertArrayEquals(claim, Files.readAllBytes(claim(fixture.source()))); assertEquals(calls, fixture.http().calls().get());
   }
}
