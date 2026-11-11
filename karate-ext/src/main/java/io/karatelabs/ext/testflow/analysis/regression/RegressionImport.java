package io.karatelabs.ext.testflow.analysis.regression;

import java.util.List;
import java.util.Objects;

/**
 * The result of importing one digest-bound standalone regression scope into a main flow.
 *
 * <p>Import never executes automation and never produces a business test verdict or release
 * decision. After a merge the flow is back at {@code AUDITING} and both Audit and the external T
 * approval are required before any authoring/execution.</p>
 */
public record RegressionImport(
   String flowId,
   String analysisId,
   String reportDigest,
   String scopeDigest,
   String changeDigest,
   List<String> mergedCaseIds,
   List<String> addedCaseIds,
   boolean scopeChanged,
   boolean caseApprovalInvalidated,
   String state,
   boolean requiresAudit,
   boolean requiresCaseApproval,
   boolean executed,
   String businessTestVerdict
) {

   public RegressionImport {
      Objects.requireNonNull(flowId, "flowId");
      Objects.requireNonNull(analysisId, "analysisId");
      Objects.requireNonNull(reportDigest, "reportDigest");
      Objects.requireNonNull(scopeDigest, "scopeDigest");
      Objects.requireNonNull(changeDigest, "changeDigest");
      mergedCaseIds = mergedCaseIds == null ? List.of() : List.copyOf(mergedCaseIds);
      addedCaseIds = addedCaseIds == null ? List.of() : List.copyOf(addedCaseIds);
      Objects.requireNonNull(state, "state");
      if (executed) {
         throw new IllegalArgumentException(
            "a regression scope import never starts automation or a formal run");
      }
      if (businessTestVerdict != null) {
         throw new IllegalArgumentException(
            "a regression scope import never produces a business test verdict");
      }
   }

   /**
    * True only when an actual execution/automation was started. Import never executes, so this is
    * always {@code false}; the alias keeps callers explicit about the new-scope guarantee.
    */
   public boolean executedNewScope() {
      return executed;
   }

   /** The resulting main-flow state ({@code AUDITING}) as an explicit string. */
   public String resultingState() {
      return state;
   }
}
