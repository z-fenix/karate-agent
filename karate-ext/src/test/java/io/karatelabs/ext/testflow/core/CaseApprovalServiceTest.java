package io.karatelabs.ext.testflow.core;

import io.karatelabs.common.Json;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.design.CaseAudit;
import io.karatelabs.ext.testflow.design.CaseRevisionService;
import io.karatelabs.ext.testflow.design.DesignFixtures;
import io.karatelabs.ext.testflow.design.RevisionRequest;
import io.karatelabs.ext.testflow.design.RevisionResult;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * External T gate, proposal digest preview, authorized revision and T invalidation.
 */
public class CaseApprovalServiceTest {

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   @Test
   public void caseApprovalIncludesActualCandidatesAndExpiresWhenGapChanges() throws Exception {
      Path root = temp.newFolder("t-gap").toPath();
      DesignFixtures.installCaseReview(root);
      ApprovalService approvals = DesignFixtures.approvals();
      TestFlowService flow = new TestFlowService(root);

      ApprovalRecord approval = approvals.approveCases(DesignFixtures.FLOW_ID,
         ApprovalFixtures.validT());

      assertEquals(ApprovalRecord.KIND_CASES, approval.kind());
      assertEquals(TestFlowState.AWAITING_CASE_APPROVAL,
         new FlowStore(DesignFixtures.workspace()).load().state());

      DesignFixtures.changeCandidateGap("TC-CAND-001", "new missing rule");
      assertFalse(approvals.isCurrent(approval));
      assertThrows(StaleApprovalException.class, () -> flow.resume(DesignFixtures.FLOW_ID));
      assertEquals(TestFlowState.AUDITING,
         new FlowStore(DesignFixtures.workspace()).load().state());
   }

   @Test
   public void proposalDigestPreviewHasNoSideEffectsAndTracksSelectionAndPolicy() throws Exception {
      Path root = temp.newFolder("preview").toPath();
      DesignFixtures.installCaseReview(root);
      ApprovalService approvals = DesignFixtures.approvals();
      CaseApprovalRequest.ExecutionPolicy policy = ApprovalFixtures.validPolicy();
      List<String> selected = ApprovalFixtures.selectedFormalIds(DesignFixtures.workspace());

      long filesBefore = approvalFileCount(DesignFixtures.workspace());
      long versionBefore = new FlowStore(DesignFixtures.workspace()).load().version();
      String digest = approvals.currentCasesDigest(DesignFixtures.FLOW_ID, selected, policy);

      assertNotNull(digest);
      assertEquals("preview must not write an approval", filesBefore,
         approvalFileCount(DesignFixtures.workspace()));
      assertEquals("preview must not advance the flow", versionBefore,
         new FlowStore(DesignFixtures.workspace()).load().version());

      String otherPolicy = approvals.currentCasesDigest(DesignFixtures.FLOW_ID, selected,
         policy.withMaxRetries(3));
      assertNotEquals(digest, otherPolicy);

      String otherSelection = approvals.currentCasesDigest(DesignFixtures.FLOW_ID,
         List.of(selected.get(0)), policy);
      assertNotEquals(digest, otherSelection);
   }

   @Test
   public void staleExpectedDigestIsRejectedBeforeWritingAnApproval() throws Exception {
      Path root = temp.newFolder("stale").toPath();
      DesignFixtures.installCaseReview(root);
      ApprovalService approvals = DesignFixtures.approvals();
      CaseApprovalRequest valid = ApprovalFixtures.validT();
      long files = approvalFileCount(DesignFixtures.workspace());

      DesignFixtures.changeCandidateGap("TC-CAND-001", "changed after review");
      assertThrows(StaleApprovalException.class, () -> approvals.approveCases(
         DesignFixtures.FLOW_ID, valid));
      assertEquals(files, approvalFileCount(DesignFixtures.workspace()));
   }

   @Test
   public void allNonBlockingFindingsAndActualCandidateGapsMustBeExplicitlyAccepted()
      throws Exception {
      Path root = temp.newFolder("acceptances").toPath();
      DesignFixtures.installCaseReview(root);
      ApprovalService approvals = DesignFixtures.approvals();
      CaseApprovalRequest valid = ApprovalFixtures.validT();

      assertThrows(ApprovalRequiredException.class, () -> approvals.approveCases(
         DesignFixtures.FLOW_ID, valid.withAcceptedAuditFindingIds(List.of())));
      assertThrows(ApprovalRequiredException.class, () -> approvals.approveCases(
         DesignFixtures.FLOW_ID, valid.withAcceptedCandidateCaseIds(List.of())));
   }

   @Test
   public void emptySelectedFormalSetCannotBeApprovedOrEnterAuthoring() throws Exception {
      Path root = temp.newFolder("empty-selection").toPath();
      DesignFixtures.installCaseReview(root);
      ApprovalService approvals = DesignFixtures.approvals();
      CaseApprovalRequest valid = ApprovalFixtures.validT();

      assertThrows(ApprovalRequiredException.class, () -> approvals.approveCases(
         DesignFixtures.FLOW_ID, valid.withSelectedCaseIds(List.of())));
      assertThrows(ApprovalRequiredException.class, () -> approvals.currentCasesDigest(
         DesignFixtures.FLOW_ID, List.of(), valid.executionPolicy()));
      assertEquals(0, caseApprovalFileCount(DesignFixtures.workspace()));
   }

   @Test
   public void executionProjectionChangesDoNotInvalidateTButCaseDefinitionChangesDo()
      throws Exception {
      Path root = temp.newFolder("projection").toPath();
      DesignFixtures.installCaseReview(root);
      ApprovalService approvals = DesignFixtures.approvals();
      ApprovalRecord approval = approvals.approveCases(DesignFixtures.FLOW_ID,
         ApprovalFixtures.validT());
      String digest = approval.digest();

      DesignFixtures.changeExecutionResult("TC-FORMAL-001", "通过");
      DesignFixtures.changeAutomationStatus("TC-FORMAL-001", "verified");
      assertTrue(approvals.isCurrent(approval));
      assertEquals(digest, approvals.currentCasesDigest(DesignFixtures.FLOW_ID,
         ApprovalFixtures.selectedFormalIds(DesignFixtures.workspace()),
         ApprovalFixtures.validPolicy()));

      DesignFixtures.changeCandidateGap("TC-CAND-001", "definition changed");
      assertFalse(approvals.isCurrent(approval));
   }

   @Test
   public void postAuthoringTInvalidationReturnsToAuditingButExecutionProjectionDoesNot()
      throws Exception {
      Path root = temp.newFolder("post-authoring").toPath();
      DesignFixtures.installCaseReview(root);
      ApprovalService approvals = DesignFixtures.approvals();
      ApprovalRecord approval = approvals.approveCases(DesignFixtures.FLOW_ID,
         ApprovalFixtures.validT());
      TestFlowService flow = new TestFlowService(root);
      assertEquals(TestFlowState.AUTHORING, flow.resume(DesignFixtures.FLOW_ID).state());

      DesignFixtures.changeExecutionResult("TC-FORMAL-001", "不通过");
      assertEquals(TestFlowState.AUTHORING, flow.resume(DesignFixtures.FLOW_ID).state());
      assertTrue(approvals.isCurrent(approval));

      DesignFixtures.changeCandidateGap("TC-CAND-001", "definition changed after authoring");
      assertThrows(StaleApprovalException.class, () -> flow.resume(DesignFixtures.FLOW_ID));
      assertEquals(TestFlowState.AUDITING,
         new FlowStore(DesignFixtures.workspace()).load().state());
   }

   @Test
   public void authorizedRevisionRecordsAuthorityMappingsAndRetainsSourceLinks() throws Exception {
      Path root = temp.newFolder("revision").toPath();
      DesignFixtures.installCaseReviewForReview(root);
      ApprovalService approvals = DesignFixtures.approvals();
      CaseRevisionService revisions = new CaseRevisionService();
      String expected = CaseRevisionService.definitionDigest(DesignFixtures.workspace());

      RevisionResult result = revisions.revise(DesignFixtures.validRenameRequest());

      assertEquals(TestFlowState.AUDITING, result.state());
      assertEquals(expected, result.previousDigest());
      assertNotEquals(expected, result.canonicalDigest());
      assertEquals("TC-FORMAL-003", result.mappings().get(0).newCaseId());

      Map<String, Object> revisionFile = DesignFixtures.readJson("design/case-revisions.json");
      assertEquals("tester", revisionFile.get("actor"));
      assertEquals("cli", revisionFile.get("origin"));
      assertEquals(expected, revisionFile.get("previousDigest"));
      assertEquals(result.canonicalDigest(), revisionFile.get("canonicalDigest"));
      Map<String, Object> mapping = firstMap(revisionFile.get("mappings"));
      assertEquals("TC-FORMAL-001", mapping.get("oldCaseId"));
      assertEquals("TC-FORMAL-003", mapping.get("newCaseId"));

      Map<String, Object> canonical = DesignFixtures.readJson("design/canonical-cases.json");
      List<String> ids = caseIds(canonical);
      assertTrue(ids.contains("TC-FORMAL-003"));
      assertFalse("the replaced ID must not remain duplicated", ids.contains("TC-FORMAL-001"));
      @SuppressWarnings("unchecked")
      Map<String, Object> replacement = (Map<String, Object>) ((List<?>) canonical.get("cases"))
         .get(0);
      @SuppressWarnings("unchecked")
      Map<String, Object> metadata = (Map<String, Object>) replacement.get("metadata");
      assertFalse(((List<?>) metadata.get("sourceCitations")).isEmpty());
      assertEquals(CaseAudit.ADMISSIBLE, result.audit().admission());
      assertTrue(Files.isRegularFile(DesignFixtures.workspace().resolve("design/case-audit.json")));
   }

   @Test
   public void revisionRejectsInternalCallersDuplicateReplacementsAndLostSourceLinks()
      throws Exception {
      Path root = temp.newFolder("revision-rejections").toPath();
      DesignFixtures.installCaseReviewForReview(root);
      CaseRevisionService revisions = new CaseRevisionService();

      RevisionRequest stageOrigin = DesignFixtures.validRenameRequest().withActorOrigin(
         "stage", "stage");
      assertThrows(ApprovalRequiredException.class, () -> revisions.revise(stageOrigin));

      assertThrows(IllegalArgumentException.class,
         () -> revisions.revise(DesignFixtures.duplicateReplacementRequest()));
      assertThrows(ApprovalRequiredException.class,
         () -> revisions.revise(DesignFixtures.dropSourceLinksRequest()));
   }

   @Test
   public void insufficientEvidenceAuditRoutesTheFlowToClarifying() throws Exception {
      Path root = temp.newFolder("insufficient").toPath();
      DesignFixtures.installL0Auditing(root);
      TestFlowService flow = new TestFlowService(root);

      TestFlowService.Status status = flow.resume(DesignFixtures.FLOW_ID);

      assertEquals(TestFlowState.CLARIFYING, status.state());
      assertEquals(CaseAudit.INSUFFICIENT, status.caseAuditAdmission());
   }

   @Test
   public void reviewReadyHandoffIsValidatedButIsNotAnApproval() throws Exception {
      Path root = temp.newFolder("review-handoff").toPath();
      DesignFixtures.installCaseReviewForReview(root);
      TestFlowService flow = new TestFlowService(root);

      assertEquals(TestFlowState.AWAITING_CASE_APPROVAL,
         flow.resume(DesignFixtures.FLOW_ID).state());
      assertEquals("the review handoff must not create a T approval",
         0, caseApprovalFileCount(DesignFixtures.workspace()));
      assertThrows(ApprovalRequiredException.class,
         () -> flow.resume(DesignFixtures.FLOW_ID));
   }

   @Test
   public void approvedRecordBindsTheExactSelectionAndExecutionPolicy() throws Exception {
      Path root = temp.newFolder("selection").toPath();
      DesignFixtures.installCaseReview(root);
      ApprovalService approvals = DesignFixtures.approvals();
      CaseApprovalRequest request = ApprovalFixtures.validT();

      ApprovalRecord approval = approvals.approveCases(DesignFixtures.FLOW_ID, request);

      Map<String, Object> record = read(DesignFixtures.workspace()
         .resolve("approvals/cases-" + approval.approvalId() + ".json"));
      assertEquals(request.selectedCaseIds(), record.get("selectedCaseIds"));
      Map<String, Object> policy = asMap(record.get("executionPolicy"));
      assertEquals(request.executionPolicy().targetEnvironment(),
         policy.get("targetEnvironment"));
      assertEquals(request.executionPolicy().allowedHosts(), policy.get("allowedHosts"));
      assertEquals(request.executionPolicy().allowedWriteCaseIds(),
         policy.get("allowedWriteCaseIds"));
      assertEquals(request.executionPolicy().maxRetries(),
         ((Number) policy.get("maxRetries")).intValue());
      assertEquals(request.acceptedAuditFindingIds(), record.get("acceptedAuditFindingIds"));
      assertEquals(request.acceptedCandidateCaseIds(), record.get("acceptedCandidateCaseIds"));
   }

   private static long approvalFileCount(Workspace workspace) {
      Path directory = workspace.resolve("approvals");
      if (!Files.isDirectory(directory)) {
         return 0;
      }
      try (var stream = Files.list(directory)) {
         return stream.filter(Files::isRegularFile).count();
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static long caseApprovalFileCount(Workspace workspace) {
      Path directory = workspace.resolve("approvals");
      if (!Files.isDirectory(directory)) {
         return 0;
      }
      try (var stream = Files.list(directory)) {
         return stream.filter(Files::isRegularFile)
            .filter(path -> path.getFileName().toString().startsWith("cases-"))
            .count();
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static List<String> caseIds(Map<String, Object> document) {
      List<String> ids = new ArrayList<>();
      for (Object element : (List<?>) document.get("cases")) {
         Map<String, Object> value = asMap(element);
         ids.add(String.valueOf(value.get("caseId")));
      }
      return ids;
   }

   private static Map<String, Object> firstMap(Object value) {
      return asMap(((List<?>) value).get(0));
   }

   private static Map<String, Object> read(Path path) {
      try {
         return asMap(Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8)));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> asMap(Object value) {
      assertTrue("expected an object but was " + value, value instanceof Map);
      return (Map<String, Object>) value;
   }
}
