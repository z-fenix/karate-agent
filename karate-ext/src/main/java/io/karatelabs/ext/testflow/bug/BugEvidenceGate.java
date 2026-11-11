package io.karatelabs.ext.testflow.bug;

import io.karatelabs.ext.testflow.automation.AutomationManifest;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.diagnosis.FailureAnalysis;
import io.karatelabs.ext.testflow.diagnosis.FailureClassification;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Conservative gate for a product Bug draft.
 *
 * <p>A Bug can only be created from the complete, corroborated formal-run product-defect path:
 * the exact approved case and manifest, the exact settled failed real-provider formal run, a
 * current diagnosis bound to that run, an approved failed assertion with approved expected versus
 * real actual values, a failed step and a related run artifact. Authoring, dry-run, mock/model/
 * oracle-only, environment, requirements-review and inconclusive evidence is rejected. Required
 * evidence must be {@code origin=formal_run}; supplementary evidence keeps its own origin.</p>
 */
public final class BugEvidenceGate {

   private static final String[] SUP = {"mockOnly", "oracleOnly", "modelOnly"};
   private static final Set<String> MODEL_PROVIDERS = Set.of("mock", "oracle", "model");

   public List<ValidationIssue> validate(BugEvidence evidence) {
      List<ValidationIssue> issues = new ArrayList<>();
      if (evidence == null) {
         issues.add(ValidationIssue.of("evidence.required", "no Bug evidence was supplied"));
         return List.copyOf(issues);
      }
      validateApprovedCase(evidence, issues);
      validateFormalRun(evidence, issues);
      validateDiagnosis(evidence, issues);
      validateAssertion(evidence, issues);
      validateEvidence(evidence, issues);
      return List.copyOf(issues);
   }

   public static List<String> codes(List<ValidationIssue> issues) {
      List<String> codes = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         codes.add(issue.code());
      }
      return List.copyOf(codes);
   }

   /** The failed approved assertion outcome the draft is about, or {@code null}. */
   static RunEvidence.AssertionOutcome failedOutcome(BugEvidence evidence) {
      if (evidence == null || evidence.diagnosis() == null) {
         return null;
      }
      String assertionId = evidence.diagnosis().failedAssertionId();
      if (assertionId == null || assertionId.isBlank()) {
         return null;
      }
      for (RunEvidence.AssertionOutcome outcome : evidence.formalRun().assertions()) {
         if (outcome.actualAssertion()
            && RunEvidence.STATUS_FAILED.equals(outcome.status())
            && assertionId.equals(outcome.assertionId())) {
            return outcome;
         }
      }
      return null;
   }

   private void validateApprovedCase(BugEvidence evidence, List<ValidationIssue> issues) {
      if (!evidence.approvedCase().formal()) {
         add(issues, "case.not-formal",
            "only an approved formal canonical case may create a product Bug");
      }
      AutomationManifest manifest = evidence.manifest();
      if (!evidence.approvedCase().caseId().equals(manifest.caseId())) {
         add(issues, "manifest.case-mismatch",
            "the manifest belongs to another case: " + manifest.caseId());
      }
      if (!AutomationManifest.caseDigest(evidence.approvedCase())
         .equals(manifest.approvedCaseDigest())) {
         add(issues, "manifest.case-digest",
            "the manifest does not bind the exact approved canonical case");
      }
      if (manifest.sourceDigest().isBlank()) {
         add(issues, "manifest.source-digest", "the manifest has no exact final-source digest");
      }
      if (manifest.assertionIds().isEmpty()) {
         add(issues, "manifest.assertions",
            "the approved manifest has no assertion mapping");
      }
      if (manifest.scenarioStableIds().isEmpty()) {
         add(issues, "manifest.scenarios",
            "the approved manifest has no stable scenario mapping");
      }
   }

   private void validateFormalRun(BugEvidence evidence, List<ValidationIssue> issues) {
      RunEvidence run = evidence.formalRun();
      if (!RunEvidence.ORIGIN_FORMAL.equals(run.origin())) {
         add(issues, "formal-run.origin",
            "Bug evidence requires a formal run, not origin " + run.origin());
      }
      if (run.runId().isBlank()) {
         add(issues, "formal-run.run-id", "the formal run has no exact run id");
      }
      if (!run.settled()) {
         add(issues, "formal-run.not-settled", "the formal run is not settled");
      }
      if (run.dryRun()) {
         add(issues, "formal-run.dry-run", "a dry run can never be product proof");
      }
      if (run.simulated()) {
         add(issues, "formal-run.simulated", "a simulated run can never be product proof");
      }
      if (run.modelInvoked()) {
         add(issues, "formal-run.model-invoked",
            "a model-invoked run can never be real SUT proof");
      }
      if (!RunEvidence.STATUS_FAILED.equals(run.terminalStatus())) {
         add(issues, "formal-run.not-failed",
            "a product Bug requires a terminal failed formal run");
      }
      String qualifier = qualifier(run);
      if (!qualifier.isEmpty()) {
         add(issues, "formal-run.qualified:" + qualifier,
            "mock/model/oracle-only evidence cannot become a business Bug");
      }
      if (!evidence.formalRun().realRun()) {
         add(issues, "formal-run.not-real",
            "the run is not a real settled clean-reset execution");
      }
      RunEvidence.TargetEvidence target = run.target();
      if (target.environment().isBlank()) {
         add(issues, "target.environment", "the formal run has no environment evidence");
      }
      if (target.provider().isBlank()) {
         add(issues, "target.provider", "the formal run has no provider evidence");
      } else if (mockProvider(target.provider())) {
         add(issues, "target.provider-not-real",
            "the formal run provider is mock/model/oracle only: " + target.provider());
      }
      if (!target.navigationReached()) {
         add(issues, "target.navigation", "the authorized target was never reached");
      }
      if (target.url().isBlank() || !target.url().equals(target.reachedUrl())) {
         add(issues, "target.url", "the observed reach does not match the exact target URL");
      }
      if (!evidence.manifest().sourceDigest().equals(run.sourceDigest())) {
         add(issues, "run.source-digest",
            "the formal run source digest does not match the final saved source");
      }
      if (!evidence.manifest().approvedCaseDigest().equals(run.approvedCaseDigest())) {
         add(issues, "run.approved-case-digest",
            "the formal run is not bound to the exact approved case digest");
      }
   }

   private void validateDiagnosis(BugEvidence evidence, List<ValidationIssue> issues) {
      FailureAnalysis diagnosis = evidence.diagnosis();
      if (diagnosis.classification() != FailureClassification.PRODUCT_DEFECT_CANDIDATE) {
         add(issues, "diagnosis.not-product-defect",
            "only a product-defect-candidate diagnosis may create a Bug; got "
               + diagnosis.classification().wire());
      }
      if (!diagnosis.formal()) {
         add(issues, "diagnosis.not-formal",
            "authoring/dry-run/diagnosis-only red is not formal product proof");
      }
      if (!RunEvidence.ORIGIN_FORMAL.equals(diagnosis.origin())) {
         add(issues, "diagnosis.origin",
            "the diagnosis is not bound to formal-run evidence: " + diagnosis.origin());
      }
      if (!evidence.formalRun().runId().equals(diagnosis.runId())
         || diagnosis.runId().isBlank()) {
         add(issues, "diagnosis.run-mismatch",
            "the diagnosis is not bound to the exact current formal run");
      }
      if (!evidence.approvedCase().caseId().equals(diagnosis.caseId())) {
         add(issues, "diagnosis.case-mismatch",
            "the diagnosis belongs to another approved case");
      }
      if (!evidence.manifest().approvedCaseDigest().equals(diagnosis.approvedCaseDigest())
         || !evidence.manifest().approvedCaseDigest().equals(
            evidence.formalRun().approvedCaseDigest())) {
         add(issues, "diagnosis.approved-case-digest",
            "the diagnosis is not bound to the exact approved case digest");
      }
      if (!evidence.manifest().sourceDigest().equals(diagnosis.sourceDigest())
         || !evidence.manifest().sourceDigest().equals(evidence.formalRun().sourceDigest())) {
         add(issues, "diagnosis.source-digest",
            "the diagnosis is not bound to the exact final source digest");
      }
      if (diagnosis.evidenceRefs().isEmpty()
         || diagnosis.evidenceRefs().stream().noneMatch(ref ->
            ref.contains(evidence.formalRun().runId()))) {
         add(issues, "diagnosis.evidence-refs",
            "the diagnosis does not reference the exact run artifact");
      }
      if (!diagnosis.missingEvidence().isEmpty()) {
         add(issues, "diagnosis.missing-evidence",
            "the diagnosis still has unresolved missing evidence: "
               + diagnosis.missingEvidence());
      }
      if (!diagnosis.corroboratingEvidence().contains("approved-expected-vs-real-actual")
         || !diagnosis.corroboratingEvidence().contains("target-provider.provenance")) {
         add(issues, "diagnosis.corroboration",
            "the diagnosis is not corroborated by approved expected versus real actual provider "
               + "evidence");
      }
   }

   private void validateAssertion(BugEvidence evidence, List<ValidationIssue> issues) {
      RunEvidence.AssertionOutcome outcome = failedOutcome(evidence);
      if (outcome == null) {
         add(issues, "failed-assertion.missing",
            "no executed failed approved assertion outcome was found");
         return;
      }
      if (!evidence.manifest().assertionIds().contains(outcome.assertionId())) {
         add(issues, "assertion.not-approved",
            "the failed assertion is not in the approved assertion mapping");
      }
      if (!evidence.manifest().scenarioStableIds().contains(outcome.scenarioStableId())) {
         add(issues, "scenario.not-approved",
            "the failed scenario is not in the approved stable scenario mapping");
      }
      boolean exactPair = evidence.formalRun().selectedUnits().stream().anyMatch(unit ->
         unit.selected() && unit.scenarioStableId().equals(outcome.scenarioStableId())
            && unit.assertionIds().contains(outcome.assertionId()));
      if (!exactPair) {
         add(issues, "assertion-scenario.not-approved",
            "the failed assertion and scenario are not an exact approved pair");
      }
      if (outcome.expected().isBlank() || outcome.actual().isBlank()) {
         add(issues, "expected-actual.missing",
            "approved expected and real actual evidence are required");
      }
      if (outcome.expected().equals(outcome.actual())) {
         add(issues, "expected-actual.equal",
            "expected and actual cannot be equal for a product failure");
      }
      if (outcome.failedStep().isBlank()) {
         add(issues, "failed-step.missing", "the failed step evidence is required");
      }
      FailureAnalysis diagnosis = evidence.diagnosis();
      if (!outcome.expected().equals(diagnosis.expected())
         || !outcome.actual().equals(diagnosis.actual())) {
         add(issues, "diagnosis.expected-actual",
            "the diagnosis expected/actual do not match the formal run outcome");
      }
      if (!outcome.assertionId().equals(diagnosis.failedAssertionId())) {
         add(issues, "diagnosis.assertion",
            "the diagnosis is bound to another assertion id");
      }
   }

   private void validateEvidence(BugEvidence evidence, List<ValidationIssue> issues) {
      Map<String, BugEvidence.Evidence> required = new LinkedHashMap<>();
      boolean relatedArtifact = false;
      for (BugEvidence.Evidence value : evidence.evidence()) {
         if (!BugEvidence.ORIGINS.contains(value.origin())) {
            add(issues, "evidence.origin.unknown:" + value.evidenceId(),
               "unknown evidence origin: " + value.origin());
         }
         if (!value.relativePath().isBlank()) {
            validatePath(value, issues);
            if (value.sha256().isBlank()) {
               add(issues, "evidence.digest.required:" + value.evidenceId(),
                  "an evidence path must carry its exact SHA-256");
            } else if (!value.sha256().matches("[0-9a-f]{64}")) {
               add(issues, "evidence.digest.invalid:" + value.evidenceId(),
                  "evidence SHA-256 must be 64 lowercase hexadecimal characters");
            } else {
               relatedArtifact = true;
            }
         }
         if (BugEvidence.isRequiredType(value.type()) && !required.containsKey(value.type())) {
            required.put(value.type(), value);
         }
      }
      for (String type : BugEvidence.REQUIRED_EVIDENCE_TYPES) {
         BugEvidence.Evidence value = required.get(type);
         if (value == null) {
            add(issues, "evidence.required:" + type,
               "required " + type + " evidence is missing");
            continue;
         }
         if (!BugEvidence.ORIGIN_FORMAL_RUN.equals(value.origin())) {
            add(issues, "evidence.origin:" + type + ":" + value.origin(),
               "required " + type + " evidence must have origin=formal_run");
         }
         if (!evidence.formalRun().runId().equals(value.runId())) {
            add(issues, "evidence.run:" + type,
               "required " + type + " evidence is not bound to the exact formal run");
         }
         if (value.relativePath().isBlank()) {
            add(issues, "evidence.path.required:" + type,
               "required " + type + " evidence needs an original run artifact path");
         } else if (!value.sha256().matches("[0-9a-f]{64}")) {
            add(issues, "evidence.digest.required:" + type,
               "required " + type + " evidence needs its exact SHA-256");
         }
      }
      if (!relatedArtifact) {
         add(issues, "evidence.artifact.required",
            "at least one related run artifact with an exact digest is required");
      }
   }

   private static void validatePath(BugEvidence.Evidence value, List<ValidationIssue> issues) {
      String path = value.relativePath().replace('\\', '/');
      if (path.startsWith("/") || path.matches("^[A-Za-z]:/.*")
         || path.equals("..") || path.startsWith("../") || path.contains("/../")
         || path.endsWith("/..")) {
         add(issues, "evidence.path.unsafe:" + value.evidenceId(),
            "evidence paths must stay inside the flow workspace");
      }
   }

   private static String qualifier(RunEvidence evidence) {
      for (String key : SUP) {
         Object value = evidence.attributes().get(key);
         if (Boolean.TRUE.equals(value)
            || (value instanceof String text && "true".equalsIgnoreCase(text.trim()))) {
            return key;
         }
      }
      Object declared = evidence.attributes().get("evidenceQualifier");
      if (declared instanceof String text) {
         String lower = text.toLowerCase(Locale.ROOT);
         if (lower.contains("mock")) {
            return "mockOnly";
         }
         if (lower.contains("oracle")) {
            return "oracleOnly";
         }
         if (lower.contains("model")) {
            return "modelOnly";
         }
      }
      String provider = lower(evidence.target().provider());
      String attributed = lower(string(evidence.attributes().get("provider")));
      for (String word : MODEL_PROVIDERS) {
         if (provider.contains(word)) {
            return switch (word) {
               case "mock" -> "mockOnly";
               case "oracle" -> "oracleOnly";
               default -> "modelOnly";
            };
         }
      }
      for (String word : MODEL_PROVIDERS) {
         if (attributed.contains(word)) {
            return switch (word) {
               case "mock" -> "mockOnly";
               case "oracle" -> "oracleOnly";
               default -> "modelOnly";
            };
         }
      }
      return "";
   }

   private static boolean mockProvider(String provider) {
      String lower = lower(provider);
      for (String word : MODEL_PROVIDERS) {
         if (lower.contains(word)) {
            return true;
         }
      }
      return false;
   }

   private static String string(Object value) {
      return value instanceof String text ? text : "";
   }

   private static String lower(String value) {
      return value == null ? "" : value.toLowerCase(Locale.ROOT);
   }

   private static void add(List<ValidationIssue> issues, String code, String message) {
      for (ValidationIssue issue : issues) {
         if (issue.code().equals(code)) {
            return;
         }
      }
      issues.add(ValidationIssue.of(code, message));
   }
}
