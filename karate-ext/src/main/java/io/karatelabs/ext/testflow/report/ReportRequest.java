package io.karatelabs.ext.testflow.report;

import io.karatelabs.ext.testflow.bug.BugDraft;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.execution.CaseExecutionResult;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Complete input to one execution report.
 *
 * <p>The request is evidence, not authority: it never reruns a test, writes an approval, or
 * creates a Bug. The service accounts for every approved selected case, including blocked and
 * unimplemented ones, and keeps case, scenario, step, assertion and run counts separate.</p>
 */
public record ReportRequest(
   String flowId,
   Workspace workspace,
   String outputDir,
   List<CaseInput> cases,
   List<BugDraft> bugs,
   List<BugRejection> notCreatedBugs,
   FlowSummary summary,
   List<RepairSummary> repairs,
   List<AnalysisSummary> analyses,
   List<String> integrityIssues,
   List<Map<String, Object>> helperHistory
) {

   public static final String DEFAULT_OUTPUT_DIR = "reports";

   /** Compatibility constructor; helper history is a separate read-only observation, never a case. */
   public ReportRequest(String flowId, Workspace workspace, String outputDir, List<CaseInput> cases,
                        List<BugDraft> bugs, List<BugRejection> notCreatedBugs, FlowSummary summary,
                        List<RepairSummary> repairs, List<AnalysisSummary> analyses, List<String> integrityIssues) {
      this(flowId, workspace, outputDir, cases, bugs, notCreatedBugs, summary, repairs, analyses,
         integrityIssues, List.of());
   }

   public ReportRequest {
      helperHistory = helperHistory.stream().map(Map::copyOf).toList();
      if (flowId == null || flowId.isBlank()) {
         throw new IllegalArgumentException("flowId must not be blank");
      }
      outputDir = outputDir == null || outputDir.isBlank() ? DEFAULT_OUTPUT_DIR : outputDir;
      List<CaseInput> caseCopy = new ArrayList<>(Objects.requireNonNull(cases, "cases"));
      for (CaseInput value : caseCopy) {
         Objects.requireNonNull(value, "cases must not contain null values");
      }
      cases = List.copyOf(caseCopy);
      bugs = List.copyOf(Objects.requireNonNull(bugs, "bugs"));
      notCreatedBugs = List.copyOf(Objects.requireNonNull(notCreatedBugs, "notCreatedBugs"));
      summary = summary == null ? FlowSummary.empty() : summary;
      repairs = List.copyOf(Objects.requireNonNull(repairs, "repairs"));
      analyses = List.copyOf(Objects.requireNonNull(analyses, "analyses"));
      List<String> issueCopy = new ArrayList<>(
         Objects.requireNonNull(integrityIssues, "integrityIssues"));
      for (String issue : issueCopy) {
         if (issue == null || issue.isBlank()) {
            throw new IllegalArgumentException("integrity issues must not be blank");
         }
      }
      integrityIssues = List.copyOf(issueCopy);
   }

   /** One approved selected case with its business result and saved evidence linkage. */
   public record CaseInput(
      CanonicalCase approvedCase,
      CaseExecutionResult execution,
      String scriptRef,
      List<String> scenarioIds,
      List<String> assertionIds,
      List<ArtifactRef> evidenceRefs,
      String automationStatus,
      String technicalValidation,
      boolean blocked,
      boolean unimplemented,
      boolean mockModelOracleTechnicalGreen,
      String bugId,
      List<String> disclosures
   ) {

      public CaseInput {
         approvedCase = Objects.requireNonNull(approvedCase, "approvedCase");
         execution = Objects.requireNonNull(execution, "execution");
         if (!approvedCase.caseId().equals(execution.caseId())) {
            throw new IllegalArgumentException(
               "the approved case and business result use different case ids");
         }
         scriptRef = text(scriptRef);
         scenarioIds = copy("scenarioIds", scenarioIds);
         assertionIds = copy("assertionIds", assertionIds);
         evidenceRefs = List.copyOf(Objects.requireNonNull(evidenceRefs, "evidenceRefs"));
         automationStatus = text(automationStatus);
         technicalValidation = text(technicalValidation);
         bugId = text(bugId);
         disclosures = copy("disclosures", disclosures);
      }

      public static CaseInput of(CanonicalCase approvedCase, CaseExecutionResult execution) {
         return new CaseInput(approvedCase, execution, "", List.of(), List.of(), List.of(), "",
            "", false, false, false, "", List.of());
      }

      public CaseInput withBlocked(boolean value) {
         return new CaseInput(approvedCase, execution, scriptRef, scenarioIds, assertionIds,
            evidenceRefs, automationStatus, technicalValidation, value, unimplemented,
            mockModelOracleTechnicalGreen, bugId, disclosures);
      }

      public CaseInput withUnimplemented(boolean value) {
         return new CaseInput(approvedCase, execution, scriptRef, scenarioIds, assertionIds,
            evidenceRefs, automationStatus, technicalValidation, blocked, value,
            mockModelOracleTechnicalGreen, bugId, disclosures);
      }

      public CaseInput withMockModelOracleTechnicalGreen(boolean value) {
         return new CaseInput(approvedCase, execution, scriptRef, scenarioIds, assertionIds,
            evidenceRefs, automationStatus, technicalValidation, blocked, unimplemented, value,
            bugId, disclosures);
      }
   }

   /** One source/approval input whose exact bytes are verified during export. */
   public enum InputRoot { PROJECT, WORKSPACE }

   public record InputRecord(
      String path,
      String sha256,
      long size,
      String kind,
      String description,
      InputRoot root
   ) {
      public InputRecord(String path, String sha256, long size, String kind, String description) {
         this(path, sha256, size, kind, description, InputRoot.WORKSPACE);
      }
      public InputRecord {
         Objects.requireNonNull(root, "input ownership root");
         if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("input path must not be blank");
         }
         sha256 = text(sha256);
         if (!sha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
               "required report inputs must carry a 64-hex SHA-256");
         }
         if (size < 0) {
            throw new IllegalArgumentException("input size must not be negative");
         }
         kind = text(kind);
         description = text(description);
      }
   }

   /** The non-case report sections required by spec §13. */
   public record FlowSummary(
      List<InputRecord> inputs,
      String admissionConclusion,
      List<String> acceptedRisks,
      List<String> exclusions,
      List<String> candidateGaps,
      Map<String, Integer> caseSetDistribution,
      Map<String, Integer> automationDistribution,
      Map<String, Integer> technicalValidationDistribution,
      int mockOnlyTechnicalGreen,
      int oracleOnlyTechnicalGreen,
      int modelOnlyTechnicalGreen,
      int notAsserted,
      int recordedRunCount,
      String targetEnvironment,
      String target,
      String provider,
      String configVersion,
      String browser,
      String protocol,
      List<String> capabilityLimitations,
      List<String> requirementMatrix,
      List<String> requirementGaps,
      String readiness,
      List<String> apiCoverage,
      List<String> ruleCoverage,
      List<String> evidenceQualifiers,
      List<String> regressionScope,
      Map<String, String> unselectedReasons,
      List<String> disclosures
   ) {

      public FlowSummary {
         inputs = List.copyOf(Objects.requireNonNull(inputs, "inputs"));
         admissionConclusion = text(admissionConclusion);
         acceptedRisks = copy("acceptedRisks", acceptedRisks);
         exclusions = copy("exclusions", exclusions);
         candidateGaps = copy("candidateGaps", candidateGaps);
         caseSetDistribution = counts(caseSetDistribution);
         automationDistribution = counts(automationDistribution);
         technicalValidationDistribution = counts(technicalValidationDistribution);
         if (mockOnlyTechnicalGreen < 0 || oracleOnlyTechnicalGreen < 0
            || modelOnlyTechnicalGreen < 0 || notAsserted < 0 || recordedRunCount < 0) {
            throw new IllegalArgumentException("report distribution counts must not be negative");
         }
         targetEnvironment = text(targetEnvironment);
         target = text(target);
         provider = text(provider);
         configVersion = text(configVersion);
         browser = text(browser);
         protocol = text(protocol);
         capabilityLimitations = copy("capabilityLimitations", capabilityLimitations);
         requirementMatrix = copy("requirementMatrix", requirementMatrix);
         requirementGaps = copy("requirementGaps", requirementGaps);
         readiness = text(readiness);
         apiCoverage = copy("apiCoverage", apiCoverage);
         ruleCoverage = copy("ruleCoverage", ruleCoverage);
         evidenceQualifiers = copy("evidenceQualifiers", evidenceQualifiers);
         regressionScope = copy("regressionScope", regressionScope);
         Map<String, String> unselected = new LinkedHashMap<>();
         if (unselectedReasons != null) {
            unselectedReasons.forEach((key, value) -> unselected.put(text(key), text(value)));
         }
         unselectedReasons = Map.copyOf(unselected);
         disclosures = copy("disclosures", disclosures);
      }

      public static FlowSummary empty() {
         return new FlowSummary(List.of(), "", List.of(), List.of(), List.of(), Map.of(), Map.of(),
            Map.of(), 0, 0, 0, 0, 0, "", "", "", "", "", "", List.of(), List.of(), List.of(), "",
            List.of(), List.of(), List.of(), List.of(), Map.of(), List.of());
      }

      public FlowSummary withInputs(List<InputRecord> values) {
         return new FlowSummary(values, admissionConclusion, acceptedRisks, exclusions,
            candidateGaps, caseSetDistribution, automationDistribution,
            technicalValidationDistribution, mockOnlyTechnicalGreen, oracleOnlyTechnicalGreen,
            modelOnlyTechnicalGreen, notAsserted, recordedRunCount, targetEnvironment, target,
            provider, configVersion, browser, protocol, capabilityLimitations, requirementMatrix,
            requirementGaps, readiness, apiCoverage, ruleCoverage, evidenceQualifiers,
            regressionScope, unselectedReasons, disclosures);
      }
   }

   /** A formal failure that cannot become a Bug, with the conservative reason. */
   public record BugRejection(String caseId, String runId, String classification, String reason) {
      public BugRejection {
         caseId = text(caseId);
         runId = text(runId);
         classification = text(classification);
         if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("a Bug rejection reason must not be blank");
         }
      }
   }

   /** Saved repair attempt/completion summary; analysis only, never a business case count. */
   public record RepairSummary(
      String attemptId,
      String caseId,
      String scriptRef,
      String phase,
      String decision,
      boolean accepted,
      boolean complete,
      String classification,
      String diagnosisRunId,
      String failedAssertionId,
      String expected,
      String actual,
      List<String> evidenceRefs,
      String beforeSourceDigest,
      String afterSourceDigest,
      List<String> followUps,
      List<String> disclosures
   ) {

      public RepairSummary {
         attemptId = text(attemptId);
         caseId = text(caseId);
         scriptRef = text(scriptRef);
         phase = text(phase);
         decision = text(decision);
         classification = text(classification);
         diagnosisRunId = text(diagnosisRunId);
         failedAssertionId = text(failedAssertionId);
         expected = text(expected);
         actual = text(actual);
         evidenceRefs = copy("evidenceRefs", evidenceRefs);
         beforeSourceDigest = text(beforeSourceDigest);
         afterSourceDigest = text(afterSourceDigest);
         followUps = copy("followUps", followUps);
         disclosures = copy("disclosures", disclosures);
      }
   }

   /** Saved conditional auxiliary analysis; counted separately from business cases/scenarios. */
   public record AnalysisSummary(
      String kind,
      String path,
      String triggerOrigin,
      String reviewStatus,
      List<String> inputEvidenceRefs,
      List<String> ruleHits,
      List<String> evidenceGaps
   ) {

      public AnalysisSummary {
         kind = text(kind);
         path = text(path);
         triggerOrigin = text(triggerOrigin);
         reviewStatus = text(reviewStatus);
         inputEvidenceRefs = copy("inputEvidenceRefs", inputEvidenceRefs);
         ruleHits = copy("ruleHits", ruleHits);
         evidenceGaps = copy("evidenceGaps", evidenceGaps);
      }
   }

   private static Map<String, Integer> counts(Map<String, Integer> values) {
      Map<String, Integer> copy = new LinkedHashMap<>();
      if (values != null) {
         values.forEach((key, value) -> copy.put(text(key), value == null ? 0 : value));
      }
      return Map.copyOf(copy);
   }

   private static List<String> copy(String name, List<String> values) {
      List<String> copy = new ArrayList<>(values == null ? List.of() : values);
      for (String value : copy) {
         if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not contain blank values");
         }
      }
      return List.copyOf(copy);
   }

   private static String text(String value) {
      return value == null ? "" : value;
   }
}
