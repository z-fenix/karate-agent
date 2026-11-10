package io.karatelabs.ext.testflow.automation;

import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Authorization context for authoring one approved case.
 *
 * <p>It carries the flow workspace, the exact current case ({@code T}) approval record, the
 * approved selected ids and execution policy, the case being authored and that case's approved
 * definition digest. Routing only chose an eligible channel; a channel must still revalidate this
 * context (including approval freshness against the workspace) before writing source, running
 * verification or calling any formal gateway.</p>
 */
public record AuthoringContext(
   Workspace workspace,
   ApprovalRecord approval,
   List<String> selectedCaseIds,
   CaseApprovalRequest.ExecutionPolicy executionPolicy,
   CanonicalCase testCase,
   String approvedCaseDigest,
   ChannelContext channelContext
) {

   public AuthoringContext {
      Objects.requireNonNull(workspace, "workspace");
      Objects.requireNonNull(approval, "approval");
      Objects.requireNonNull(executionPolicy, "executionPolicy");
      Objects.requireNonNull(testCase, "testCase");
      Objects.requireNonNull(channelContext, "channelContext");
      if (!ApprovalRecord.KIND_CASES.equals(approval.kind())) {
         throw new IllegalArgumentException(
            "authoring requires the exact case (T) approval, not " + approval.kind());
      }

      List<String> ids = new ArrayList<>(
         Objects.requireNonNull(selectedCaseIds, "selectedCaseIds"));
      Set<String> unique = new LinkedHashSet<>();
      for (String id : ids) {
         if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("selectedCaseIds must not contain blank ids");
         }
         if (!unique.add(id)) {
            throw new IllegalArgumentException("selectedCaseIds must be unique: " + id);
         }
      }
      selectedCaseIds = List.copyOf(ids);

      if (!unique.contains(testCase.caseId())) {
         throw new IllegalArgumentException(
            "the authored case is not in the approved T selection: " + testCase.caseId());
      }
      if (!testCase.formal()) {
         throw new IllegalArgumentException(
            "only approved formal cases can be authored: " + testCase.caseId());
      }
      Object automationCandidate = testCase.metadataMap("automation").get("candidate");
      if ("no".equals(automationCandidate) || "blocked".equals(automationCandidate)) {
         throw new IllegalArgumentException("automation.candidate=" + automationCandidate
            + " cannot be authored: " + testCase.caseId());
      }
      String expectedDigest = AutomationManifest.caseDigest(testCase);
      if (!expectedDigest.equals(approvedCaseDigest)) {
         throw new IllegalArgumentException(
            "approvedCaseDigest does not match the approved case definition");
      }
   }
}
