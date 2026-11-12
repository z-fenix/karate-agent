package io.karatelabs.ext.testflow.core;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.intake.EvidenceManifest;
import io.karatelabs.ext.testflow.intake.ImageFixtures;
import io.karatelabs.ext.testflow.intake.ImageInspectionLedger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class RequirementApprovalServiceTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path projectRoot;
   private Workspace workspace;
   private FlowStore flowStore;
   private ApprovalService approvals;

   @Before
   public void setUp() throws Exception {
      projectRoot = temp.newFolder("project").toPath();
      ApprovalFixtures.install(projectRoot);
      workspace = ApprovalFixtures.workspace();
      flowStore = new FlowStore(workspace);
      approvals = ApprovalFixtures.approvals();
   }

   @Test
   public void rApprovalRequiresClosedP0AdmissibleEvidenceAndExternalActor() throws Exception {
      assertThrows(ApprovalRequiredException.class,
         () -> approvals.approveRequirements(ApprovalFixtures.FLOW_ID,
            ApprovalFixtures.withOpenP0()));

      ApprovalRecord approval = approvals.approveRequirements(ApprovalFixtures.FLOW_ID,
         ApprovalFixtures.validR());

      assertEquals("requirements", approval.kind());
      assertEquals("tester", approval.actor());
      assertEquals("cli", approval.origin());
      assertEquals(approval.digest(), approvals.currentRequirementsDigest(ApprovalFixtures.FLOW_ID));
      assertNotNull(approval.snapshot());
      assertTrue(Files.isRegularFile(workspace.resolve(approval.snapshot().path())));
      assertEquals(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL, flowStore.load().state());
   }

   @Test
   public void requirementOrEvidenceChangeInvalidatesRButExecutionSidecarDoesNot() throws Exception {
      ApprovalRecord approval = approvals.approveRequirements(ApprovalFixtures.FLOW_ID,
         ApprovalFixtures.validR());

      ApprovalFixtures.changeExecutionProjectionOnly();
      assertTrue(approvals.isCurrent(approval));
      assertEquals(TestFlowState.AWAITING_REQUIREMENTS_APPROVAL, flowStore.load().state());

      ApprovalFixtures.changeAcceptedRequirementText();
      assertFalse(approvals.isCurrent(approval));
      assertEquals(TestFlowState.CLARIFYING, flowStore.load().state());

      // Repeated checks are idempotent and do not walk the state machine again.
      long version = flowStore.load().version();
      assertFalse(approvals.isCurrent(approval));
      assertEquals(TestFlowState.CLARIFYING, flowStore.load().state());
      assertEquals(version, flowStore.load().version());
   }

   @Test
   public void digestCoversDefinitionInputsButNotTimestampsRunIdsOrExecutionProjections()
      throws Exception {
      assertThrows(ApprovalRequiredException.class,
         () -> approvals.approveRequirements(ApprovalFixtures.FLOW_ID,
            ApprovalFixtures.withOpenP0()));
      ApprovalFixtures.validR();
      String original = approvals.currentRequirementsDigest(ApprovalFixtures.FLOW_ID);

      // A generated_at timestamp is not definition content.
      Map<String, Object> report = ApprovalFixtures.readJson(
         "clarification/clarification-report.json");
      @SuppressWarnings("unchecked")
      Map<String, Object> meta = (Map<String, Object>) report.get("report_meta");
      meta.put("generated_at", "2030-01-01T00:00:00Z");
      ApprovalFixtures.writeJson("clarification/clarification-report.json", report);
      assertEquals(original, approvals.currentRequirementsDigest(ApprovalFixtures.FLOW_ID));

      // Execution results, lint projections and future design candidates are not R definitions.
      ApprovalFixtures.changeExecutionProjectionOnly();
      assertEquals(original, approvals.currentRequirementsDigest(ApprovalFixtures.FLOW_ID));

      // Incidental JSON whitespace/key ordering is canonicalized away.
      Map<String, Object> snapshot = ApprovalFixtures.readJson(
         "requirements/requirements-snapshot.json");
      Files.write(workspace.resolve("requirements/requirements-snapshot.json"),
         (Json.of(snapshot).toString() + "\n").getBytes(StandardCharsets.UTF_8));
      Map<String, Object> canonicalReport = ApprovalFixtures.readJson(
         "clarification/clarification-report.json");
      Files.write(workspace.resolve("clarification/clarification-report.json"),
         (Json.of(canonicalReport).toString() + "\n").getBytes(StandardCharsets.UTF_8));
      assertEquals(original, approvals.currentRequirementsDigest(ApprovalFixtures.FLOW_ID));

      // Requirements text is definition content.
      ApprovalFixtures.changeAcceptedRequirementText();
      String changed = approvals.currentRequirementsDigest(ApprovalFixtures.FLOW_ID);
      assertNotEquals(original, changed);

      // Raw product answers are definition content too.
      Map<String, Object> answers = ApprovalFixtures.readJson(
         "clarification/clarification-report.json");
      @SuppressWarnings("unchecked")
      Map<String, Object> firstQuestion = (Map<String, Object>)
         ((List<?>) answers.get("questions")).get(0);
      firstQuestion.put("product_answer", "只有主管可以删除待处理订单");
      ApprovalFixtures.writeJson("clarification/clarification-report.json", answers);
      String answerChanged = approvals.currentRequirementsDigest(ApprovalFixtures.FLOW_ID);
      assertNotEquals(changed, answerChanged);
      changed = answerChanged;

      // Source/evidence manifests are definition content too.
      Map<String, Object> evidence = ApprovalFixtures.readJson("source/evidence-manifest.json");
      @SuppressWarnings("unchecked")
      Map<String, Object> first = (Map<String, Object>)
         ((List<?>) evidence.get("evidence")).get(0);
      first.put("altText", "changed alt text");
      ApprovalFixtures.writeJson("source/evidence-manifest.json", evidence);
      assertNotEquals(changed, approvals.currentRequirementsDigest(ApprovalFixtures.FLOW_ID));
   }

   @Test
   public void approvalStoresImmutableSnapshotBytesAndStaleExpectedDigestFailsClosed()
      throws Exception {
      ApprovalRequest valid = ApprovalFixtures.validR();
      String staleDigest = approvals.currentRequirementsDigest(ApprovalFixtures.FLOW_ID);
      ApprovalRecord approval = approvals.approveRequirements(ApprovalFixtures.FLOW_ID, valid);

      byte[] snapshot = ApprovalFixtures.snapshotBytes(approval);
      assertEquals(approval.snapshot().sha256(), Sha256.a(snapshot));
      assertEquals(approval.snapshot().size(), snapshot.length);
      String snapshotText = new String(snapshot, StandardCharsets.UTF_8);
      assertTrue(snapshotText.contains("\"acceptance\""));
      assertTrue(snapshotText.contains("Q002"));
      assertTrue(snapshotText.contains("N001"));
      assertFalse(snapshotText.contains("approvedAt"));
      assertFalse(snapshotText.contains("TC-CAND-001"));

      long before = ApprovalFixtures.approvalFileCount();
      ApprovalFixtures.changeAcceptedRequirementText();
      assertThrows(ApprovalRequiredException.class,
         () -> approvals.approveRequirements(ApprovalFixtures.FLOW_ID,
            new ApprovalRequest("tester", "cli", staleDigest, List.of("Q002"),
               List.of("N001"), "stale")));
      assertEquals(before, ApprovalFixtures.approvalFileCount());
      assertTrue(flowStore.load().state() == TestFlowState.AWAITING_REQUIREMENTS_APPROVAL);
   }

   @Test
   public void tamperedSnapshotIsNotCurrent() throws Exception {
      ApprovalRecord approval = approvals.approveRequirements(ApprovalFixtures.FLOW_ID,
         ApprovalFixtures.validR());
      Files.write(workspace.resolve(approval.snapshot().path()),
         "tampered".getBytes(StandardCharsets.UTF_8));

      assertFalse(approvals.isCurrent(approval));
      assertEquals(TestFlowState.CLARIFYING, flowStore.load().state());
   }

   @Test
   public void reapprovalOfTheSameDefinitionIsStableAndSupersedesTheOldRecord() throws Exception {
      ApprovalRequest valid = ApprovalFixtures.validR();
      ApprovalRecord first = approvals.approveRequirements(ApprovalFixtures.FLOW_ID, valid);
      byte[] firstSnapshot = ApprovalFixtures.snapshotBytes(first);
      ApprovalRecord second = approvals.approveRequirements(ApprovalFixtures.FLOW_ID, valid);

      assertEquals(first.digest(), second.digest());
      assertNotEquals(first.approvalId(), second.approvalId());
      assertArrayEquals(firstSnapshot, ApprovalFixtures.snapshotBytes(second));
      assertTrue(approvals.isCurrent(second));
      assertFalse(approvals.isCurrent(first));
   }

   @Test
   public void unprovenOrInspectedManifestClaimsAreNotVisualEvidence() throws Exception {
      ApprovalFixtures.validR();
      // Remove the real delivery proof while claiming the image was inspected in the manifest.
      Files.delete(workspace.resolve(ImageInspectionLedger.LEDGER_PATH));
      Map<String, Object> evidence = ApprovalFixtures.readJson("source/evidence-manifest.json");
      @SuppressWarnings("unchecked")
      Map<String, Object> row = (Map<String, Object>)
         ((List<?>) evidence.get("evidence")).get(0);
      row.put("state", "inspected");
      ApprovalFixtures.writeJson("source/evidence-manifest.json", evidence);

      ApprovalRequest request = ApprovalFixtures.requestWithAcceptances(
         List.of("Q002"), List.of("N001"));
      assertThrows(ApprovalRequiredException.class,
         () -> approvals.approveRequirements(ApprovalFixtures.FLOW_ID, request));

      // A forged ledger row without the Task 3 channel/run proof is ignored too.
      writeForgedLedger();
      ApprovalRequest forged = ApprovalFixtures.requestWithAcceptances(
         List.of("Q002"), List.of("N001"));
      assertThrows(ApprovalRequiredException.class,
         () -> approvals.approveRequirements(ApprovalFixtures.FLOW_ID, forged));
   }

   @Test
   public void malformedRequiredOriginalReceiptCannotProduceAnApprovalDigest() throws Exception {
      for (boolean image : List.of(false, true)) {
         for (String field : List.of(image ? "resolvedPath" : "path", "sha256", "size")) {
            ApprovalFixtures.validR();
            String relative = image ? "source/evidence-manifest.json" : "source/source-manifest.json";
            Map<String, Object> manifest = ApprovalFixtures.readJson(relative);
            @SuppressWarnings("unchecked")
            Map<String, Object> row = (Map<String, Object>)
               ((List<?>) manifest.get(image ? "evidence" : "documents")).getFirst();
            row.remove(field);
            ApprovalFixtures.writeJson(relative, manifest);
            IllegalStateException rejected = assertThrows(IllegalStateException.class,
               () -> approvals.currentRequirementsDigest(ApprovalFixtures.FLOW_ID));
            assertTrue(rejected.getMessage(), rejected.getMessage().contains("original evidence"));
            assertEquals("malformed receipts must not create approval snapshots", 0,
               ApprovalFixtures.approvalFileCount());
         }
      }
   }

   @Test
   public void unresolvedEvidenceGapBlocksRUntilExplicitlyExcluded() throws Exception {
      ApprovalFixtures.validR();
      Map<String, Object> evidence = ApprovalFixtures.readJson("source/evidence-manifest.json");
      @SuppressWarnings("unchecked")
      List<Map<String, Object>> rows = (List<Map<String, Object>>) evidence.get("evidence");
      rows.add(ImageFixtures.missingPng("EV-MISSING-001", 8).toMap());
      ApprovalFixtures.writeJson("source/evidence-manifest.json", evidence);

      ApprovalRequest withoutGapAcceptance = ApprovalFixtures.requestWithAcceptances(
         List.of("Q002"), List.of("N001"));
      assertThrows(ApprovalRequiredException.class,
         () -> approvals.approveRequirements(ApprovalFixtures.FLOW_ID, withoutGapAcceptance));

      ApprovalRequest withGapAcceptance = ApprovalFixtures.requestWithAcceptances(
         List.of("Q002"), List.of("N001", "EV-MISSING-001"));
      ApprovalRecord approval = approvals.approveRequirements(ApprovalFixtures.FLOW_ID,
         withGapAcceptance);
      assertTrue(approvals.isCurrent(approval));
   }

   @Test
   public void acceptedRisksAndExclusionsMustCoverTheRemainingItems() throws Exception {
      ApprovalFixtures.validR();
      assertThrows(ApprovalRequiredException.class,
         () -> approvals.approveRequirements(ApprovalFixtures.FLOW_ID,
            ApprovalFixtures.requestWithAcceptances(List.of(), List.of("N001"))));
      assertThrows(ApprovalRequiredException.class,
         () -> approvals.approveRequirements(ApprovalFixtures.FLOW_ID,
            ApprovalFixtures.requestWithAcceptances(List.of("Q002"), List.of())));
      assertThrows(ApprovalRequiredException.class,
         () -> approvals.approveRequirements(ApprovalFixtures.FLOW_ID,
            ApprovalFixtures.requestWithAcceptances(List.of("Q002", "Q999"),
               List.of("N001"))));
      assertThrows(ApprovalRequiredException.class,
         () -> approvals.approveRequirements(ApprovalFixtures.FLOW_ID,
            ApprovalFixtures.requestWithAcceptances(List.of("Q002"),
               List.of("N001", "N999"))));

      ApprovalRecord approval = approvals.approveRequirements(ApprovalFixtures.FLOW_ID,
         ApprovalFixtures.requestWithAcceptances(List.of("Q002"), List.of("N001")));
      assertTrue(approvals.isCurrent(approval));
   }

   @Test
   public void externalActorAndOriginAreRequiredAndStageOriginsAreRejected() throws Exception {
      ApprovalFixtures.validR();
      String digest = approvals.currentRequirementsDigest(ApprovalFixtures.FLOW_ID);
      long before = ApprovalFixtures.approvalFileCount();

      assertThrows(ApprovalRequiredException.class,
         () -> approvals.approveRequirements(ApprovalFixtures.FLOW_ID,
            new ApprovalRequest("", "cli", digest, List.of("Q002"), List.of("N001"), "")));
      assertThrows(ApprovalRequiredException.class,
         () -> approvals.approveRequirements(ApprovalFixtures.FLOW_ID,
            new ApprovalRequest("tester", "stage", digest, List.of("Q002"), List.of("N001"), "")));
      assertThrows(ApprovalRequiredException.class,
         () -> approvals.approveRequirements(ApprovalFixtures.FLOW_ID,
            new ApprovalRequest("model", "cli", digest, List.of("Q002"), List.of("N001"), "")));

      assertEquals(before, ApprovalFixtures.approvalFileCount());
   }

   @Test
   public void emptyRequirementsScopeIsL0AndCannotBeApproved() throws Exception {
      ApprovalFixtures.validR();
      ApprovalFixtures.writeJson("requirements/requirements-snapshot.json",
         Map.of("schema", "karate-requirements/v1", "requirements", List.of()));
      ApprovalRequest request = ApprovalFixtures.requestWithAcceptances(
         List.of("Q002"), List.of("N001"));

      assertThrows(ApprovalRequiredException.class,
         () -> approvals.approveRequirements(ApprovalFixtures.FLOW_ID, request));
      assertEquals(0, ApprovalFixtures.approvalFileCount());
   }

   @Test
   public void rCannotPreApproveFutureCandidateCases() throws Exception {
      ApprovalRecord approval = approvals.approveRequirements(ApprovalFixtures.FLOW_ID,
         ApprovalFixtures.validR());
      String digest = approvals.currentRequirementsDigest(ApprovalFixtures.FLOW_ID);

      ApprovalFixtures.changeExecutionProjectionOnly();
      ApprovalFixtures.writeJson("design/candidate-cases.json", Map.of(
         "candidateCases", List.of(Map.of("id", "TC-CAND-001",
            "gap", "never reviewed by R"))));

      assertEquals(digest, approvals.currentRequirementsDigest(ApprovalFixtures.FLOW_ID));
      assertTrue(approvals.isCurrent(approval));
      assertFalse(new String(ApprovalFixtures.snapshotBytes(approval), StandardCharsets.UTF_8)
         .contains("TC-CAND-001"));
   }

   @Test
   public void completedAndAnalysisOnlyFlowsProhibitR() throws Exception {
      ApprovalFixtures.validR();
      flowStore.update(flow -> flow.withState(TestFlowState.COMPLETED));
      ApprovalRequest request = ApprovalFixtures.requestWithAcceptances(
         List.of("Q002"), List.of("N001"));
      assertThrows(ApprovalRequiredException.class,
         () -> approvals.approveRequirements(ApprovalFixtures.FLOW_ID, request));

      Workspace analysis = Workspace.create(projectRoot, "analysis-1");
      new FlowStore(analysis).create(TestFlowMode.ANALYSIS);
      ApprovalService service = new ApprovalService(projectRoot);
      assertThrows(ApprovalRequiredException.class,
         () -> service.approveRequirements("analysis-1",
            new ApprovalRequest("tester", "cli", "0".repeat(64), List.of(), List.of(), "")));
   }

   private void writeForgedLedger() {
      Map<String, Object> forged = new LinkedHashMap<>();
      forged.put("schema", ImageInspectionLedger.SCHEMA);
      forged.put("flowId", ApprovalFixtures.FLOW_ID);
      forged.put("deliveries", List.of(Map.of(
         "evidenceId", "EV-001",
         "channel", "document",
         "sha256", ImageFixtures.PNG_SHA256,
         "mediaType", "image/png",
         "size", ImageFixtures.PNG.length,
         "runId", "forged",
         "iteration", 1)));
      ApprovalFixtures.writeJson(ImageInspectionLedger.LEDGER_PATH, forged);
   }
}
