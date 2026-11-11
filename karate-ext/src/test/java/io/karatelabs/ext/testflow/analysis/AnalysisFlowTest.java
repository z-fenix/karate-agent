package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.jsonschema.validation.CompiledSchema;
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
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
 * <p>The formal-failure cases use the real canonical main-flow chain (approvals, run evidence,
 * exact receipt, canonical failure analysis). No test supplies a model, network, database or
 * tracker capability; hostile text is inert data.</p>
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
   public void typedProjectionCannotOverwriteProtectedCommonFields() {
      AnalysisRequest request = AnalysisFixtures.standaloneLogRequest();
      AuxiliaryAnalysisService.Projection malicious = new AuxiliaryAnalysisService.Projection() {
         @Override
         public Map<String, Object> documentFields() {
            Map<String, Object> value = new LinkedHashMap<>();
            value.put("analysisId", "forged-analysis");
            value.put("flowId", "forged-flow");
            value.put("envelope", Map.of());
            value.put("businessTestVerdict", "PASS");
            value.put("releaseDecision", "可以上线");
            return value;
         }

         @Override
         public void appendMarkdown(StringBuilder out) {
            out.append("可以上线\n");
         }
      };

      assertThrows(IllegalArgumentException.class,
         () -> AnalysisFixtures.analyses().analyze(request, malicious));
      Workspace workspace = Workspace.open(projectRoot, request.flowId());
      TestFlowSnapshot flow = new FlowStore(workspace).load();
      assertNull("a rejected projection must not commit an analysis pointer",
         flow.data().get("analysis"));
      assertFalse(Files.exists(workspace.resolve("analyses")) && hasReport(workspace));
   }

   private static boolean hasReport(Workspace workspace) {
      try (Stream<Path> stream = Files.walk(workspace.resolve("analyses"))) {
         return stream.anyMatch(path -> path.getFileName().toString().equals("report.json"));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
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
      Constructor<?>[] constructors = AuxiliaryAnalysisService.class.getConstructors();
      assertEquals(1, constructors.length);
      assertEquals(1, constructors[0].getParameterCount());
      assertEquals(Path.class, constructors[0].getParameterTypes()[0]);
   }

   @Test
   public void exactFormalFailureBindsRealRunAndExactApprovalsReadOnly() {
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
      assertEquals(AnalysisFixtures.REQUIREMENT_APPROVAL_ID,
         envelope.requirementApprovalRef());
      assertEquals(AnalysisFixtures.CASE_APPROVAL_ID, envelope.testApprovalRef());
      assertArrayEquals("the bound main flow must never be mutated", before,
         AnalysisFixtures.mainFlowBytes());
   }

   @Test
   public void canonicalSchemaPhaseOriginClassificationAndEvidenceAreRequired() {
      AnalysisFixtures.installMainFlowWithFormalFailure();

      AnalysisFixtures.mutateFailure(value ->
         value.put("schema", "karate-test-flow-failure/v1"));
      assertBlocked("formal.failure.schema");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.mutateFailure(value -> value.put("phase", "authoring"));
      assertBlocked("formal.failure.phase");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.mutateFailure(value -> value.remove("origin"));
      assertBlocked("formal.failure.origin");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.mutateFailure(value -> value.put("classification", "totally-broken"));
      assertBlocked("formal.failure.classification");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.mutateFailure(value -> value.put("evidenceRefs", List.of()));
      assertBlocked("formal.failure.evidence");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.mutateFailure(value -> value.put("approvedCaseDigest", ""));
      assertBlocked("formal.failure.identity");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.mutateFailure(value -> value.remove("caseId"));
      assertBlocked("formal.failure.case");
   }

   @Test
   public void runEvidenceMustBeTheExactSettledFailedRealFormalRun() {
      AnalysisFixtures.installMainFlowWithFormalFailure();

      AnalysisFixtures.updateRunEvidenceAndReceipt(value ->
         value.put("terminalStatus", "passed"));
      assertBlocked("formal.failure.run");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.updateRunEvidenceAndReceipt(value -> value.put("settled", false));
      assertBlocked("formal.failure.run");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.updateRunEvidenceAndReceipt(value -> value.put("origin", "authoring"));
      assertBlocked("formal.failure.run");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.updateRunEvidenceAndReceipt(value -> value.put("modelInvoked", true));
      assertBlocked("formal.failure.run");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.updateRunEvidenceAndReceipt(value -> value.put("dryRun", true));
      assertBlocked("formal.failure.run");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.updateRunEvidenceAndReceipt(value -> value.put("simulated", true));
      assertBlocked("formal.failure.run");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.updateRunEvidenceAndReceipt(value ->
         ((Map<String, Object>) value.get("target")).put("provider", "mock"));
      assertBlocked("formal.failure.run");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.updateRunEvidenceAndReceipt(value -> value.put("runId", "other-run"));
      assertBlocked("formal.failure.run");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.deleteRunEvidence();
      assertBlocked("formal.failure.run");
   }

   @Test
   public void receiptAndArtifactDigestsMustVerifyExactly() {
      AnalysisFixtures.installMainFlowWithFormalFailure();
      AnalysisFixtures.deleteReceipt();
      assertBlocked("formal.failure.receipt");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.rewriteReceipt(value -> value.put("observed", false));
      assertBlocked("formal.failure.receipt");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.rewriteReceipt(value -> value.put("caseId", "OTHER-CASE"));
      assertBlocked("formal.failure.receipt");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.rewriteReceipt(value -> value.put("approvedCaseDigest",
         "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"));
      assertBlocked("formal.failure.receipt");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.rewriteReceipt(value -> value.put("sourceDigest",
         "cccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccccc"));
      assertBlocked("formal.failure.receipt");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.tamperRunEvidenceBytes();
      assertBlocked("formal.failure.artifact");
   }

   @Test
   public void sourceFlowMustBePostFormalMainAndArtifactsMustNotEscape() {
      AnalysisFixtures.installPreFormalWithCopiedArtifacts(TestFlowState.CLARIFYING);
      assertBlocked("formal.failure.ownership");

      AnalysisFixtures.installAnalysisFlowWithLookalikeFailure();
      AnalysisBlockedException analysisSource = assertThrows(AnalysisBlockedException.class,
         () -> AnalysisFixtures.analyses().analyze(AnalysisFixtures.formalFailureRequest(
            "analysis-source:" + AnalysisFixtures.FAILURE_PATH)));
      assertTrue(analysisSource.blockers().toString(),
         analysisSource.blockers().stream().anyMatch(value ->
            value.contains("formal.failure.source")));

      installFreshCanonicalMainFlow();
      AnalysisFixtures.symlinkFailureArtifact();
      assertBlocked("formal.failure.source");
   }

   @Test
   public void driftedCurrentApprovalsAreNotCopiedButRunAssociationRemains() {
      AnalysisFixtures.installMainFlowWithFormalFailure();
      AnalysisFixtures.driftCurrentCaseApproval();

      AnalysisResult result = AnalysisFixtures.analyses()
         .analyze(AnalysisFixtures.formalFailureRequest());
      AnalysisEnvelope envelope = result.report().envelope();
      assertNull("a changed current T must not authorize the old run",
         envelope.requirementApprovalRef());
      assertNull(envelope.testApprovalRef());
      assertEquals(AnalysisFixtures.RUN_ID, envelope.runId());
      assertEquals(List.of(AnalysisFixtures.CASE_ID), envelope.caseIds());
      assertEquals("formal_run", envelope.evidence("run").origin());
   }

   @Test
   public void driftedRequirementApprovalIdentityIsNotCopied() {
      AnalysisFixtures.installMainFlowWithFormalFailure();
      AnalysisFixtures.driftCurrentRequirementsApproval();

      AnalysisResult result = AnalysisFixtures.analyses()
         .analyze(AnalysisFixtures.formalFailureRequest());
      assertNull(result.report().envelope().requirementApprovalRef());
      assertNull(result.report().envelope().testApprovalRef());
      assertEquals(AnalysisFixtures.RUN_ID, result.report().envelope().runId());
   }

   @Test
   public void fabricatedOrCallerSuppliedFormalEvidenceAndPathsAreRejected() {
      AnalysisFixtures.installMainFlowWithFormalFailure();

      assertBlockedForRef("missing-flow:failures/run-42.json", "formal.failure.source");
      assertBlockedForRef("flow-main:analyses/run-42.json", "formal.failure.source.reference");
      assertBlockedForRef("flow-main:failures/../../flow.json", "formal.failure.source.reference");
      assertBlockedForRef("flow-main:failures/missing.json", "formal.failure.source.artifact");
      assertThrows(AnalysisBlockedException.class, () -> AnalysisFixtures.analyses().analyze(
         AnalysisFixtures.requestWithCallerFormalEvidence()));
   }

   @Test
   public void blockedRouteCarriesExactFlowIdBlockersAndRetryIsStable() {
      AnalysisBlockedException blocked = assertThrows(AnalysisBlockedException.class,
         () -> AnalysisFixtures.analyses().analyze(
            AnalysisFixtures.incompleteStandaloneRequest("blocked-flow")));

      assertEquals("blocked-flow", blocked.flowId());
      assertTrue(blocked.blockers().toString(),
         blocked.blockers().stream().anyMatch(value -> value.contains("analysis.environment.missing")));
      Workspace workspace = Workspace.open(projectRoot, "blocked-flow");
      FlowStore store = new FlowStore(workspace);
      assertEquals(TestFlowState.BLOCKED, store.load().state());
      Object stored = store.load().data().get("analysisBlockers");
      assertTrue(stored instanceof List<?>);
      assertFalse(((List<?>) stored).isEmpty());

      AnalysisBlockedException retry = assertThrows(AnalysisBlockedException.class,
         () -> AnalysisFixtures.analyses().analyze(
            AnalysisFixtures.incompleteStandaloneRequest("blocked-flow")));
      assertEquals("blocked-flow", retry.flowId());
      assertEquals(blocked.blockers(), retry.blockers());
   }

   @Test
   public void generatedBlockedFlowIdRemainsDiscoverable() {
      AnalysisBlockedException blocked = assertThrows(AnalysisBlockedException.class,
         () -> AnalysisFixtures.analyses().analyze(
            AnalysisFixtures.incompleteStandaloneRequest(null)));

      assertNotNull(blocked.flowId());
      assertTrue(blocked.flowId(), blocked.flowId().startsWith("analysis-"));
      Workspace workspace = Workspace.open(projectRoot, blocked.flowId());
      assertEquals(TestFlowState.BLOCKED, new FlowStore(workspace).load().state());
   }

   @Test
   public void existingMainFlowIdIsRejectedWithoutSideEffects() {
      AnalysisFixtures.installMainFlowWithFormalFailure();
      byte[] before = AnalysisFixtures.mainFlowBytes();

      assertThrows(IllegalArgumentException.class, () -> AnalysisFixtures.analyses().analyze(
         AnalysisFixtures.standaloneLogRequest(AnalysisFixtures.MAIN_FLOW_ID)));

      assertArrayEquals(before, AnalysisFixtures.mainFlowBytes());
   }

   @Test
   public void unexpectedWriteFailureRoutesToFailedWithTheCause() throws Exception {
      Workspace workspace = Workspace.create(projectRoot, "failed-flow");
      new FlowStore(workspace).create(TestFlowMode.ANALYSIS);
      Path analyses = workspace.resolve("analyses");
      var original = Files.getPosixFilePermissions(analyses);
      Files.setPosixFilePermissions(analyses, PosixFilePermissions.fromString("r-xr-xr-x"));
      try {
         assertThrows(RuntimeException.class, () -> AnalysisFixtures.analyses().analyze(
            AnalysisFixtures.standaloneLogRequest("failed-flow")));
      } finally {
         Files.setPosixFilePermissions(analyses, original);
      }

      TestFlowSnapshot flow = new FlowStore(workspace).load();
      assertEquals(TestFlowState.FAILED, flow.state());
      assertNotNull(flow.data().get("analysisError"));
   }

   @Test
   public void analysisWorkspaceMaterializesOnlyTheAnalysisLayout() throws Exception {
      AnalysisResult result = AnalysisFixtures.analyses()
         .analyze(AnalysisFixtures.standaloneLogRequest());
      Workspace workspace = Workspace.open(projectRoot, result.flowId());

      List<String> directories = new ArrayList<>();
      try (Stream<Path> stream = Files.list(workspace.root())) {
         stream.filter(Files::isDirectory)
            .forEach(path -> directories.add(path.getFileName().toString()));
      }
      assertTrue(directories.toString(), directories.containsAll(
         List.of("source", "analyses", "reports", "journal")));
      for (String absent : List.of("clarification", "requirements", "approvals", "design",
         "automation", "runs", "failures", "bugs")) {
         assertFalse("analysis-only workspace must not create " + absent,
            directories.contains(absent));
      }
   }

   @Test
   public void observedVerificationRequiresEvidence() {
      AnalysisEnvelopeValidator validator = new AnalysisEnvelopeValidator();
      AnalysisEnvelope empty = new AnalysisEnvelope(AnalysisKind.LOG, "1.0", null, null, null,
         List.of(), "staging", "2.1.0", "user_supplied", List.of(), "observed",
         List.of(), "unreviewed", null);
      List<String> codes = codes(validator.validate(empty));
      assertTrue(codes.toString(), codes.contains("verification.observed.evidence.missing"));

      AnalysisEnvelope withEvidence = new AnalysisEnvelope(AnalysisKind.LOG, "1.0", null, null,
         null, List.of(), "staging", "2.1.0", "user_supplied",
         List.of(AnalysisFixtures.ref("log", "user_supplied", AnalysisFixtures.LOG_SHA, null,
            null, List.of())),
         "observed", List.of(), "unreviewed", null);
      assertFalse(codes(validator.validate(withEvidence)).contains(
         "verification.observed.evidence.missing"));
   }

   @Test
   public void callerControlledValuesAreRedactedAndMarkdownIsHtmlSafe() {
      AnalysisResult result = AnalysisFixtures.analyses()
         .analyze(AnalysisFixtures.adversarialStandaloneRequest());
      Workspace workspace = Workspace.open(projectRoot, result.flowId());
      String json = read(workspace.resolve(result.report().jsonPath()));
      String markdown = read(workspace.resolve(result.report().markdownPath()));

      assertFalse(json, json.contains("hunter2"));
      assertFalse(json, json.contains("SECRETVALUE12345"));
      assertFalse(json, json.contains("abc12345"));
      assertTrue(json, json.contains("‹masked›"));
      assertFalse(markdown, markdown.contains("hunter2"));
      assertFalse(markdown, markdown.contains("<img"));
      assertFalse(markdown, markdown.contains("<script"));
      assertTrue(markdown, markdown.contains("&lt;img"));
      assertTrue(markdown, markdown.contains("&amp;"));
   }

   @Test
   public void persistedReportMatchesTheShippedEnvelopeAndReportSchemas() throws Exception {
      AnalysisResult result = AnalysisFixtures.analyses()
         .analyze(AnalysisFixtures.standaloneLogRequest());
      Map<String, Object> document = AnalysisFixtures.reportDocument(result.report().analysisId());

      Object reportSchema = Json.parseStrict(resource(
         "META-INF/karate/test-flow/analysis-report.schema.json"));
      assertTrue("report sidecar must satisfy the shipped report schema",
         CompiledSchema.compile(reportSchema).validate(document).valid);
      Object envelopeSchema = Json.parseStrict(resource(
         "META-INF/karate/test-flow/analysis-envelope.schema.json"));
      assertTrue("envelope must satisfy the shipped envelope schema",
         CompiledSchema.compile(envelopeSchema).validate(document.get("envelope")).valid);

      Map<String, Object> extra = new LinkedHashMap<>(document);
      extra.put("unexpected", true);
      assertFalse(CompiledSchema.compile(reportSchema).validate(extra).valid);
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

   @Test
   public void preFormalCaseRevisingWithoutDurableFormalOwnershipIsRejected() {
      AnalysisFixtures.installPreFormalWithCopiedArtifacts(TestFlowState.CASE_REVISING);
      assertBlocked("formal.failure.ownership");
   }

   @Test
   public void preFormalBlockedWithoutDurableFormalOwnershipIsRejected() {
      AnalysisFixtures.installPreFormalWithCopiedArtifacts(TestFlowState.BLOCKED);
      assertBlocked("formal.failure.ownership");
   }

   @Test
   public void preFormalFailedWithoutDurableFormalOwnershipIsRejected() {
      AnalysisFixtures.installPreFormalWithCopiedArtifacts(TestFlowState.FAILED);
      assertBlocked("formal.failure.ownership");
   }

   @Test
   public void postFormalReturnedToClarifyingRemainsAnalyzableFromDurableHistory() {
      AnalysisFixtures.installMainFlowWithFormalFailure();
      AnalysisFixtures.returnMainFlowTo(TestFlowState.CLARIFYING);
      assertEquals(TestFlowState.CLARIFYING, AnalysisFixtures.mainFlowState());

      AnalysisResult result = AnalysisFixtures.analyses()
         .analyze(AnalysisFixtures.formalFailureRequest());
      assertEquals(TestFlowState.CLARIFYING, AnalysisFixtures.mainFlowState());
      assertEquals(AnalysisFixtures.RUN_ID, result.report().envelope().runId());
      assertEquals(List.of(AnalysisFixtures.CASE_ID), result.report().envelope().caseIds());
      assertEquals("formal_run", result.report().envelope().evidence("run").origin());
   }

   @Test
   public void deletingTheProductionFormalBatchFailsOwnershipClosed() {
      AnalysisFixtures.installMainFlowWithFormalFailure();
      AnalysisFixtures.deleteBatch();
      assertBlocked("formal.failure.ownership");
   }

   @Test
   public void tamperingTheProductionFormalBatchFailsOwnershipClosed() {
      AnalysisFixtures.installMainFlowWithFormalFailure();
      AnalysisFixtures.rewriteBatch(value -> {
         List<Map<String, Object>> runs = (List<Map<String, Object>>) value.get("runs");
         runs.get(0).put("observed", false);
      });
      assertBlocked("formal.failure.ownership");
   }

   @Test
   public void copyingACanonicalBatchWithoutFlowHistoryDoesNotOwnTheRun() {
      AnalysisFixtures.installPreFormalWithCopiedArtifacts(TestFlowState.CASE_REVISING);
      AnalysisFixtures.copyBatchWithoutHistory();
      assertBlocked("formal.failure.ownership");
   }

   @Test
   public void missingOrTamperedFlowBoundBatchHistoryFailsOwnershipClosed() {
      AnalysisFixtures.installMainFlowWithFormalFailure();
      AnalysisFixtures.deleteBatchHistory();
      assertBlocked("formal.failure.ownership");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.mutateBatchHistory(entry -> entry.put("batchSha256",
         "0000000000000000000000000000000000000000000000000000000000000000"));
      assertBlocked("formal.failure.ownership");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.mutateBatchHistory(entry -> entry.put("runs",
         List.of(AnalysisFixtures.map("runId", "other-run", "caseId",
            AnalysisFixtures.CASE_ID))));
      assertBlocked("formal.failure.ownership");
   }

   @Test
   public void fullBatchShapeCorruptionFailsOwnershipClosed() {
      AnalysisFixtures.installMainFlowWithFormalFailure();
      AnalysisFixtures.rewriteBatchWithHistory(batch -> batch.put("approvedCases", -1));
      assertBlocked("formal.failure.ownership");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.rewriteBatchWithHistory(batch -> {
         List<Map<String, Object>> runs = (List<Map<String, Object>>) batch.get("runs");
         runs.get(0).remove("confirmationState");
      });
      assertBlocked("formal.failure.ownership");
   }

   @Test
   public void selectedFlagMissingConfigurationAndBlankAssertionAreRejected() {
      AnalysisFixtures.installMainFlowWithFormalFailure();
      AnalysisFixtures.updateRunEvidenceAndReceipt(value -> {
         List<Map<String, Object>> units = (List<Map<String, Object>>) value.get("selectedUnits");
         units.get(0).put("selected", false);
      });
      assertBlocked("formal.failure.run");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.rewriteReceipt(value -> value.remove("configuration"));
      assertBlocked("formal.failure.receipt");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.mutateFailure(value -> value.put("failedAssertionId", ""));
      assertBlocked("formal.failure.assertion");
   }

   @Test
   public void invalidCallerOriginIsNeverPersistedRawInBlockedState() {
      String secret = "SECRETVALUE12345";
      AnalysisBlockedException blocked = assertThrows(AnalysisBlockedException.class,
         () -> AnalysisFixtures.analyses().analyze(
            AnalysisFixtures.invalidOriginRequest(secret)));

      String flowJson = read(Workspace.open(projectRoot, blocked.flowId())
         .resolve(FlowStore.FLOW_FILE));
      assertFalse(flowJson, flowJson.contains(secret));
      assertFalse(blocked.getMessage(), blocked.getMessage().contains(secret));
      assertFalse(blocked.blockers().toString(), blocked.blockers().toString().contains(secret));
      assertTrue(flowJson, flowJson.contains("‹masked›"));
      assertTrue(flowJson, flowJson.contains("evidence.origin.invalid"));
   }

   @Test
   public void runTargetRunTypeMockPolicyAndCaseAssertionMembershipMustMatchTheReceipt() {
      AnalysisFixtures.installMainFlowWithFormalFailure();

      AnalysisFixtures.updateRunEvidenceAndReceipt(value ->
         ((Map<String, Object>) value.get("target")).put("environment", "performance"));
      assertBlocked("formal.failure.receipt");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.rewriteReceipt(value -> value.put("runType", "dry-run"));
      assertBlocked("formal.failure.receipt");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.rewriteReceipt(value ->
         ((Map<String, Object>) value.get("configuration")).put("mockPolicy", "allow-mocks"));
      assertBlocked("formal.failure.receipt");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.updateRunEvidenceAndReceipt(value ->
         value.put("selectedUnits", List.of()));
      assertBlocked("formal.failure.run");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.updateRunEvidenceAndReceipt(value ->
         value.put("executedUnits", List.of()));
      assertBlocked("formal.failure.run");

      AnalysisFixtures.restoreCanonicalArtifacts();
      AnalysisFixtures.updateRunEvidenceAndReceipt(value -> {
         List<Map<String, Object>> assertions = (List<Map<String, Object>>) value.get("assertions");
         assertions.get(0).put("assertionId", "OTHER-ASSERTION");
      });
      assertBlocked("formal.failure.run");
   }

   @Test
   public void existingMainFlowIdCreatesNoAnalysisDirectories() throws Exception {
      AnalysisFixtures.installMainFlowWithFormalFailure();
      Workspace main = Workspace.open(projectRoot, AnalysisFixtures.MAIN_FLOW_ID);
      for (String relative : List.of("source", "analyses", "reports", "journal")) {
         Path directory = main.resolve(relative);
         if (Files.isDirectory(directory) && isEmptyDirectory(directory)) {
            Files.delete(directory);
         }
      }
      List<String> before = directoryNames(main.root());

      assertThrows(IllegalArgumentException.class, () -> AnalysisFixtures.analyses().analyze(
         AnalysisFixtures.standaloneLogRequest(AnalysisFixtures.MAIN_FLOW_ID)));

      assertEquals(before, directoryNames(main.root()));
      for (String relative : List.of("source", "analyses", "reports", "journal")) {
         assertFalse("analysis directory must not be created in a main flow: " + relative,
            Files.exists(main.resolve(relative)));
      }
   }

   @Test
   public void observedVerificationRequiresCurrentNonLibraryEvidence() {
      AnalysisEnvelopeValidator validator = new AnalysisEnvelopeValidator();
      AnalysisEnvelope libraryOnly = new AnalysisEnvelope(AnalysisKind.LOG, "1.0", null, null,
         null, List.of(), "staging", "2.1.0", "user_supplied",
         List.of(AnalysisFixtures.ref("history", "library", AnalysisFixtures.HISTORY_SHA,
            null, "history-1", List.of())),
         "observed", List.of(AnalysisFixtures.library("ORDER-RULES", "3.2.0", "history")),
         "unreviewed", null);
      List<String> codes = codes(validator.validate(libraryOnly));
      assertTrue(codes.toString(), codes.contains("verification.observed.current-evidence.missing"));
   }

   @Test
   public void logWorkflowWithoutRawLogIsBlockedWithoutAReport() {
      AnalysisBlockedException blocked = assertThrows(AnalysisBlockedException.class,
         () -> AnalysisFixtures.analyses().analyze(logRequestWithoutRawLog("log-no-raw")));

      assertEquals("log-no-raw", blocked.flowId());
      assertTrue(blocked.blockers().toString(),
         blocked.blockers().stream().anyMatch(value ->
            value.contains("analysis.rawLog.required")));
      Workspace workspace = Workspace.open(projectRoot, "log-no-raw");
      assertEquals(TestFlowState.BLOCKED, new FlowStore(workspace).load().state());
      assertFalse("a blocked log request must not write a report", hasReport(workspace));
      assertNull(new FlowStore(workspace).load().data().get("analysis"));
   }

   @Test
   public void malformedTypedLogInputIsBlockedNotAnUnmanagedUsageException() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("environment", "staging");
      inputs.put("version", "2.1.0");
      inputs.put("raw_log", "2026-11-11T10:00:00Z ERROR payment-service traceId=TRACE-E "
         + "java.lang.IllegalStateException: boom");
      inputs.put("evidenceRefs", List.of("not-an-object"));
      inputs.put("libraryMatches", List.of());
      AnalysisRequest request = new AnalysisRequest("log-bad-typed", AnalysisKind.LOG,
         inputs, "user_supplied", null);

      AnalysisBlockedException blocked = assertThrows(AnalysisBlockedException.class,
         () -> AnalysisFixtures.analyses().analyze(request));
      assertEquals("log-bad-typed", blocked.flowId());
      assertTrue(blocked.blockers().toString(),
         blocked.blockers().stream().anyMatch(value ->
            value.contains("analysis.rawLog.evidence")));
      Workspace workspace = Workspace.open(projectRoot, "log-bad-typed");
      assertEquals(TestFlowState.BLOCKED, new FlowStore(workspace).load().state());
      assertFalse(hasReport(workspace));
   }

   @Test
   public void logWorkflowBelowThreeCategoriesPersistsOnlyTheChecklist() {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("environment", "staging");
      inputs.put("version", "2.1.0");
      inputs.put("raw_log", "2026-11-11T10:00:00Z ERROR "
         + "java.lang.IllegalStateException: boom");
      inputs.put("evidenceRefs", List.of());
      inputs.put("libraryMatches", List.of());
      AnalysisRequest request = new AnalysisRequest("log-service-checklist",
         AnalysisKind.LOG, inputs, "user_supplied", null);

      AnalysisResult result = AnalysisFixtures.analyses().analyze(request);
      assertEquals("missing-evidence-checklist", result.report().reportKind());
      assertFalse(result.report().hasCompleteSections());
      assertTrue(result.report().missingInformation().contains("trace ID"));
      assertNull(result.report().rootCauseService());
   }

   private static AnalysisRequest logRequestWithoutRawLog(String flowId) {
      Map<String, Object> inputs = new LinkedHashMap<>();
      inputs.put("workflowVersion", "1.0");
      inputs.put("environment", "staging");
      inputs.put("version", "2.1.0");
      inputs.put("evidenceRefs", List.of());
      inputs.put("libraryMatches", List.of());
      return new AnalysisRequest(flowId, AnalysisKind.LOG, inputs, "user_supplied", null);
   }

   private static boolean isEmptyDirectory(Path directory) throws IOException {
      try (Stream<Path> stream = Files.list(directory)) {
         return stream.findAny().isEmpty();
      }
   }

   private static List<String> directoryNames(Path root) throws IOException {
      List<String> names = new ArrayList<>();
      try (Stream<Path> stream = Files.list(root)) {
         stream.filter(Files::isDirectory)
            .forEach(path -> names.add(path.getFileName().toString()));
      }
      names.sort(String::compareTo);
      return names;
   }

   private void installFreshCanonicalMainFlow() {
      Path flow = projectRoot.resolve(Workspace.TEST_FLOWS_DIR)
         .resolve(AnalysisFixtures.MAIN_FLOW_ID);
      if (Files.isDirectory(flow)) {
         deleteRecursively(flow);
      }
      AnalysisFixtures.installMainFlowWithFormalFailure();
   }

   private static void deleteRecursively(Path root) {
      try (Stream<Path> stream = Files.walk(root)) {
         stream.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
            try {
               if (!Files.isSymbolicLink(path)) {
                  Files.deleteIfExists(path);
               } else {
                  Files.deleteIfExists(path);
               }
            } catch (IOException e) {
               throw new UncheckedIOException(e);
            }
         });
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private void assertBlocked(String code) {
      AnalysisBlockedException blocked = assertThrows(AnalysisBlockedException.class,
         () -> AnalysisFixtures.analyses().analyze(AnalysisFixtures.formalFailureRequest()));
      assertTrue("expected blocker " + code + " in " + blocked.blockers(),
         blocked.blockers().stream().anyMatch(value -> value.contains(code)));
   }

   private void assertBlockedForRef(String ref, String code) {
      AnalysisBlockedException blocked = assertThrows(AnalysisBlockedException.class,
         () -> AnalysisFixtures.analyses().analyze(AnalysisFixtures.formalFailureRequest(ref)));
      assertTrue("expected blocker " + code + " in " + blocked.blockers(),
         blocked.blockers().stream().anyMatch(value -> value.contains(code)));
   }

   private static List<String> codes(List<ValidationIssue> issues) {
      List<String> codes = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         codes.add(issue.code());
      }
      return codes;
   }

   private static long fileCount(Path directory) {
      if (!Files.isDirectory(directory)) {
         return 0;
      }
      try (Stream<Path> stream = Files.list(directory)) {
         return stream.filter(Files::isRegularFile).count();
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static List<String> regularFiles(Path root) {
      List<String> files = new ArrayList<>();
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
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, value) -> values.put(String.valueOf(key), value));
      return values;
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> object(Object value) {
      return new LinkedHashMap<>((Map<String, Object>) value);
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

   private static String resource(String path) throws Exception {
      try (var stream = AnalysisFlowTest.class.getClassLoader().getResourceAsStream(path)) {
         return stream == null ? null : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      }
   }
}
