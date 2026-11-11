package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.analysis.*;
import io.karatelabs.http.HttpServer;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.analysis.linkage.LinkageFixtures;
import io.karatelabs.ext.testflow.analysis.linkage.LinkageInput;
import io.karatelabs.ext.testflow.analysis.linkage.LinkageWorkflow;
import io.karatelabs.ext.testflow.analysis.regression.RegressionScopeImporter;
import io.karatelabs.ext.testflow.automation.ProtocolFixtures;
import io.karatelabs.ext.testflow.automation.api.ApiFixtures;
import io.karatelabs.ext.testflow.bug.BugDraftService;
import io.karatelabs.ext.testflow.core.*;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.diagnosis.*;
import io.karatelabs.ext.testflow.execution.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import tools.jackson.databind.json.JsonMapper;

import static org.junit.Assert.*;

/** Real R/T -> native technical red -> independent formal -> linkage/Bug/regression contention.
 * The outer committed-carrier lock is deliberately held at a rendezvous to force the historical
 * opposite acquisition, rather than relying on a race inside a fast deterministic child workflow.
 * Subprocess deadlines also clean up the non-interruptible historical implementation on RED.
 */
public class CrossFlowCoordinationTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();
   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final String FAILURE = "failures/contention.json";

   @Test public void productionOwnedNativeFailureBindsExactCommittedLinkage() throws Exception {
      Setup setup = install();
      byte[] before = Files.readAllBytes(setup.source.resolve(FlowStore.FLOW_FILE));
      var committed = new AnalysisReviewService(setup.root).committed(setup.carrier.analysisId(), setup.carrier.reportDigest());
      assertEquals(setup.carrier.reportDigest(), committed.reportDigest());
      assertArrayEquals(before, Files.readAllBytes(setup.source.resolve(FlowStore.FLOW_FILE)));
   }

   @Test public void sameJvmParentChildSourceAndMainToCommittedCarrierCannotDeadlock() throws Exception {
      Setup setup = install();
      Process worker = worker(setup, "threads");
      try {
         assertTrue("actual inversion exceeded deadline: " + output(setup, "threads"),
            worker.waitFor(15, TimeUnit.SECONDS));
         assertEquals(output(setup, "threads"), 0, worker.exitValue());
         assertResult(setup);
      } finally { ProjectFlowLockTest.stop(worker); }
   }

   @Test public void separateJvmsParentChildSourceAndMainToCommittedCarrierCannotDeadlock() throws Exception {
      Setup setup = install();
      Process analysis = worker(setup, "analysis");
      Process importer = null;
      try {
         ProjectFlowLockTest.awaitFile(setup.root.resolve("analysis-held"));
         importer = worker(setup, "import");
         ProjectFlowLockTest.awaitFile(setup.root.resolve("import-waiting"));
         Files.writeString(setup.root.resolve("proceed"), "go");
         assertTrue("analysis inversion deadline: " + output(setup, "analysis"),
            analysis.waitFor(15, TimeUnit.SECONDS));
         assertTrue("import inversion deadline: " + output(setup, "import"),
            importer.waitFor(10, TimeUnit.SECONDS));
         assertEquals(output(setup, "analysis"), 0, analysis.exitValue());
         assertEquals(output(setup, "import"), 0, importer.exitValue());
         assertResult(setup);
      } finally {
         ProjectFlowLockTest.stop(analysis);
         if (importer != null) ProjectFlowLockTest.stop(importer);
      }
   }

   @Test public void queuedImportRejectsChangedCommittedChildWithoutPartialScopeOrApprovalWrites() throws Exception {
      Setup setup = install();
      var importer = new RegressionScopeImporter(setup.root);
      importer.linkIntoMain(setup.source.flowId(), setup.carrier.analysisId(),
         setup.carrier.reportDigest(), "tester", "cli");
      Workspace child = AnalysisReviewService.workspaceFor(setup.root, setup.carrier.regressionAnalysisId());
      byte[] flowBefore = Files.readAllBytes(setup.source.resolve(FlowStore.FLOW_FILE));
      byte[] canonicalBefore = Files.readAllBytes(setup.source.resolve("design/canonical-cases.json"));
      FutureTask<Boolean> attempt = new FutureTask<>(() -> {
         try {
            importer.importIntoMain(setup.source.flowId(), setup.carrier.analysisId(), setup.carrier.regressionDigest());
            return false;
         } catch (AnalysisReviewStaleException expected) { return true; }
      });
      Thread[] waiter = new Thread[1];
      new FlowStore(child).withLock(() -> {
         waiter[0] = start(attempt);
         awaitLockWait(waiter[0]);
         Files.writeString(AnalysisReviewService.reportPath(setup.root,
            setup.carrier.regressionAnalysisId()), "\n", java.nio.file.StandardOpenOption.APPEND);
         return null;
      });
      assertTrue(attempt.get(5, TimeUnit.SECONDS));
      waiter[0].join(1000);
      assertArrayEquals(flowBefore, Files.readAllBytes(setup.source.resolve(FlowStore.FLOW_FILE)));
      assertArrayEquals(canonicalBefore, Files.readAllBytes(setup.source.resolve("design/canonical-cases.json")));
      assertFalse(Files.exists(setup.source.resolve(RegressionScopeImporter.SCOPE_JSON)));
      assertFalse(Files.exists(setup.source.resolve(RegressionScopeImporter.PENDING_JSON)));
      assertTrue(new ApprovalService(setup.root).isCurrentCasesReadOnly(
         new ApprovalService(setup.root).casesApproval(setup.source.flowId())));
   }

   @Test public void nativeMirrorRejectsMissingTamperedForeignAndSymlinkedGatewayArtifacts() throws Exception {
      Setup setup = install();
      String relative = "runs/" + setup.formal.runId() + "/testflow-run-evidence.json";
      Path gatewayArtifact = setup.root.resolve(relative);
      byte[] exact = Files.readAllBytes(gatewayArtifact);
      byte[] mirrorBefore = Files.readAllBytes(setup.source.resolve(relative));
      assertArrayEquals("workspace mirror must preserve receipt-owned bytes", exact, mirrorBefore);
      var mirror = ProtocolExecutionBridge.class.getDeclaredMethod("mirrorEvidence", Workspace.class, RunRecord.class);
      mirror.setAccessible(true); // Exercise the same private completion step on a real settled record.
      for (String mode : List.of("missing", "tampered", "foreign", "symlink", "parent-symlink")) {
         Path moved = setup.root.resolve("moved-native-run");
         RunRecord record = setup.formal;
         try {
            if ("missing".equals(mode)) Files.delete(gatewayArtifact);
            if ("tampered".equals(mode)) Files.writeString(gatewayArtifact, "changed native bytes");
            if ("foreign".equals(mode)) {
               Map<String, Object> value = new LinkedHashMap<>(MAPPER.convertValue(record, Map.class));
               String foreign = "runs/foreign-run/testflow-run-evidence.json";
               Files.createDirectories(setup.root.resolve(foreign).getParent());
               Files.write(setup.root.resolve(foreign), exact);
               value.put("artifacts", record.artifacts().stream().map(ref -> relative.equals(ref.path())
                  ? new ArtifactRef(foreign, ref.sha256(), ref.size()) : ref).toList());
               record = MAPPER.convertValue(value, RunRecord.class);
            }
            if ("symlink".equals(mode)) {
               Files.write(moved, exact); Files.delete(gatewayArtifact); Files.createSymbolicLink(gatewayArtifact, moved);
            }
            if ("parent-symlink".equals(mode)) {
               Files.move(gatewayArtifact.getParent(), moved);
               Files.createSymbolicLink(gatewayArtifact.getParent(), moved);
            }
            RunRecord candidate = record;
            var thrown = assertThrows(mode, java.lang.reflect.InvocationTargetException.class,
               () -> mirror.invoke(null, setup.source, candidate));
            assertTrue(mode + ": " + thrown.getCause(), thrown.getCause() instanceof SecurityException
               || thrown.getCause() instanceof java.io.UncheckedIOException);
            assertArrayEquals(mode + " must not change the committed workspace mirror", mirrorBefore,
               Files.readAllBytes(setup.source.resolve(relative)));
         } finally {
            if ("parent-symlink".equals(mode)) {
               Files.delete(gatewayArtifact.getParent()); Files.move(moved, gatewayArtifact.getParent());
            } else {
               Files.deleteIfExists(gatewayArtifact); Files.write(gatewayArtifact, exact);
               Files.deleteIfExists(moved);
            }
         }
      }
   }

   @Test public void flowBoundBatchCannotPointAtAnotherRunOrForeignReceipt() throws Exception {
      Setup setup = install();
      FlowStore store = new FlowStore(setup.source);
      var original = store.load();
      List<?> entries = (List<?>) original.data().get(FormalRunBatch.HISTORY_DATA_KEY);
      Map<String, Object> history = new LinkedHashMap<>((Map<String, Object>) entries.get(0));
      String batchPath = (String) history.get("batchPath");
      Map<String, Object> batch = object(setup.source.resolve(batchPath));
      for (String reference : List.of("execution/formal/another-run.json",
         "../foreign/execution/formal/" + setup.formal.runId() + ".json",
         "runs/another-run/testflow-run-evidence.json")) {
         List<Map<String, Object>> runs = new java.util.ArrayList<>();
         for (Object item : (List<?>) batch.get("runs")) {
            Map<String, Object> run = new LinkedHashMap<>((Map<String, Object>) item);
            run.put("evidenceRef", reference); runs.add(run);
         }
         Map<String, Object> changed = new LinkedHashMap<>(batch); changed.put("runs", runs);
         ArtifactRef ref = setup.source.replaceAtomic(batchPath, io.karatelabs.common.Json.toBytes(changed));
         // Rebind the byte receipt as a privileged partial rewrite: semantic exact-run checks,
         // not just a stale hash, must reject the foreign reference.
         Map<String, Object> rebound = new LinkedHashMap<>(history);
         rebound.put("batchSha256", ref.sha256()); rebound.put("batchSize", ref.size());
         store.update(flow -> {
            var data = new LinkedHashMap<>(flow.data()); data.put(FormalRunBatch.HISTORY_DATA_KEY, List.of(rebound));
            return flow.withData(data);
         });
         byte[] before = Files.readAllBytes(setup.source.resolve(FlowStore.FLOW_FILE));
         var denied = assertThrows(AnalysisBlockedException.class, () -> new LinkageWorkflow(setup.root)
            .analyze(input("foreign-" + runs.hashCode(), setup.source.flowId())));
         assertTrue(denied.blockers().toString(), denied.blockers().stream().anyMatch(code -> code.startsWith("formal.failure.ownership")));
         assertArrayEquals(before, Files.readAllBytes(setup.source.resolve(FlowStore.FLOW_FILE)));
      }
   }

   @Test public void queuedStaleApprovalCannotWriteSourceBugOrApprovalState() throws Exception {
      Setup setup = install();
      FutureTask<AnalysisReport> attempt = new FutureTask<>(() -> new LinkageWorkflow(setup.root)
         .analyze(input("queued-stale", setup.source.flowId())));
      byte[] flow = Files.readAllBytes(setup.source.resolve(FlowStore.FLOW_FILE));
      byte[] bugs = Files.readAllBytes(setup.source.resolve(BugDraftService.BUGS_FILE));
      new FlowStore(setup.source).withLock(() -> {
         Thread thread = start(attempt); awaitLockWait(thread);
         ApiFixtures.changeCurrentExpectedResult(setup.source, "changed unapproved expectation");
         return null;
      });
      // Historical exact-run analysis may remain readable; stale working definitions cannot
      // authorize a new source Bug or invalidate/rewrite approval state through a read path.
      assertNotNull(attempt.get(5, TimeUnit.SECONDS));
      assertFalse(new ApprovalService(setup.root).isCurrentCasesReadOnly(
         new ApprovalService(setup.root).casesApproval(setup.source.flowId())));
      assertArrayEquals(flow, Files.readAllBytes(setup.source.resolve(FlowStore.FLOW_FILE)));
      assertArrayEquals(bugs, Files.readAllBytes(setup.source.resolve(BugDraftService.BUGS_FILE)));
      assertFalse(Files.exists(setup.source.resolve(RegressionScopeImporter.SCOPE_JSON)));
   }

   private static Map<String, Object> object(Path file) throws Exception {
      return new LinkedHashMap<>((Map<String, Object>) io.karatelabs.common.Json.parseStrict(Files.readString(file)));
   }

   private Setup install() throws Exception {
      Path root = temp.newFolder().toPath();
      AtomicInteger frames = new AtomicInteger();
      HttpServer server = HttpServer.builder().host("127.0.0.1").port(0).wsHandler((request, connection) ->
         connection.onMessage(frame -> { frames.incrementAndGet(); connection.send(frame); })).start();
      Workspace source;
      String runId;
      RunRecord formalRecord;
      try {
         String target = "ws://127.0.0.1:" + server.getPort() + "/echo";
         var base = ProtocolFixtures.testCase("websocket", Map.of("frame", "hello", "expectedFrame", "different",
            "lifecycle", "start-send-pop-stop"));
         var metadata = new LinkedHashMap<String, Object>(base.metadata()); metadata.put("target", target);
         CanonicalCase testCase = new CanonicalCase(base.caseId(), base.module(), base.title(), base.preconditions(),
            base.steps(), base.expectedResult(), base.priority(), base.executionResult(), base.caseSet(), base.gap(), metadata);
         var policy = new CaseApprovalRequest.ExecutionPolicy("local", List.of("127.0.0.1"), List.of("websocket"),
            List.of(), List.of(), List.of(), List.of(), List.of(), "none", 0, 0);
         source = ApiFixtures.installAuthoringWorkspace(root, testCase, policy).workspace();
         Files.writeString(root.resolve("karate-boot.js"), "boot.ext('websocket');\n");
         TestFlowService service = new TestFlowService(root);
         service.authorConditional(source.flowId());
         var technical = service.verifyConditional(source.flowId()).results().get(0);
         assertEquals("validated-product-red", technical.validation().status());
         var batch = FormalExecutionService.at(root).execute(ExecutionRequest.builder().workspace(source)
            .manifests(List.of(technical.manifest())).configVersion("contention-v1").build());
         assertEquals(batch.issues().toString(), 1, batch.executed());
         var formal = batch.runs().get(0);
         assertTrue(formal.observed());
         runId = formal.record().runId();
         formalRecord = formal.record();
         assertTrue(formal.toString(), formal.settled());
         assertEquals("failed", formal.terminalStatus());
         assertEquals("execution/formal/" + runId + ".json", formal.evidenceRef());
         assertNotEquals(technical.record().runId(), runId);
         RunEvidence evidence = formal.evidence();
         var failed = evidence.assertions().stream().filter(outcome -> "failed".equals(outcome.status())).findFirst().orElseThrow();
         FailureAnalysis diagnosis = new FailureDiagnosisService().diagnose(new DiagnosisRequest(testCase.caseId(),
            "formal", runId, evidence, DiagnosisRequest.VERDICT_SUT_BUG, List.of("assertion-failure"),
            new DiagnosisRequest.Corroboration(failed.expected(), failed.actual(), failed.assertionId(),
               technical.manifest().assertionIds(), true, true, false, false, false, false, false, false),
            List.of("runs/" + runId + "/testflow-run-evidence.json")));
         assertEquals(FailureClassification.PRODUCT_DEFECT_CANDIDATE, diagnosis.classification());
         Map<String, Object> document = new LinkedHashMap<>(MAPPER.convertValue(diagnosis, Map.class));
         document.put("classification", diagnosis.classification().wire());
         source.replaceAtomic(FAILURE, io.karatelabs.common.Json.toBytes(document));
         assertEquals("only actual technical and independent formal native runs", 2, frames.get());
      } finally { server.stop(); }
      AnalysisReport carrier;
      try {
         carrier = new LinkageWorkflow(root).analyze(input("carrier", source.flowId()));
      } catch (AnalysisBlockedException blocked) {
         throw new AssertionError("genuine production-owned native formal failure refused by linkage: "
            + blocked.blockers(), blocked);
      }
      assertEquals("complete", carrier.linkageStatus());
      assertEquals(runId, carrier.envelope().runId());
      assertEquals(4, carrier.childReports().size());
      assertTrue("formal Bug handoff uses source write lock", Files.exists(source.resolve(BugDraftService.BUGS_FILE)));
      return new Setup(root, source, carrier, formalRecord);
   }

   private static LinkageInput input(String flow, String source) {
      return new LinkageInput(flow, "local", "contention-v1", "formal_run", source + ":" + FAILURE,
         LinkageFixtures.bugInputs(), LinkageFixtures.logInputs(), LinkageFixtures.sqlInputs(),
         LinkageFixtures.regressionInputs(), null);
   }
   private record Setup(Path root, Workspace source, AnalysisReport carrier, RunRecord formal) { }
   private static void assertResult(Setup setup) throws Exception {
      assertEquals(TestFlowState.AUDITING, new FlowStore(setup.source).load().state());
      assertNull(new ApprovalService(setup.root).casesApproval(setup.source.flowId()));
      assertTrue(Files.exists(setup.source.resolve(RegressionScopeImporter.SCOPE_JSON)));
      assertFalse(Files.exists(setup.source.resolve(RegressionScopeImporter.PENDING_JSON)));
      assertTrue(Files.exists(setup.root.resolve("analysis-complete")));
      var committed = new AnalysisReviewService(setup.root).committed(setup.carrier.analysisId(), setup.carrier.reportDigest());
      assertEquals(setup.carrier.regressionDigest(), committed.report().regressionDigest());
   }
   private static Process worker(Setup setup, String mode) throws Exception {
      return new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
         System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")), Worker.class.getName(),
         setup.root.toString(), setup.source.flowId(), setup.carrier.analysisId(), setup.carrier.reportDigest(), mode)
         .redirectErrorStream(true).redirectOutput(setup.root.resolve(mode + ".log").toFile()).start();
   }
   private static String output(Setup setup, String mode) throws Exception {
      return Files.readString(setup.root.resolve(mode + ".log"));
   }
   private static Thread start(FutureTask<?> task) {
      Thread thread = new Thread(task); thread.setDaemon(true); thread.start(); return thread;
   }
   private static void awaitLockWait(Thread thread) {
      long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
      while (System.nanoTime() < until) {
         for (StackTraceElement frame : thread.getStackTrace()) {
            if ((frame.getClassName().contains("LockSupport") && frame.getMethodName().startsWith("park"))
               || (frame.getClassName().contains("FileDispatcher") && frame.getMethodName().startsWith("lock"))) return;
         }
         if (!thread.isAlive()) fail("worker ended before lock rendezvous");
         LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2));
      }
      fail("worker did not reach a lock wait");
   }
   public static class Worker {
      public static void main(String[] args) throws Exception {
         Path root = Path.of(args[0]); String source = args[1], id = args[2], digest = args[3], mode = args[4];
         if ("threads".equals(mode)) {
            CountDownLatch held = new CountDownLatch(1), proceed = new CountDownLatch(1);
            FutureTask<Void> analysis = new FutureTask<>(() -> new FlowStore(AnalysisReviewService.workspaceFor(root, id)).withLock(() -> {
               held.countDown(); ProjectFlowLockTest.await(proceed); analyze(root, source); return null;
            }));
            start(analysis); ProjectFlowLockTest.await(held);
            FutureTask<Void> importing = new FutureTask<>(() -> { importScope(root, source, id, digest); return null; });
            Thread thread = start(importing); awaitLockWait(thread); proceed.countDown();
            analysis.get(10, TimeUnit.SECONDS); importing.get(10, TimeUnit.SECONDS);
         } else if ("analysis".equals(mode)) {
            new FlowStore(AnalysisReviewService.workspaceFor(root, id)).withLock(() -> {
               Files.writeString(root.resolve("analysis-held"), "held");
               ProjectFlowLockTest.awaitFile(root.resolve("proceed")); analyze(root, source); return null;
            });
         } else {
            Thread main = Thread.currentThread();
            FutureTask<Void> observer = new FutureTask<>(() -> {
               awaitLockWait(main); Files.writeString(root.resolve("import-waiting"), "waiting"); return null;
            });
            start(observer); importScope(root, source, id, digest); observer.get(5, TimeUnit.SECONDS);
         }
      }
      private static void analyze(Path root, String source) throws Exception {
         AnalysisReport report = new LinkageWorkflow(root).analyze(input("contended-linkage", source));
         assertEquals("complete", report.linkageStatus());
         assertEquals(4, report.childReports().size());
         assertNotNull(report.envelope().testApprovalRef());
         new AnalysisReviewService(root).committed(report.analysisId(), report.reportDigest());
         Files.writeString(root.resolve("analysis-complete"), report.analysisId());
      }
      private static void importScope(Path root, String source, String id, String digest) throws Exception {
         new FlowStore(Workspace.open(root, source)).withLock(() -> {
            RegressionScopeImporter importer = new RegressionScopeImporter(root);
            importer.linkIntoMain(source, id, digest, "tester", "cli");
            var result = importer.importIntoMain(source, id, digest);
            assertEquals("AUDITING", result.resultingState());
            assertTrue(result.caseApprovalInvalidated());
            assertFalse(result.executed());
            return null;
         });
      }
   }
}
