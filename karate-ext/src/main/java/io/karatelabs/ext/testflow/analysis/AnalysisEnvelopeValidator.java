package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Deterministic validation of the common analysis envelope.
 *
 * <p>It never executes, resolves or promotes anything. It only reports contract violations so a
 * malformed or over-claiming analysis is blocked before a complete-looking report is published.</p>
 */
public final class AnalysisEnvelopeValidator {

   public List<ValidationIssue> validate(AnalysisEnvelope envelope) {
      return validate(envelope, false);
   }

   /**
    * Validates the common envelope. {@code allowMissingBugTargets} is honored only for a Bug
    * workflow's incomplete partial report, whose required environment/version inputs are absent;
    * null is allowed there, while blank strings are never accepted. Complete Bug reports and all
    * other workflows keep the exact nonblank target requirements.
    */
   public List<ValidationIssue> validate(AnalysisEnvelope envelope,
                                         boolean allowMissingBugTargets) {
      return validate(envelope, allowMissingBugTargets, false);
   }

   /**
    * Controlled Prompt main-flow reports are {@code user_supplied} analyses whose exact R/T
    * approval references are verified by {@code PromptTestService}. They may carry those refs, but
    * still must not invent a formal run or case association. Standalone Prompt analyze keeps the
    * strict approval-null rule through {@link #validate(AnalysisEnvelope, boolean)}.
    */
   public List<ValidationIssue> validatePromptMainFlow(AnalysisEnvelope envelope) {
      return validate(envelope, false, true);
   }

   private List<ValidationIssue> validate(AnalysisEnvelope envelope,
                                          boolean allowMissingBugTargets,
                                          boolean allowPromptApprovalRefs) {
      List<ValidationIssue> issues = new ArrayList<>();
      if (envelope == null) {
         issues.add(ValidationIssue.of("envelope.required", "an analysis envelope is required"));
         return List.copyOf(issues);
      }
      if (envelope.workflow() == null) {
         issues.add(ValidationIssue.of("workflow.missing",
            "the envelope must select exactly one workflow kind"));
      }
      if (blank(envelope.workflowVersion())) {
         issues.add(ValidationIssue.of("workflow.version.missing",
            "the envelope must carry the workflow version"));
      }
      boolean targetAllowance = allowMissingBugTargets
         && envelope.workflow() == AnalysisKind.BUG;
      validateTarget(envelope.environment(), "environment",
         targetAllowance, issues);
      validateTarget(envelope.version(), "version", targetAllowance, issues);
      validateTrigger(envelope, issues, allowPromptApprovalRefs);
      validateEvidence(envelope, issues);
      validateLibraries(envelope, issues);
      validateCases(envelope, issues);
      validateReview(envelope, issues);
      return List.copyOf(issues);
   }

   private void validateTarget(String value, String name, boolean allowMissing,
                               List<ValidationIssue> issues) {
      if (blank(value) && !allowMissing) {
         issues.add(ValidationIssue.of("analysis." + name + ".missing",
            "the envelope must record the " + (name.equals("environment")
               ? "environment" : "product/build version")));
      } else if (value != null && value.isBlank()) {
         // A present but blank value is never a valid target, even for the partial Bug report.
         issues.add(ValidationIssue.of("analysis." + name + ".missing",
            "the envelope must record the " + (name.equals("environment")
               ? "environment" : "product/build version")));
      }
   }

   private void validateTrigger(AnalysisEnvelope envelope, List<ValidationIssue> issues,
                                boolean allowPromptApprovalRefs) {
      String trigger = envelope.triggerOrigin();
      if (!AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(trigger)
         && !AnalysisEnvelope.TRIGGER_USER_SUPPLIED.equals(trigger)) {
         issues.add(ValidationIssue.of("trigger.origin.invalid",
            "triggerOrigin must be formal_run or user_supplied, not " + trigger));
      }
      if (AnalysisEnvelope.TRIGGER_FORMAL_RUN.equals(trigger) && blank(envelope.runId())) {
         issues.add(ValidationIssue.of("formal.runId.missing",
            "a formal_run analysis must be bound to the exact formal run"));
      }
      if (envelope.workflow() == AnalysisKind.PROMPT
         && !AnalysisEnvelope.TRIGGER_USER_SUPPLIED.equals(trigger)) {
         issues.add(ValidationIssue.of("prompt.trigger.invalid",
            "a Prompt analysis must use triggerOrigin=user_supplied"));
      }
      boolean promptMainFlow = allowPromptApprovalRefs
         && envelope.workflow() == AnalysisKind.PROMPT;
      if (AnalysisEnvelope.TRIGGER_USER_SUPPLIED.equals(trigger) && !promptMainFlow) {
         if (envelope.requirementApprovalRef() != null) {
            issues.add(ValidationIssue.of("standalone.approvalRef.unexpected",
               "a standalone analysis must not invent a requirements approval reference"));
         }
         if (envelope.testApprovalRef() != null) {
            issues.add(ValidationIssue.of("standalone.approvalRef.unexpected",
               "a standalone analysis must not invent a case approval reference"));
         }
         if (envelope.runId() != null) {
            issues.add(ValidationIssue.of("standalone.runId.unexpected",
               "a standalone analysis must not invent a formal run reference"));
         }
         if (!envelope.caseIds().isEmpty()) {
            issues.add(ValidationIssue.of("standalone.caseIds.unexpected",
               "a standalone analysis must not invent case association"));
         }
      }
      if (promptMainFlow) {
         if (envelope.runId() != null) {
            issues.add(ValidationIssue.of("prompt.runId.unexpected",
               "a Prompt main-flow report must not invent a formal run reference"));
         }
         if (!envelope.caseIds().isEmpty()) {
            issues.add(ValidationIssue.of("prompt.caseIds.unexpected",
               "a Prompt main-flow report must not invent business case association"));
         }
      }
      if (!AnalysisEnvelope.VERIFICATION_STATUSES.contains(envelope.verificationStatus())) {
         issues.add(ValidationIssue.of("verification.status.invalid",
            "verificationStatus must be one of "
               + AnalysisEnvelope.VERIFICATION_STATUSES + ", not " + envelope.verificationStatus()));
      }
      if (AnalysisEnvelope.VERIFICATION_OBSERVED.equals(envelope.verificationStatus())
         && envelope.evidenceRefs().isEmpty()) {
         issues.add(ValidationIssue.of("verification.observed.evidence.missing",
            "an observed claim requires at least one evidence ref; empty evidence may only be "
               + "inferred, pending_verification or insufficient_evidence"));
      } else if (AnalysisEnvelope.VERIFICATION_OBSERVED.equals(envelope.verificationStatus())
         && envelope.evidenceRefs().stream().noneMatch(evidence ->
            EvidenceRef.ORIGIN_FORMAL_RUN.equals(evidence.origin())
               || EvidenceRef.ORIGIN_USER_SUPPLIED.equals(evidence.origin()))) {
         issues.add(ValidationIssue.of("verification.observed.current-evidence.missing",
            "an observed claim requires a formal_run or user_supplied evidence ref; "
               + "derived/library hypotheses cannot support observed status"));
      }
   }

   private void validateEvidence(AnalysisEnvelope envelope, List<ValidationIssue> issues) {
      Set<String> refs = new LinkedHashSet<>();
      for (EvidenceRef evidence : envelope.evidenceRefs()) {
         if (evidence == null) {
            issues.add(ValidationIssue.of("evidence.item.missing",
               "evidenceRefs must not contain null items"));
            continue;
         }
         if (!refs.add(evidence.ref())) {
            issues.add(ValidationIssue.of("evidence.ref.duplicate:" + evidence.ref(),
               "evidence refs must be unique: " + evidence.ref()));
         }
         if (!EvidenceRef.ORIGINS.contains(evidence.origin())) {
            issues.add(ValidationIssue.of("evidence.origin.invalid:" + evidence.ref(),
               "evidence origin must be one of " + EvidenceRef.ORIGINS + ", not "
                  + evidence.origin()));
         }
         if (EvidenceRef.ORIGIN_FORMAL_RUN.equals(evidence.origin())
            && blank(evidence.runId())) {
            issues.add(ValidationIssue.of(
               "evidence.formalRun.runId.missing:" + evidence.ref(),
               "formal_run evidence must name its exact run"));
         }
         if (EvidenceRef.ORIGIN_DERIVED.equals(evidence.origin())
            && evidence.parentEvidenceRefs().isEmpty()) {
            issues.add(ValidationIssue.of(
               "evidence.derived.parents.missing:" + evidence.ref(),
               "derived evidence must link its parent evidence refs"));
         }
         if (!EvidenceRef.ORIGIN_DERIVED.equals(evidence.origin())
            && !evidence.parentEvidenceRefs().isEmpty()) {
            issues.add(ValidationIssue.of(
               "evidence.parents.unexpected:" + evidence.ref(),
               "only derived evidence may declare parentEvidenceRefs"));
         }
      }
      for (EvidenceRef evidence : envelope.evidenceRefs()) {
         if (evidence == null) {
            continue;
         }
         for (String parent : evidence.parentEvidenceRefs()) {
            if (!refs.contains(parent)) {
               issues.add(ValidationIssue.of(
                  "evidence.parent.unknown:" + evidence.ref() + ":" + parent,
                  "parent evidence is not part of this envelope: " + parent));
            }
         }
      }
   }

   private void validateLibraries(AnalysisEnvelope envelope, List<ValidationIssue> issues) {
      int index = 0;
      for (AnalysisEnvelope.LibraryMatch match : envelope.libraryMatches()) {
         if (match == null) {
            issues.add(ValidationIssue.of("library.item.missing",
               "libraryMatches must not contain null items"));
            index++;
            continue;
         }
         if (blank(match.libraryId())) {
            issues.add(ValidationIssue.of("library.id.missing:" + index,
               "a library match must record its rule/asset ID"));
         }
         if (blank(match.libraryVersion())) {
            issues.add(ValidationIssue.of("library.version.missing:" + index,
               "a library match must record the exact library version"));
         }
         if (blank(match.matchedEvidenceRef())) {
            issues.add(ValidationIssue.of("library.evidence.missing:" + index,
               "a library match must point at the evidence it matched"));
         } else if (envelope.evidence(match.matchedEvidenceRef()) == null) {
            issues.add(ValidationIssue.of("library.evidence.unknown:" + index,
               "a library match references unknown evidence: " + match.matchedEvidenceRef()));
         }
         index++;
      }
   }

   private void validateCases(AnalysisEnvelope envelope, List<ValidationIssue> issues) {
      Set<String> seen = new LinkedHashSet<>();
      for (String caseId : envelope.caseIds()) {
         if (blank(caseId)) {
            issues.add(ValidationIssue.of("caseId.blank",
               "caseIds must not contain blank values"));
         } else if (!seen.add(caseId)) {
            issues.add(ValidationIssue.of("caseId.duplicate:" + caseId,
               "caseIds must be unique: " + caseId));
         }
      }
   }

   private void validateReview(AnalysisEnvelope envelope, List<ValidationIssue> issues) {
      String review = envelope.reviewStatus();
      if (!AnalysisEnvelope.REVIEW_STATUSES.contains(review)) {
         issues.add(ValidationIssue.of("review.status.invalid",
            "reviewStatus must be unreviewed or reviewed, not " + review));
         return;
      }
      if (AnalysisEnvelope.REVIEW_REVIEWED.equals(review) && blank(envelope.reviewerRef())) {
         issues.add(ValidationIssue.of("review.reviewer.missing",
            "a reviewed analysis must record the human reviewer reference"));
      }
      if (AnalysisEnvelope.REVIEW_UNREVIEWED.equals(review)
         && !blank(envelope.reviewerRef())) {
         issues.add(ValidationIssue.of("review.reviewer.unexpected",
            "an unreviewed analysis must not claim a reviewer"));
      }
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }
}
