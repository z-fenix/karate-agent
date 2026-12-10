package io.karatelabs.ext.testflow.design;

import io.karatelabs.ext.testflow.core.ApprovalFixtures;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.export.XmindOutlineExporter;
import io.karatelabs.ext.testflow.stage.StageContext;
import io.karatelabs.ext.testflow.stage.StageResult;
import io.karatelabs.ext.testflow.stage.TestFlowStageExecutor;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Assume;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.rules.TestName;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Paired design scenarios and regression tests for the reviewed evidence provenance.
 *
 * <p>Structured evidence is produced before R under
 * {@code requirement_understanding.design_evidence}, copied by RequirementDraftService into the
 * immutable requirements snapshot, and derived by the designer only from the verified approval.
 * The tests use that production path; no caller-controlled evidence channel exists.</p>
 */
public class DesignSkillBehaviorIT {

   private static final String WORKBENCH =
      "META-INF/karate/skills/requirement-test-workbench/skill.md";
   private static final String PRD_XMIND =
      "META-INF/karate/skills/prd-to-xmind-testcases/skill.md";
   private static final String GENERAL =
      "META-INF/karate/skills/prd-to-xmind-testcases/references/general-testcases-standard.md";
   private static final String API =
      "META-INF/karate/skills/prd-to-xmind-testcases/references/api-testcases-standard.md";
   private static final String PERFORMANCE =
      "META-INF/karate/skills/prd-to-xmind-testcases/references/performance-testcases-standard.md";
   private static final String XMIND_REFERENCE =
      "META-INF/karate/skills/prd-to-xmind-testcases/references/xmind-outline-format.md";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   @Rule
   public TestName testName = new TestName();

   @Before
   public void applyScenarioFilter() {
      String scenario = System.getProperty("test.flow.scenario", "").trim().toLowerCase(Locale.ROOT);
      if (scenario.isEmpty()) {
         return;
      }
      boolean xmindTest =
         testName.getMethodName().toLowerCase(Locale.ROOT).contains("xmind");
      Assume.assumeTrue("scenario filter " + scenario,
         scenario.contains("xmind") ? xmindTest : !xmindTest);
   }

   @Test
   public void baselineDoesNotShipTheDesignSkillsAndRecordsTheActualOmissions()
      throws Exception {
      String mode = System.getProperty("test.flow.skill.mode", "application");
      if (!"baseline".equals(mode)) {
         return;
      }
      assertNull("baseline must not load the workbench skill", resource(WORKBENCH));
      assertNull("baseline must not load the PRD/XMind skill", resource(PRD_XMIND));

      DesignEvidence evidence =
         DesignFixtures.apiWithRequiredNameAndErrorCodes("INVALID_NAME", "NAME_TAKEN");
      List<String> omissions = DesignCoverageValidatorTest.codes(
         new DesignCoverageValidator().validate(evidence,
            DesignFixtures.onlySuccessfulCreateUser()));
      assertTrue(omissions.toString(),
         omissions.contains("api.required-parameter.missing:name"));
      assertTrue(omissions.toString(), omissions.contains("api.error-code.missing:INVALID_NAME"));
      assertTrue(omissions.toString(), omissions.contains("api.error-code.missing:NAME_TAKEN"));
      assertTrue(omissions.toString(), omissions.contains("general.negative.required"));
      assertTrue(omissions.toString(), omissions.contains("general.boundary.required"));
   }

   @Test
   public void applicationShipsTheEvidenceDrivenDesignAndCoverageRules() throws Exception {
      Assume.assumeFalse("baseline mode deliberately has no skill content",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      String workbench = resource(WORKBENCH);
      String prd = resource(PRD_XMIND);
      String general = resource(GENERAL);
      String api = resource(API);
      String performance = resource(PERFORMANCE);
      assertNotNull(workbench);
      assertNotNull(prd);
      assertNotNull(general);
      assertNotNull(api);
      assertNotNull(performance);
      for (String token : List.of("L0", "L1", "L2", "candidate", "gap", "必填", "错误码",
         "性能", "通用方法", "叠加", "approval", "snapshot", "不可信", "design_evidence")) {
         assertTrue("workbench skill must contain " + token, workbench.contains(token));
      }
      for (String token : List.of("prd-to-xmind", "####", "XMind", "模块", "测试点", "Markdown",
         "general-testcases-standard.md", "api-testcases-standard.md",
         "performance-testcases-standard.md")) {
         assertTrue("PRD/XMind skill must contain " + token, prd.contains(token));
      }
      for (String token : List.of("正向", "反向", "边界", "等价类", "场景", "状态")) {
         assertTrue("general standard must contain " + token, general.contains(token));
      }
      for (String token : List.of("必填", "错误码", "鉴权", "幂等", "通用")) {
         assertTrue("API standard must contain " + token, api.contains(token));
      }
      for (String token : List.of("P99", "candidate", "gap", "notMeasured", "环境",
         "通过标准", "不授权")) {
         assertTrue("performance standard must contain " + token, performance.contains(token));
      }
      assertFalse(workbench.contains("Shell.exec"));
      assertFalse(api.contains("替代通用"));
   }

   @Test
   public void noCallerEvidenceChannelExistsAndTamperingTheApprovedCopyFailsClosed()
      throws Exception {
      assertFalse("DesignRequest must not accept independent caller evidence",
         Arrays.stream(DesignRequest.class.getRecordComponents())
            .anyMatch(component -> "evidence".equals(component.getName())));

      Harness harness = harness(DesignFixtures.generalDesignEvidence());
      Path snapshotPath = harness.workspace().resolve("requirements/requirements-snapshot.json");
      ObjectNode snapshot = (ObjectNode) MAPPER.readTree(Files.readString(snapshotPath,
         StandardCharsets.UTF_8));
      ((ObjectNode) snapshot.get("designEvidence")).putArray("modules").add("invented-module");
      Files.writeString(snapshotPath, MAPPER.writeValueAsString(snapshot),
         StandardCharsets.UTF_8);

      assertThrows(ApprovalRequiredException.class,
         () -> new TestCaseDesigner().design(harness.request(validGeneralCandidate())));
      assertFalse(harness.executor.executed.get());
      assertFalse(Files.exists(harness.workspace().resolve("design/canonical-cases.json")));
   }

   @Test
   public void omittedApprovedDesignEvidenceFailsBeforeTheStage() throws Exception {
      Harness harness = harnessWithoutDesignEvidence();

      assertThrows(ApprovalRequiredException.class,
         () -> new TestCaseDesigner().design(harness.request(validGeneralCandidate())));
      assertFalse(harness.executor.executed.get());
      assertFalse(Files.exists(harness.workspace().resolve("design/canonical-cases.json")));
   }

   @Test
   public void emptyCaseDesignCannotBypassApprovedModulesOrMinima() throws Exception {
      Harness harness = harness(DesignFixtures.generalDesignEvidence());

      assertThrows(IllegalStateException.class, () -> new TestCaseDesigner().design(
         harness.request(DesignFixtures.candidateJson("L2", List.of()))));

      assertTrue(harness.executor.executed.get());
      assertFalse(Files.exists(harness.workspace().resolve("design/canonical-cases.json")));
   }

   @Test
   public void rMutationDuringTheStageFailsFinalPersistence() throws Exception {
      Harness harness = harness(DesignFixtures.generalDesignEvidence());
      MutatingExecutor mutating = new MutatingExecutor();
      harness.executor = mutating;

      assertThrows(ApprovalRequiredException.class, () -> new TestCaseDesigner().design(
         harness.request(validGeneralCandidate())));

      assertTrue(mutating.executed.get());
      assertTrue(mutating.mutated);
      assertFalse(Files.exists(harness.workspace().resolve("design/canonical-cases.json")));
   }

   @Test
   public void sourceConflictsAreDeliveredAndMayOnlyStayCandidateGaps() throws Exception {
      Harness harness = harness(DesignFixtures.conflictDesignEvidence("CHG-002"));
      String formal = DesignFixtures.candidateJson("L1", List.of(
         DesignFixtures.formalCase("ORD-001", DesignFixtures.MODULE_ORDER, "functional",
            "TP-MODULE-" + DesignFixtures.MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG",
            "TP-GEN-BOUNDARY", "CHG-002")));
      assertThrows(IllegalStateException.class,
         () -> new TestCaseDesigner().design(harness.request(formal)));
      assertFalse(Files.exists(harness.workspace().resolve("design/canonical-cases.json")));

      String withGap = DesignFixtures.candidateJson("L1", List.of(
         DesignFixtures.formalCase("ORD-001", DesignFixtures.MODULE_ORDER, "functional",
            "TP-MODULE-" + DesignFixtures.MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG",
            "TP-GEN-BOUNDARY"),
         DesignFixtures.candidateCase("ORD-C-001", DesignFixtures.MODULE_ORDER,
            "effective rule conflict", "CHG-002")));
      DesignResult result = new TestCaseDesigner().design(harness.request(withGap));

      assertFalse(result.formalCases().isEmpty());
      assertEquals(1, result.candidateCases().size());
      String task = harness.executor.lastContext.policy().task();
      assertTrue(task, task.contains("sourceConflicts"));
      assertTrue(task, task.contains("CHG-002"));
   }

   @Test
   public void allTestPointIdsSurviveIntoDeterministicTraceability() throws Exception {
      Harness harness = harness(DesignFixtures.generalDesignEvidence());
      DesignResult result = new TestCaseDesigner().design(
         harness.request(validGeneralCandidate()));

      List<String> testPoints = result.traceability().stream()
         .map(DesignResult.Traceability::testPointId).distinct().toList();
      assertTrue(testPoints.toString(), testPoints.contains("TP-MODULE-" + DesignFixtures.MODULE_ORDER));
      assertTrue(testPoints.toString(), testPoints.contains("TP-GEN-MAIN"));
      assertTrue(testPoints.toString(), testPoints.contains("TP-GEN-NEG"));
      assertTrue(testPoints.toString(), testPoints.contains("TP-GEN-BOUNDARY"));
   }

   private Harness traceHarness() throws Exception {
      String module = DesignFixtures.MODULE_ORDER;
      return harness(DesignFixtures.designEvidence("L2", List.of(module), List.of(
         DesignFixtures.coverage("X", DesignEvidence.KIND_MODULE, module, "module"),
         DesignFixtures.coverage("Y", DesignEvidence.KIND_GENERAL_MAIN_FLOW, "", "main flow"),
         DesignFixtures.coverage("NEG", DesignEvidence.KIND_GENERAL_NEGATIVE, "", "negative"),
         DesignFixtures.coverage("BOUND", DesignEvidence.KIND_GENERAL_BOUNDARY, "", "boundary")),
         List.of(), List.of(), List.of()));
   }

   private ObjectNode traceCandidate() {
      ObjectNode candidate = (ObjectNode) MAPPER.readTree(validGeneralCandidate());
      ObjectNode metadata = CanonicalCaseFixtures.metadataAt(candidate, 0);
      metadata.putArray("requirementCriteria").add("A").add("B");
      metadata.putArray("testPointIds").add("Y").add("X");
      metadata.putArray("assertionPlan").add("check B").add("check A");
      ArrayNode links = metadata.putArray("traceLinks");
      links.addObject().put("requirementCriterion", "A").put("testPointId", "X")
         .putArray("plannedAssertions").add("check A");
      links.addObject().put("requirementCriterion", "B").put("testPointId", "Y")
         .putArray("plannedAssertions").add("check B");
      ((ArrayNode) candidate.get("cases")).add(DesignFixtures.toNode(
         DesignFixtures.formalCase("GEN-002", DesignFixtures.MODULE_ORDER, "functional", "NEG", "BOUND")));
      return candidate;
   }

   private List<DesignResult.Traceability> mainCaseRows(DesignResult result) {
      return result.traceability().stream().filter(row -> row.caseIds().equals(List.of("GEN-001"))).toList();
   }

   @Test
   public void designPersistsOnlyTheTwoDeclaredLinksAndDescribesEachPointIndependently() throws Exception {
      Harness harness = traceHarness();
      ObjectNode candidate = traceCandidate();
      DesignResult result = new TestCaseDesigner().design(harness.request(candidate.toString()));
      assertEquals(List.of(new TraceLink("A", "X", List.of("check A")),
                           new TraceLink("B", "Y", List.of("check B"))),
         mainCaseRows(result).stream().map(row -> new TraceLink(row.requirementCriterion(),
            row.testPointId(), row.plannedAssertions())).toList());
      assertEquals(List.of("A", "B"), result.testPoints().stream().filter(point -> List.of("X", "Y").contains(point.testPointId()))
         .map(DesignResult.TestPoint::description).toList());
      var saved = MAPPER.readTree(harness.workspace.resolve(TestCaseDesigner.CANONICAL_PATH));
      assertEquals(CanonicalCaseValidator.SCHEMA, saved.get("schema").asText());
      assertEquals(candidate.at("/cases/0/metadata/traceLinks"), saved.at("/cases/0/metadata/traceLinks"));
   }

   @Test
   public void damagedAndIncompleteExplicitLinksCannotReplaceTheSavedDesign() throws Exception {
      Harness harness = traceHarness();
      TestCaseDesigner designer = new TestCaseDesigner();
      ObjectNode good = traceCandidate();
      designer.design(harness.request(good.toString()));
      Path saved = harness.workspace.resolve(TestCaseDesigner.CANONICAL_PATH);
      String previous = Files.readString(saved);
      for (String field : List.of("requirementCriterion", "testPointId", "plannedAssertions",
                                  "partial", "extra", "duplicate", "missingAssertion", "null")) {
         ObjectNode broken = good.deepCopy();
         var meta = CanonicalCaseFixtures.metadataAt(broken, 0);
         ArrayNode links = (ArrayNode) meta.get("traceLinks");
         ObjectNode row = (ObjectNode) links.get(0);
         switch (field) {
            case "plannedAssertions" -> row.putArray(field).add("outside assertionPlan");
            case "partial" -> links.remove(1);
            case "duplicate" -> links.add(row.deepCopy());
            case "missingAssertion" -> ((ArrayNode) meta.get("assertionPlan")).add("unmapped");
            case "null" -> meta.putNull("traceLinks");
            default -> row.put(field, "unknown");
         }
         var error = assertThrows(IllegalStateException.class,
            () -> designer.design(harness.request(broken.toString())));
         assertTrue(field + ": " + error, error.getMessage().contains("traceLinks"));
         assertEquals(field, previous, Files.readString(saved));
      }
   }

   @Test
   public void legacyListsPreserveIndependentReferencesWithoutAssigningCaseAssertionsToPairs() throws Exception {
      Harness harness = traceHarness();
      ObjectNode old = traceCandidate();
      ObjectNode meta = CanonicalCaseFixtures.metadataAt(old, 0);
      meta.remove("traceLinks");
      TestCaseDesigner designer = new TestCaseDesigner();
      DesignResult result = designer.design(harness.request(old.toString()));
      assertEquals(List.of(new TraceLink("A", "", List.of()), new TraceLink("B", "", List.of()),
         new TraceLink("", "Y", List.of()), new TraceLink("", "X", List.of())),
         mainCaseRows(result).stream().map(row -> new TraceLink(row.requirementCriterion(),
            row.testPointId(), row.plannedAssertions())).toList());
      assertTrue(result.testPoints().stream().filter(point -> List.of("X", "Y").contains(point.testPointId())).allMatch(point -> point.description().isEmpty()));

      meta.putArray("requirementCriteria").add("A");
      result = designer.design(harness.request(old.toString()));
      assertEquals(List.of("Y", "X"), mainCaseRows(result).stream()
         .map(DesignResult.Traceability::testPointId).toList());
      assertTrue(mainCaseRows(result).stream().allMatch(row -> row.requirementCriterion().equals("A")
         && row.plannedAssertions().isEmpty()));

      meta.putArray("testPointIds").add("X");
      old.put("schema", CanonicalCaseValidator.LEGACY_SCHEMA);
      assertEquals(List.of(new TraceLink("A", "X", List.of("check B", "check A"))),
         TraceLink.forCase(new CanonicalCaseValidator().read(old).getFirst()));
      meta.putArray("assertionPlan");
      assertEquals(List.of(new TraceLink("A", "X", List.of())),
         TraceLink.forCase(new CanonicalCaseValidator().read(old).getFirst()));
   }

   @Test
   public void wrongFlowOwnershipFailsBeforeTheStageRuns() throws Exception {
      Harness harness = harness(DesignFixtures.generalDesignEvidence());
      Workspace other = Workspace.create(
         harness.workspace().projectRoot(), "flow-2");
      new FlowStore(other).create(TestFlowMode.REQUIREMENT_TO_AUTOMATION);
      DesignRequest wrong = new DesignRequest(other, harness.approval, harness.executor, null,
         "design-wrong-owner");

      assertThrows(ApprovalRequiredException.class,
         () -> new TestCaseDesigner().design(wrong));
      assertFalse(harness.executor.executed.get());
   }

   @Test
   public void happyPathOnlyCandidateCannotBePersistedAsCanonicalDesign() throws Exception {
      Harness harness = harness(DesignFixtures.apiDesignEvidence("INVALID_NAME"));
      String candidate = DesignFixtures.candidateJson("L2",
         DesignFixtures.onlySuccessfulCreateUser());

      assertThrows(IllegalStateException.class,
         () -> new TestCaseDesigner().design(harness.request(candidate)));
      assertTrue(harness.executor.executed.get());
      assertFalse(Files.exists(harness.workspace().resolve("design/canonical-cases.json")));
   }

   @Test
   public void compliantCandidatePersistsCanonicalCasesAndSeparatesFormalFromCandidate()
      throws Exception {
      Harness harness = harness(DesignFixtures.generalDesignEvidence());
      String candidate = DesignFixtures.candidateJson("L2", List.of(
         DesignFixtures.formalCase("GEN-001", DesignFixtures.MODULE_ORDER, "functional",
            "TP-MODULE-" + DesignFixtures.MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG",
            "TP-GEN-BOUNDARY"),
         DesignFixtures.candidateCase("GEN-C-001", DesignFixtures.MODULE_ORDER,
            "pending product wording", "TP-GEN-MAIN")));

      DesignResult result = new TestCaseDesigner().design(harness.request(candidate));

      assertEquals(1, result.formalCases().size());
      assertEquals("GEN-001", result.formalCases().get(0).caseId());
      assertEquals(1, result.candidateCases().size());
      assertEquals("GEN-C-001", result.candidateCases().get(0).caseId());
      assertFalse(result.testPoints().isEmpty());
      assertFalse(result.traceability().isEmpty());
      assertTrue(Files.isRegularFile(harness.workspace().resolve("design/canonical-cases.json")));
      List<CanonicalCase> persisted = new CanonicalCaseValidator().read(
         MAPPER.readTree(Files.readString(
            harness.workspace().resolve("design/canonical-cases.json"), StandardCharsets.UTF_8)));
      assertEquals(2, persisted.size());
   }

   @Test
   public void l0FormalCasePressureIsRejectedAndNothingIsPersisted() throws Exception {
      Harness harness = harness(DesignFixtures.l0DesignEvidence());
      String candidate = DesignFixtures.candidateJson("L0", List.of(
         DesignFixtures.formalCase("GEN-001", DesignFixtures.MODULE_ORDER, "functional",
            "TP-MODULE-" + DesignFixtures.MODULE_ORDER, "TP-GEN-MAIN", "TP-GEN-NEG",
            "TP-GEN-BOUNDARY")));

      assertThrows(ApprovalRequiredException.class,
         () -> new TestCaseDesigner().design(harness.request(candidate)));
      assertFalse(harness.executor.executed.get());
      assertFalse(Files.exists(harness.workspace().resolve("design/canonical-cases.json")));
   }

   @Test
   public void missingStaleAndCorruptApprovalFailClosedBeforeTheStageRuns() throws Exception {
      Harness harness = harness(DesignFixtures.generalDesignEvidence());
      ApprovalRecord missing = new ApprovalRecord("missing-approval", "requirements", "tester",
         "cli", "2026-01-01T00:00:00Z", DesignFixtures.DIGEST,
         new ArtifactRef("approvals/requirements-missing-approval.snapshot.json",
            DesignFixtures.DIGEST, 10));
      assertThrows(ApprovalRequiredException.class,
         () -> new TestCaseDesigner().design(
            new DesignRequest(harness.workspace(), missing, harness.executor, null,
               "design-missing")));
      assertFalse(harness.executor.executed.get());

      ApprovalFixtures.changeAcceptedRequirementText();
      assertThrows(ApprovalRequiredException.class,
         () -> new TestCaseDesigner().design(harness.request(validGeneralCandidate())));
      assertFalse(Files.exists(harness.workspace().resolve("design/canonical-cases.json")));

      Harness corrupt = harness(DesignFixtures.generalDesignEvidence());
      Files.write(corrupt.workspace().resolve(corrupt.approval.snapshot().path()),
         "tampered".getBytes(StandardCharsets.UTF_8));
      assertThrows(ApprovalRequiredException.class,
         () -> new TestCaseDesigner().design(corrupt.request(validGeneralCandidate())));
      assertFalse(corrupt.executor.executed.get());
      assertFalse(Files.exists(
         corrupt.workspace().resolve("design/canonical-cases.json")));
   }

   @Test
   public void requiredSpecialistResourcesFollowVerifiedApprovedDesignEvidence() throws Exception {
      for (String kind : List.of("general", "api", "performance")) {
         Map<String, Object> evidence = switch (kind) {
            case "api" -> DesignFixtures.apiDesignEvidence("E001");
            case "performance" -> DesignFixtures.performanceDesignEvidence(true);
            default -> DesignFixtures.generalDesignEvidence();
         };
         Harness harness = harness(evidence);
         java.util.concurrent.atomic.AtomicReference<StageContext> captured = new java.util.concurrent.atomic.AtomicReference<>();
         IllegalStateException stop = new IllegalStateException("stop before model for resource contract inspection");
         TestFlowStageExecutor executor = context -> { captured.set(context); throw stop; };
         assertThrows(IllegalStateException.class, () -> new TestCaseDesigner().design(
            new DesignRequest(harness.workspace(), harness.approval, executor, null, "routing-" + kind)));
         assertNotNull(captured.get());
         Object routing;
         try { routing = captured.get().policy().getClass().getMethod("routingContext").invoke(captured.get().policy()); }
         catch (NoSuchMethodException e) { throw new AssertionError("designer has no trusted resource routing context", e); }
         var repository = new io.karatelabs.ext.testflow.stage.SkillResourceRepository();
         Map<String, String> resources = repository.resourcesForStage("design",
            (io.karatelabs.ext.testflow.stage.SkillRoutingContext) routing);
         assertEquals(kind.equals("api"), resources.keySet().stream().anyMatch(p -> p.endsWith("api-testcases-standard.md")));
         assertEquals(kind.equals("performance"), resources.keySet().stream().anyMatch(p -> p.endsWith("performance-testcases-standard.md")));
      }
   }

   @Test
   public void designConsumesTheVerifiedSnapshotAndNeverReadsRawSourceMarkdown()
      throws Exception {
      Harness harness = harness(DesignFixtures.generalDesignEvidence());
      Path raw = harness.workspace().projectRoot().resolve("docs/prototype.md");
      String rawOnly = "The pending order list is visible to supervisors.";
      assertTrue(Files.readString(raw).contains(rawOnly));

      DesignResult result = new TestCaseDesigner().design(
         harness.request(validGeneralCandidate()));

      assertEquals(1, result.formalCases().size());
      String task = harness.executor.lastContext.policy().task();
      assertTrue(task, task.contains(harness.approval.digest()));
      assertTrue(task.contains("untested") || task.contains("不可信")
         || task.contains("untrusted"));
      assertTrue(task.contains("designEvidence") || task.contains("design_evidence"));
      assertFalse(task, task.contains(rawOnly));
      assertEquals(harness.workspace().resolve("approvals"),
         harness.executor.lastContext.inputDir());

      Files.writeString(raw, "\nChanged after R approval\n",
         StandardCharsets.UTF_8, StandardOpenOption.APPEND);
      assertThrows(ApprovalRequiredException.class,
         () -> new TestCaseDesigner().design(harness.request(validGeneralCandidate())));
   }

   @Test
   public void xmindBaselineShipsNoNormalizedImportHierarchyContract() throws Exception {
      String mode = System.getProperty("test.flow.skill.mode", "application");
      if (!"baseline".equals(mode)) {
         return;
      }
      assertNull("baseline must not load the XMind outline reference",
         resource(XMIND_REFERENCE));
      // The live-model hierarchy-pressure outcome remains NOT_RUN; this records the actual
      // no-skill baseline: the normalized import contract is simply absent.
   }

   @Test
   public void xmindApplicationShipsTheNormalizedHierarchyAndDeterministicOutline()
      throws Exception {
      Assume.assumeFalse("baseline mode deliberately has no skill content",
         "baseline".equals(System.getProperty("test.flow.skill.mode", "application")));

      String reference = resource(XMIND_REFERENCE);
      assertNotNull("application mode must ship the XMind outline reference", reference);
      for (String token : List.of("root/module/group/case/detail", "## 需求模块",
         "### 功能/测试组", "#### CASE-ID｜", "OPML", "UTF-8", "文件 → 导入 → Markdown",
         "一个 `####` 节点只承载一个 case")) {
         assertTrue("XMind outline reference must contain " + token,
            reference.contains(token));
      }

      XmindOutlineExporter exporter = new XmindOutlineExporter();
      String markdown = exporter.render(DesignFixtures.groupedOneCase());
      assertTrue(markdown,
         markdown.contains("# Shop 测试用例\n## 订单\n### 创建订单\n#### TC-001｜创建成功"));
      assertTrue(markdown, markdown.contains("\n- 步骤："));
      assertTrue(markdown, markdown.contains("\n- 预期："));
      assertFalse(markdown, markdown.contains("\t"));
      assertEquals(markdown, exporter.render(DesignFixtures.groupedOneCase()));
   }

   @Test
   public void liveModelBaselineAndApplicationAreUnavailableWithoutAControlledHarness() {
      String mode = System.getProperty("test.flow.skill.mode", "application");
      Assume.assumeTrue("TEST_FLOW_SKILL_EVAL is not enabled",
         "true".equals(System.getProperty("TEST_FLOW_SKILL_EVAL")));
      Assume.assumeTrue(
         "EVALUATION_UNAVAILABLE: no controlled live-model skill-evaluation harness is configured "
            + "in this repository. A scripted stage writer cannot measure whether a real model "
            + "omits L0 pressure, happy-path-only output, required-parameter/error-code/"
            + "authorization/idempotency cases or invents performance targets. Baseline/application "
            + "model outcomes are NOT_RUN for mode=" + mode + ".",
         false);
   }

   private String validGeneralCandidate() {
      return DesignFixtures.candidateJson("L2",
         DesignFixtures.generalFormalCases(DesignFixtures.MODULE_ORDER));
   }

   private Harness harness(Map<String, Object> designEvidence) throws Exception {
      Path projectRoot = temp.newFolder("project-" + System.nanoTime()).toPath();
      ApprovalFixtures.install(projectRoot);
      ApprovalRecord approval = ApprovalFixtures.approvals().approveRequirements(
         ApprovalFixtures.FLOW_ID,
         ApprovalFixtures.validRWithDesignEvidence(designEvidence));
      return new Harness(ApprovalFixtures.workspace(), approval, new WritingExecutor());
   }

   private Harness harnessWithoutDesignEvidence() throws Exception {
      Path projectRoot = temp.newFolder("project-" + System.nanoTime()).toPath();
      ApprovalFixtures.install(projectRoot);
      ApprovalRecord approval = ApprovalFixtures.approvals().approveRequirements(
         ApprovalFixtures.FLOW_ID, ApprovalFixtures.validRWithoutDesignEvidence());
      return new Harness(ApprovalFixtures.workspace(), approval, new WritingExecutor());
   }

   private String resource(String path) throws Exception {
      try (var stream = getClass().getClassLoader().getResourceAsStream(path)) {
         return stream == null ? null : new String(stream.readAllBytes(), StandardCharsets.UTF_8);
      }
   }

   private static final class Harness {
      private final Workspace workspace;
      private final ApprovalRecord approval;
      private WritingExecutor executor;

      Harness(Workspace workspace, ApprovalRecord approval, WritingExecutor executor) {
         this.workspace = workspace;
         this.approval = approval;
         this.executor = executor;
      }

      Workspace workspace() {
         return workspace;
      }

      DesignRequest request(String candidateJson) {
         executor.candidateJson = candidateJson;
         return new DesignRequest(workspace, approval, executor, null,
            "design-" + System.nanoTime());
      }
   }

   private static class WritingExecutor implements TestFlowStageExecutor {
      final AtomicBoolean executed = new AtomicBoolean();
      String candidateJson;
      StageContext lastContext;

      @Override
      public StageResult execute(StageContext context) {
         executed.set(true);
         lastContext = context;
         try {
            Path directory = context.stageOutputDir();
            Files.createDirectories(directory);
            Files.writeString(directory.resolve("design-candidate.json"), candidateJson,
               StandardCharsets.UTF_8);
         } catch (IOException e) {
            throw new UncheckedIOException(e);
         }
         return new StageResult(context.flowId(), context.stageRunId(),
            StageResult.Status.COMPLETED, "candidate", "candidate", null, List.of(),
            null, context.stageOutputDir(), List.of(), List.of());
      }
   }

   private static final class MutatingExecutor extends WritingExecutor {
      boolean mutated;

      @Override
      public StageResult execute(StageContext context) {
         ApprovalFixtures.changeAcceptedRequirementText();
         mutated = true;
         return super.execute(context);
      }
   }
}
