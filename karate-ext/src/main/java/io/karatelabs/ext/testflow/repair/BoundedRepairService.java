package io.karatelabs.ext.testflow.repair;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.diagnosis.FailureClassification;
import io.karatelabs.ext.testflow.execution.FormalRunBatch;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.ext.testflow.execution.TechnicalValidation;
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

   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final String DIRECTORY = "analyses/repairs";
   private static final List<String> QUALIFIER_KEYS =
      List.of("mockOnly", "oracleOnly", "modelOnly");

   private final Workspace workspace;
   private final RepairGuard guard;

   public BoundedRepairService(Workspace workspace) {
      this(workspace, new RepairGuard());
   }

   BoundedRepairService(Workspace workspace, RepairGuard guard) {
      this.workspace = Objects.requireNonNull(workspace, "workspace");
      this.guard = Objects.requireNonNull(guard, "guard");
   }

   public RepairResult repair(RepairRequest request) {
      Objects.requireNonNull(request, "request");
      RepairContext context = request.context();
      String attemptRef = attemptRef(context, request.attemptId());
      if (Files.exists(workspace.resolve(attemptRef))) {
         throw new IllegalArgumentException(
            "repair attempt id was already used: " + request.attemptId());
      }

      int limit = context.maxRepairs();
      int used = usedAttempts(context);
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
      return result;
   }

   /**
    * Verifies the post-repair evidence chain: exact saved repaired-source Task 4 validation, new
    * Task 5 formal evidence for the same repaired digest and approved case, and a complete
    * formal-eligible regression batch with any incomplete/flaky outcome disclosed.
    */
   public RepairResult complete(RepairContext context, String attemptId,
                                TechnicalValidation validation, RunEvidence formalEvidence,
                                FormalRunBatch regression, List<String> disclosures) {
      Objects.requireNonNull(context, "context");
      Attempt attempt = loadAttempt(context, attemptId);
      if (!attempt.accepted()) {
         throw new IllegalStateException(
            "repair attempt " + attemptId + " was not accepted and cannot be completed");
      }
      List<ValidationIssue> issues = new ArrayList<>();

      if (validation == null) {
         addIfAbsent(issues, "validation.required",
            "the repaired source needs exact saved-source Task 4 validation");
      } else {
         boolean eligibleStatus = AutomationManifest.VERIFIED_GREEN.equals(validation.status())
            || AutomationManifest.VALIDATED_PRODUCT_RED.equals(validation.status());
         if (!eligibleStatus) {
            addIfAbsent(issues, "validation.status",
               "Task 4 validation must be verified-green or validated-product-red");
         }
         if (!validation.formalEligible()) {
            addIfAbsent(issues, "validation.not-eligible",
               "Task 4 validation is not formal-eligible");
         }
         if (!attempt.afterSourceDigest().equals(validation.sourceDigest())) {
            addIfAbsent(issues, "validation.source-digest",
               "Task 4 validation is not bound to the repaired source digest");
         }
         if (validation.runId().isBlank()) {
            addIfAbsent(issues, "validation.run-id",
               "Task 4 validation has no exact saved-source run id");
         }
      }

      if (formalEvidence == null) {
         addIfAbsent(issues, "formal-evidence.required",
            "the repaired source needs new Task 5 formal evidence");
      } else {
         if (!RunEvidence.ORIGIN_FORMAL.equals(formalEvidence.origin())) {
            addIfAbsent(issues, "formal-evidence.origin",
               "authoring/recording evidence cannot stand in for a formal run");
         }
         if (!formalEvidence.realRun()) {
            addIfAbsent(issues, "formal-evidence.not-real",
               "formal evidence must be settled, clean-reset, non-dry and non-simulated");
         }
         if (formalEvidence.modelInvoked()) {
            addIfAbsent(issues, "formal-evidence.model",
               "model-invoked evidence cannot be formal SUT evidence");
         }
         if (!RunEvidence.STATUS_PASSED.equals(formalEvidence.terminalStatus())
            && !RunEvidence.STATUS_FAILED.equals(formalEvidence.terminalStatus())) {
            addIfAbsent(issues, "formal-evidence.nonterminal",
               "formal evidence must be a terminal passed/failed run");
         }
         if (!attempt.afterSourceDigest().equals(formalEvidence.sourceDigest())) {
            addIfAbsent(issues, "formal-evidence.source-digest",
               "formal evidence is not for the repaired source digest");
         }
         if (!context.approvedCaseDigest().equals(formalEvidence.approvedCaseDigest())) {
            addIfAbsent(issues, "formal-evidence.approved-case",
               "formal evidence is not for the current approved case digest");
         }
         if (formalEvidence.runId().isBlank()) {
            addIfAbsent(issues, "formal-evidence.run-id",
               "formal evidence must carry its exact run id");
         }
         if (formalEvidence.target().provider().isBlank()) {
            addIfAbsent(issues, "formal-evidence.provider",
               "formal evidence needs explicit target/provider provenance");
         }
         String qualifier = qualifier(formalEvidence.attributes());
         if (qualifier != null) {
            addIfAbsent(issues, "formal-evidence.qualifier." + qualifier,
               "mock/model/oracle-only evidence cannot complete a repair");
         }
      }

      if (regression == null) {
         addIfAbsent(issues, "regression.required",
            "the repaired flow needs the complete formal-eligible suite regression");
      } else {
         if (!FormalRunBatch.RUN_TYPE.equals(regression.runType())) {
            addIfAbsent(issues, "regression.type",
               "the final regression must be a formal batch");
         }
         if (regression.approvedCases() <= 0) {
            addIfAbsent(issues, "regression.denominator",
               "the final regression must keep a nonempty approved-case denominator");
         }
         int accounted = regression.executed() + regression.blocked()
            + regression.unimplemented();
         if (accounted != regression.approvedCases()) {
            addIfAbsent(issues, "regression.denominator.mismatch",
               "executed + blocked + unimplemented must equal the approved cases");
         }
         boolean incomplete = regression.blocked() > 0 || regression.unimplemented() > 0
            || regression.issues().stream().anyMatch(BoundedRepairService::flaky);
         if (incomplete && blank(disclosures)) {
            addIfAbsent(issues, "flaky-incomplete.undisclosed",
               "blocked, unimplemented or flaky outcomes must be disclosed");
         }
      }

      boolean complete = issues.isEmpty();
      List<String> disclosureCopy = disclosures == null ? List.of() : List.copyOf(disclosures);
      RepairResult result = new RepairResult(RepairResult.SCHEMA, attemptId, context.caseId(),
         context.scriptRef(), context.phase(),
         complete ? RepairResult.DECISION_COMPLETED : RepairResult.DECISION_COMPLETION_REJECTED,
         true, complete, context.diagnosis(), issues, attempt.beforeSourceDigest(),
         attempt.afterSourceDigest(), attempt.attemptRef(), attempt.repairsUsed(),
         attempt.repairsLimit(), attempt.repairsRemaining(), List.of(), disclosureCopy,
         validation == null ? "" : validation.status(),
         formalEvidence == null ? "" : formalEvidence.runId());
      persistCompletion(context, attemptId, result);
      return result;
   }

   // ---- durable attempt storage ----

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
      document.put("diagnosisRunId", request.diagnosisRunId());
      document.put("evidenceRefs", request.evidenceRefs());
      document.put("issues", issues(result.issues()));
      document.put("followUps", result.followUps());
      document.put("disclosures", result.disclosures());
      write(attemptRef, document);
   }

   private void persistCompletion(RepairContext context, String attemptId, RepairResult result) {
      Map<String, Object> document = new LinkedHashMap<>();
      document.put("schema", COMPLETION_SCHEMA);
      document.put("attemptId", attemptId);
      document.put("caseId", result.caseId());
      document.put("scriptRef", result.scriptRef());
      document.put("decision", result.decision());
      document.put("complete", result.complete());
      document.put("validationStatus", result.validationStatus());
      document.put("formalRunId", result.formalRunId());
      document.put("afterSourceDigest", result.afterSourceDigest());
      document.put("issues", issues(result.issues()));
      document.put("disclosures", result.disclosures());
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
         followUps, disclosures, validationStatus, formalRunId);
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
         value.put("message", issue.message());
         values.add(value);
      }
      return values;
   }

   private static String qualifier(Map<String, Object> attributes) {
      for (String key : QUALIFIER_KEYS) {
         if (Boolean.TRUE.equals(attributes.get(key))) {
            return key;
         }
      }
      return null;
   }

   private static boolean flaky(String issue) {
      String value = issue == null ? "" : issue.toLowerCase(Locale.ROOT);
      return value.contains("flaky") || value.contains("incomplete");
   }

   private static boolean blank(List<String> values) {
      if (values == null || values.isEmpty()) {
         return true;
      }
      for (String value : values) {
         if (value != null && !value.isBlank()) {
            return false;
         }
      }
      return true;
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
}
