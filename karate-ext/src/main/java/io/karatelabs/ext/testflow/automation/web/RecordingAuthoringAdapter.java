package io.karatelabs.ext.testflow.automation.web;

import io.karatelabs.ext.testflow.automation.AuthoringContext;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.Workspace;
import java.util.Objects;

/**
 * Validates that a recording is a trusted stopped recording bound to the approved flow/case/digest
 * and policy.
 *
 * <p>The default catalog ({@link RunStoreRecordingCatalog}) reads only the reserved product run
 * store and the recording flow's own marker. There is no public self-binding seam: a
 * caller-authored transcript/meta pair without the recording-stop marker is rejected.</p>
 */
public final class RecordingAuthoringAdapter {

   private final Workspace workspace;
   private final String flowId;
   private final String caseId;
   private final String approvedCaseDigest;
   private final String approvedTarget;
   private final CaseApprovalRequest.ExecutionPolicy policy;
   private final RecordingCatalog catalog;

   public RecordingAuthoringAdapter(Workspace workspace, String flowId, String caseId,
                                    String approvedCaseDigest, String approvedTarget,
                                    CaseApprovalRequest.ExecutionPolicy policy,
                                    RecordingCatalog catalog) {
      this.workspace = Objects.requireNonNull(workspace, "workspace");
      this.flowId = Objects.requireNonNull(flowId, "flowId");
      this.caseId = Objects.requireNonNull(caseId, "caseId");
      this.approvedCaseDigest = Objects.requireNonNull(approvedCaseDigest, "approvedCaseDigest");
      this.approvedTarget = Objects.requireNonNull(approvedTarget, "approvedTarget");
      this.policy = Objects.requireNonNull(policy, "policy");
      this.catalog = Objects.requireNonNull(catalog, "catalog");
   }

   public static RecordingAuthoringAdapter of(AuthoringContext context) {
      Workspace workspace = context.workspace();
      return new RecordingAuthoringAdapter(workspace, workspace.flowId(),
         context.testCase().caseId(), context.approvedCaseDigest(),
         context.testCase().metadataText("target"), context.executionPolicy(),
         new RunStoreRecordingCatalog(workspace, workspace.flowId(),
            context.testCase().caseId(), context.approvedCaseDigest(),
            context.testCase().metadataText("target"), context.executionPolicy()));
   }

   /**
    * True only for a stopped recording returned by the trusted catalog whose flow, case, approved
    * digest, target, provider, action count and stable locators satisfy the current approved
    * case/policy. Never throws.
    */
   public boolean canAuthor(String recordingRunId) {
      try {
         RecordingCatalog.RecordingEvidence evidence = catalog.find(recordingRunId).orElse(null);
         return evidence != null
            && workspace.flowId().equals(evidence.flowId())
            && flowId.equals(evidence.flowId())
            && caseId.equals(evidence.caseId())
            && approvedCaseDigest.equals(evidence.approvedCaseDigest())
            && approvedTarget.equals(evidence.target())
            && ("cdp".equalsIgnoreCase(evidence.provider())
               || "w3c".equalsIgnoreCase(evidence.provider()))
            && evidence.replayableActions() > 0
            && evidence.stableLocators() > 0;
      } catch (RuntimeException e) {
         return false;
      }
   }
}
