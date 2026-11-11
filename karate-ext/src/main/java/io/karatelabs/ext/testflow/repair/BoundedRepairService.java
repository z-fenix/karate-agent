package io.karatelabs.ext.testflow.repair;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.max.apitest.FeatureSource;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.automation.api.ApiTechnicalReviewGate;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.diagnosis.FailureClassification;
import io.karatelabs.ext.testflow.execution.FormalRunBatch;
import io.karatelabs.ext.testflow.execution.KarateRunGateway;
import io.karatelabs.ext.testflow.execution.RepairExecutionBridge;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.ext.testflow.execution.RunQualifiers;
import io.karatelabs.ext.testflow.execution.StaticEligibility;
import io.karatelabs.ext.testflow.execution.StaticEligibilityService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.stream.Stream;
import tools.jackson.databind.json.JsonMapper;

/**
 * Separate, explicit, bounded repair for already-diagnosed automation defects.
 *
 * <p>The service never repairs product-defect candidates, environment blockers, requirements
 * review outcomes or inconclusive failures. For an automation defect it applies the protected
 * {@link RepairGuard}, consumes one attempt from the durable shared {@link RepairBudget} and
 * persists every attempt (accepted, rejected or failed) with before/after digests, issues, evidence
 * references and decision.</p>
 *
 * <p>Acceptance is not completion. An accepted repair returns the mandatory follow-ups: exact
 * saved-source Task 4 validation, a new Task 5 formal run of the repaired source digest, the
 * complete formal-eligible suite regression, and disclosure of any flaky or incomplete outcome.
 * {@link #complete} verifies those exact digests/run identities and refuses authoring-only green
 * evidence, stale source or an undisclosed incomplete regression.</p>
 */
public final class BoundedRepairService {

   public static final String ATTEMPT_SCHEMA = "karate-test-flow-repair-attempt/v1";
   public static final String COMPLETION_SCHEMA = "karate-test-flow-repair-completion/v1";
   public static final String BUDGET_SCHEMA = "karate-test-flow-repair-budget/v1";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final String DIRECTORY = "analyses/repairs";
   private static final String BUDGET_DIRECTORY = "analyses/repair-budgets";
   private static final Set<String> DESKTOP_PROVIDERS =
      Set.of("cdp", "w3c", "chrome", "chromium", "desktop");
   /**
    * The only issue code whose detail is defined to be a verifiable run identity. The detail is
    * retained only when it exactly matches an admitted batch/run identity. Non-formal runs have
    * no admitted record, so {@code run.not-formal} deliberately remains a code-only disclosure.
    */
   private static final Set<String> IDENTITY_DETAIL_CODES = Set.of("evidence.unreadable");
   private static final String INCOMPLETE_RUN_CODE = "formal.run.incomplete";
   private static final String DISCLOSURE_PREFIX = "INCOMPLETE: ";
   private static final String UNRECOGNIZED_ISSUE = "unrecognized-issue";
   /**
    * Fixed vocabulary of issue codes emitted by the Task 5 formal execution producers
    * ({@code FormalExecutionService}, {@code ProductionFormalRunner} and
    * {@code ExecutionEvidenceLinker}). A persisted code-only disclosure must name one of these
    * exact codes; an arbitrary code-shaped token is never treated as an issue code.
    */
   private static final Set<String> KNOWN_ISSUE_CODES = Set.of(
      "approval.required", "approval.stale", "approval.unavailable",
      "approval.snapshot.invalid", "approval.selection.missing", "approval.policy.invalid",
      "approval.case.unavailable", "canonical.invalid", "confirmation.consumed",
      "manifest.missing", "manifest.unselected", "source.changed", "static.failed", "run.failed",
      "run.not-formal", "evidence.unreadable", "evidence.link", "evidence.mirror",
      "evidence.persistence", "evidence.empty", "evidence.runId.missing", "evidence.runId",
      "evidence.settled", "evidence.terminalStatus", "evidence.sourceDigest",
      "evidence.approvedCase", "evidence.origin", "evidence.serialize", "evidence.check.missing",
      "evidence.check.changed", "evidence.check.unreadable", "expected.sourceDigest.missing",
      "expected.approvedCase.missing", "record.sourceDigest", "observation.unsupported",
      "web.record", "web.close");

   private final Workspace workspace;
   private final RepairGuard guard;
   private final Runnable afterReservationHook;
   private final io.karatelabs.ext.testflow.execution.FormalExecutionService execution;

   /** Keeps the owning formal driver's explicit trusted-Java composition for regression. */
   public BoundedRepairService(Workspace workspace,
         io.karatelabs.ext.testflow.execution.FormalExecutionService execution) {
      this(workspace, new RepairGuard(), () -> { }, execution);
   }

   public BoundedRepairService(Workspace workspace) {
      this(workspace, new RepairGuard(), () -> { });
   }

   BoundedRepairService(Workspace workspace, RepairGuard guard) {
      this(workspace, guard, () -> { });
   }

   /** Test-only deterministic contention hook; never exposed through a production constructor. */
   BoundedRepairService(Workspace workspace, RepairGuard guard, Runnable afterReservationHook) {
      this(workspace, guard, afterReservationHook,
         io.karatelabs.ext.testflow.execution.FormalExecutionService.at(workspace.projectRoot()));
   }

   private BoundedRepairService(Workspace workspace, RepairGuard guard, Runnable afterReservationHook,
         io.karatelabs.ext.testflow.execution.FormalExecutionService execution) {
      this.execution = Objects.requireNonNull(execution, "execution");
      this.workspace = Objects.requireNonNull(workspace, "workspace");
      this.guard = Objects.requireNonNull(guard, "guard");
      this.afterReservationHook = Objects.requireNonNull(afterReservationHook,
         "afterReservationHook");
   }

   /** Durable consumed-attempt count for observability and deterministic contention tests. */
   public int usedRepairs(RepairContext context) {
      return usedAttempts(context);
   }

   public RepairResult repair(RepairRequest request) {
      Objects.requireNonNull(request, "request");
      return locked(() -> repairLocked(request));
   }

   /**
    * Attempt-id admission, durable budget scan, reservation and persistence are one atomic
    * critical section under the existing {@link FlowStore} in-process + workspace file lock. The
    * lock is released before any real authoring/formal execution in {@link #complete}.
    */
   private RepairResult repairLocked(RepairRequest request) {
      RepairContext context = request.context();
      String attemptRef = attemptRef(context, request.attemptId());
      if (Files.exists(workspace.resolve(attemptRef))) {
         throw new IllegalArgumentException(
            "repair attempt id was already used: " + request.attemptId());
      }

      List<ValidationIssue> ceilingIssues = new ArrayList<>();
      int limit = approvedLimit(context, ceilingIssues);
      int used = usedAttempts(context);
      if (!ceilingIssues.isEmpty()) {
         RepairResult rejected = result(request, RepairResult.DECISION_REJECTED, false, false,
            ceilingIssues, used, limit, Math.max(0, limit - used), List.of(), List.of(), "",
            "");
         persistAttempt(request, attemptRef, rejected, false);
         return rejected;
      }
      if (context.diagnosis() != FailureClassification.AUTOMATION_DEFECT) {
         RepairResult rejected = result(request, RepairResult.DECISION_REJECTED, false, false,
            List.of(ValidationIssue.of("diagnosis.not-repairable",
               "only an automation-defect diagnosis may be repaired; got "
                  + context.diagnosis().wire())),
            used, limit, Math.max(0, limit - used), List.of(), List.of(), "", "");
         persistAttempt(request, attemptRef, rejected, false);
         return rejected;
      }

      RepairBudget budget = RepairBudget.withUsed(limit, Map.of(scriptKey(context), used));
      int newUsed;
      try {
         newUsed = budget.consume(scriptKey(context), request.attemptId());
      } catch (RepairBudgetExceededException exceeded) {
         RepairResult rejected = result(request, RepairResult.DECISION_BUDGET_EXCEEDED, false,
            false, List.of(ValidationIssue.of("repair.budget.exhausted",
               exceeded.getMessage())), used, limit, 0, List.of(), List.of(), "", "");
         persistAttempt(request, attemptRef, rejected, false);
         throw exceeded;
      }
      afterReservationHook.run();

      List<ValidationIssue> issues = new ArrayList<>(
         guard.validate(context, request.before(), request.after()));
      if (Arrays.equals(request.before(), request.after())) {
         addIfAbsent(issues, "repair.no-change",
            "the repaired bytes are identical to the failing source");
      }
      boolean accepted = issues.isEmpty();
      int remaining = Math.max(0, limit - newUsed);
      RepairResult result = result(request,
         accepted ? RepairResult.DECISION_ACCEPTED : RepairResult.DECISION_REJECTED,
         accepted, false, issues, newUsed, limit, remaining, List.of(),
         accepted ? RepairResult.ACCEPTED_FOLLOW_UPS : List.of(), "", "");
      persistAttempt(request, attemptRef, result, true);
      if (accepted) {
         // Persist the exact accepted repaired bytes with the durable reservation so completion
         // never has to trust a caller-supplied source copy.
         workspace.replaceAtomic(attemptRef + ".source", request.after());
      }
      return result;
   }

   private <T> T locked(Callable<T> action) {
      try {
         return new FlowStore(workspace).withLock(action);
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("could not acquire the test-flow workspace lock", e);
      }
   }

   /**
    * Trusted production completion of one accepted repair.
    *
    * <p>The service itself saves the exact repaired bytes, obtains a real new authoring validation
    * run, recomputes Task 4 saved-source validation including a real dry run, and invokes the
    * existing Task 5 {@link io.karatelabs.ext.testflow.execution.FormalExecutionService} for new
    * formal evidence and the complete eligible-suite regression. Caller-created validation or
    * evidence records are never accepted.</p>
    */
   public RepairResult complete(RepairContext context, String attemptId,
                                CanonicalCase approvedCase,
                                List<AutomationManifest> manifests, String configVersion,
                                Map<String, String> props) {
      Objects.requireNonNull(context, "context");
      List<AutomationManifest> manifestCopy = List.copyOf(
         Objects.requireNonNull(manifests, "manifests"));
      CompletionPlan plan = locked(() -> prepareCompletion(context, attemptId, approvedCase,
         manifestCopy));
      if (plan.result() != null) {
         return plan.result();
      }

      List<ValidationIssue> issues = new ArrayList<>();
      RunEvidence authoringEvidence = null;
      String validationStatus = "";
      try {
         authoringEvidence = RepairExecutionBridge.authoringValidation(workspace, approvedCase,
            plan.manifest(), context.executionPolicy(), configVersion, props);
         RunEvidence evidence = authoringEvidence;
         locked(() -> {
            workspace.replaceAtomic(plan.manifest().evidenceRef(),
               MAPPER.writeValueAsBytes(evidence));
            return null;
         });
         StaticEligibility eligibility = new StaticEligibilityService(
            new KarateRunGateway(workspace.projectRoot()), workspace)
            .account(List.of(approvedCase), List.of(plan.manifest()));
         StaticEligibility.CaseEligibility caseEligibility =
            eligibility.caseResult(context.caseId());
         StaticEligibility.UnitEligibility unit = unit(caseEligibility, context.scriptRef());
         if (unit == null) {
            addIfAbsent(issues, "validation.unit.missing",
               "Task 4 accounting has no unit for the repaired script");
         } else {
            validationStatus = unit.technicalStatus();
            if (!unit.formalEligible()) {
               addIfAbsent(issues, "validation.not-eligible",
                  "Task 4 validation did not make the repaired source formal-eligible");
               for (String issue : unit.issues()) {
                  addIfAbsent(issues, "validation." + issue, issue);
               }
            }
         }
      } catch (RuntimeException e) {
         addIfAbsent(issues, "authoring-validation.failed",
            "the repaired source could not be validated: " + message(e));
      }

      if (!issues.isEmpty()) {
         RepairResult failed = completionResult(context, attemptId, plan.attempt(),
            RepairResult.DECISION_COMPLETION_REJECTED, false, issues, validationStatus, "",
            "", null, false, List.of());
         return locked(() -> finalizeCompletion(context, attemptId, plan, failed, null));
      }

      AutomationManifest formalManifest = plan.manifest()
         .withTechnicalValidation(validationStatus)
         .withAutomationStatus(AutomationManifest.VERIFIED_GREEN.equals(validationStatus)
            ? AutomationManifest.VERIFIED : AutomationManifest.IMPLEMENTED)
         .withAuthoringRunIds(List.of(authoringEvidence.runId()));
      List<AutomationManifest> formalManifests =
         replaceManifest(plan.manifests(), formalManifest);
      FormalRunBatch batch;
      try {
         batch = RepairExecutionBridge.formalSuite(workspace, formalManifests, configVersion,
            props, execution);
      } catch (RuntimeException e) {
         addIfAbsent(issues, "formal-execution.failed",
            "Task 5 formal execution failed: " + message(e));
         RepairResult failed = completionResult(context, attemptId, plan.attempt(),
            RepairResult.DECISION_COMPLETION_REJECTED, false, issues, validationStatus, "",
            "", null, false, List.of());
         return locked(() -> finalizeCompletion(context, attemptId, plan, failed, null));
      }

      String formalRunId = "";
      String formalTerminal = "";
      FormalRunBatch.FormalRun repaired = null;
      for (FormalRunBatch.FormalRun run : batch.runs()) {
         if (run.caseId().equals(context.caseId())
            && !plan.attempt().afterSourceDigest().isBlank()
            && plan.attempt().afterSourceDigest().equals(run.evidence().sourceDigest())) {
            repaired = run;
            break;
         }
      }
      if (batch.approvedCases() <= 0) {
         addIfAbsent(issues, "regression.denominator",
            "the final regression kept no approved-case denominator");
      }
      int accounted = batch.executed() + batch.blocked() + batch.unimplemented();
      if (accounted != batch.approvedCases()) {
         addIfAbsent(issues, "regression.denominator.mismatch",
            "executed + blocked + unimplemented must equal the approved cases");
      }
      if (repaired == null) {
         addIfAbsent(issues, "formal-evidence.missing",
            "no formal run was linked for the repaired source digest");
      } else {
         formalRunId = repaired.runId();
         formalTerminal = repaired.terminalStatus();
         for (ValidationIssue issue : formalEvidenceIssues(repaired,
            plan.attempt().afterSourceDigest(), context.approvedCaseDigest(),
            plan.manifest().scriptRef().endsWith(".js"),
            approvedCase.metadataText("target"))) {
            addIfAbsent(issues, issue.code(), issue.message());
         }
      }

      boolean regressionIncomplete = batch.incomplete() || batch.blocked() > 0
         || batch.unimplemented() > 0
         || batch.runs().stream().anyMatch(FormalRunBatch.FormalRun::incomplete);
      List<String> disclosures = incompleteDisclosures(batch);

      boolean complete = issues.isEmpty();
      RepairResult result = completionResult(context, attemptId, plan.attempt(),
         complete ? RepairResult.DECISION_COMPLETED
            : RepairResult.DECISION_COMPLETION_REJECTED,
         complete, issues, validationStatus, formalRunId, formalTerminal, batch,
         regressionIncomplete, List.copyOf(disclosures));
      CompletionPlan completedPlan = new CompletionPlan(plan.attempt(), formalManifest, formalManifests, null);
      return locked(() -> finalizeCompletion(context, attemptId, completedPlan, result, batch));
   }

   private CompletionPlan prepareCompletion(RepairContext context, String attemptId,
                                            CanonicalCase approvedCase,
                                            List<AutomationManifest> manifests) {
      Attempt attempt = loadAttempt(context, attemptId);
      if (!attempt.accepted()) {
         throw new IllegalStateException(
            "repair attempt " + attemptId + " was not accepted and cannot be completed");
      }
      List<ValidationIssue> issues = new ArrayList<>();
      if (approvedCase == null) {
         addIfAbsent(issues, "approved-case.required",
            "the current approved case is required for trusted completion");
      } else if (!AutomationManifest.caseDigest(approvedCase)
         .equals(context.approvedCaseDigest())) {
         addIfAbsent(issues, "approved-case.mismatch",
            "the current approved case is not the repair context's approved case");
      }
      AutomationManifest manifest = findManifest(manifests, context.caseId(),
         context.scriptRef());
      if (manifest == null) {
         addIfAbsent(issues, "manifest.required",
            "no current manifest matches the repaired case and script");
      } else if (!context.approvedCaseDigest().equals(manifest.approvedCaseDigest())) {
         addIfAbsent(issues, "manifest.approved-case",
            "the manifest is not bound to the current approved case digest");
      }
      byte[] current = manifest == null ? null : currentSource(manifest);
      String currentDigest = current == null ? "" : Sha256.a(current);
      RepairResult existing = persistedCompletion(context, attemptId, attempt);
      boolean completedRecord = existing != null && existing.complete();
      if (issues.isEmpty() && completedRecord) {
         // Cached completion is rechecked against the current approved case and source; a newer
         // completed repair makes the old cached result fail closed without erasing its record.
         if (!attempt.afterSourceDigest().equals(currentDigest)) {
            addIfAbsent(issues, "source.current.changed",
               "the current source no longer matches this completed repair");
         } else {
            return new CompletionPlan(attempt, null, List.of(), existing);
         }
      }
      if (issues.isEmpty()) {
         if (current == null) {
            addIfAbsent(issues, "source.current.missing",
               "the current saved source is missing");
         } else if (!attempt.beforeSourceDigest().equals(currentDigest)
            && !attempt.afterSourceDigest().equals(currentDigest)) {
            addIfAbsent(issues, "source.current.changed",
               "the current saved source is neither this attempt's before nor after source");
         }
      }
      byte[] afterBytes = acceptedSource(context, attemptId);
      if (afterBytes == null) {
         addIfAbsent(issues, "source.required",
            "the accepted repaired source bytes were not persisted");
      } else if (!attempt.afterSourceDigest().equals(Sha256.a(afterBytes))) {
         addIfAbsent(issues, "source.digest.mismatch",
            "the persisted repaired source does not match the accepted digest");
      }
      if (issues.isEmpty()) {
         try {
            workspace.replaceAtomic(manifest.scriptRef(), afterBytes);
            if (manifest.scriptRef().endsWith(".feature")) {
               new ApiTechnicalReviewGate().review(approvedCase, FeatureSource.of(afterBytes))
                  .persist(workspace);
            }
         } catch (RuntimeException e) {
            addIfAbsent(issues, "source.save.failed",
               "the repaired source/review could not be saved: " + message(e));
         }
      }
      if (!issues.isEmpty()) {
         RepairResult failed = completionResult(context, attemptId, attempt,
            RepairResult.DECISION_COMPLETION_REJECTED, false, issues, "", "", "", null,
            false, List.of());
         if (!completedRecord) {
            persistCompletion(context, attemptId, failed, null);
         }
         return new CompletionPlan(attempt, null, List.of(), failed);
      }

      String afterDigest = Sha256.a(afterBytes);
      String evidenceRef = "automation/evidence/" + safe(context.caseId()) + "-repair-"
         + afterDigest.substring(0, 12) + "-authoring-evidence.json";
      AutomationManifest refreshed = manifest.withSourceDigest(afterDigest)
         .withTechnicalValidation(AutomationManifest.NOT_VALIDATED)
         .withAutomationStatus(AutomationManifest.IMPLEMENTED)
         .withEvidenceRef(evidenceRef)
         .withAuthoringRunIds(List.of());
      return new CompletionPlan(attempt, refreshed, replaceManifest(manifests, refreshed),
         null);
   }

   private byte[] acceptedSource(RepairContext context, String attemptId) {
      Path path = workspace.resolve(attemptRef(context, attemptId) + ".source");
      if (!Files.isRegularFile(path)) {
         return null;
      }
      try {
         return Files.readAllBytes(path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the accepted repaired source", e);
      }
   }

   private byte[] currentSource(AutomationManifest manifest) {
      if (manifest == null || manifest.scriptRef().isBlank()) {
         return null;
      }
      Path path = workspace.resolve(manifest.scriptRef());
      if (!Files.isRegularFile(path)) {
         return null;
      }
      try {
         return Files.readAllBytes(path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read the current saved source", e);
      }
   }

   /**
    * Revalidates source order under the final flow lock. A concurrent/later completion that saved
    * another attempt's source makes this result fail closed instead of overwriting the newer
    * source or returning a stale completed result.
    */
   private RepairResult finalizeCompletion(RepairContext context, String attemptId,
                                           CompletionPlan plan, RepairResult result,
                                           FormalRunBatch batch) {
      byte[] current = currentSource(plan.manifest());
      String digest = current == null ? "" : Sha256.a(current);
      if (!plan.attempt().afterSourceDigest().equals(digest)) {
         List<ValidationIssue> issues = new ArrayList<>(result.issues());
         addIfAbsent(issues, "completion.superseded",
            "another accepted repair superseded this completion's saved source");
         RepairResult rejected = completionResult(context, attemptId, plan.attempt(),
            RepairResult.DECISION_COMPLETION_REJECTED, false, issues,
            result.validationStatus(), "", result.formalTerminalStatus(), null,
            result.regressionIncomplete(), result.disclosures());
         persistCompletion(context, attemptId, rejected, batch);
         return rejected;
      }
      if (result.complete() && batch != null) {
         io.karatelabs.ext.testflow.automation.ConditionalAuthoringService.publish(workspace,
            plan.manifests().stream().map(manifest -> new io.karatelabs.ext.testflow.automation.AuthoringResult(manifest, List.of(), false, "yes")).toList());
      }
      persistCompletion(context, attemptId, result, batch);
      return result;
   }

   private RepairResult persistedCompletion(RepairContext context, String attemptId,
                                            Attempt attempt) {
      Path path = workspace.resolve(attemptRef(context, attemptId) + ".completion.json");
      if (!Files.isRegularFile(path)) {
         return null;
      }
      Object parsed;
      try {
         parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read repair completion: " + attemptId, e);
      }
      if (!(parsed instanceof Map<?, ?> map) || !Boolean.TRUE.equals(map.get("complete"))) {
         return null;
      }
      return new RepairResult(RepairResult.SCHEMA, attemptId, context.caseId(),
         context.scriptRef(), context.phase(), RepairResult.DECISION_COMPLETED, true, true,
         context.diagnosis(), issuesFrom(map.get("issues")), attempt.beforeSourceDigest(),
         attempt.afterSourceDigest(), attempt.attemptRef(), attempt.repairsUsed(),
         attempt.repairsLimit(), attempt.repairsRemaining(), List.of(),
         strings(map.get("disclosures")), text(map.get("validationStatus")),
         text(map.get("formalRunId")), text(map.get("formalTerminalStatus")),
         text(map.get("regressionBatchId")), intValue(map.get("regressionApprovedCases")),
         intValue(map.get("regressionExecuted")), intValue(map.get("regressionBlocked")),
         intValue(map.get("regressionUnimplemented")),
         Boolean.TRUE.equals(map.get("regressionIncomplete")));
   }

   private static RepairResult completionResult(RepairContext context, String attemptId,
                                                Attempt attempt, String decision,
                                                boolean complete,
                                                List<ValidationIssue> issues,
                                                String validationStatus, String formalRunId,
                                                String formalTerminal, FormalRunBatch batch,
                                                boolean regressionIncomplete,
                                                List<String> disclosures) {
      return new RepairResult(RepairResult.SCHEMA, attemptId, context.caseId(),
         context.scriptRef(), context.phase(), decision, true, complete, context.diagnosis(),
         issues, attempt.beforeSourceDigest(), attempt.afterSourceDigest(), attempt.attemptRef(),
         attempt.repairsUsed(), attempt.repairsLimit(), attempt.repairsRemaining(), List.of(),
         disclosures, validationStatus, formalRunId, formalTerminal,
         batch == null ? "" : batch.batchId(),
         batch == null ? 0 : batch.approvedCases(),
         batch == null ? 0 : batch.executed(),
         batch == null ? 0 : batch.blocked(),
         batch == null ? 0 : batch.unimplemented(), regressionIncomplete);
   }

   private static AutomationManifest findManifest(List<AutomationManifest> manifests,
                                                  String caseId, String scriptRef) {
      for (AutomationManifest manifest : manifests) {
         if (manifest.caseId().equals(caseId) && manifest.scriptRef().equals(scriptRef)) {
            return manifest;
         }
      }
      return null;
   }

   private static List<AutomationManifest> replaceManifest(List<AutomationManifest> manifests,
                                                           AutomationManifest replacement) {
      List<AutomationManifest> copy = new ArrayList<>();
      boolean replaced = false;
      for (AutomationManifest manifest : manifests) {
         if (!replaced && manifest.caseId().equals(replacement.caseId())
            && manifest.scriptRef().equals(replacement.scriptRef())) {
            copy.add(replacement);
            replaced = true;
         } else {
            copy.add(manifest);
         }
      }
      if (!replaced) {
         copy.add(replacement);
      }
      return List.copyOf(copy);
   }

   private static StaticEligibility.UnitEligibility unit(
      StaticEligibility.CaseEligibility caseEligibility, String scriptRef) {
      if (caseEligibility == null) {
         return null;
      }
      for (StaticEligibility.UnitEligibility unit : caseEligibility.units()) {
         if (unit.scriptRef().equals(scriptRef)) {
            return unit;
         }
      }
      return null;
   }

   // ---- durable attempt storage ----

   /**
    * Pins the approved effective ceiling on the first attempt and rejects any later context that
    * tries to raise it. The ceiling is part of the durable script key, not a per-call value.
    */
   private int approvedLimit(RepairContext context, List<ValidationIssue> issues) {
      Path path = workspace.resolve(budgetRef(context));
      if (Files.isRegularFile(path)) {
         Object parsed;
         try {
            parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
         } catch (Exception e) {
            addIfAbsent(issues, "budget.ceiling.invalid",
               "the durable repair budget ceiling cannot be read");
            return 0;
         }
         int pinned = parsed instanceof Map<?, ?> map ? intValue(map.get("maxRepairs")) : -1;
         if (pinned < 0) {
            addIfAbsent(issues, "budget.ceiling.invalid",
               "the durable repair budget ceiling is invalid");
            return 0;
         }
         if (pinned != context.maxRepairs()) {
            addIfAbsent(issues, "budget.ceiling.mismatch",
               "a later repair context cannot change the approved total repair ceiling");
         }
         return Math.max(0, pinned);
      }
      int limit = context.maxRepairs();
      Map<String, Object> document = new LinkedHashMap<>();
      document.put("schema", BUDGET_SCHEMA);
      document.put("caseId", context.caseId());
      document.put("scriptRef", context.scriptRef());
      document.put("maxRepairs", limit);
      write(budgetRef(context), document);
      return limit;
   }

   private String budgetRef(RepairContext context) {
      return BUDGET_DIRECTORY + "/" + safe(context.caseId()) + "-"
         + Sha256.a(scriptKey(context).getBytes(StandardCharsets.UTF_8)).substring(0, 16)
         + ".json";
   }

   private void persistAttempt(RepairRequest request, String attemptRef, RepairResult result,
                               boolean budgetConsumed) {
      Map<String, Object> document = new LinkedHashMap<>();
      document.put("schema", ATTEMPT_SCHEMA);
      document.put("attemptId", result.attemptId());
      document.put("caseId", result.caseId());
      document.put("scriptRef", result.scriptRef());
      document.put("phase", result.phase());
      document.put("classification", result.classification().wire());
      document.put("decision", result.decision());
      document.put("accepted", result.accepted());
      document.put("complete", result.complete());
      document.put("budgetConsumed", budgetConsumed);
      document.put("repairsUsed", result.repairsUsed());
      document.put("repairsLimit", result.repairsLimit());
      document.put("repairsRemaining", result.repairsRemaining());
      document.put("beforeSourceDigest", result.beforeSourceDigest());
      document.put("afterSourceDigest", result.afterSourceDigest());
      document.put("diagnosisRunId", safeIdentifier(request.diagnosisRunId()));
      // Persist the exact durable failed outcome the report must bind to. This is the producer's
      // own projection of the persisted diagnosis run evidence, never a caller-supplied value.
      RunEvidence.AssertionOutcome outcome = diagnosisOutcome(request);
      document.put("failedAssertionId", outcome == null ? "" : outcome.assertionId());
      document.put("expected",
         outcome == null ? "" : io.karatelabs.ext.testflow.bug.BugDraftService.redact(
            outcome.expected()));
      document.put("actual",
         outcome == null ? "" : io.karatelabs.ext.testflow.bug.BugDraftService.redact(
            outcome.actual()));
      document.put("evidenceRefs", safeRefs(request.evidenceRefs()));
      document.put("issues", issues(result.issues()));
      document.put("followUps", result.followUps());
      document.put("disclosures", fixedDisclosures(result.disclosures()));
      write(attemptRef, document);
   }

   /**
    * The exact failed approved assertion outcome from the persisted diagnosis run, or {@code null}
    * when the run is unavailable, ambiguous or not an exact failed evidence artifact. Persistence
    * must never invent an outcome from caller input.
    */
   private RunEvidence.AssertionOutcome diagnosisOutcome(RepairRequest request) {
      String runId = request.diagnosisRunId();
      if (runId == null || !runId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
         || runId.contains("..")) {
         return null;
      }
      Path path = workspace.resolve("runs/" + runId + "/testflow-run-evidence.json");
      if (Files.isSymbolicLink(path) || !Files.isRegularFile(path)) {
         return null;
      }
      RunEvidence evidence;
      try {
         evidence = MAPPER.readValue(Files.readAllBytes(path), RunEvidence.class);
      } catch (IOException | RuntimeException e) {
         return null;
      }
      if (!runId.equals(evidence.runId())
         || !RunEvidence.STATUS_FAILED.equals(evidence.terminalStatus())
         || !RunEvidence.ORIGIN_FORMAL.equals(evidence.origin())) {
         return null;
      }
      Set<String> approved = new LinkedHashSet<>(request.context().approvedAssertionIds());
      RunEvidence.AssertionOutcome match = null;
      for (RunEvidence.AssertionOutcome candidate : evidence.assertions()) {
         if (!candidate.actualAssertion()
            || !RunEvidence.STATUS_FAILED.equals(candidate.status())
            || !approved.contains(candidate.assertionId())
            || candidate.expected().isBlank() || candidate.actual().isBlank()
            || candidate.expected().equals(candidate.actual())) {
            continue;
         }
         if (match != null) {
            return null;
         }
         match = candidate;
      }
      return match;
   }

   /**
    * Persists only a trusted disclosure projection. When the trusted Task 5 batch is available the
    * disclosures are regenerated from that batch (admitted run identities and the fixed issue-code
    * vocabulary); arbitrary strings carried by {@code result.disclosures()} are never written.
    * Early/cached paths without a batch persist only fixed code-only/count labels and no identities.
    */
   private void persistCompletion(RepairContext context, String attemptId, RepairResult result,
                                  FormalRunBatch batch) {
      Map<String, Object> document = new LinkedHashMap<>();
      document.put("schema", COMPLETION_SCHEMA);
      document.put("attemptId", attemptId);
      document.put("caseId", result.caseId());
      document.put("scriptRef", result.scriptRef());
      document.put("decision", result.decision());
      document.put("complete", result.complete());
      document.put("validationStatus", result.validationStatus());
      document.put("formalRunId", result.formalRunId());
      document.put("formalTerminalStatus", result.formalTerminalStatus());
      document.put("regressionBatchId", result.regressionBatchId());
      document.put("regressionApprovedCases", result.regressionApprovedCases());
      document.put("regressionExecuted", result.regressionExecuted());
      document.put("regressionBlocked", result.regressionBlocked());
      document.put("regressionUnimplemented", result.regressionUnimplemented());
      document.put("regressionIncomplete", result.regressionIncomplete());
      document.put("afterSourceDigest", result.afterSourceDigest());
      document.put("issues", issues(result.issues()));
      document.put("disclosures", batch == null
         ? fixedDisclosures(result.disclosures())
         : safeDisclosures(incompleteDisclosures(batch), safeRunIdentities(batch)));
      write(attemptRef(context, attemptId) + ".completion.json", document);
   }

   private void write(String relative, Map<String, Object> document) {
      workspace.replaceAtomic(relative, MAPPER.writeValueAsBytes(document));
   }

   private Attempt loadAttempt(RepairContext context, String attemptId) {
      Path path = workspace.resolve(attemptRef(context, attemptId));
      if (!Files.isRegularFile(path)) {
         throw new IllegalArgumentException("no persisted repair attempt: " + attemptId);
      }
      Object parsed;
      try {
         parsed = Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read repair attempt: " + attemptId, e);
      }
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException("repair attempt does not parse: " + attemptId);
      }
      String schema = String.valueOf(map.get("schema"));
      if (!ATTEMPT_SCHEMA.equals(schema)) {
         throw new IllegalStateException("repair attempt schema is not " + ATTEMPT_SCHEMA);
      }
      return new Attempt(Boolean.TRUE.equals(map.get("accepted")),
         text(map.get("beforeSourceDigest")), text(map.get("afterSourceDigest")),
         attemptRef(context, attemptId),
         intValue(map.get("repairsUsed")), intValue(map.get("repairsLimit")),
         intValue(map.get("repairsRemaining")));
   }

   private int usedAttempts(RepairContext context) {
      String directory = directory(context);
      Path root = workspace.resolve(directory);
      if (!Files.isDirectory(root)) {
         return 0;
      }
      Set<String> attempts = new LinkedHashSet<>();
      try (Stream<Path> files = Files.walk(root, 1)) {
         for (Path file : files.filter(Files::isRegularFile).toList()) {
            String name = file.getFileName().toString();
            if (!name.endsWith(".json") || name.endsWith(".completion.json")) {
               continue;
            }
            Object parsed;
            try {
               parsed = Json.parseStrict(Files.readString(file, StandardCharsets.UTF_8));
            } catch (IOException e) {
               throw new UncheckedIOException("cannot read repair attempt: " + file, e);
            }
            if (!(parsed instanceof Map<?, ?> map)) {
               throw new IllegalStateException("repair attempt does not parse: " + file);
            }
            if (Boolean.TRUE.equals(map.get("budgetConsumed"))
               && map.get("attemptId") instanceof String id) {
               attempts.add(id);
            }
         }
      } catch (IOException e) {
         throw new UncheckedIOException("cannot scan repair attempts for " + context.scriptRef(), e);
      }
      return attempts.size();
   }

   private String attemptRef(RepairContext context, String attemptId) {
      return directory(context) + "/" + safe(attemptId) + "-"
         + Sha256.a(attemptId.getBytes(StandardCharsets.UTF_8)).substring(0, 8) + ".json";
   }

   private String directory(RepairContext context) {
      return DIRECTORY + "/" + safe(context.caseId()) + "-"
         + Sha256.a(scriptKey(context).getBytes(StandardCharsets.UTF_8)).substring(0, 16);
   }

   private static String scriptKey(RepairContext context) {
      return context.caseId() + "\n" + context.scriptRef();
   }

   private static String safe(String value) {
      return value.replaceAll("[^A-Za-z0-9._-]", "_");
   }

   // ---- result helpers ----

   private static RepairResult result(RepairRequest request, String decision, boolean accepted,
                                      boolean complete, List<ValidationIssue> issues,
                                      int used, int limit, int remaining, List<String> disclosures,
                                      List<String> followUps, String validationStatus,
                                      String formalRunId) {
      return new RepairResult(RepairResult.SCHEMA, request.attemptId(),
         request.context().caseId(), request.context().scriptRef(),
         request.context().phase(), decision, accepted, complete,
         request.context().diagnosis(), issues, digest(request.before()),
         digest(request.after()), attemptRefForResult(request), used, limit, remaining,
         followUps, disclosures, validationStatus, formalRunId, "", "", 0, 0, 0, 0, false);
   }

   private static String attemptRefForResult(RepairRequest request) {
      String scriptKey = scriptKey(request.context());
      return DIRECTORY + "/" + safe(request.context().caseId()) + "-"
         + Sha256.a(scriptKey.getBytes(StandardCharsets.UTF_8)).substring(0, 16) + "/"
         + safe(request.attemptId()) + "-"
         + Sha256.a(request.attemptId().getBytes(StandardCharsets.UTF_8)).substring(0, 8)
         + ".json";
   }

   private static String digest(byte[] bytes) {
      return bytes == null ? "" : Sha256.a(bytes);
   }

   private static void addIfAbsent(List<ValidationIssue> issues, String code, String message) {
      for (ValidationIssue issue : issues) {
         if (issue.code().equals(code)) {
            return;
         }
      }
      issues.add(ValidationIssue.of(code, message));
   }

   private static List<Map<String, Object>> issues(List<ValidationIssue> issues) {
      List<Map<String, Object>> values = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("code", issue.code());
         if (issue.path() != null) {
            value.put("path", issue.path());
         }
         // Persist only the safe code/path; detailed messages may contain source fragments or
         // exception text. The in-memory RepairResult still carries the detailed message.
         values.add(value);
      }
      return values;
   }

   private static List<ValidationIssue> issuesFrom(Object value) {
      List<ValidationIssue> values = new ArrayList<>();
      if (value instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof Map<?, ?> map) {
               String code = text(map.get("code"));
               String message = text(map.get("message"));
               String path = text(map.get("path"));
               if (!code.isBlank()) {
                  String safeMessage = message.isBlank() ? code : message;
                  values.add(path.isBlank() ? ValidationIssue.of(code, safeMessage)
                     : ValidationIssue.at(code, path, safeMessage));
               }
            }
         }
      }
      return List.copyOf(values);
   }

   private static List<String> strings(Object value) {
      List<String> values = new ArrayList<>();
      if (value instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof String text && !text.isBlank()) {
               values.add(text);
            }
         }
      }
      return List.copyOf(values);
   }

   private static String message(Throwable throwable) {
      String message = throwable == null ? null : throwable.getMessage();
      return message == null || message.isBlank()
         ? (throwable == null ? "unknown" : throwable.getClass().getSimpleName()) : message;
   }

   /**
    * Structured formal-evidence completion gate. Mirrors the required channel proof: terminal
    * passed/failed, formal origin, exact source/case identity, real settled evidence, explicit
    * target/provider/navigation/reached URL, channel-appropriate provider/target, and no
    * mock/model/oracle qualifier in either boolean or string form.
    */
   static List<ValidationIssue> formalEvidenceIssues(FormalRunBatch.FormalRun repaired,
                                                     String afterSourceDigest,
                                                     String approvedCaseDigest,
                                                     boolean web, String approvedTarget) {
      List<ValidationIssue> issues = new ArrayList<>();
      RunEvidence evidence = repaired.evidence();
      String terminal = repaired.terminalStatus();
      if (!RunEvidence.STATUS_PASSED.equals(terminal)
         && !RunEvidence.STATUS_FAILED.equals(terminal)) {
         addIfAbsent(issues, "formal-evidence.nonterminal",
            "completion requires a terminal passed/failed formal result");
      }
      if (!RunEvidence.ORIGIN_FORMAL.equals(evidence.origin())) {
         addIfAbsent(issues, "formal-evidence.origin",
            "formal evidence must be a formal-origin run");
      }
      if (!afterSourceDigest.equals(evidence.sourceDigest())) {
         addIfAbsent(issues, "formal-evidence.source-digest",
            "formal evidence is not for the repaired source digest");
      }
      if (!approvedCaseDigest.equals(evidence.approvedCaseDigest())) {
         addIfAbsent(issues, "formal-evidence.approved-case",
            "formal evidence is not for the current approved case");
      }
      if (!evidence.realRun()) {
         addIfAbsent(issues, "formal-evidence.not-real",
            "formal evidence must be settled, clean-reset, non-dry and non-simulated");
      }
      if (evidence.modelInvoked()) {
         addIfAbsent(issues, "formal-evidence.model",
            "model-invoked evidence cannot be formal SUT evidence");
      }
      if (!terminal.equals(evidence.terminalStatus())) {
         addIfAbsent(issues, "formal-evidence.terminal-status",
            "the formal record and evidence terminal states disagree");
      }
      RunEvidence.TargetEvidence target = evidence.target();
      if (target.environment().isBlank() || target.provider().isBlank()) {
         addIfAbsent(issues, "formal-evidence.target-provider",
            "formal evidence needs explicit target/provider provenance");
      }
      if (!target.navigationReached()) {
         addIfAbsent(issues, "formal-evidence.navigation",
            "formal evidence never reached the approved target");
      }
      if (target.url().isBlank() || !target.url().equals(target.reachedUrl())) {
         addIfAbsent(issues, "formal-evidence.reached-url",
            "formal evidence target and reached URL must be explicit and equal");
      }
      if (web) {
         if (!DESKTOP_PROVIDERS.contains(target.provider().toLowerCase(Locale.ROOT))) {
            addIfAbsent(issues, "formal-evidence.provider",
               "desktop Web formal evidence needs a CDP/W3C provider");
         }
         String expected = approvedTarget == null ? "" : approvedTarget.trim();
         if (expected.isEmpty() || !expected.equals(target.url())) {
            addIfAbsent(issues, "formal-evidence.target",
               "Web formal evidence is not for the approved target");
         }
      } else if (!"rest".equalsIgnoreCase(target.provider())) {
         addIfAbsent(issues, "formal-evidence.provider",
            "REST formal evidence needs the real REST provider");
      }
      String qualifier = RunQualifiers.qualifier(evidence.attributes());
      if (!qualifier.isEmpty()) {
         addIfAbsent(issues, "formal-evidence.qualifier." + qualifier,
            "mock/model/oracle-only formal evidence cannot complete a repair");
      }
      return List.copyOf(issues);
   }

   /**
    * Discloses every nonempty regression batch and per-run issue, plus blocked/unimplemented
    * denominators. Issue labels use only the safe code prefix; exception/source text is never
    * copied into persisted disclosures.
    */
   static List<String> incompleteDisclosures(FormalRunBatch batch) {
      List<String> disclosures = new ArrayList<>();
      Set<String> runIdentities = safeRunIdentities(batch);
      if (batch.blocked() > 0) {
         disclosures.add("INCOMPLETE: " + batch.blocked()
            + " approved case(s) blocked in the eligible-suite regression");
      }
      if (batch.unimplemented() > 0) {
         disclosures.add("INCOMPLETE: " + batch.unimplemented()
            + " approved case(s) unimplemented in the eligible-suite regression");
      }
      for (String issue : batch.issues()) {
         addDisclosure(disclosures,
            "INCOMPLETE: " + safeIssueLabel(issue, runIdentities));
      }
      for (FormalRunBatch.FormalRun run : batch.runs()) {
         for (String issue : run.issues()) {
            addDisclosure(disclosures,
               "INCOMPLETE: " + safeIssueLabel(issue, runIdentities));
         }
         if (run.incomplete() && run.issues().isEmpty()) {
            addDisclosure(disclosures,
               "INCOMPLETE: " + INCOMPLETE_RUN_CODE + ":" + safeRunId(run.runId()));
         }
      }
      return List.copyOf(disclosures);
   }

   private static Set<String> safeRunIdentities(FormalRunBatch batch) {
      Set<String> identities = new LinkedHashSet<>();
      for (FormalRunBatch.FormalRun run : batch.runs()) {
         addSafeIdentity(identities, run.runId());
         addSafeIdentity(identities, run.caseId());
         addSafeIdentity(identities, run.evidence().runId());
      }
      return identities;
   }

   private static void addSafeIdentity(Set<String> identities, String value) {
      String safe = safeIdentifier(value);
      if (!safe.isEmpty()) {
         identities.add(safe);
      }
   }

   private static void addDisclosure(List<String> disclosures, String value) {
      if (!disclosures.contains(value)) {
         disclosures.add(value);
      }
   }

   private static String safeIssueLabel(String issue, Set<String> runIdentities) {
      if (issue == null || issue.isBlank()) {
         return UNRECOGNIZED_ISSUE;
      }
      int colon = issue.indexOf(':');
      String code = colon < 0 ? issue.trim() : issue.substring(0, colon).trim();
      if (!KNOWN_ISSUE_CODES.contains(code)) {
         return UNRECOGNIZED_ISSUE;
      }
      if (colon < 0) {
         return code;
      }
      String detail = issue.substring(colon + 1).trim();
      // Retain a detail only for identity-bearing codes and only when the value is the exact
      // trusted identity carried by the batch/run context. Message-bearing details are dropped.
      if (trustedIdentity(code, detail, runIdentities)) {
         return code + ":" + detail;
      }
      return code;
   }

   private static boolean trustedIdentity(String code, String detail, Set<String> runIdentities) {
      return IDENTITY_DETAIL_CODES.contains(code) && runIdentities.contains(detail);
   }

   /**
    * Persistence allowlist for disclosures. Code-only labels must be exact known issue codes (or
    * the fixed unrecognized sentinel); an identity detail is kept only when it is an exact trusted
    * identity for that specific code. No arbitrary text, identifier shape or namespace prefix is
    * accepted.
    */
   private static List<String> safeDisclosures(List<String> disclosures, Set<String> runIdentities) {
      List<String> safe = new ArrayList<>();
      if (disclosures != null) {
         for (String disclosure : disclosures) {
            if (disclosure == null || !disclosure.startsWith(DISCLOSURE_PREFIX)) {
               continue;
            }
            String body = disclosure.substring(DISCLOSURE_PREFIX.length());
            if (isCountDisclosure(body)) {
               safe.add(disclosure);
               continue;
            }
            int colon = body.indexOf(':');
            if (colon < 0) {
               if (KNOWN_ISSUE_CODES.contains(body) || UNRECOGNIZED_ISSUE.equals(body)) {
                  safe.add(disclosure);
               }
               continue;
            }
            if (colon == body.length() - 1) {
               continue;
            }
            String code = body.substring(0, colon);
            String detail = body.substring(colon + 1);
            boolean allowed = INCOMPLETE_RUN_CODE.equals(code)
               ? runIdentities.contains(detail)
               : trustedIdentity(code, detail, runIdentities);
            if (allowed) {
               safe.add(disclosure);
            }
         }
      }
      return List.copyOf(safe);
   }

   private static boolean isCountDisclosure(String body) {
      return body.matches("\\d+ approved case\\(s\\) (?:blocked|unimplemented) "
         + "in the eligible-suite regression");
   }

   /**
    * No trusted batch is available, so only fixed code-only/count labels may persist. A
    * message-bearing detail is reduced to its known code; an identity-bearing label is dropped
    * entirely because no exact trusted identity can be verified.
    */
   private static List<String> fixedDisclosures(List<String> disclosures) {
      List<String> safe = new ArrayList<>();
      if (disclosures == null) {
         return List.copyOf(safe);
      }
      for (String disclosure : disclosures) {
         if (disclosure == null || !disclosure.startsWith(DISCLOSURE_PREFIX)) {
            continue;
         }
         String body = disclosure.substring(DISCLOSURE_PREFIX.length());
         if (isCountDisclosure(body)) {
            safe.add(disclosure);
            continue;
         }
         int colon = body.indexOf(':');
         if (colon < 0) {
            if (KNOWN_ISSUE_CODES.contains(body) || UNRECOGNIZED_ISSUE.equals(body)) {
               safe.add(disclosure);
            }
            continue;
         }
         String code = body.substring(0, colon);
         if (IDENTITY_DETAIL_CODES.contains(code) || INCOMPLETE_RUN_CODE.equals(code)) {
            continue;
         }
         if (KNOWN_ISSUE_CODES.contains(code)) {
            safe.add(DISCLOSURE_PREFIX + code);
         }
      }
      return List.copyOf(safe);
   }

   private static List<String> safeRefs(List<String> refs) {
      List<String> safe = new ArrayList<>();
      if (refs != null) {
         for (String ref : refs) {
            if (ref != null && ref.matches("[A-Za-z0-9][A-Za-z0-9._/-]{0,255}")
               && !ref.contains("..")) {
               safe.add(ref);
            }
         }
      }
      return List.copyOf(safe);
   }

   private static String safeIdentifier(String value) {
      return value != null && value.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
         ? value : "";
   }

   private static String safeRunId(String runId) {
      return runId != null && runId.matches("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
         ? runId : "run";
   }

   private static int intValue(Object value) {
      return value instanceof Number number ? number.intValue() : 0;
   }

   private static String text(Object value) {
      return value instanceof String text ? text : "";
   }

   private record Attempt(boolean accepted, String beforeSourceDigest,
                          String afterSourceDigest, String attemptRef, int repairsUsed,
                          int repairsLimit, int repairsRemaining) {
   }

   private record CompletionPlan(Attempt attempt, AutomationManifest manifest,
                                 List<AutomationManifest> manifests, RepairResult result) {
   }
}
