package io.karatelabs.ext.testflow.design;

import io.karatelabs.ext.testflow.core.TestFlowState;
import java.util.List;

/**
 * Result of one authorized revision: the recorded old-to-new mappings, the fresh definition
 * digest, the rerun audit and the state the flow was returned to ({@code AUDITING}, or
 * {@code CLARIFYING} when the evidence is insufficient).
 */
public record RevisionResult(
   String revisionId,
   String flowId,
   String previousDigest,
   String canonicalDigest,
   String auditDigest,
   List<Mapping> mappings,
   CaseAudit audit,
   TestFlowState state
) {

   public RevisionResult {
      mappings = List.copyOf(mappings == null ? List.of() : mappings);
   }

   public record Mapping(String oldCaseId, String newCaseId, String changeReason) {
   }
}
