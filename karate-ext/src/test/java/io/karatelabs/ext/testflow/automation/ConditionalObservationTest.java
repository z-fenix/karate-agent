package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.execution.*;
import io.karatelabs.http.HttpServer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Actual native boot, transport, saved source and production ApprovalService R/T. */
public class ConditionalObservationTest {
   @Rule public TemporaryFolder temporary = new TemporaryFolder();
   private record Setup(Path root, Workspace workspace, CanonicalCase testCase, TestFlowService service) {
      ProtocolExecutionBridge.Verification verify() { return service.verifyConditional(workspace.flowId()).results().get(0); }
      FormalRunBatch execute(AutomationManifest manifest) {
         return FormalExecutionService.at(root).execute(ExecutionRequest.builder().workspace(workspace)
            .manifests(List.of(manifest)).configVersion("native-test").build());
      }
   }
   private Setup install(String target, String expected) throws Exception { return install(target, expected, "hello"); }
   private Setup install(String target, String expected, String frame) throws Exception {
      Path root = temporary.newFolder().toPath();
      var plan = Map.<String, Object>of("frame", frame, "expectedFrame", expected, "lifecycle", "start-send-pop-stop");
      var base = ProtocolFixtures.testCase("websocket", plan);
      var metadata = new LinkedHashMap<String, Object>(base.metadata()); metadata.put("target", target);
      CanonicalCase testCase = new CanonicalCase(base.caseId(), base.module(), base.title(), base.preconditions(),
         base.steps(), base.expectedResult(), base.priority(), base.executionResult(), base.caseSet(), base.gap(), metadata);
      var policy = new CaseApprovalRequest.ExecutionPolicy("local", List.of("127.0.0.1"), List.of("websocket"),
         List.of(), List.of(), List.of(), List.of(), List.of(), "none", 0, 0);
      var fixture = ApiFixtures.installAuthoringWorkspace(root, testCase, policy);
      Files.writeString(root.resolve("karate-boot.js"), "boot.ext('websocket');\n");
      var service = new TestFlowService(root); service.authorConditional(fixture.workspace().flowId());
      return new Setup(root, fixture.workspace(), testCase, service);
   }
   private static HttpServer echo(AtomicInteger frames) {
      return HttpServer.builder().host("127.0.0.1").port(0).wsHandler((request, connection) ->
         connection.onMessage(frame -> { frames.incrementAndGet(); connection.send(frame); })).start();
   }
   private static String target(HttpServer server) { return "ws://127.0.0.1:" + server.getPort() + "/echo"; }

   /** Launched with java, not a shell; it cannot access the parent JVM's static proof state. */
   public static final class FreshJvm {
      public static void main(String[] args) throws Exception {
         Path root = Path.of(args[0]); Workspace workspace = Workspace.open(root, args[1]);
         var mapper = tools.jackson.databind.json.JsonMapper.builder().build();
         var document = (Map<?, ?>) io.karatelabs.common.Json.parseStrict(Files.readString(workspace.resolve("automation/manifest.json")));
         var entries = (List<?>) document.get("manifests");
         AutomationManifest manifest = entries.stream().map(item -> mapper.convertValue(item, AutomationManifest.class))
            .filter(item -> item.caseId().equals("USR-001")).findFirst().orElseThrow();
         CanonicalCase testCase = ApprovedAuthoring.cases(workspace).stream().filter(item -> item.caseId().equals("USR-001")).findFirst().orElseThrow();
         RunEvidence evidence = mapper.readValue(Files.readAllBytes(workspace.resolve(manifest.evidenceRef())), RunEvidence.class);
         var validation = new TechnicalValidationService().validateSaved(workspace, testCase, manifest, evidence);
         boolean expected = Boolean.parseBoolean(args[2]);
         if (validation.formalEligible() != expected) throw new AssertionError("fresh JVM eligibility=" + validation.formalEligible() + " issues=" + validation.issues());
         if (expected) {
            var eligibility = new StaticEligibilityService(new KarateRunGateway(root), workspace).account(List.of(testCase), List.of(manifest));
            if (eligibility.formalEligibleGreen() != 1) throw new AssertionError("fresh JVM static resume=" + eligibility);
         }
         System.out.println(expected ? "DURABLE-ELIGIBLE" : "DURABLE-BLOCKED");
      }
   }
   private static void inFreshJvm(Setup setup, boolean expected) throws Exception {
      Path output = Files.createTempFile(setup.root, "fresh-jvm-", ".log");
      String classpath = System.getProperty("surefire.test.class.path", System.getProperty("java.class.path"));
      byte[] flowBefore = Files.readAllBytes(setup.workspace.resolve(FlowStore.FLOW_FILE));
      Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", classpath,
         FreshJvm.class.getName(), setup.root.toString(), setup.workspace.flowId(), String.valueOf(expected))
         .redirectErrorStream(true).redirectOutput(output.toFile()).start();
      try {
         assertTrue("fresh JVM did not finish", process.waitFor(30, java.util.concurrent.TimeUnit.SECONDS));
         assertEquals(Files.readString(output), 0, process.exitValue());
         assertArrayEquals("persisted proof reads must not rewrite approval/lifecycle state", flowBefore,
            Files.readAllBytes(setup.workspace.resolve(FlowStore.FLOW_FILE)));
      } finally { if (process.isAlive()) process.destroyForcibly(); }
   }

   @Test public void savedNativeProofAndStaticEligibilitySurviveAFreshJvmInLaterFlowState() throws Exception {
      AtomicInteger frames = new AtomicInteger(); HttpServer server = echo(frames);
      Setup setup;
      try { setup = install(target(server), "hello"); assertTrue(setup.verify().validation().formalEligible()); }
      finally { server.stop(); }
      new FlowStore(setup.workspace).update(flow -> flow.withState(TestFlowState.STATIC_VERIFYING));
      inFreshJvm(setup, true);
      assertEquals("validation/static resume must not re-execute the source", 1, frames.get());
      assertEquals(TestFlowState.STATIC_VERIFYING, new FlowStore(setup.workspace).load().state());
   }

   private static ArtifactRef committedIndex(Setup setup) {
      return tools.jackson.databind.json.JsonMapper.builder().build().convertValue(
         new FlowStore(setup.workspace).load().data().get("nativeProtocolEvidence"), ArtifactRef.class);
   }
   private static Map<String, Object> object(Path file) throws Exception {
      return new LinkedHashMap<>(ApprovedAuthoring.map(io.karatelabs.common.Json.parseStrict(Files.readString(file))));
   }
   /** Deliberately model a privileged partial rewrite, to exercise semantic ownership checks too. */
   private static void replaceCommittedIndex(Setup setup, Map<String, Object> index) {
      ArtifactRef written = setup.workspace.replaceAtomic(committedIndex(setup).path(), io.karatelabs.common.Json.toBytes(index));
      new FlowStore(setup.workspace).update(flow -> {
         var data = new LinkedHashMap<>(flow.data());
         data.put("nativeProtocolEvidence", tools.jackson.databind.json.JsonMapper.builder().build().convertValue(written, Map.class));
         return flow.withData(data);
      });
   }
   private static void rewriteReceipt(Setup setup, String runId, java.util.function.Consumer<Map<String, Object>> change) throws Exception {
      String path = "automation/protocol-receipts/" + runId + ".json";
      var receipt = object(setup.workspace.resolve(path)); change.accept(receipt);
      ArtifactRef saved = setup.workspace.replaceAtomic(path, io.karatelabs.common.Json.toBytes(receipt));
      var index = object(setup.workspace.resolve(committedIndex(setup).path()));
      var entries = new java.util.ArrayList<Object>((List<?>) index.get("entries"));
      for (int i = 0; i < entries.size(); i++) {
         var entry = new LinkedHashMap<>(ApprovedAuthoring.map(entries.get(i)));
         if (runId.equals(entry.get("runId"))) {
            entry.put("receipt", tools.jackson.databind.json.JsonMapper.builder().build().convertValue(saved, Map.class)); entries.set(i, entry);
         }
      }
      index.put("entries", entries); replaceCommittedIndex(setup, index);
   }

   @Test public void orphanNativeSidecarsAndCallerDtoDoNotSurviveWithoutFlowCommit() throws Exception {
      HttpServer server = echo(new AtomicInteger());
      try {
         Setup setup = install(target(server), "hello"); var run = setup.verify();
         var original = new FlowStore(setup.workspace).load();
         new FlowStore(setup.workspace).update(flow -> {
            var data = new LinkedHashMap<>(flow.data()); data.remove("nativeProtocolEvidence"); return flow.withData(data);
         });
         assertFalse(new TechnicalValidationService().validateSaved(setup.workspace, setup.testCase, run.manifest(), run.evidence()).formalEligible());
         inFreshJvm(setup, false);
         new FlowStore(setup.workspace).update(flow -> flow.withData(original.data()));
         inFreshJvm(setup, true);
      } finally { server.stop(); }
   }

   @Test public void missingOrTamperedCommittedIndexReceiptAndNativeArtifactsFailInFreshJvm() throws Exception {
      HttpServer server = echo(new AtomicInteger());
      try {
         Setup setup = install(target(server), "hello"); var run = setup.verify();
         List<Path> artifacts = List.of(setup.workspace.resolve(committedIndex(setup).path()),
            setup.workspace.resolve("automation/protocol-receipts/" + run.record().runId() + ".json"),
            setup.root.resolve("runs/" + run.record().runId() + "/testflow-native-protocol.json"),
            setup.root.resolve("runs/" + run.record().runId() + "/karate-summary.html"));
         for (Path artifact : artifacts) {
            byte[] saved = Files.readAllBytes(artifact);
            try {
               Files.delete(artifact); inFreshJvm(setup, false);
               Files.write(artifact, "tampered committed artifact".getBytes(java.nio.charset.StandardCharsets.UTF_8)); inFreshJvm(setup, false);
            } finally { Files.write(artifact, saved); }
         }
         inFreshJvm(setup, true);
      } finally { server.stop(); }
   }

   @Test public void foreignRunPurposeFlowScenarioAssertionAndApprovalCannotRebindCommittedProof() throws Exception {
      HttpServer server = echo(new AtomicInteger());
      try {
         Setup setup = install(target(server), "hello"); var run = setup.verify();
         Path receipt = setup.workspace.resolve("automation/protocol-receipts/" + run.record().runId() + ".json");
         Path index = setup.workspace.resolve(committedIndex(setup).path());
         byte[] savedReceipt = Files.readAllBytes(receipt), savedIndex = Files.readAllBytes(index);
         var savedFlow = new FlowStore(setup.workspace).load();
         var changes = List.<java.util.function.Consumer<Map<String, Object>>>of(
            value -> value.put("flowId", "another-flow"), value -> value.put("caseId", "FOREIGN-CASE"),
            value -> value.put("approvedCaseDigest", "b".repeat(64)), value -> value.put("scenarios", List.of("foreign-scenario")),
            value -> value.put("assertions", List.of("foreign-assertion")), value -> {
               var record = new LinkedHashMap<>(ApprovedAuthoring.map(value.get("record"))); record.put("runId", "foreign-run"); value.put("record", record);
            }, value -> {
               var record = new LinkedHashMap<>(ApprovedAuthoring.map(value.get("record"))); record.put("origin", "formal"); value.put("record", record);
            }, value -> {
               var record = new LinkedHashMap<>(ApprovedAuthoring.map(value.get("record"))); record.put("target", "ws://foreign.example/echo"); value.put("record", record);
            }, value -> {
               var record = new LinkedHashMap<>(ApprovedAuthoring.map(value.get("record"))); record.put("environment", "unapproved-environment"); value.put("record", record);
            }, value -> {
               var record = new LinkedHashMap<>(ApprovedAuthoring.map(value.get("record"))); record.put("protocol", "rest"); value.put("record", record);
            }, value -> {
               var record = new LinkedHashMap<>(ApprovedAuthoring.map(value.get("record"))); record.put("provider", "mock"); value.put("record", record);
            }, value -> {
               var record = new LinkedHashMap<>(ApprovedAuthoring.map(value.get("record"))); record.put("mockPolicy", "mock-only"); value.put("record", record);
            }, value -> {
               var approval = new LinkedHashMap<>(ApprovedAuthoring.map(value.get("casesApproval"))); approval.put("approvalId", "foreign-approval"); value.put("casesApproval", approval);
            });
         for (var change : changes) {
            try { rewriteReceipt(setup, run.record().runId(), change); inFreshJvm(setup, false); }
            finally {
               Files.write(receipt, savedReceipt); Files.write(index, savedIndex);
               new FlowStore(setup.workspace).update(flow -> flow.withData(savedFlow.data()));
            }
         }
         inFreshJvm(setup, true);
      } finally { server.stop(); }
   }

   @Test public void duplicateOrForeignCommittedOwnershipAndSymlinkedArtifactsFailClosed() throws Exception {
      HttpServer server = echo(new AtomicInteger());
      try {
         Setup setup = install(target(server), "hello"); var run = setup.verify();
         Path indexPath = setup.workspace.resolve(committedIndex(setup).path()); byte[] saved = Files.readAllBytes(indexPath);
         var flow = new FlowStore(setup.workspace).load(); var index = object(indexPath);
         var entry = ((List<?>) index.get("entries")).get(0); index.put("entries", List.of(entry, entry));
         replaceCommittedIndex(setup, index); inFreshJvm(setup, false);
         Files.write(indexPath, saved); new FlowStore(setup.workspace).update(value -> value.withData(flow.data()));
         index = object(indexPath); index.put("flowId", "foreign-flow"); replaceCommittedIndex(setup, index); inFreshJvm(setup, false);
         Files.write(indexPath, saved); new FlowStore(setup.workspace).update(value -> value.withData(flow.data()));
         String foreignPath = "automation/protocol-receipts/foreign-run.json";
         byte[] receiptBytes = Files.readAllBytes(setup.workspace.resolve("automation/protocol-receipts/" + run.record().runId() + ".json"));
         Files.write(setup.workspace.resolve(foreignPath), receiptBytes);
         var foreignRef = new ArtifactRef(foreignPath, io.karatelabs.ext.common.Sha256.a(receiptBytes), receiptBytes.length);
         index = object(indexPath);
         index.put("entries", List.of(entry, Map.of("runId", "foreign-run", "purpose", "authoring", "receipt", tools.jackson.databind.json.JsonMapper.builder().build().convertValue(foreignRef, Map.class))));
         replaceCommittedIndex(setup, index); inFreshJvm(setup, false);
         Files.write(indexPath, saved); new FlowStore(setup.workspace).update(value -> value.withData(flow.data()));
         Path proof = setup.root.resolve("runs/" + run.record().runId() + "/testflow-native-protocol.json");
         byte[] proofBytes = Files.readAllBytes(proof); Path sameBytes = setup.root.resolve("same-proof.json"); Files.write(sameBytes, proofBytes);
         Files.delete(proof); Files.createSymbolicLink(proof, sameBytes); inFreshJvm(setup, false);
         Files.delete(proof); Files.write(proof, proofBytes); inFreshJvm(setup, true);
      } finally { server.stop(); }
   }

   @Test public void changedSourceAndApprovalCannotBeRecoveredByFreshJvmReclassification() throws Exception {
      HttpServer server = echo(new AtomicInteger());
      try {
         Setup setup = install(target(server), "hello"); var run = setup.verify();
         Path source = setup.workspace.resolve(run.manifest().scriptRef()); byte[] saved = Files.readAllBytes(source);
         Files.writeString(source, Files.readString(source).replace("USR-001-protocol", "foreign-scenario")); inFreshJvm(setup, false);
         Files.write(source, saved);
         ApiFixtures.changeCurrentExpectedResult(setup.workspace, "changed unapproved expectation");
         inFreshJvm(setup, false);
      } finally { server.stop(); }
   }

   @Test public void finalApprovedWebsocketSourceProducesConsumedNativeAssertionEvidenceAndIndependentFormal() throws Exception {
      AtomicInteger frames = new AtomicInteger(); HttpServer server = echo(frames);
      try {
         Setup setup = install(target(server), "hello"); var result = setup.verify(); var evidence = result.evidence();
         assertEquals(1, frames.get()); assertTrue(result.validation().issues().toString(), result.validation().formalEligible());
         assertEquals(target(server), evidence.target().reachedUrl()); assertTrue(evidence.cleanReset());
         assertEquals("\"hello\"", evidence.assertions().get(0).actual()); assertEquals("\"hello\"", evidence.assertions().get(0).expected());
         assertTrue(result.record().artifacts().stream().anyMatch(a -> a.path().endsWith("karate-summary.html")));
         assertTrue(result.record().artifacts().stream().anyMatch(a -> a.path().endsWith("testflow-native-protocol.json")));
         assertTrue(Files.isRegularFile(setup.workspace.resolve("automation/validation/USR-001-technical-validation.json")));
         var batch = setup.execute(result.manifest());
         assertEquals(batch.issues().toString(), 1, batch.executed()); assertEquals(2, frames.get());
         assertTrue(batch.runs().get(0).observed()); assertEquals("formal", batch.runs().get(0).evidence().origin());
         assertNotEquals(evidence.runId(), batch.runs().get(0).record().runId());
      } finally { server.stop(); }
   }

   @Test public void approvedMismatchIsProductRedAndConsumesOneIndependentFormalConfirmation() throws Exception {
      AtomicInteger frames = new AtomicInteger(); HttpServer server = echo(frames);
      try {
         Setup setup = install(target(server), "different"); var result = setup.verify();
         assertEquals("validated-product-red", result.validation().status()); assertTrue(result.validation().formalEligible());
         assertEquals("\"hello\"", result.evidence().assertions().get(0).actual());
         assertEquals("\"different\"", result.evidence().assertions().get(0).expected());
         assertFalse(result.evidence().assertions().get(0).failedStep().isBlank());
         var first = setup.execute(result.manifest());
         assertEquals(first.issues().toString(), 1, first.executed()); assertTrue(first.runs().get(0).observed());
         assertEquals("failed", first.runs().get(0).evidence().terminalStatus());
         assertEquals(0, setup.execute(result.manifest()).executed()); assertEquals(2, frames.get());
      } finally { server.stop(); }
   }

   @Test public void nativeProofWriteFailureStillConsumesExecutedProductRedConfirmation() throws Exception {
      var active = new java.util.concurrent.atomic.AtomicReference<Setup>();
      var blockedProof = new java.util.concurrent.atomic.AtomicReference<Path>();
      var faultError = new java.util.concurrent.atomic.AtomicReference<Throwable>();
      AtomicInteger frames = new AtomicInteger();
      HttpServer server = HttpServer.builder().host("127.0.0.1").port(0).wsHandler((request, connection) -> connection.onMessage(frame -> {
         if (frames.incrementAndGet() == 2) {
            try (var directories = Files.list(active.get().root.resolve("runs"))) {
               var running = directories.filter(Files::isDirectory).filter(directory -> {
                  try {
                     var meta = object(directory.resolve("meta.json"));
                     return Boolean.TRUE.equals(meta.get("formal")) && !Boolean.TRUE.equals(meta.get("dryRun")) && "running".equals(meta.get("status"));
                  } catch (Exception e) { throw new IllegalStateException(e); }
               }).toList();
               if (running.size() != 1) throw new AssertionError("expected one actual active formal run: " + running);
               Path proof = running.get(0).resolve("testflow-native-protocol.json");
               Files.createDirectory(proof); Files.writeString(proof.resolve("blocked"), "native sidecar write fault");
               blockedProof.set(proof);
            } catch (Throwable e) { faultError.set(e); }
         }
         connection.send(frame);
      })).start();
      try {
         Setup setup = install(target(server), "different"); active.set(setup);
         var authoring = setup.verify(); assertEquals("validated-product-red", authoring.validation().status());
         var first = setup.execute(authoring.manifest());
         assertNull("fault injection must reach the real formal sidecar path", faultError.get());
         assertNotNull(blockedProof.get()); assertEquals(2, frames.get());
         var key = FormalEligibilityKey.of(authoring.manifest());
         assertTrue("auxiliary native-proof I/O must not release an executed terminal confirmation", new ConfirmationLedger(setup.workspace).consumed(key));
         assertEquals(first.issues().toString(), 1, first.executed());
         var run = first.runs().get(0);
         assertEquals("failed", run.record().terminalStatus()); assertTrue(run.record().settled());
         assertEquals(1, run.record().failed()); assertEquals("consumed", run.confirmationState());
         assertTrue(run.incomplete()); assertFalse(run.observed()); assertFalse(run.evidence().realRun());
         assertTrue(first.issues().toString(), first.issues().stream().anyMatch(issue -> issue.contains("evidence.persistence") && issue.contains("testflow-native-protocol.json")));
         var ledger = object(setup.workspace.resolve(ConfirmationLedger.LEDGER));
         var entry = ApprovedAuthoring.map(((List<?>) ledger.get("entries")).get(0));
         assertEquals("CONSUMED", entry.get("state")); assertEquals("failed", entry.get("terminalStatus"));
         assertEquals(Boolean.TRUE, entry.get("settled")); assertEquals(run.record().runId(), entry.get("runId"));
         // Remove the write fault: only the consumed key, not a lingering I/O error, must prevent a second execution.
         Files.delete(blockedProof.get().resolve("blocked")); Files.delete(blockedProof.get());
         var retry = setup.execute(authoring.manifest());
         assertEquals(0, retry.executed()); assertEquals(2, frames.get());
         assertTrue(retry.issues().toString(), retry.issues().stream().anyMatch(issue -> issue.contains("confirmation.consumed")));
      } finally { server.stop(); }
   }

   @Test public void alteredNativeFrameProofCannotReuseTheGatewayReceipt() throws Exception {
      HttpServer server = echo(new AtomicInteger());
      try {
         Setup setup = install(target(server), "hello"); var result = setup.verify();
         Path proof = setup.root.resolve("runs/" + result.record().runId() + "/testflow-native-protocol.json");
         Files.writeString(proof, Files.readString(proof).replace("hello", "forged"));
         var validation = new TechnicalValidationService().validateSaved(setup.workspace, setup.testCase, result.manifest(), result.evidence());
         assertFalse(validation.formalEligible()); assertTrue(validation.issues().contains("protocol.native-proof-untrusted"));
         assertEquals(0, setup.execute(result.manifest()).executed());
      } finally { server.stop(); }
   }

   @Test public void forgedReceiptAndCrossRunDtoCannotAuthorizeAnObservation() throws Exception {
      HttpServer server = echo(new AtomicInteger());
      try {
         Setup setup = install(target(server), "hello"); var first = setup.verify(); var second = setup.verify();
         Path receipt = setup.workspace.resolve("automation/protocol-receipts/" + second.record().runId() + ".json");
         Files.writeString(receipt, Files.readString(receipt).replace(second.record().runId(), first.record().runId()));
         assertFalse(new TechnicalValidationService().validateSaved(setup.workspace, setup.testCase, second.manifest(), second.evidence()).formalEligible());
         var foreign = first.evidence();
         var claims = new RunEvidence(foreign.schema(), second.record().runId(), foreign.origin(), foreign.mode(), foreign.terminalStatus(),
            foreign.settled(), foreign.dryRun(), foreign.modelInvoked(), foreign.cleanReset(), foreign.simulated(), foreign.sourceDigest(),
            foreign.approvedCaseDigest(), foreign.target(), foreign.selectedUnits(), foreign.executedUnits(), foreign.assertions(), foreign.artifacts(), foreign.attributes());
         assertFalse(new TechnicalValidationService().validateSaved(setup.workspace, setup.testCase, second.manifest(), claims).formalEligible());
      } finally { server.stop(); }
   }

   @Test public void changedFinalScenarioOrEndpointIsBlockedBeforeAnotherNativeConnection() throws Exception {
      AtomicInteger frames = new AtomicInteger(); HttpServer server = echo(frames);
      try {
         Setup setup = install(target(server), "hello"); var result = setup.verify();
         Path source = setup.workspace.resolve(result.manifest().scriptRef());
         Files.writeString(source, Files.readString(source).replace("USR-001-protocol", "other-scenario"));
         assertThrows(SecurityException.class, setup::verify); assertEquals(1, frames.get());
         assertEquals(0, setup.execute(result.manifest()).executed());
      } finally { server.stop(); }
   }

   @Test public void emptyNativeTextFrameRemainsAnObservedTypedJsonValueNotMissingEvidence() throws Exception {
      HttpServer server = echo(new AtomicInteger());
      try {
         Setup setup = install(target(server), "", ""); var run = setup.verify();
         assertTrue(run.validation().issues().toString(), run.validation().formalEligible());
         assertEquals("\"\"", run.evidence().assertions().get(0).actual());
         assertEquals("\"\"", run.evidence().assertions().get(0).expected());
      } finally { server.stop(); }
   }

   @Test public void concurrentNativeSuitesCannotBorrowEachOthersCallbackAttribution() throws Exception {
      var both = new java.util.concurrent.CountDownLatch(2);
      java.util.function.Supplier<HttpServer> server = () -> HttpServer.builder().host("127.0.0.1").port(0)
         .wsHandler((request, connection) -> connection.onMessage(frame -> {
            both.countDown();
            try { if (both.await(5, java.util.concurrent.TimeUnit.SECONDS)) connection.send(frame); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
         })).start();
      HttpServer firstServer = server.get(), secondServer = server.get();
      var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
      try {
         Setup first = install(target(firstServer), "hello"), second = install(target(secondServer), "hello");
         var a = pool.submit(first::verify); var b = pool.submit(second::verify);
         var firstRun = a.get(15, java.util.concurrent.TimeUnit.SECONDS); var secondRun = b.get(15, java.util.concurrent.TimeUnit.SECONDS);
         assertTrue(firstRun.validation().issues().toString(), firstRun.validation().formalEligible());
         assertTrue(secondRun.validation().issues().toString(), secondRun.validation().formalEligible());
         assertEquals(target(firstServer), firstRun.evidence().target().reachedUrl());
         assertEquals(target(secondServer), secondRun.evidence().target().reachedUrl());
         assertNotEquals(firstRun.record().runId(), secondRun.record().runId());
      } finally { pool.shutdownNow(); firstServer.stop(); secondServer.stop(); }
   }

   @Test public void unapprovedBootHeadersAreRejectedBeforeTheNativeHandshake() throws Exception {
      AtomicInteger frames = new AtomicInteger(); HttpServer server = echo(frames);
      try {
         Setup setup = install(target(server), "hello");
         Files.writeString(setup.root.resolve("karate-boot.js"), "var ws = boot.ext('websocket'); ws.headers = { 'X-Unapproved': 'value' };\n");
         var run = setup.verify();
         assertFalse(run.validation().formalEligible()); assertEquals(0, frames.get());
         assertFalse(run.evidence().realRun());
      } finally { server.stop(); }
   }

   @Test public void missingFrameTimesOutAndClosesWithoutManufacturingAnAssertion() throws Exception {
      HttpServer server = HttpServer.builder().host("127.0.0.1").port(0).wsHandler((request, connection) -> { }).start();
      try {
         Setup setup = install(target(server), "hello"); var run = setup.verify();
         assertFalse(run.validation().formalEligible()); assertTrue(run.evidence().assertions().isEmpty());
         var proof = (Map<?, ?>) io.karatelabs.common.Json.parseStrict(Files.readString(setup.root.resolve("runs/" + run.record().runId() + "/testflow-native-protocol.json")));
         assertEquals(true, ((Map<?, ?>) proof.get("facts")).get("closed"));
         assertFalse(run.evidence().realRun());
      } finally { server.stop(); }
   }

   @Test public void recognizedRawSecretsInNativeResponsesAreNotPersistedAsNewProtocolEvidence() throws Exception {
      String secret = "AIzaSyD-1234567890abcdef";
      HttpServer server = HttpServer.builder().host("127.0.0.1").port(0).wsHandler((request, connection) -> connection.onMessage(frame -> connection.send(secret))).start();
      try {
         Setup setup = install(target(server), "hello"); var run = setup.verify();
         assertFalse(run.validation().formalEligible());
         for (String file : List.of("testflow-native-protocol.json", "testflow-run-evidence.json"))
            assertFalse(file, Files.readString(setup.root.resolve("runs/" + run.record().runId() + "/" + file)).contains(secret));
      } finally { server.stop(); }
   }

   @Test public void strictWssIsExplicitlyBlockedBeforeNativeNetworkInsteadOfPlaintextFallback() throws Exception {
      Setup setup = install("wss://127.0.0.1:9/echo", "hello");
      var error = assertThrows(SecurityException.class, setup::verify);
      assertTrue(error.getMessage().contains("strict-wss-native-tls-proof-unsupported"));
   }
}
