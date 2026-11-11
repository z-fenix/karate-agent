package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.IllegalTransitionException;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.TestFlowStateMachine;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.core.Workspace;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Constructor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic contract tests for the isolated analysis-only envelope and orchestration.
 *
 * <p>No test supplies a model, network, database or tracker capability. The raw inputs contain
 * hostile-looking text only to prove the service treats it as inert data.</p>
 */
public class AnalysisFlowTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private final TestFlowStateMachine stateMachine = new TestFlowStateMachine();
   private Path projectRoot;

   @Before
   public void setUp() throws Exception {
      projectRoot = temp.newFolder("analysis-" + System.nanoTime()).toPath();
      AnalysisFixtures.install(projectRoot);
   }

   @Test
   public void standaloneAnalysisHasNoApprovalsCasesOrBusinessVerdict() {
      AnalysisResult result = AnalysisFixtures.analyses()
         .analyze(AnalysisFixtures.standaloneLogRequest());
      Workspace workspace = Workspace.open(projectRoot, result.flowId());
      TestFlowSnapshot flow = new FlowStore(workspace).load();

      assertEquals(TestFlowMode.ANALYSIS, flow.mode());
      assertEquals(TestFlowState.REPORTING, flow.state());
      assertNull(result.report().envelope().requirementApprovalRef());
      assertNull(result.report().envelope().testApprovalRef());
      assertTrue(result.report().envelope().caseIds().isEmpty());
      assertNull(result.report().envelope().runId());
      assertNull(result.businessTestVerdict());
      assertThrows(IllegalTransitionException.class,
         () -> stateMachine.transition(flow, TestFlowState.AUTHORING));

      assertTrue(Files.isRegularFile(workspace.resolve(result.report().jsonPath())));
      assertTrue(Files.isRegularFile(workspace.resolve(result.report().markdownPath())));
      assertEquals(Sha256.a(readBytes(workspace.resolve(result.report().jsonPath()))),
         result.report().reportDigest());

      Object pointer = flow.data().get("analysis");
      assertNotNull("the flow must persist its analysis pointer", pointer);
      assertTrue(pointer instanceof Map<?, ?>);
      assertEquals(result.report().analysisId(), ((Map<?, ?>) pointer).get("analysisId"));
   }

   @Test
   public void mixedEvidenceOriginsAndParentLinksSurviveDerivation() {
      AnalysisFixtures.installMainFlowWithFormalFailure();
      AnalysisResult result = AnalysisFixtures.analyses()
         .analyze(AnalysisFixtures.formalFailureRequest());

      AnalysisEnvelope envelope = result.report().envelope();
      assertEquals("formal_run", envelope.evidence("run").origin());
      assertEquals("user_supplied", envelope.evidence("log").origin());
      assertEquals("library", envelope.evidence("history").origin());
      assertEquals(List.of("run", "log"), envelope.evidence("derived").parentEvidenceRefs());
      assertEquals("derived", envelope.evidence("derived").origin());

      // The same contract holds on the directly constructed fixture envelope.
      AnalysisEnvelope fixture = AnalysisFixtures.formalFailureWithUserLogAndLibraryMatch();
      assertEquals("formal_run", fixture.evidence("run").origin());
      assertEquals("user_supplied", fixture.evidence("log").origin());
      assertEquals("library", fixture.evidence("history").origin());
      assertEquals(List.of("run", "log"), fixture.evidence("derived").parentEvidenceRefs());
   }

   @Test
   public void analysisOnlyWritesAndTransitionsStayInsideTheIsolatedGraph() {
      AnalysisResult result = AnalysisFixtures.analyses()
         .analyze(AnalysisFixtures.standaloneLogRequest());
      Workspace workspace = Workspace.open(projectRoot, result.flowId());

      List<String> files = regularFiles(workspace.root());
      for (String file : files) {
         assertTrue("unexpected analysis write: " + file,
            file.equals(FlowStore.FLOW_FILE)
               || file.equals(FlowStore.LOCK_FILE)
               || file.startsWith("analyses/"));
      }
      assertFalse("no approval may be written", files.stream()
         .anyMatch(path -> path.startsWith("approvals/")));
      assertFalse("no run may be written", files.stream().anyMatch(path -> path.startsWith("runs/")));
      assertFalse("no Bug may be written", files.stream().anyMatch(path -> path.startsWith("bugs/")));
      assertFalse("no execution report may be written", files.stream()
         .anyMatch(path -> path.startsWith("reports/")));

      TestFlowSnapshot created = TestFlowSnapshot.initial("graph", TestFlowMode.ANALYSIS);
      TestFlowSnapshot analyzing = stateMachine.transition(created, TestFlowState.ANALYZING_AUX);
      TestFlowSnapshot reporting = stateMachine.transition(analyzing, TestFlowState.REPORTING);
      assertEquals(TestFlowState.COMPLETED,
         stateMachine.transition(reporting, TestFlowState.COMPLETED).state());
      assertThrows(IllegalTransitionException.class,
         () -> stateMachine.transition(reporting, TestFlowState.AUTHORING));
      assertThrows(IllegalTransitionException.class,
         () -> stateMachine.transition(analyzing, TestFlowState.DESIGNING));
   }

   @Test
   public void analyzePerformsNoModelNetworkSqlTrackerOrShellAction() {
      Path wouldBePwned = projectRoot.resolve("PWNED-BY-ANALYSIS");
      assertFalse(Files.exists(wouldBePwned));

      AnalysisResult result = AnalysisFixtures.analyses().analyze(
         AnalysisFixtures.suspiciousStandaloneRequest(wouldBePwned));

      assertFalse("input text must never be executed", Files.exists(wouldBePwned));
      Workspace workspace = Workspace.open(projectRoot, result.flowId());
      assertEquals(0, fileCount(workspace.resolve("runs")));
      assertEquals(0, fileCount(workspace.resolve("approvals")));
      assertEquals(0, fileCount(workspace.resolve("bugs")));
      assertEquals(0, fileCount(workspace.resolve("reports")));
      // The service has no injected model/network/database capability at all.
      Constructor<?>[] constructors = AuxiliaryAnalysisService.class.getConstructors();
      assertEquals(1, constructors.length);
      assertEquals(1, constructors[0].getParameterCount());
      assertEquals(Path.class, constructors[0].getParameterTypes()[0]);
   }

   @Test
   public void formalFailureAssociationIsBoundToTheSourceMainFlowAndIsReadOnly() {
      AnalysisFixtures.installMainFlowWithFormalFailure();
      byte[] before = AnalysisFixtures.mainFlowBytes();

      AnalysisResult result = AnalysisFixtures.analyses()
         .analyze(AnalysisFixtures.formalFailureRequest());

      AnalysisEnvelope envelope = result.report().envelope();
      assertEquals("formal_run", envelope.triggerOrigin());
      assertEquals(AnalysisFixtures.RUN_ID, envelope.runId());
      assertEquals(List.of(AnalysisFixtures.CASE_ID), envelope.caseIds());
      assertEquals("formal_run", envelope.evidence("run").origin());
      assertEquals(AnalysisFixtures.RUN_ID, envelope.evidence("run").runId());
      assertArrayEquals("the bound main flow must never be mutated", before,
         AnalysisFixtures.mainFlowBytes());
   }

   @Test
   public void fabricatedOrCallerSuppliedFormalEvidenceIsRejected() {
      AnalysisFixtures.installMainFlowWithFormalFailure();

      assertThrows(IllegalArgumentException.class, () -> AnalysisFixtures.analyses().analyze(
         AnalysisFixtures.formalFailureRequest("missing-flow:failures/run-42.json")));
      assertThrows(IllegalArgumentException.class, () -> AnalysisFixtures.analyses().analyze(
         AnalysisFixtures.formalFailureRequest("flow-main:analyses/run-42.json")));
      assertThrows(IllegalArgumentException.class, () -> AnalysisFixtures.analyses().analyze(
         AnalysisFixtures.formalFailureRequest("flow-main:failures/../../flow.json")));
      assertThrows(IllegalArgumentException.class, () -> AnalysisFixtures.analyses().analyze(
         AnalysisFixtures.requestWithCallerFormalEvidence()));
      assertThrows(IllegalArgumentException.class, () -> AnalysisFixtures.analyses().analyze(
         AnalysisFixtures.formalFailureRequest("flow-main:failures/missing.json")));
   }

   @Test
   public void envelopeValidatorReportsRealCommonContractViolations() {
      AnalysisEnvelopeValidator validator = new AnalysisEnvelopeValidator();
      assertTrue(validator.validate(
         AnalysisFixtures.formalFailureWithUserLogAndLibraryMatch()).isEmpty());

      List<String> codes = codes(validator.validate(AnalysisFixtures.naiveBaselineEnvelope()));
      assertTrue(codes.toString(), codes.contains("workflow.version.missing"));
      assertTrue(codes.toString(), codes.contains("formal.runId.missing"));
      assertTrue(codes.toString(), codes.contains("analysis.environment.missing"));
      assertTrue(codes.toString(), codes.contains("analysis.version.missing"));
      assertTrue(codes.toString(), codes.contains("verification.status.invalid"));
      assertTrue(codes.toString(), codes.contains("review.reviewer.missing"));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("evidence.origin.invalid:copied")));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("evidence.derived.parents.missing:derived")));
      assertTrue(codes.toString(), codes.stream()
         .anyMatch(code -> code.startsWith("library.id.missing")));
   }

   @Test
   public void reportIsInitiallyUnreviewedAndCarriesNoReleaseDecision() {
      AnalysisResult result = AnalysisFixtures.analyses()
         .analyze(AnalysisFixtures.standaloneLogRequest());
      Workspace workspace = Workspace.open(projectRoot, result.flowId());
      Map<String, Object> document = parse(workspace.resolve(result.report().jsonPath()));
      Map<String, Object> envelope = object(document.get("envelope"));

      assertEquals("unreviewed", envelope.get("reviewStatus"));
      assertNull(envelope.get("reviewerRef"));
      assertNull(document.get("businessTestVerdict"));
      String markdown = read(workspace.resolve(result.report().markdownPath()));
      assertFalse(markdown.contains("可以上线"));
      assertFalse(markdown.contains("可以发布"));
      assertTrue(markdown.toLowerCase().contains("no business test verdict")
         || markdown.toLowerCase().contains("no business verdict"));
   }

   @Test
   public void testFlowServiceExposesAnalyzeAndDigestBoundReview() {
      TestFlowService service = TestFlowService.at(projectRoot);
      AnalysisResult result = service.analyze(
         AnalysisFixtures.standaloneLogRequest("service-analysis-flow"));
      ReviewRecord review = service.review(ReviewFixtures.valid());

      assertEquals(result.report().analysisId(), review.analysisId());
      assertEquals("reviewed", service.reviewStatus(result.report().analysisId()).reviewStatus());
   }

   private static List<String> codes(List<ValidationIssue> issues) {
      List<String> codes = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         codes.add(issue.code());
      }
      return codes;
   }

   private static long fileCount(Path directory) {
      try (Stream<Path> stream = Files.list(directory)) {
         return stream.filter(Files::isRegularFile).count();
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static List<String> regularFiles(Path root) {      List<String> files = new ArrayList<>();
      try (Stream<Path> stream = Files.walk(root)) {
         stream.filter(Files::isRegularFile)
            .forEach(path -> files.add(root.relativize(path).toString().replace('\\', '/')));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
      return files;
   }

   private static Map<String, Object> parse(Path path) {
      Object parsed = Json.parseStrict(read(path));
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException(path + " is not a JSON object");
      }
      Map<String, Object> values = new java.util.LinkedHashMap<>();
      map.forEach((key, value) -> values.put(String.valueOf(key), value));
      return values;
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> object(Object value) {
      return new java.util.LinkedHashMap<>((Map<String, Object>) value);
   }

   private static String read(Path path) {
      return new String(readBytes(path), StandardCharsets.UTF_8);
   }

   private static byte[] readBytes(Path path) {
      try {
         return Files.readAllBytes(path);
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }
}
