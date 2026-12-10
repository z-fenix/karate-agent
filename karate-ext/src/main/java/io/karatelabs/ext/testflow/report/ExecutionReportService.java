package io.karatelabs.ext.testflow.report;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.MaxPaths;
import io.karatelabs.ext.common.ReportHtmlBuilder;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.automation.ApprovedAuthoring;
import io.karatelabs.ext.requirements.jsapi.Requirement;
import io.karatelabs.ext.testflow.automation.web.WebBrowserChannel;
import io.karatelabs.ext.testflow.bug.BugDraft;
import io.karatelabs.ext.testflow.bug.BugDraftService;
import io.karatelabs.ext.testflow.bug.BugEvidence;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.core.ArtifactRef;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.TraceLink;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import io.karatelabs.ext.testflow.design.CaseGrouper;
import io.karatelabs.ext.testflow.design.GroupedCases;
import io.karatelabs.ext.testflow.diagnosis.DiagnosisRequest;
import io.karatelabs.ext.testflow.diagnosis.FailureAnalysis;
import io.karatelabs.ext.testflow.diagnosis.FailureClassification;
import io.karatelabs.ext.testflow.diagnosis.FailureDiagnosisService;
import io.karatelabs.ext.testflow.execution.ApprovedEvidenceIndex;
import io.karatelabs.ext.testflow.execution.CaseExecutionHistory;
import io.karatelabs.ext.testflow.execution.CaseExecutionResult;
import io.karatelabs.ext.testflow.execution.ExecutionEvidenceLinker;
import io.karatelabs.ext.testflow.execution.ExecutionResultJoiner;
import io.karatelabs.ext.testflow.execution.RunEvidence;
import io.karatelabs.ext.testflow.execution.StaticEligibility;
import io.karatelabs.ext.testflow.export.MindMapExporter;
import io.karatelabs.ext.testflow.export.ExportManifest;
import io.karatelabs.ext.testflow.export.ExportPublisher;
import io.karatelabs.ext.testflow.export.ExportIntegrityValidator;
import io.karatelabs.ext.testflow.core.ArtifactIO;
import io.karatelabs.ext.testflow.export.XlsxSupport;
import java.io.IOException;
import java.io.StringReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds and exports the complete execution report and native report links.
 *
 * <p>{@link #build(ReportRequest)} is pure aggregation. {@link #export(ReportRequest)} only
 * re-reads/re-verifies already saved evidence and writes confined offline artifacts: it never
 * starts a runner, browser, model, network socket, tracker or database, and adds no approval.
 * Every output is confined to the designated workspace output directory with traversal/symlink
 * checks. Digest/link/CRC failures downgrade the report to {@code INCOMPLETE} so a partial or
 * tampered evidence set can never produce a success summary.</p>
 */
public final class ExecutionReportService {

   public static final String JSON_FILE = "test-report.json";
   public static final String MARKDOWN_FILE = "test-report.md";
   public static final String HTML_FILE = "test-report.html";
   public static final String XLSX_FILE = "test-report.xlsx";
   public static final String JUNIT_FILE = "karate/junit.xml";
   public static final String KARATE_SUMMARY_FILE = "karate/flow-summary.json";
   public static final String NATIVE_DIRECTORY = "karate/native";
   public static final String COVERAGE_JSON_FILE = "coverage/coverage.json";
   public static final String COVERAGE_HTML_FILE = "coverage/coverage.html";
   public static final String TRACEABILITY_JSON_FILE = "traceability/traceability.json";
   public static final String TRACEABILITY_HTML_FILE = "traceability/traceability.html";
   public static final String TRACEABILITY_CSV_FILE = "traceability/traceability.csv";
   public static final String MINDMAP_XMIND_FILE = "mindmap.xmind";
   public static final String MINDMAP_FREEMIND_FILE = "mindmap.mm";
   public static final String MINDMAP_HTML_FILE = "mindmap.html";

   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final ArtifactLimits LIMITS = ArtifactLimits.defaults();
   private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
   private static final Pattern INVALID_XML_CHARACTER =
      Pattern.compile("[^\\x09\\x0A\\x0D\\x20-\\x{D7FF}\\x{E000}-\\x{FFFD}\\x{10000}-\\x{10FFFF}]");

   private final ArtifactLimits limits;
   private final io.karatelabs.ext.testflow.export.ExportRedactor redaction;

   public ExecutionReportService() {
      this(LIMITS);
   }

   ExecutionReportService(ArtifactLimits limits) {
      this(limits, java.util.function.UnaryOperator.identity());
   }

   public ExecutionReportService(ArtifactLimits limits, java.util.function.UnaryOperator<String> redactor) {
      this.limits = Objects.requireNonNull(limits, "limits");
      this.redaction = new io.karatelabs.ext.testflow.export.ExportRedactor(redactor);
   }

   // ---- pure aggregation ----

   public TestReport build(ReportRequest request) {
      Objects.requireNonNull(request, "request");
      List<TestReport.CaseReport> cases = new ArrayList<>();
      Set<String> caseIds = new LinkedHashSet<>();
      Set<String> runIds = new LinkedHashSet<>();
      int passed = 0;
      int failed = 0;
      int pending = 0;
      int notRun = 0;
      int blocked = 0;
      int unimplemented = 0;
      int scenarios = 0;
      int steps = 0;
      int assertions = 0;
      int executedUnique = 0;
      int mockOnly = 0;
      for (ReportRequest.CaseInput input : request.cases()) {
         if (!caseIds.add(input.approvedCase().caseId())) {
            throw new IllegalArgumentException(
               "the report accounts for a duplicate approved case: "
                  + input.approvedCase().caseId());
         }
         CaseExecutionResult execution = input.execution();
         if (input.blocked() || input.unimplemented() || input.mockModelOracleTechnicalGreen()
            || !execution.evidenceQualifier().isBlank()
            || !"formal".equals(execution.runType())) {
            if (CaseExecutionResult.PASS.equals(execution.executionResult())
               || CaseExecutionResult.FAIL.equals(execution.executionResult())) {
               List<String> adjustedIssues = new ArrayList<>(execution.issues());
               adjustedIssues.add("business.result.pending:"
                  + (input.mockModelOracleTechnicalGreen()
                     || !execution.evidenceQualifier().isBlank()
                        ? "mock-model-oracle-technical-evidence"
                        : "not-a-formal-business-result"));
               execution = new CaseExecutionResult(execution.caseId(),
                  CaseExecutionResult.PENDING, execution.rawStatus(),
                  execution.evidenceQualifier(), execution.runId(), execution.runType(),
                  execution.sourceDigest(), execution.failureClassification(), false,
                  execution.scenarioCount(), execution.stepCount(),
                  execution.uniqueCaseCount(), adjustedIssues);
            }
         }
         switch (execution.executionResult()) {
            case CaseExecutionResult.PASS -> passed++;
            case CaseExecutionResult.FAIL -> failed++;
            case CaseExecutionResult.PENDING -> pending++;
            default -> notRun++;
         }
         if (input.blocked()) {
            blocked++;
         }
         if (input.unimplemented()) {
            unimplemented++;
         }
         if (input.mockModelOracleTechnicalGreen()
            || !execution.evidenceQualifier().isBlank()) {
            mockOnly++;
         }
         scenarios += execution.scenarioCount();
         steps += execution.stepCount();
         assertions += input.assertionIds().size();
         executedUnique += execution.uniqueCaseCount();
         if (!execution.runId().isBlank()) {
            runIds.add(execution.runId());
         }
         cases.add(caseReport(input, execution));
      }
      Set<String> issues = new LinkedHashSet<>(redactAll(request.integrityIssues()));
      List<BugDraft> bugs = new ArrayList<>();
      List<ReportRequest.BugRejection> rejections = new ArrayList<>();
      for (ReportRequest.BugRejection rejection : request.notCreatedBugs()) {
         rejections.add(new ReportRequest.BugRejection(BugDraftService.redact(rejection.caseId()),
            BugDraftService.redact(rejection.runId()),
            BugDraftService.redact(rejection.classification()),
            BugDraftService.redact(rejection.reason())));
      }
      for (BugDraft bug : request.bugs()) {
         List<io.karatelabs.ext.testflow.core.ValidationIssue> verified;
         if (request.workspace() == null) {
            verified = List.of(io.karatelabs.ext.testflow.core.ValidationIssue.of(
               "bug.workspace", "a Bug cannot be trusted without the flow workspace"));
         } else {
            try {
               verified = new BugDraftService().verifySaved(request.workspace(), bug);
            } catch (io.karatelabs.ext.testflow.core.ApprovalRequiredException e) {
               verified = List.of(io.karatelabs.ext.testflow.core.ValidationIssue.of(
                  "bug.approval", "a current T approval is required"));
            }
         }
         if (verified.isEmpty()) {
            bugs.add(redactBugDraft(bug));
         } else {
            issues.add("integrity.bug.untrusted:" + BugDraftService.redact(bug.bugId()));
            rejections.add(new ReportRequest.BugRejection(bug.caseId(), bug.runId(),
               bug.classification(), "untrusted Bug sidecar: " + verified.get(0).code()));
         }
      }
      String verdict;
      if (!issues.isEmpty()) {
         verdict = TestReport.INCOMPLETE;
      } else if (failed > 0) {
         verdict = TestReport.FAIL;
      } else if (passed == cases.size() && blocked == 0 && unimplemented == 0
         && pending == 0 && notRun == 0) {
         verdict = TestReport.PASS;
      } else {
         verdict = TestReport.INCOMPLETE;
      }
      ReportRequest sanitized = new ReportRequest(request.flowId(), request.workspace(),
         request.outputDir(), request.cases(), bugs, rejections, request.summary(),
         request.repairs(), request.analyses(), List.of(), request.helperHistory());
      Map<String, Object> sections = sections(sanitized, cases, passed, failed, pending, notRun,
         blocked, unimplemented, scenarios, steps, assertions, runIds.size(), mockOnly,
         executedUnique);
      return new TestReport(TestReport.SCHEMA, request.flowId(), verdict, cases.size(),
         executedUnique, passed, failed, pending, notRun, blocked, unimplemented, scenarios,
         steps, assertions, runIds.size(), mockOnly, cases, bugs, rejections,
         sections, List.copyOf(issues), redactAll(request.summary().disclosures()));
   }

   private static BugDraft redactBugDraft(BugDraft bug) {
      Object value = redactValue(bug.toMap());
      if (!(value instanceof Map<?, ?> map)) {
         throw new IllegalStateException("cannot redact the Bug draft");
      }
      @SuppressWarnings("unchecked")
      Map<String, Object> redacted = (Map<String, Object>) map;
      return BugDraft.fromMap(redacted);
   }

   private TestReport.CaseReport caseReport(ReportRequest.CaseInput input,
                                            CaseExecutionResult execution) {
      List<String> issues = new ArrayList<>();
      for (String issue : execution.issues()) {
         issues.add(BugDraftService.redact(issue));
      }
      return new TestReport.CaseReport(BugDraftService.redact(input.approvedCase().caseId()),
         BugDraftService.redact(input.approvedCase().title()),
         BugDraftService.redact(input.approvedCase().module()),
         BugDraftService.redact(input.approvedCase().priority()),
         execution.executionResult(), BugDraftService.redact(execution.rawStatus()),
         BugDraftService.redact(execution.runType()), BugDraftService.redact(execution.runId()),
         BugDraftService.redact(execution.evidenceQualifier()),
         BugDraftService.redact(execution.failureClassification()),
         execution.diagnosisRequired(), BugDraftService.redact(execution.sourceDigest()),
         BugDraftService.redact(input.scriptRef()), redactAll(input.scenarioIds()),
         redactAll(input.assertionIds()), input.blocked(), input.unimplemented(),
         input.mockModelOracleTechnicalGreen(), BugDraftService.redact(input.bugId()),
         input.evidenceRefs().stream().map(ArtifactRef::path).map(BugDraftService::redact)
            .toList(),
         redactAll(input.disclosures()), issues, BugDraftService.redact(input.automationStatus()),
         BugDraftService.redact(input.technicalValidation()),
         TraceLink.forCase(input.approvedCase()).stream().map(link -> new TraceLink(
            BugDraftService.redact(link.requirementCriterion()), BugDraftService.redact(link.testPointId()),
            redactAll(link.plannedAssertions()))).toList());
   }

   private Map<String, Object> sections(ReportRequest request,
                                        List<TestReport.CaseReport> cases, int passed,
                                        int failed, int pending, int notRun, int blocked,
                                        int unimplemented, int scenarios, int steps,
                                        int assertions, int runCount, int mockOnly,
                                        int executedUnique) {
      ReportRequest.FlowSummary summary = request.summary();
      Map<String, Object> sections = new LinkedHashMap<>();
      sections.put("1-inputs", section(TestReport.SECTION_TITLES.get(0),
         Map.of("inputs", summary.inputs().stream().map(ExecutionReportService::inputMap)
            .toList())));
      sections.put("2-admission", section(TestReport.SECTION_TITLES.get(1),
         map("admissionConclusion", summary.admissionConclusion(),
            "acceptedRisks", summary.acceptedRisks(), "exclusions", summary.exclusions(),
            "candidateGaps", summary.candidateGaps())));
      Map<String, Object> distribution = map(
         "caseSetDistribution", summary.caseSetDistribution(),
         "automationDistribution", summary.automationDistribution(),
         "technicalValidationDistribution", summary.technicalValidationDistribution(),
         "mockOnlyTechnicalGreen", summary.mockOnlyTechnicalGreen(),
         "oracleOnlyTechnicalGreen", summary.oracleOnlyTechnicalGreen(),
         "modelOnlyTechnicalGreen", summary.modelOnlyTechnicalGreen(),
         "notAsserted", summary.notAsserted(),
         "recordedRunCount", summary.recordedRunCount(),
         "uniqueApprovedCases", cases.size(), "scenarios", scenarios, "steps", steps,
         "assertions", assertions, "runs", runCount, "mockModelOracleOnly", mockOnly);
      sections.put("3-distribution", section(TestReport.SECTION_TITLES.get(2), distribution));
      sections.put("4-results", section(TestReport.SECTION_TITLES.get(3), map(
         "selected", cases.size(), "passed", passed, "failed", failed, "pending", pending,
         "notRun", notRun, "blocked", blocked, "unimplemented", unimplemented,
         "rawScenarioCount", scenarios, "rawStepCount", steps,
         "rawAssertionCount", assertions, "rawRunCount", runCount,
         "uniqueExecutionCaseCount", executedUnique,
         "mockModelOracleOnlyTechnicalGreen", mockOnly,
         "note", "mock/model/oracle-only technical green is disclosed separately and is never "
            + "counted as a business pass")));
      List<Map<String, Object>> layers = new ArrayList<>();
      for (TestReport.CaseReport value : cases) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("caseId", value.caseId());
         row.put("runType", value.runType());
         row.put("runId", value.runId());
         layers.add(row);
      }
      sections.put("5-layers", section(TestReport.SECTION_TITLES.get(4), map(
         "layers", layers, "formalRuns", runCount,
         "authoringEvidenceCountedAsBusiness", 0, "dryRunEvidenceCountedAsBusiness", 0,
         "disclosures", request.summary().disclosures())));
      List<Map<String, Object>> traceability = new ArrayList<>();
      for (TestReport.CaseReport value : cases) {
         traceability.add(map("caseId", value.caseId(), "scriptRef", value.scriptRef(),
            "scenarioIds", value.scenarioIds(), "assertionIds", value.assertionIds(),
            "designTraceability", value.traceRows(),
            "runId", value.runId(), "failureClassification", value.failureClassification(),
            "bugId", value.bugId(), "evidenceRefs", value.evidenceRefs(),
            "issues", value.issues(), "disclosures", value.disclosures()));
      }
      sections.put("6-traceability", section(TestReport.SECTION_TITLES.get(5),
         Map.of("links", traceability)));
      sections.put("7-coverage", section(TestReport.SECTION_TITLES.get(6), map(
         "requirementMatrix", summary.requirementMatrix(),
         "requirementGaps", summary.requirementGaps(), "readiness", summary.readiness(),
         "apiCoverage", summary.apiCoverage(), "ruleCoverage", summary.ruleCoverage(),
         "evidenceQualifiers", summary.evidenceQualifiers())));
      sections.put("8-environment", section(TestReport.SECTION_TITLES.get(7), map(
         "targetEnvironment", summary.targetEnvironment(), "target", summary.target(),
         "provider", summary.provider(), "configVersion", summary.configVersion(),
         "browser", summary.browser(), "protocol", summary.protocol(),
         "capabilityLimitations", summary.capabilityLimitations())));
      List<Map<String, Object>> failures = new ArrayList<>();
      for (TestReport.CaseReport value : cases) {
         if (CaseExecutionResult.FAIL.equals(value.executionResult())
            || CaseExecutionResult.PENDING.equals(value.executionResult())) {
            failures.add(map("caseId", value.caseId(), "runId", value.runId(),
               "executionResult", value.executionResult(),
               "failureClassification", value.failureClassification(),
               "sourceDigest", value.sourceDigest(), "issues", value.issues(),
               "disclosures", value.disclosures()));
         }
      }
      List<Map<String, Object>> repairs = new ArrayList<>();
      for (ReportRequest.RepairSummary repair : request.repairs()) {
         repairs.add(map("attemptId", repair.attemptId(), "caseId", repair.caseId(),
            "scriptRef", repair.scriptRef(), "phase", repair.phase(),
            "decision", repair.decision(), "accepted", repair.accepted(),
            "complete", repair.complete(), "classification", repair.classification(),
            "diagnosisRunId", repair.diagnosisRunId(),
            "beforeSourceDigest", repair.beforeSourceDigest(),
            "afterSourceDigest", repair.afterSourceDigest(),
            "followUps", repair.followUps(), "disclosures", repair.disclosures()));
      }
      sections.put("9-failures-repairs", section(TestReport.SECTION_TITLES.get(8),
         map("failures", failures, "repairs", repairs,
            "helperHistory", request.helperHistory().stream().filter(h -> !"native-transport".equals(h.get("kind"))).toList(),
            "transportDiagnostics", request.helperHistory().stream().filter(h -> "native-transport".equals(h.get("kind"))).toList())));
      List<Map<String, Object>> analyses = new ArrayList<>();
      for (ReportRequest.AnalysisSummary analysis : request.analyses()) {
         analyses.add(map("kind", analysis.kind(), "path", analysis.path(),
            "triggerOrigin", analysis.triggerOrigin(),
            "reviewStatus", analysis.reviewStatus(),
            "inputEvidenceRefs", analysis.inputEvidenceRefs(),
            "ruleHits", analysis.ruleHits(), "evidenceGaps", analysis.evidenceGaps()));
      }
      sections.put("10-auxiliary", section(TestReport.SECTION_TITLES.get(9), map(
         "analyses", analyses, "regressionScope", summary.regressionScope(),
         "unselectedReasons", summary.unselectedReasons(),
         "note", "auxiliary analyses do not add unique business cases or scenarios")));
      List<Map<String, Object>> bugValues = new ArrayList<>();
      for (BugDraft bug : request.bugs()) {
         bugValues.add(redactBugDraft(bug).toMap());
      }
      List<Map<String, Object>> rejectionValues = new ArrayList<>();
      for (ReportRequest.BugRejection rejection : request.notCreatedBugs()) {
         rejectionValues.add(map("caseId", BugDraftService.redact(rejection.caseId()),
            "runId", BugDraftService.redact(rejection.runId()),
            "classification", BugDraftService.redact(rejection.classification()),
            "reason", BugDraftService.redact(rejection.reason())));
      }
      sections.put("11-bugs", section(TestReport.SECTION_TITLES.get(10),
         map("bugs", bugValues, "notCreatedBugs", rejectionValues)));
      return redactObject(sections);
   }

   // ---- saved-evidence re-export ----

   public ReportRequest load(Workspace workspace, String outputDir)
      throws ApprovalRequiredException {
      Objects.requireNonNull(workspace, "workspace");
      ApprovalService approvals = new ApprovalService(workspace.projectRoot());
      ApprovalRecord approval = approvals.casesApproval(workspace.flowId());
      if (approval == null) {
         throw new ApprovalRequiredException(
            "a current T approval is required before a report can be exported");
      }
      List<String> issues = new ArrayList<>();
      // The approval snapshot is the report's authority. A missing/digest-invalid snapshot is a
      // controlled approval failure, never an internal error, and is never trusted to build a
      // report.
      Map<String, Object> snapshot = verifiedSnapshot(workspace, approval);
      boolean current;
      try {
         current = approvals.isCurrentCasesReadOnly(approval);
      } catch (RuntimeException e) {
         current = false;
      }
      if (!current) {
         // Distinguish genuine canonical/T staleness from damaged auxiliary evidence. Only a
         // trustworthy approval snapshot with unchanged canonical/requirements identity can be
         // reported conservatively; an actual definition change stays APPROVAL_REQUIRED.
         List<CanonicalCase> currentCanonical;
         try {
            currentCanonical = readCanonical(workspace);
         } catch (RuntimeException e) {
            throw new ApprovalRequiredException(
               "the T approval is stale; return to AUDITING before exporting a report", e);
         }
         if (currentCanonical.isEmpty()) {
            throw new ApprovalRequiredException(
               "the current canonical definition has no cases");
         }
         if (!tDefinitionCoreUnchanged(workspace, approval, snapshot, approvals)) {
            throw new ApprovalRequiredException(
               "the T approval is stale; return to AUDITING before exporting a report");
         }
         issues.add("approval.current.verification-unavailable");
         issues.add("approval.current.auxiliary-damage");
      }
      List<String> selected = strings(snapshot.get("selectedCaseIds"));
      if (selected.isEmpty()) {
         throw new IllegalStateException("the current T approval has no selected cases");
      }
      List<CanonicalCase> canonical = readCanonical(workspace);
      verifyCanonicalBinding(workspace, issues);
      ApprovedEvidenceIndex approvedIndex = ApprovedEvidenceIndex.load(workspace, canonical,
         new LinkedHashSet<>(selected));
      issues.addAll(approvedIndex.issues());
      for (String caseId : selected) {
         ApprovedEvidenceIndex.CaseExpectation expectation = approvedIndex.forCase(caseId);
         if (expectation != null) {
            for (String issue : expectation.issues()) {
               issues.add("approved-expectation." + issue + ":" + caseId);
            }
         }
      }
      Set<String> invalidSources = verifyApprovedScripts(workspace, approvedIndex, selected,
         issues);
      Map<String, CanonicalCase> byId = new LinkedHashMap<>();
      for (CanonicalCase value : canonical) {
         byId.put(value.caseId(), value);
      }
      List<ReportRequest.BugRejection> rejections = new ArrayList<>();
      Map<String, BugDraft> bugs = readBugs(workspace, issues, rejections);
      List<BugDraft> bugList = new ArrayList<>(bugs.values());
      bugList.sort(Comparator.comparing(BugDraft::bugId));
      BatchInfo batch = latestBatch(workspace, issues);
      if (batch != null && (batch.incomplete() || !batch.issues().isEmpty())) {
         issues.add("integrity.batch.incomplete");
         for (String issue : batch.issues()) {
            issues.add("batch.issue:" + BugDraftService.redact(issue));
         }
      }
      Map<String, LinkInfo> links = latestLinks(workspace, issues);
      Map<String, String> eligibility = readEligibility(workspace, selected, true, issues);
      List<ReportRequest.RepairSummary> repairs = readRepairs(workspace, issues);
      var helperHistory = new ArrayList<>(io.karatelabs.ext.testflow.automation.StaleWaitProof.readCompletedHistory(workspace, issues));
      helperHistory.addAll(io.karatelabs.ext.testflow.execution.NativeTransportProof.readHistory(workspace, issues));
      Map<String, List<DurableClassification>> durableClassifications =
         readDurableClassifications(workspace, bugs, repairs, approvedIndex, issues, helperHistory);
      Map<String, Map<String, Object>> runsByCase = batch == null
         ? Map.of() : batch.runs();
      List<ReportRequest.CaseInput> caseInputs = new ArrayList<>();
      for (String caseId : selected) {
         CanonicalCase approved = byId.get(caseId);
         if (approved == null || !approved.formal()) {
            issues.add("integrity.canonical.missing:" + caseId);
            caseInputs.add(missingCanonicalCase(caseId));
            continue;
         }
         LinkInfo link = links.get(caseId);
         Map<String, Object> run = runsByCase.get(caseId);
         if (link == null && !eligibility.containsKey(caseId)) {
            issues.add("integrity.static-eligibility.unknown:" + caseId);
         }
         String durableClassification = link == null ? ""
            : exactRunClassification(durableClassifications, workspace, caseId, link.runId(),
               approvedIndex.forCase(caseId), link, run, issues);
         String automationStatus = currentAutomationStatus(workspace, approved, link, run,
            approvedIndex.forCase(caseId), invalidSources, issues);
         ReportRequest.CaseInput input = caseInput(approved, link, run, bugList,
            eligibility.get(caseId), durableClassification, approvedIndex.forCase(caseId),
            invalidSources, issues, rejections, automationStatus);
         caseInputs.add(input);
      }
      ReportRequest.FlowSummary summary = flowSummary(workspace, canonical, caseInputs, links,
         issues, approval, approvals.requirementsApproval(workspace.flowId()));
      return new ReportRequest(workspace.flowId(), workspace, outputDir, caseInputs,
         new ArrayList<>(bugs.values()), rejections, summary, repairs,
         readAnalyses(workspace, issues), issues, helperHistory);
   }

   private static Set<String> verifyApprovedScripts(Workspace workspace,
                                                    ApprovedEvidenceIndex index,
                                                    List<String> selected,
                                                    List<String> issues) {
      Set<String> invalid = new LinkedHashSet<>();
      for (String caseId : selected) {
         ApprovedEvidenceIndex.CaseExpectation expectation = index.forCase(caseId);
         if (expectation == null) {
            continue;
         }
         for (ApprovedEvidenceIndex.UnitExpectation unit : expectation.units()) {
            if (unit.scriptRef().isBlank() || unit.sourceDigest().isBlank()
               || !verifyScript(workspace, unit.scriptRef(), unit.sourceDigest())) {
               invalid.add(caseId + "\n" + unit.scriptRef());
               issues.add("integrity.approved-source:" + caseId);
            }
         }
      }
      return invalid;
   }

   private static boolean verifyScript(Workspace workspace, String scriptRef, String sha) {
      try {
         Path path = workspace.resolve(scriptRef);
         if (!safeRegular(path)) {
            return false;
         }
         return Sha256.a(ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, LIMITS.maxStageOutputBytes())).equals(sha);
      } catch (IOException | RuntimeException e) {
         return false;
      }
   }

   private static ReportRequest.CaseInput missingCanonicalCase(String caseId) {
      CanonicalCase placeholder = new CanonicalCase(caseId, "未分类",
         "缺失的已批准用例", "", "", "", "UNTRIAGED", "未执行", CanonicalCase.FORMAL, null,
         Map.of());
      CaseExecutionResult result = new CaseExecutionResult(caseId, CaseExecutionResult.NOT_RUN,
         "canonical-missing", "", "", "formal", "", "", false, 0, 0, 0,
         List.of("canonical.missing"));
      return new ReportRequest.CaseInput(placeholder, result, "", List.of(), List.of(),
         List.of(), "", "", false, false, false, "", List.of("canonical.missing"));
   }

   /** Presentation only: current sidecar plus independently authenticated formal and saved-source
    * proof. Canonical design status is immutable and cannot describe post-approval implementation. */
   private String currentAutomationStatus(Workspace workspace, CanonicalCase approved, LinkInfo link,
                                         Map<String, Object> run, ApprovedEvidenceIndex.CaseExpectation expected,
                                         Set<String> invalidSources, List<String> issues) {
      String fallback = io.karatelabs.ext.testflow.automation.AutomationManifest.NOT_IMPLEMENTED;
      if (expected == null || !expected.available() || expected.units().size() != 1
         || link == null || !link.observed() || link.evidence() == null || !link.issues().isEmpty()
         || run == null || !Boolean.TRUE.equals(run.get("observed"))
         || invalidSources.contains(approved.caseId() + "\n" + string(run.get("scriptRef")))) return fallback;
      // The approved index also supports a static-eligibility-only inventory. In that legacy
      // shape, absent optional automation status proof is a disclosure, not corrupt formal evidence.
      if (!Files.exists(workspace.resolve(ApprovedEvidenceIndex.MANIFEST_FILE), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return fallback;
      try {
         var document = readObject(workspace.resolve(ApprovedEvidenceIndex.MANIFEST_FILE));
         if (!ApprovedEvidenceIndex.MANIFEST_SCHEMA.equals(document.get("schema"))
            || !(document.get("manifests") instanceof List<?> rows)) throw new SecurityException("manifest schema");
         // Match the approved index's envelope-first scope: unrelated historical entries are not
         // current-case proof inputs and must not invalidate a selected implementation projection.
         var matches = rows.stream()
            .filter(value -> value instanceof Map<?, ?> row && approved.caseId().equals(row.get("caseId")))
            .map(value -> MAPPER.convertValue(value,
               io.karatelabs.ext.testflow.automation.AutomationManifest.class)).toList();
         if (matches.size() != 1) throw new SecurityException("manifest unit binding");
         var manifest = matches.getFirst();
         if (!manifest.scriptRef().equals(string(run.get("scriptRef")))
            || !manifest.sourceDigest().equals(link.evidence().sourceDigest())
            || !manifest.approvedCaseDigest().equals(expected.approvedCaseDigest())) throw new SecurityException("manifest source/case binding");
         byte[] bytes = io.karatelabs.ext.testflow.automation.ApprovedAuthoring.read(workspace, manifest.evidenceRef());
         var authoring = MAPPER.readValue(bytes, RunEvidence.class);
         if (!RunEvidence.ORIGIN_AUTHORING.equals(authoring.origin())
            || !manifest.authoringRunIds().contains(authoring.runId())) throw new SecurityException("authoring proof binding");
         var validator = new io.karatelabs.ext.testflow.execution.TechnicalValidationService();
         var saved = validator.validateSaved(workspace, approved, manifest, authoring);
         var formal = validator.validateSaved(workspace, approved, manifest, link.evidence());
         if (!saved.formalEligible() || !formal.formalEligible()
            || !saved.status().equals(manifest.technicalValidation())
            // Independent eligible runs may observe different business outcomes on identical source.
            || !manifest.automationStatus().equals(saved.automationStatus())) throw new SecurityException("implementation proof changed");
         return saved.automationStatus();
      } catch (RuntimeException invalid) {
         issues.add("integrity.automation-status.proof:" + approved.caseId());
         return fallback;
      }
   }

   private ReportRequest.CaseInput caseInput(CanonicalCase approved, LinkInfo link,
                                             Map<String, Object> run, List<BugDraft> bugs,
                                             String eligibility, String durableClassification,
                                             ApprovedEvidenceIndex.CaseExpectation expectation,
                                             Set<String> invalidSources,
                                             List<String> issues,
                                             List<ReportRequest.BugRejection> rejections,
                                             String automationStatus) {
      String technicalValidation = technicalValidation(eligibility, run);
      String scriptRef = run == null ? "" : string(run.get("scriptRef"));
      boolean blocked = StaticEligibility.BLOCKED.equals(eligibility);
      boolean unimplemented = StaticEligibility.UNIMPLEMENTED.equals(eligibility);
      if (link == null) {
         List<String> notRunIssues = new ArrayList<>();
         notRunIssues.add("formal.not-executed");
         if (eligibility == null || eligibility.isBlank()) {
            notRunIssues.add("eligibility.unknown");
         }
         String raw = blocked ? "blocked"
            : unimplemented ? "not-implemented" : "not-run";
         CaseExecutionResult notRun = new CaseExecutionResult(approved.caseId(),
            CaseExecutionResult.NOT_RUN, raw, "", "", "formal", "", "", false, 0, 0, 0,
            notRunIssues);
         return new ReportRequest.CaseInput(approved, notRun, scriptRef, List.of(), List.of(),
            List.of(), automationStatus, technicalValidation, blocked, unimplemented, false, "",
            List.of());
      }
      if (blocked || unimplemented) {
         issues.add("integrity.static-eligibility.contradiction:" + approved.caseId());
      }
      RunEvidence evidence = link.evidence();
      List<String> runIssues = new ArrayList<>(link.issues());
      if (evidence == null) {
         runIssues.add("evidence.unreadable");
         CaseExecutionResult pending = new CaseExecutionResult(approved.caseId(),
            CaseExecutionResult.PENDING, link.terminalStatus(), "", link.runId(), "formal",
            link.sourceDigest(), "", false, 0, 0, 0, runIssues);
         return new ReportRequest.CaseInput(approved, pending, scriptRef, List.of(), List.of(),
            link.asArtifacts(), automationStatus, technicalValidation, blocked, unimplemented,
            false, "", runIssues);
      }
      boolean eligibilityContradiction = blocked || unimplemented;
      ApprovedEvidenceIndex.UnitExpectation unit = expectation == null ? null
         : expectation.unitFor(scriptRef, evidence.sourceDigest());
      boolean expectationAvailable = expectation != null && expectation.available()
         && unit != null && !invalidSources.contains(approved.caseId() + "\n"
            + (unit == null ? "" : unit.scriptRef()));
      if (!expectationAvailable) {
         String issue = "approved-expectation.unavailable:" + approved.caseId();
         issues.add(issue);
         runIssues.add(issue);
      }
      if (eligibilityContradiction) {
         runIssues.add("eligibility.contradiction:" + approved.caseId());
      }
      boolean multiUnitUnaggregated = expectation != null && expectation.available()
         && expectation.units().stream().map(ApprovedEvidenceIndex.UnitExpectation::scriptRef)
            .distinct().count() > 1;
      if (multiUnitUnaggregated) {
         runIssues.add("multi-unit.aggregation.required:" + approved.caseId());
      }
      expectationAvailable = expectationAvailable && !multiUnitUnaggregated;
      String expectedCaseDigest = expectationAvailable
         ? expectation.approvedCaseDigest() : "";
      String expectedSourceDigest = expectationAvailable
         ? unit.sourceDigest() : "";
      List<String> requiredScenarios = expectationAvailable
         ? unit.scenarioStableIds() : List.of();
      List<String> requiredAssertions = expectationAvailable
         ? unit.assertionIds() : List.of();
      boolean failed = RunEvidence.STATUS_FAILED.equals(evidence.terminalStatus());
      FailureAnalysis diagnosis = null;
      String classification = "";
      boolean productCandidate = false;
      if (failed) {
         if (durableClassification != null && !durableClassification.isBlank()) {
            classification = durableClassification;
            productCandidate = FailureClassification.PRODUCT_DEFECT_CANDIDATE.wire()
               .equals(classification);
         } else {
            diagnosis = diagnose(approved, link);
            if (diagnosis != null && diagnosis.productDefectCandidate()) {
               // A product classification is never manufactured during export. It must already be
               // durable for this exact run (Bug/repair/failure sidecar); otherwise stay pending.
               String issue = "diagnosis.persistence.required:" + link.runId();
               issues.add(issue);
               runIssues.add(issue);
            } else if (diagnosis != null) {
               classification = diagnosis.classification().wire();
            } else {
               classification = FailureClassification.INCONCLUSIVE.wire();
            }
         }
      }
      Map<String, String> classifications = classification.isBlank()
         ? Map.of() : Map.of(link.runId(), classification);
      CaseExecutionHistory history = new CaseExecutionHistory(approved.caseId(),
         List.of(evidence), List.of(), false, false, requiredScenarios, requiredAssertions,
         classifications, expectedSourceDigest, expectedCaseDigest,
         evidence.executedScenarioStableIds().size(), 0, 1);
      CaseExecutionResult joined = new ExecutionResultJoiner().join(history);
      String execution = joined.executionResult();
      if (eligibilityContradiction && !CaseExecutionResult.FAIL.equals(execution)) {
         execution = CaseExecutionResult.PENDING;
      }
      int executedScenarios = evidence.executedScenarioStableIds().size();
      int executedAssertions = evidence.executedAssertionIds().size();
      boolean executedTerminal = evidence.settled()
         && (RunEvidence.STATUS_PASSED.equals(evidence.terminalStatus())
            || RunEvidence.STATUS_FAILED.equals(evidence.terminalStatus()));
      int executedUnique = executedTerminal ? 1 : 0;
      List<String> executedScenarioIds = List.copyOf(evidence.executedScenarioStableIds());
      List<String> executedAssertionIds = List.copyOf(evidence.executedAssertionIds());
      List<String> countGaps = new ArrayList<>();
      countGaps.add("count.gap.steps");
      String bugId = "";
      BugDraft exactBug = selectBug(bugs, approved.caseId(), link.runId(), evidence, unit, issues);
      if (CaseExecutionResult.FAIL.equals(execution)) {
         if (exactBug != null) {
            bugId = exactBug.bugId();
         } else {
            rejections.add(new ReportRequest.BugRejection(approved.caseId(), link.runId(),
               classification, "diagnosed formal product red without a saved local Bug draft; "
                  + "no Bug was created"));
         }
      } else if (failed) {
         String reason;
         if (exactBug != null) {
            reason = "verified exact-run Bug " + exactBug.bugId()
               + " exists, but the case remains PENDING: " + joined.issues();
         } else if (classification.isBlank()) {
            reason = "no complete persisted exact-run diagnosis is available; the product-shaped "
               + "red is not published as a business FAIL and no Bug was created";
         } else if (productCandidate) {
            reason = "the persisted product-defect candidate could not be corroborated as a "
               + "failed approved assertion; no Bug was created";
         } else {
            reason = "the persisted exact-run diagnosis is " + classification
               + "; no Bug was created";
         }
         rejections.add(new ReportRequest.BugRejection(approved.caseId(), link.runId(),
            classification, reason));
      }
      List<String> disclosures = new ArrayList<>(runIssues);
      if (io.karatelabs.ext.testflow.automation.AutomationManifest.NOT_IMPLEMENTED.equals(automationStatus))
         disclosures.add("report.gap.automation-status-proof");
      for (String issue : joined.issues()) {
         disclosures.add(issue);
      }
      disclosures.addAll(countGaps);
      CaseExecutionResult result = new CaseExecutionResult(approved.caseId(), execution,
         joined.rawStatus(), joined.evidenceQualifier(), link.runId(), "formal",
         link.sourceDigest(), classification, joined.diagnosisRequired(),
         executedScenarios, 0, executedUnique, joined.issues());
      return new ReportRequest.CaseInput(approved, result, scriptRef, executedScenarioIds,
         executedAssertionIds, link.asArtifacts(), automationStatus, technicalValidation,
         blocked, unimplemented, !joined.evidenceQualifier().isBlank(), bugId, disclosures);
   }

   /**
    * Reconstructs the current exact-run Task 6 diagnosis from saved formal evidence without a
    * model/network/execution call. A red run alone is never product proof: the failed assertion
    * must be an executed, approved stable assertion with nonblank expected/actual, and the target
    * must be a real reached provider. Missing evidence stays inconclusive.
    */
   private static FailureAnalysis diagnose(CanonicalCase approved, LinkInfo link) {
      RunEvidence evidence = link.evidence();
      if (evidence == null) {
         return null;
      }
      List<String> approvedAssertions = selectedAssertions(evidence);
      List<String> selectedScenarios = selectedScenarios(evidence);
      RunEvidence.AssertionOutcome failed = failedOutcome(evidence, approvedAssertions,
         selectedScenarios);
      boolean real = link.observed() && realProvider(evidence);
      boolean incomplete = !link.observed() || failed == null;
      DiagnosisRequest.Corroboration corroboration = new DiagnosisRequest.Corroboration(
         failed == null ? "" : failed.expected(), failed == null ? "" : failed.actual(),
         failed == null ? "" : failed.assertionId(), approvedAssertions, real, real, false,
         false, false, false, false, incomplete);
      DiagnosisRequest request = new DiagnosisRequest(approved.caseId(),
         DiagnosisRequest.PHASE_FORMAL, link.runId(), evidence, "", List.of("assertion-failure"),
         corroboration, List.of(link.evidenceRef()));
      return new FailureDiagnosisService().diagnose(request);
   }

   private static List<String> selectedScenarios(RunEvidence evidence) {
      List<String> values = new ArrayList<>();
      for (RunEvidence.Unit unit : evidence.selectedUnits()) {
         if (unit.selected() && !unit.scenarioStableId().isBlank()
            && !values.contains(unit.scenarioStableId())) {
            values.add(unit.scenarioStableId());
         }
      }
      return List.copyOf(values);
   }

   private static List<String> selectedAssertions(RunEvidence evidence) {
      List<String> values = new ArrayList<>();
      for (RunEvidence.Unit unit : evidence.selectedUnits()) {
         if (!unit.selected()) {
            continue;
         }
         for (String assertionId : unit.assertionIds()) {
            if (!assertionId.isBlank() && !values.contains(assertionId)) {
               values.add(assertionId);
            }
         }
      }
      return List.copyOf(values);
   }

   private static BugDraft selectBug(List<BugDraft> bugs, String caseId, String runId,
                                     RunEvidence evidence,
                                     ApprovedEvidenceIndex.UnitExpectation unit,
                                     List<String> issues) {
      List<BugDraft> candidates = new ArrayList<>();
      for (BugDraft bug : bugs) {
         if (!bug.caseId().equals(caseId) || !bug.runId().equals(runId) || unit == null
            || !unit.approvesPair(bug.scenarioStableId(), bug.assertionId())) {
            continue;
         }
         boolean exactFailedPair = evidence.assertions().stream().anyMatch(outcome ->
            outcome.actualAssertion() && RunEvidence.STATUS_FAILED.equals(outcome.status())
               && outcome.scenarioStableId().equals(bug.scenarioStableId())
               && outcome.assertionId().equals(bug.assertionId()));
         if (exactFailedPair) {
            candidates.add(bug);
         }
      }
      if (candidates.size() > 1) {
         issues.add("bug.exact-run.conflict:" + runId);
      }
      return candidates.isEmpty() ? null : candidates.get(0);
   }

   private static RunEvidence.AssertionOutcome failedOutcome(RunEvidence evidence,
                                                             List<String> approvedAssertions,
                                                             List<String> scenarios) {
      for (RunEvidence.AssertionOutcome outcome : evidence.assertions()) {
         if (outcome.actualAssertion()
            && RunEvidence.STATUS_FAILED.equals(outcome.status())
            && approvedAssertions.contains(outcome.assertionId())
            && scenarios.contains(outcome.scenarioStableId())) {
            return outcome;
         }
      }
      return null;
   }

   private static String technicalValidation(String eligibility, Map<String, Object> run) {
      String value = eligibility;
      if (value == null || value.isBlank()) {
         value = run == null ? "" : string(run.get("eligibility"));
      }
      return switch (value) {
         case StaticEligibility.FORMAL_ELIGIBLE_GREEN -> "verified-green";
         case StaticEligibility.FORMAL_ELIGIBLE_PRODUCT_RED -> "validated-product-red";
         default -> "";
      };
   }

   private ReportRequest.FlowSummary flowSummary(Workspace workspace,
                                                 List<CanonicalCase> canonical,
                                                 List<ReportRequest.CaseInput> cases,
                                                 Map<String, LinkInfo> links,
                                                 List<String> issues,
                                                 ApprovalRecord approval,
                                                 ApprovalRecord requirements) {
      List<ReportRequest.InputRecord> inputs = new ArrayList<>();
      readSourceInputs(workspace, inputs, issues);
      addApprovalInput(inputs, approval, "case approval");
      addApprovalInput(inputs, requirements, "requirements approval");
      Path requirementsSnapshot = workspace.resolve("requirements/requirements-snapshot.json");
      if (safeRegular(requirementsSnapshot)) {
         try {
            byte[] bytes = ArtifactIO.readChecked(requirementsSnapshot.toAbsolutePath().getParent(), requirementsSnapshot, LIMITS.maxStageOutputBytes());
            inputs.add(new ReportRequest.InputRecord("requirements/requirements-snapshot.json",
               Sha256.a(bytes), bytes.length, "requirements", "approved requirements snapshot"));
         } catch (IOException e) {
            issues.add("integrity.requirements.unreadable");
         }
      }
      Map<String, Integer> caseSets = new LinkedHashMap<>();
      Map<String, Integer> automation = new LinkedHashMap<>();
      Map<String, Integer> technical = new LinkedHashMap<>();
      List<String> gaps = new ArrayList<>();
      List<String> matrix = new ArrayList<>();
      for (CanonicalCase value : canonical) {
         if (value.candidate() && !value.gap().isBlank()) {
            gaps.add(value.caseId() + ": " + value.gap());
         }
         matrix.add(value.caseId() + " -> "
            + String.join(",", value.metadataStrings("requirementCriteria")));
      }
      for (ReportRequest.CaseInput value : cases) {
         caseSets.merge(value.approvedCase().caseSet(), 1, Integer::sum);
         // The same selected denominator drives every distribution; candidate or unselected
         // canonical cases cannot inflate the automation counts.
         automation.merge(value.automationStatus(), 1, Integer::sum);
      }
      Set<String> recordedRuns = new LinkedHashSet<>();
      for (ReportRequest.CaseInput value : cases) {
         String runId = value.execution().runId();
         if (!runId.isBlank()) {
            recordedRuns.add(runId);
         }
      }
      Set<String> selectedCaseIds = cases.stream().map(value -> value.approvedCase().caseId())
         .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new));
      Map<String, String> runEvidenceDigests = verifiedRunEvidenceDigests(workspace,
         links.values(), selectedCaseIds);
      int mock = 0;
      int oracle = 0;
      int model = 0;
      List<String> qualifiers = new ArrayList<>();
      for (ReportRequest.CaseInput value : cases) {
         technical.merge(value.technicalValidation(), 1, Integer::sum);
         String qualifier = value.execution().evidenceQualifier();
         if ("mockOnly".equals(qualifier)) {
            mock++;
         } else if ("oracleOnly".equals(qualifier)) {
            oracle++;
         } else if ("modelOnly".equals(qualifier)) {
            model++;
         }
         if (!qualifier.isBlank() && !qualifiers.contains(qualifier)) {
            qualifiers.add(qualifier);
         }
      }
      int automationTotal = automation.values().stream().mapToInt(Integer::intValue).sum();
      int caseSetTotal = caseSets.values().stream().mapToInt(Integer::intValue).sum();
      if (automationTotal != cases.size()) {
         issues.add("integrity.distribution.automation");
      }
      if (caseSetTotal != cases.size()) {
         issues.add("integrity.distribution.case-set");
      }
      String admission = readAuditAdmission(workspace, issues);
      List<String> acceptedRisks = new ArrayList<>();
      List<String> exclusions = new ArrayList<>();
      readAcceptance(workspace, requirements, acceptedRisks, exclusions, issues);
      String targetEnvironment = "";
      String target = "";
      String provider = "";
      String browser = "";
      String protocol = "";
      String configVersion = "";
      LinkInfo any = latestAnyLink(workspace);
      if (any != null && any.evidence() != null) {
         targetEnvironment = any.evidence().target().environment();
         target = any.evidence().target().url();
         provider = any.evidence().target().provider();
         String[] configuration = verifiedRunConfiguration(workspace, any, issues);
         browser = configuration[0];
         protocol = configuration[1];
         configVersion = configuration[2];
      }
      List<String> disclosures = new ArrayList<>();
      Map<String, Object> regression = readRegressionScope(workspace, disclosures);
      List<String> regressionScope = strings(regression.get("scope"));
      Map<String, String> unselectedReasons = stringMap(regression.get("unselectedReasons"));
      List<String> ruleCoverage = strings(regression.get("ruleCoverage"));
      String readiness = readReadiness(workspace, recordedRuns, runEvidenceDigests, approval,
         requirements, issues, disclosures);
      if (browser.isBlank()) {
         disclosures.add("report.gap.browser");
      }
      if (protocol.isBlank()) {
         disclosures.add("report.gap.protocol");
      }
      if (configVersion.isBlank()) {
         disclosures.add("report.gap.config-version");
      }
      disclosures.add("report.gap.not-asserted.unavailable");
      return new ReportRequest.FlowSummary(inputs, admission, acceptedRisks, exclusions, gaps,
         caseSets, automation, technical, mock, oracle, model, 0, recordedRuns.size(),
         targetEnvironment, target, provider, configVersion, browser, protocol, List.of(),
         matrix, gaps, readiness, List.of("api: " + cases.stream()
            .filter(value -> "api".equals(value.approvedCase().metadataText("surface")))
            .count()), ruleCoverage, qualifiers, regressionScope, unselectedReasons,
         disclosures);
   }

   /** Digest exact verified receipts for T-selected owners only. Filter by owner, not by available
    * coverage keys: alternate evidence for a selected owner must still participate in exact-set
    * equality. Missing/conflicting receipts cannot supply coverage READY. */
   private static Map<String, String> verifiedRunEvidenceDigests(Workspace workspace,
                                                                  Iterable<LinkInfo> links,
                                                                  Set<String> selectedCaseIds) {
      Map<String, String> values = new LinkedHashMap<>();
      Set<String> conflicts = new LinkedHashSet<>();
      for (LinkInfo link : links) {
         String runId = link.runId();
         if (!selectedCaseIds.contains(link.caseId()) || runId.isBlank()
            || link.evidence() == null || !link.inventoryTrusted()
            || conflicts.contains(runId)) {
            continue;
         }
         try {
            Path path = workspace.resolve(link.evidenceRef());
            if (!safeRegular(path)) {
               continue;
            }
            byte[] bytes = ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, LIMITS.maxStageOutputBytes());
            ArtifactRef receipt = null;
            for (ArtifactRef artifact : link.artifacts()) {
               if (artifact.path().equals(link.evidenceRef())) {
                  receipt = artifact;
                  break;
               }
            }
            String digest = Sha256.a(bytes);
            if (receipt == null || !receipt.sha256().equals(digest)
               || receipt.size() != bytes.length) {
               continue;
            }
            String previous = values.putIfAbsent(runId, digest);
            if (previous != null && !previous.equals(digest)) {
               values.remove(runId);
               conflicts.add(runId);
            }
         } catch (IOException | RuntimeException e) {
            values.remove(runId);
            conflicts.add(runId);
         }
      }
      return values;
   }

   private static void readAcceptance(Workspace workspace, ApprovalRecord requirements,
                                      List<String> risks, List<String> exclusions,
                                      List<String> issues) {
      if (requirements == null) {
         issues.add("report.gap.accepted-risks");
         return;
      }
      Path path = workspace.resolve(requirements.snapshot().path());
      if (!safeRegular(path)) {
         issues.add("integrity.approval.requirements-missing");
         return;
      }
      try {
         Map<String, Object> snapshot = readObject(path);
         Object acceptance = snapshot.get("acceptance");
         if (acceptance instanceof Map<?, ?> map) {
            risks.addAll(strings(map.get("riskIds")));
            exclusions.addAll(strings(map.get("exclusionIds")));
         } else {
            issues.add("report.gap.accepted-risks");
         }
      } catch (RuntimeException e) {
         issues.add("integrity.approval.requirements-unreadable");
      }
   }

   private static Map<String, Object> readRegressionScope(Workspace workspace,
                                                          List<String> disclosures) {
      Path path = workspace.resolve("design/regression-scope.json");
      Map<String, Object> value = new LinkedHashMap<>();
      if (!safeRegular(path)) {
         disclosures.add("report.gap.regression-scope");
         return value;
      }
      try {
         Map<String, Object> document = readObject(path);
         List<String> scope = new ArrayList<>();
         for (String key : List.of("mustTest", "suggested", "sampled")) {
            for (String item : strings(document.get(key))) {
               scope.add(key + ":" + item);
            }
         }
         value.put("scope", scope);
         value.put("unselectedReasons", stringMap(document.get("unselectedReasons")));
         value.put("ruleCoverage", strings(document.get("ruleCoverage")));
         if (scope.isEmpty()) {
            disclosures.add("report.gap.regression-scope.empty");
         }
         if (strings(document.get("ruleCoverage")).isEmpty()) {
            disclosures.add("report.gap.rule-coverage");
         }
      } catch (RuntimeException e) {
         disclosures.add("report.gap.regression-scope.unreadable");
      }
      return value;
   }

   private static final String COVERAGE_OWNERSHIP_SCHEMA =
      "karate-test-flow-coverage-ownership/v1";

   /**
    * Readiness must come from an authenticated flow-owned coverage projection: the publisher
    * bytes must match a digest in the ownership artifact, that artifact must name this flow and
    * the exact current T/R approvals, and it must record exactly the complete set of report run
    * identities and their verified evidence digests. A project-global, subset, superset, stale or
    * tampered projection is never imported as READY; it is disclosed as unverified and keeps the
    * report INCOMPLETE. There is no unproduced readiness-file fallback.
    */
   private static String readReadiness(Workspace workspace, Set<String> recordedRunIds,
                                       Map<String, String> runEvidenceDigests,
                                       ApprovalRecord approval, ApprovalRecord requirements,
                                       List<String> issues, List<String> disclosures) {
      Path path = workspace.resolve("reports/ext/coverage/coverage-data.json");
      Path ownershipPath = workspace.resolve("reports/ext/coverage/coverage-ownership.json");
      if (Files.isSymbolicLink(path) || Files.isSymbolicLink(ownershipPath)) {
         issues.add("integrity.coverage.symlink");
         disclosures.add("report.gap.readiness.unverified");
         return "NOT_EVALUATED";
      }
      if (!safeRegular(path)) {
         disclosures.add("report.gap.readiness.not-evaluated");
         return "";
      }
      try {
         byte[] bytes = ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, LIMITS.maxStageOutputBytes());
         Map<String, Object> coverage = readObjectBytes(bytes);
         if (!safeRegular(ownershipPath)) {
            issues.add("integrity.coverage.ownership-missing");
            disclosures.add("report.gap.readiness.unverified");
            return "NOT_EVALUATED";
         }
         Map<String, Object> ownership = readObject(ownershipPath);
         if (!COVERAGE_OWNERSHIP_SCHEMA.equals(string(ownership.get("schema")))) {
            issues.add("integrity.coverage.ownership-schema");
            disclosures.add("report.gap.readiness.unverified");
            return "NOT_EVALUATED";
         }
         if (!workspace.flowId().equals(string(ownership.get("flowId")))) {
            issues.add("integrity.coverage.flow-mismatch");
            disclosures.add("report.gap.readiness.unverified");
            return "NOT_EVALUATED";
         }
         if (approval == null
            || !approval.approvalId().equals(string(ownership.get("approvalId")))
            || !approval.digest().equals(string(ownership.get("approvalDigest")))
            || requirements == null
            || !requirements.approvalId().equals(
               string(ownership.get("requirementsApprovalId")))
            || !requirements.digest().equals(string(ownership.get("requirementsDigest")))) {
            issues.add("integrity.coverage.approval-mismatch");
            disclosures.add("report.gap.readiness.unverified");
            return "NOT_EVALUATED";
         }
         if (!Sha256.a(bytes).equals(string(ownership.get("coverageSha256")))
            || !(ownership.get("coverageSize") instanceof Number size)
            || size.longValue() != bytes.length) {
            issues.add("integrity.coverage.unverified");
            disclosures.add("report.gap.readiness.unverified");
            return "NOT_EVALUATED";
         }
         if (!coverageRunsMatch(coverage, ownership, recordedRunIds, runEvidenceDigests)) {
            issues.add("integrity.coverage.unverified");
            disclosures.add("report.gap.readiness.unverified");
            return "NOT_EVALUATED";
         }
         Object readiness = Requirement.readinessData(coverage).get("verdict");
         String verdict = string(readiness);
         if (!verdict.isBlank()) {
            return verdict;
         }
         issues.add("integrity.coverage.unverified");
         disclosures.add("report.gap.readiness.unverified");
         return "NOT_EVALUATED";
      } catch (IOException | RuntimeException e) {
         issues.add("integrity.coverage.unreadable");
         disclosures.add("report.gap.readiness.unverified");
         return "NOT_EVALUATED";
      }
   }

   /**
    * The ownership artifact and the projection itself must both name exactly the complete set of
    * recorded report runs, with each run's evidence digest equal to the verified link inventory.
    */
   private static boolean coverageRunsMatch(Map<String, Object> coverage,
                                            Map<String, Object> ownership,
                                            Set<String> recordedRunIds,
                                            Map<String, String> runEvidenceDigests) {
      if (recordedRunIds.isEmpty()) {
         return false;
      }
      Set<String> projectionRuns = new LinkedHashSet<>();
      if (coverage.get("executions") instanceof List<?> executions) {
         for (Object element : executions) {
            if (!(element instanceof Map<?, ?> execution)) {
               return false;
            }
            String runId = string(execution.get("runId"));
            if (runId.isBlank() || !projectionRuns.add(runId)) {
               return false;
            }
         }
      }
      if (!projectionRuns.equals(recordedRunIds)) {
         return false;
      }
      Map<String, String> owned = new LinkedHashMap<>();
      if (ownership.get("runs") instanceof List<?> runs) {
         for (Object element : runs) {
            if (!(element instanceof Map<?, ?> run)) {
               return false;
            }
            String runId = string(run.get("runId"));
            String digest = string(run.get("evidenceSha256"));
            if (runId.isBlank() || !digest.matches("[0-9a-f]{64}")
               || owned.putIfAbsent(runId, digest) != null) {
               return false;
            }
         }
      }
      return owned.keySet().equals(recordedRunIds)
         && runEvidenceDigests.keySet().equals(recordedRunIds)
         && owned.equals(runEvidenceDigests);
   }

   private static List<CanonicalCase> readCanonical(Workspace workspace) {
      Path path = workspace.resolve("design/canonical-cases.json");
      requireRegular(path, "canonical cases");
      try {
         JsonNode document = MAPPER.readTree(ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, LIMITS.maxStageOutputBytes()));
         return new CanonicalCaseValidator().read(document);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read canonical cases", e);
      }
   }

   /**
    * The approved design export is immutable. Re-export never rewrites canonical cases; this
    * check only proves the saved canonical bytes still match the durable design binding.
    */
   private static void verifyCanonicalBinding(Workspace workspace, List<String> issues) {
      Path binding = workspace.resolve("design/design-binding.json");
      if (!safeRegular(binding)) {
         issues.add("integrity.design-binding.missing");
         return;
      }
      try {
         Path canonical = workspace.resolve("design/canonical-cases.json");
         Map<String, Object> value = readObject(binding);
         String expected = string(value.get("canonicalSha256"));
         String actual = Sha256.a(ArtifactIO.readChecked(canonical.toAbsolutePath().getParent(), canonical, LIMITS.maxStageOutputBytes()));
         if (expected.isBlank() || !expected.equals(actual)) {
            issues.add("integrity.digest:design/canonical-cases.json");
         }
      } catch (IOException | RuntimeException e) {
         issues.add("integrity.design-binding.unreadable");
      }
   }

   private static Map<String, BugDraft> readBugs(Workspace workspace, List<String> issues,
                                                 List<ReportRequest.BugRejection> rejectedBugs)
      throws ApprovalRequiredException {
      Path path = sidecarPath(workspace, BugDraftService.BUGS_FILE, issues);
      Map<String, BugDraft> bugs = new LinkedHashMap<>();
      if (path == null) {
         return bugs;
      }
      if (Files.isSymbolicLink(path)) {
         issues.add("integrity.symlink:" + BugDraftService.BUGS_FILE);
         return bugs;
      }
      if (!safeRegular(path)) {
         if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
            issues.add("integrity.bugs.unreadable:" + BugDraftService.BUGS_FILE);
         }
         return bugs;
      }
      try {
         Object parsed = Json.parseStrict(new String(ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, LIMITS.maxStageOutputBytes()), StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?> document)) {
            issues.add("integrity.bugs.malformed:" + BugDraftService.BUGS_FILE);
            return bugs;
         }
         if (!(document.get("bugs") instanceof List<?> bugList)) {
            issues.add("integrity.bugs.malformed:" + BugDraftService.BUGS_FILE);
            return bugs;
         }
         for (Object element : bugList) {
            if (element instanceof Map<?, ?> map) {
               Map<String, Object> value = new LinkedHashMap<>();
               map.forEach((key, item) -> value.put(String.valueOf(key), item));
               try {
                  BugDraft bug = BugDraft.fromMap(value);
                  List<io.karatelabs.ext.testflow.core.ValidationIssue> verified =
                     new BugDraftService().verifySaved(workspace, bug);
                  if (!verified.isEmpty()) {
                     issues.add("integrity.bug.untrusted:" + BugDraftService.redact(bug.bugId()));
                     rejectedBugs.add(new ReportRequest.BugRejection(bug.caseId(), bug.runId(),
                        bug.classification(), "untrusted Bug sidecar: "
                           + verified.get(0).code()));
                     continue;
                  }
                  bugs.put(bug.bugId(), bug);
               } catch (io.karatelabs.ext.testflow.core.ApprovalRequiredException e) {
                  // Workspace damage can make the current approval unverifiable for the Bug
                  // path. The report stays INCOMPLETE and the Bug is disclosed as untrusted;
                  // aborting the whole export would hide every other §13 gap.
                  issues.add("integrity.bug.approval-unavailable:"
                     + BugDraftService.redact(string(map.get("bugId"))));
                  rejectedBugs.add(new ReportRequest.BugRejection(string(map.get("caseId")),
                     string(map.get("runId")), string(map.get("classification")),
                     "the current T approval cannot verify this saved Bug"));
               } catch (RuntimeException e) {
                  issues.add("integrity.bugs.invalid:"
                     + BugDraftService.redact(String.valueOf(map.get("bugId"))));
                  rejectedBugs.add(new ReportRequest.BugRejection(string(map.get("caseId")),
                     string(map.get("runId")), string(map.get("classification")),
                     "invalid/untrusted Bug sidecar"));
               }
            }
         }
      } catch (IOException e) {
         issues.add("integrity.bugs.unreadable:" + BugDraftService.BUGS_FILE);
      } catch (RuntimeException e) {
         issues.add("integrity.bugs.unreadable:" + BugDraftService.BUGS_FILE);
      }
      return bugs;
   }

   private static BatchInfo latestBatch(Workspace workspace, List<String> issues) {
      Path directory = sidecarPath(workspace, "execution/formal/batches", issues);
      if (directory == null
         || !safeDirectory(directory, "execution/formal/batches", issues)) {
         return null;
      }
      Path latest = null;
      long latestOrder = Long.MIN_VALUE;
      boolean latestOrderKnown = false;
      try (Stream<Path> files = Files.list(directory)) {
         for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".json"))
               .filter(ExecutionReportService::safeRegular).toList()) {
            Map<String, Object> value;
            try {
               value = readObject(file);
            } catch (RuntimeException e) {
               issues.add("integrity.batch.unreadable:" + relative(workspace, file));
               continue;
            }
            Order order = recordedOrder(value, file, relative(workspace, file), issues);
            if (latest == null || order.value() > latestOrder
               || (order.value() == latestOrder && order.known() && !latestOrderKnown)) {
               latest = file;
               latestOrder = order.value();
               latestOrderKnown = order.known();
            }
         }
      } catch (IOException e) {
         throw new UncheckedIOException("cannot list formal batches", e);
      }
      if (latest == null) {
         return null;
      }
      try {
         Object parsed = Json.parseStrict(new String(ArtifactIO.readChecked(latest.toAbsolutePath().getParent(), latest, LIMITS.maxStageOutputBytes()), StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?> map)) {
            issues.add("integrity.batch.malformed:" + relative(workspace, latest));
            return null;
         }
         Map<String, Map<String, Object>> runs = new LinkedHashMap<>();
         if (map.get("runs") instanceof List<?> list) {
            for (Object element : list) {
               if (element instanceof Map<?, ?> runMap) {
                  Map<String, Object> value = new LinkedHashMap<>();
                  runMap.forEach((key, item) -> value.put(String.valueOf(key), item));
                  runs.put(string(value.get("caseId")), value);
               }
            }
         }
         return new BatchInfo(number(map.get("blocked")), number(map.get("unimplemented")),
            runs, strings(map.get("issues")), Boolean.TRUE.equals(map.get("incomplete")));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read formal batch", e);
      } catch (RuntimeException e) {
         issues.add("integrity.batch.unreadable:" + relative(workspace, latest));
         return null;
      }
   }

   /**
    * Reloads Task 4's exact persisted per-case static eligibility. Aggregate batch counts are
    * never distributed by selected order; when the exact mapping is needed but unavailable, the
    * case stays unknown/pending and an explicit integrity issue is recorded.
    */
   private static Map<String, String> readEligibility(Workspace workspace,
                                                      List<String> selected,
                                                      boolean needed,
                                                      List<String> issues) {
      Path path = workspace.resolve("automation/validation/static-checklist.json");
      Map<String, String> eligibility = new LinkedHashMap<>();
      if (!safeRegular(path)) {
         if (needed) {
            issues.add("integrity.static-eligibility.missing");
         }
         return eligibility;
      }
      try {
         Map<String, Object> document = readObject(path);
         if (!StaticEligibility.SCHEMA.equals(string(document.get("schema")))) {
            issues.add("integrity.static-eligibility.schema");
            return eligibility;
         }
         if (document.get("cases") instanceof List<?> list) {
            for (Object element : list) {
               if (element instanceof Map<?, ?> map) {
                  String caseId = string(map.get("caseId"));
                  String value = string(map.get("eligibility"));
                  if (!caseId.isBlank() && StaticEligibility.ELIGIBILITIES.contains(value)) {
                     eligibility.put(caseId, value);
                  }
               }
            }
         }
      } catch (RuntimeException e) {
         issues.add("integrity.static-eligibility.unreadable");
         return eligibility;
      }
      if (needed) {
         for (String caseId : selected) {
            if (!eligibility.containsKey(caseId)) {
               issues.add("integrity.static-eligibility.case-missing:" + caseId);
            }
         }
      }
      return eligibility;
   }

   private static Map<String, LinkInfo> latestLinks(Workspace workspace, List<String> issues) {
      Path directory = sidecarPath(workspace, "execution/formal", issues);
      Map<String, LinkInfo> selected = new LinkedHashMap<>();
      Map<String, LinkInfo> latestAny = new LinkedHashMap<>();
      if (directory == null || !safeDirectory(directory, "execution/formal", issues)) {
         return selected;
      }
      try (Stream<Path> files = Files.list(directory)) {
         List<Path> candidates = files
            .filter(path -> path.getFileName().toString().endsWith(".json"))
            .filter(ExecutionReportService::safeRegular)
            .sorted(Comparator.comparingLong(ExecutionReportService::lastModified))
            .toList();
         for (Path file : candidates) {
            try {
               LinkInfo link = readLink(workspace, file, issues);
               if (link == null) {
                  continue;
               }
               LinkInfo previous = latestAny.get(link.caseId());
               if (previous == null || link.order() >= previous.order()) {
                  latestAny.put(link.caseId(), link);
               }
               if (completeTerminal(link)) {
                  LinkInfo current = selected.get(link.caseId());
                  if (current == null || link.order() >= current.order()) {
                     selected.put(link.caseId(), link);
                  }
               }
            } catch (RuntimeException e) {
               issues.add("integrity.link.unreadable:" + relative(workspace, file));
            }
         }
      } catch (IOException e) {
         throw new UncheckedIOException("cannot list formal evidence links", e);
      }
      for (Map.Entry<String, LinkInfo> entry : latestAny.entrySet()) {
         LinkInfo chosen = selected.get(entry.getKey());
         if (chosen == null) {
            selected.put(entry.getKey(), entry.getValue());
         } else if (!chosen.runId().equals(entry.getValue().runId())) {
            issues.add("latest.run.incomplete:" + entry.getValue().runId());
         }
      }
      return selected;
   }

   private static boolean completeTerminal(LinkInfo link) {
      RunEvidence evidence = link.evidence();
      return evidence != null && evidence.settled()
         && (RunEvidence.STATUS_PASSED.equals(evidence.terminalStatus())
            || RunEvidence.STATUS_FAILED.equals(evidence.terminalStatus()));
   }

   private static LinkInfo latestAnyLink(Workspace workspace) {
      Map<String, LinkInfo> links = latestLinks(workspace, new ArrayList<>());
      LinkInfo any = null;
      for (LinkInfo value : links.values()) {
         any = value;
      }
      return any;
   }

   private static boolean authenticatedTransportLink(Workspace workspace, String caseId, String runId,
                                                       String sourceDigest, String approvedCaseDigest) {
      try {
         var document = ApprovedAuthoring.map(Json.parseStrict(new String(ApprovedAuthoring.read(workspace, ApprovedEvidenceIndex.MANIFEST_FILE), StandardCharsets.UTF_8)));
         for (Object item : (List<?>) document.get("manifests")) {
            var manifest = MAPPER.convertValue(item, io.karatelabs.ext.testflow.automation.AutomationManifest.class);
            if (!manifest.caseId().equals(caseId) || !manifest.sourceDigest().equals(sourceDigest)
               || !manifest.approvedCaseDigest().equals(approvedCaseDigest)) continue;
            // Factory independently authenticates current T, selected scope, original native
            // and mirror inventories, source/configuration, and exact formal batch/link owner.
            if (io.karatelabs.ext.testflow.execution.NativeTransportProof.find(workspace, manifest, runId, "formal").isPresent()) return true;
         }
      } catch (RuntimeException unavailable) { /* Not a transport presentation capability. */ }
      return false;
   }

   private static LinkInfo readLink(Workspace workspace, Path file, List<String> issues) {
      Map<String, Object> map = readObject(file);
      String caseId = string(map.get("caseId"));
      String runId = string(map.get("runId"));
      if (caseId.isBlank() || runId.isBlank()) {
         issues.add("integrity.link.malformed:" + relative(workspace, file));
         return null;
      }
      String terminalStatus = string(map.get("terminalStatus"));
      boolean validTerminal = RunEvidence.TERMINAL_STATUSES.contains(terminalStatus);
      if (!validTerminal) {
         issues.add("integrity.link.terminal-status:" + runId);
         terminalStatus = RunEvidence.STATUS_UNKNOWN;
      }
      String evidenceRef = string(map.get("evidenceRef"));
      if (evidenceRef.isBlank()) {
         evidenceRef = "runs/" + runId + "/testflow-run-evidence.json";
      }
      boolean evidenceRefOwned = runOwnedPath(evidenceRef, runId);
      if (!evidenceRefOwned) {
         issues.add("integrity.link.evidence-ref:" + runId);
      }
      List<ArtifactRef> artifacts = new ArrayList<>();
      boolean allRunOwned = true;
      if (map.get("artifacts") instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof Map<?, ?> artifact) {
               try {
                  ArtifactRef ref = new ArtifactRef(string(artifact.get("path")),
                     string(artifact.get("sha256")), numberLong(artifact.get("size")));
                  artifacts.add(ref);
                  if (!runOwnedPath(ref.path(), runId)) {
                     allRunOwned = false;
                  }
               } catch (RuntimeException e) {
                  issues.add("integrity.link.artifact:" + relative(workspace, file));
               }
            }
         }
      }
      List<ArtifactRef> linkArtifacts = List.copyOf(artifacts);
      RunEvidence evidence = null;
      ArtifactRef evidenceArtifact = null;
      try {
         if (evidenceRefOwned) {
            Path path = workspace.resolve(evidenceRef);
            if (!safeRegular(path)) {
               issues.add("integrity.missing:" + evidenceRef);
            } else {
               byte[] bytes = ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, LIMITS.maxStageOutputBytes());
               evidence = MAPPER.readValue(bytes, RunEvidence.class);
               evidenceArtifact = new ArtifactRef(evidenceRef, Sha256.a(bytes), bytes.length);
               // An authenticated native transport run has readable original facts but no
               // observed business-case digest. This route grants presentation only, not a
               // completed exchange, eligible assertion, business verdict or replay authority.
               boolean transportReadable = !Boolean.TRUE.equals(map.get("observed"))
                  && "unsupported".equals(evidence.origin())
                  && evidenceRef.equals("runs/" + runId + "/testflow-run-evidence.json")
                  && file.equals(workspace.resolve("execution/formal/" + runId + ".json"))
                  && authenticatedTransportLink(workspace, caseId, runId,
                     string(map.get("sourceDigest")), string(map.get("approvedCaseDigest")));
               if (!runId.equals(evidence.runId())
                  || !string(map.get("sourceDigest")).equals(evidence.sourceDigest())
                  || (!string(map.get("approvedCaseDigest")).equals(evidence.approvedCaseDigest()) && !transportReadable)) {
                  issues.add("integrity.digest:" + evidenceRef);
                  evidence = null;
               } else if (!caseUnitMatches(caseId, evidence)) {
                  issues.add("integrity.link.case-unit:" + runId);
                  evidence = null;
               }
            }
         }
      } catch (IOException | RuntimeException e) {
         issues.add("integrity.digest:" + evidenceRef);
      }
      if (!validTerminal) {
         evidence = null;
      }
      // A formal link is not authority merely because its path/hash matches. Its artifact
      // inventory only becomes trusted when the link schema, exact run identity and the
      // digest of the evidence artifact it names all verify.
      boolean schemaTrusted = ExecutionEvidenceLinker.SCHEMA.equals(string(map.get("schema")));
      boolean evidenceInventoryTrusted = false;
      if (evidence != null && evidenceArtifact != null) {
         for (ArtifactRef ref : linkArtifacts) {
            if (ref.path().equals(evidenceRef)
               && ref.sha256().equals(evidenceArtifact.sha256())) {
               evidenceInventoryTrusted = true;
               break;
            }
         }
         if (!schemaTrusted) {
            issues.add("integrity.link.schema:" + runId);
         }
         if (!evidenceInventoryTrusted || !allRunOwned) {
            issues.add("integrity.link.evidence-inventory:" + runId);
         }
      }
      boolean inventoryTrusted = evidence != null && schemaTrusted
         && evidenceInventoryTrusted && allRunOwned;
      if (evidenceArtifact != null) {
         artifacts.add(evidenceArtifact);
      }
      Map<String, Object> configuration = mapFrom(map.get("configuration"));
      String browser = string(configuration.get("browser"));
      String protocol = string(configuration.get("protocol"));
      String configVersion = string(configuration.get("configVersion"));
      Order order = recordedOrder(map, file, runId, issues);
      return new LinkInfo(caseId, runId, terminalStatus,
         Boolean.TRUE.equals(map.get("observed")), string(map.get("sourceDigest")),
         string(map.get("approvedCaseDigest")), evidenceRef, List.copyOf(artifacts),
         strings(map.get("issues")), evidence, order.value(), browser, protocol,
         configVersion, inventoryTrusted);
   }

   private static Order recordedOrder(Map<String, Object> map, Path file, String label,
                                      List<String> issues) {
      Object value = map.get("recordedAt");
      if (value == null) {
         value = map.get("completedAt");
      }
      if (value == null) {
         issues.add("integrity.order.missing:" + label);
         return new Order(false, lastModified(file));
      }
      if (value instanceof Number number) {
         return new Order(true, number.longValue());
      }
      if (value instanceof String text && !text.isBlank()) {
         try {
            return new Order(true, Instant.parse(text).toEpochMilli());
         } catch (RuntimeException e) {
            issues.add("integrity.order.invalid:" + label);
            return new Order(false, Long.MIN_VALUE);
         }
      }
      issues.add("integrity.order.invalid:" + label);
      return new Order(false, Long.MIN_VALUE);
   }

   private record Order(boolean known, long value) {
   }

   private static Map<String, Object> verifiedSnapshot(Workspace workspace, ApprovalRecord approval)
      throws ApprovalRequiredException {
      Path path = workspace.resolve(approval.snapshot().path());
      if (!safeRegular(path)) {
         throw new ApprovalRequiredException(
            "the current T approval snapshot is missing or not a regular file");
      }
      try {
         byte[] bytes = ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, LIMITS.maxStageOutputBytes());
         if (!approval.snapshot().sha256().equals(Sha256.a(bytes))
            || approval.snapshot().size() != bytes.length) {
            throw new ApprovalRequiredException(
               "the current T approval snapshot bytes changed");
         }
         Map<String, Object> snapshot = readObject(path);
         if (!approval.kind().equals(snapshot.get("kind"))
            || !approval.digest().equals(snapshot.get("digest"))) {
            throw new ApprovalRequiredException(
               "the current T approval snapshot does not describe the approved definition");
         }
         return snapshot;
      } catch (IOException e) {
         throw new ApprovalRequiredException(
            "cannot read the current T approval snapshot", e);
      } catch (RuntimeException e) {
         throw new ApprovalRequiredException(
            "the current T approval snapshot is unreadable", e);
      }
   }

   /**
    * True only when the approved snapshot still describes the complete current T definition
    * (cases, audit disposition, case revisions, selected cases, execution policy and requirements
    * approval identity) and the current R semantic definition (requirements Markdown/criteria and
    * clarification content). Damage limited to the auxiliary source/evidence manifests is allowed
    * so the export can render an INCOMPLETE integrity report; any genuine definition drift makes
    * this false and the export stays APPROVAL_REQUIRED.
    */
   private static boolean tDefinitionCoreUnchanged(Workspace workspace, ApprovalRecord approval,
                                                   Map<String, Object> snapshot,
                                                   ApprovalService approvals) {
      try {
         ApprovalRecord persisted = approvals.casesApproval(workspace.flowId());
         if (persisted == null || !persisted.equals(approval)) {
            return false;
         }
         ApprovalRecord requirements = approvals.requirementsApproval(workspace.flowId());
         if (requirements == null) {
            return false;
         }
         Map<String, Object> requirementsSnapshot = verifiedSnapshot(workspace, requirements);
         if (!requirementsSemanticsUnchanged(workspace, requirementsSnapshot)) {
            return false;
         }
         Map<String, Object> current = approvals.currentTDefinitionProjection(workspace,
            approval);
         for (String key : List.of("flowId", "requirementsApproval", "formalCases",
               "candidateCases", "audit", "caseRevisions", "selectedCaseIds",
               "executionPolicy")) {
            if (!Objects.equals(snapshot.get(key), current.get(key))) {
               return false;
            }
         }
         return true;
      } catch (RuntimeException | ApprovalRequiredException e) {
         return false;
      }
   }

   /**
    * Compares only the semantic R components a human approved: the requirements Markdown bytes and
    * normalized requirements snapshot, and the clarification report definition (excluding its
    * generation timestamp). Source and evidence manifest changes are auxiliary damage, not a
    * requirement revision, and are deliberately excluded here.
    */
   private static boolean requirementsSemanticsUnchanged(Workspace workspace,
                                                          Map<String, Object> requirementsSnapshot) {
      try {
         Map<String, Object> requirements = mapFrom(requirementsSnapshot.get("requirements"));
         String markdownPath = string(requirements.get("markdownPath"));
         String markdownSha = string(requirements.get("markdownSha256"));
         Object markdownSize = requirements.get("markdownSize");
         if (markdownPath.isBlank() || markdownSha.isBlank() || !(markdownSize instanceof Number)) {
            return false;
         }
         Path ledger = workspace.resolve(markdownPath);
         if (!safeRegular(ledger)) {
            return false;
         }
         byte[] ledgerBytes = ArtifactIO.readChecked(ledger.toAbsolutePath().getParent(), ledger, LIMITS.maxStageOutputBytes());
         if (!markdownSha.equals(Sha256.a(ledgerBytes))
            || ((Number) markdownSize).longValue() != ledgerBytes.length) {
            return false;
         }
         Map<String, Object> approvedRequirements = mapFrom(requirements.get("snapshot"));
         Path requirementsPath = workspace.resolve("requirements/requirements-snapshot.json");
         if (!safeRegular(requirementsPath)
            || !readObject(requirementsPath).equals(approvedRequirements)) {
            return false;
         }
         Map<String, Object> approvedClarification =
            mapFrom(requirementsSnapshot.get("clarification"));
         Path clarificationPath = workspace.resolve("clarification/clarification-report.json");
         if (!safeRegular(clarificationPath)) {
            return false;
         }
         Map<String, Object> currentClarification = readObject(clarificationPath);
         Object meta = currentClarification.get("report_meta");
         if (meta instanceof Map<?, ?> rawMeta) {
            Map<String, Object> copy = new LinkedHashMap<>();
            rawMeta.forEach((key, value) -> copy.put(String.valueOf(key), value));
            copy.remove("generated_at");
            currentClarification.put("report_meta", copy);
         }
         return currentClarification.equals(approvedClarification);
      } catch (IOException | RuntimeException e) {
         return false;
      }
   }

   private static void readSourceInputs(Workspace workspace, List<ReportRequest.InputRecord> inputs,
                                        List<String> issues) {
      Path source = sidecarPath(workspace, "source/source-manifest.json", issues);
      if (source == null || !safeRegular(source)) {
         issues.add("integrity.source-manifest.missing");
      } else {
         try {
            Map<String, Object> manifest = readObject(source);
            if (manifest.get("documents") instanceof List<?> list) {
               for (Object element : list) {
                  if (element instanceof Map<?, ?> map) {
                     String path = string(map.get("path"));
                     String sha = string(map.get("sha256"));
                     long size = numberLong(map.get("size"));
                     if (path.isBlank() || !sha.matches("[0-9a-f]{64}")) {
                        issues.add("integrity.source-document.digest:" + path);
                        continue;
                     }
                     inputs.add(new ReportRequest.InputRecord(path, sha, size, "document",
                        string(map.get("title")), ReportRequest.InputRoot.PROJECT));
                  }
               }
            }
         } catch (RuntimeException e) {
            issues.add("integrity.source-manifest.unreadable");
         }
      }
      Path evidence = sidecarPath(workspace, "source/evidence-manifest.json", issues);
      if (evidence == null || !safeRegular(evidence)) {
         issues.add("integrity.evidence-manifest.missing");
      } else {
         try {
            Map<String, Object> manifest = readObject(evidence);
            if (manifest.get("evidence") instanceof List<?> list) {
               for (Object element : list) {
                  if (element instanceof Map<?, ?> map) {
                     String path = string(map.get("resolvedPath"));
                     if (path.isBlank()) {
                        path = string(map.get("sourceDocument"));
                     }
                     String sha = string(map.get("sha256"));
                     String evidenceId = string(map.get("evidenceId"));
                     if (path.isBlank()) {
                        issues.add("integrity.evidence.path:" + evidenceId);
                        continue;
                     }
                     if (!sha.matches("[0-9a-f]{64}")) {
                        issues.add("integrity.evidence.digest:" + evidenceId);
                        continue;
                     }
                     inputs.add(new ReportRequest.InputRecord(path, sha,
                        numberLong(map.get("size")), "image", evidenceId, ReportRequest.InputRoot.PROJECT));
                  }
               }
            }
         } catch (RuntimeException e) {
            issues.add("integrity.evidence-manifest.unreadable");
         }
      }
   }

   private static void addApprovalInput(List<ReportRequest.InputRecord> inputs,
                                        ApprovalRecord approval, String description) {
      if (approval == null) {
         return;
      }
      inputs.add(new ReportRequest.InputRecord(approval.snapshot().path(),
         approval.snapshot().sha256(), approval.snapshot().size(), "approval",
         description + " " + approval.approvalId()));
   }

   private static String[] verifiedRunConfiguration(Workspace workspace, LinkInfo link,
                                                    List<String> issues) {
      if (!link.inventoryTrusted() || link.evidence() == null) {
         issues.add("integrity.run-config.unverified:" + link.runId());
         return new String[] { "", "", "" };
      }
      RunEvidence evidence = link.evidence();
      String evidenceBrowser = string(evidence.attributes().get("browser"));
      String evidenceProtocol = string(evidence.attributes().get("protocol"));
      String evidenceConfigVersion = string(evidence.attributes().get("configVersion"));
      if (evidenceBrowser.isBlank() || evidenceProtocol.isBlank()
         || evidenceConfigVersion.isBlank()) {
         issues.add("integrity.run-config.unverified:" + link.runId());
         return new String[] { "", "", "" };
      }
      String relative = "runs/" + link.runId() + "/meta.json";
      Path meta = workspace.resolve(relative);
      if (!safeRegular(meta)) {
         issues.add("integrity.run-meta.missing:" + link.runId());
         issues.add("integrity.run-config.unverified:" + link.runId());
         return new String[] { "", "", "" };
      }
      String metaDigest;
      try {
         metaDigest = Sha256.a(ArtifactIO.readChecked(meta.toAbsolutePath().getParent(), meta, LIMITS.maxStageOutputBytes()));
      } catch (IOException e) {
         issues.add("integrity.run-meta.unreadable:" + link.runId());
         return new String[] { "", "", "" };
      }
      boolean authenticated = false;
      for (ArtifactRef ref : link.artifacts()) {
         if (ref.path().equals(relative)) {
            authenticated = ref.sha256().equals(metaDigest);
            if (!authenticated) {
               issues.add("integrity.run-meta.digest:" + link.runId());
            }
            break;
         }
      }
      if (!authenticated) {
         issues.add("integrity.run-meta.unverified:" + link.runId());
         issues.add("integrity.run-config.unverified:" + link.runId());
         return new String[] { "", "", "" };
      }
      try {
         Map<String, Object> document = readObject(meta);
         if (!link.runId().equals(string(document.get("runId")))) {
            // A meta file from another run is never this run's configuration.
            issues.add("integrity.run-meta.identity:" + link.runId());
            issues.add("integrity.run-config.unverified:" + link.runId());
            return new String[] { "", "", "" };
         }
         Map<String, Object> configuration = mapFrom(document.get("configuration"));
         String browser = string(configuration.get("browser"));
         String protocol = string(configuration.get("protocol"));
         String configVersion = string(configuration.get("configVersion"));
         if (!browser.equals(evidenceBrowser) || !protocol.equals(evidenceProtocol)
            || !configVersion.equals(evidenceConfigVersion)
            || !browser.equals(link.browser()) || !protocol.equals(link.protocol())
            || !configVersion.equals(link.configVersion())) {
            issues.add("integrity.run-config.mismatch:" + link.runId());
         }
         // The digest-bound run evidence is the anchor; a tampered link/meta pair cannot change
         // the reported §13.8 values.
         return new String[] { evidenceBrowser, evidenceProtocol, evidenceConfigVersion };
      } catch (RuntimeException e) {
         issues.add("integrity.run-meta.unreadable:" + link.runId());
         return new String[] { "", "", "" };
      }
   }

   private static String readAuditAdmission(Workspace workspace, List<String> issues) {
      Path path = workspace.resolve("design/case-audit.json");
      if (Files.isSymbolicLink(path)) {
         issues.add("integrity.symlink:design/case-audit.json");
         return "";
      }
      if (!safeRegular(path)) {
         issues.add("integrity.case-audit.missing");
         return "";
      }
      try {
         return string(readObject(path).get("admission"));
      } catch (RuntimeException e) {
         issues.add("integrity.case-audit.unreadable");
         return "";
      }
   }

   private static List<ReportRequest.RepairSummary> readRepairs(Workspace workspace,
                                                                List<String> issues) {
      Path directory = sidecarPath(workspace, "analyses/repairs", issues);
      List<ReportRequest.RepairSummary> repairs = new ArrayList<>();
      if (directory == null
         || !safeDirectory(directory, "analyses/repairs", issues)) {
         return repairs;
      }
      try (Stream<Path> files = Files.walk(directory, 2)) {
         for (Path file : files.filter(ExecutionReportService::safeRegular)
               .filter(path -> path.getFileName().toString().endsWith(".json"))
               .sorted().toList()) {
            try {
               repairs.add(repairSummary(readObject(file)));
            } catch (RuntimeException ignored) {
               // A malformed auxiliary repair record never changes the business result.
            }
         }
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read repair records", e);
      }
      return repairs;
   }

   private static ReportRequest.RepairSummary repairSummary(Map<String, Object> map) {
      boolean completion = map.containsKey("complete");
      return new ReportRequest.RepairSummary(string(map.get("attemptId")),
         string(map.get("caseId")), string(map.get("scriptRef")), string(map.get("phase")),
         string(map.get("decision")), Boolean.TRUE.equals(map.get("accepted")),
         completion && Boolean.TRUE.equals(map.get("complete")),
         string(map.get("classification")), string(map.get("diagnosisRunId")),
         string(map.get("failedAssertionId")), string(map.get("expected")),
         string(map.get("actual")), strings(map.get("evidenceRefs")),
         string(map.get("beforeSourceDigest")), string(map.get("afterSourceDigest")),
         strings(map.get("followUps")), strings(map.get("disclosures")));
   }

   /**
    * Exact-run classifications may only come from durable, already-gated sidecars: saved Bug
    * drafts, saved repair attempts/completions, or persisted formal failure-analysis records.
    * This method never classifies anything from a fresh run.
    */
   private static Map<String, List<DurableClassification>> readDurableClassifications(
      Workspace workspace, Map<String, BugDraft> bugs,
      List<ReportRequest.RepairSummary> repairs, ApprovedEvidenceIndex approvedIndex,
      List<String> issues, List<Map<String, Object>> helperHistory) {
      Map<String, List<DurableClassification>> values = new LinkedHashMap<>();
      for (BugDraft bug : bugs.values()) {
         if (!bug.caseId().isBlank() && !bug.runId().isBlank()
            && !bug.classification().isBlank()) {
            FailureClassification parsed = canonicalClassification(bug.classification());
            if (parsed == null) {
               issues.add("diagnosis.invalid:" + bug.runId());
               continue;
            }
            List<String> refs = new ArrayList<>();
            for (BugEvidence.Evidence evidence : bug.evidence()) {
               if (BugEvidence.isRequiredType(evidence.type())
                  && BugEvidence.ORIGIN_FORMAL_RUN.equals(evidence.origin())
                  && !evidence.relativePath().isBlank()) {
                  refs.add(evidence.relativePath());
               }
            }
            addClassification(values, bug.caseId(), bug.runId(),
               new DurableClassification(parsed.wire(), bug.sourceDigest(),
                  bug.approvedCaseDigest(), bug.assertionId(), bug.expected(), bug.actual(),
                  List.copyOf(refs)));
         }
      }
      for (ReportRequest.RepairSummary repair : repairs) {
         if (!"formal".equals(repair.phase())
            || (!repair.accepted() && !repair.complete())
            || "rejected".equals(repair.decision())
            || "budget-exceeded".equals(repair.decision())
            || repair.caseId().isBlank() || repair.diagnosisRunId().isBlank()
            || repair.classification().isBlank()) {
            continue;
         }
         // Only exact independently authenticated non-business history takes this separate
         // presentation path. It is never inserted into the failed-assertion classification map.
         if (helperHistory.stream().anyMatch(history -> repair.accepted() && "accepted".equals(repair.decision())
            && "formal".equals(repair.phase()) && "automation-defect".equals(repair.classification())
            && repair.failedAssertionId().isEmpty() && repair.expected().isEmpty() && repair.actual().isEmpty()
            && repair.caseId().equals(history.get("caseId")) && repair.scriptRef().equals(history.get("scriptRef"))
            && repair.attemptId().equals(history.get("attemptId")) && repair.diagnosisRunId().equals(history.get("runId"))
            && repair.beforeSourceDigest().equals(history.get("beforeSourceDigest"))
            && repair.afterSourceDigest().equals(history.get("afterSourceDigest"))
            && repair.evidenceRefs().equals(List.of(history.get("diagnosisRef"), history.get("candidateRef"))))) continue;
         // Repair classifications use the same canonical parser as failure analyses. Case and
         // whitespace variants of the product wire value are still product; unknown values are a
         // diagnosis-integrity failure and are never carried into joining/reporting.
         FailureClassification parsed = canonicalClassification(repair.classification());
         if (parsed == null) {
            issues.add("diagnosis.invalid:" + repair.diagnosisRunId());
            continue;
         }
         if (parsed == FailureClassification.PRODUCT_DEFECT_CANDIDATE) {
            issues.add("diagnosis.repair.product:" + repair.diagnosisRunId());
            continue;
         }
         // The diagnosis run's source is the failing (before) bytes; the repaired after bytes are
         // a follow-up source, not the source that produced the classified red.
         String source = !repair.beforeSourceDigest().isBlank()
            ? repair.beforeSourceDigest() : repair.afterSourceDigest();
         ApprovedEvidenceIndex.CaseExpectation expectation =
            approvedIndex.forCase(repair.caseId());
         if (source.isBlank() || repair.failedAssertionId().isBlank()
            || repair.expected().isBlank() || repair.actual().isBlank()
            || repair.evidenceRefs().isEmpty()
            || expectation == null || !expectation.available()) {
            issues.add("diagnosis.binding.repair:" + repair.diagnosisRunId());
            continue;
         }
         addClassification(values, repair.caseId(), repair.diagnosisRunId(),
            new DurableClassification(parsed.wire(), source,
               expectation.approvedCaseDigest(), repair.failedAssertionId(),
               repair.expected(), repair.actual(), repair.evidenceRefs()));
      }
      Path directory = sidecarPath(workspace, "failures", issues);
      if (directory == null || !safeDirectory(directory, "failures", issues)) {
         return values;
      }
      try (Stream<Path> files = Files.list(directory)) {
         for (Path file : files.filter(path -> path.getFileName().toString().endsWith(".json"))
               .filter(ExecutionReportService::safeRegular).sorted().toList()) {
            try {
               Map<String, Object> value = readObject(file);
               if (!FailureAnalysis.SCHEMA.equals(string(value.get("schema")))
                  || !DiagnosisRequest.PHASE_FORMAL.equals(string(value.get("phase")))) {
                  continue;
               }
               if (helperHistory.stream().anyMatch(history -> ("failures/" + file.getFileName()).equals(history.get("diagnosisRef"))
                  && Sha256.a(ApprovedAuthoring.read(workspace, "failures/" + file.getFileName())).equals(history.get("diagnosisSha256"))))
                  continue; // Authenticated helper history is presentation only, never business proof.
               String caseId = string(value.get("caseId"));
               String runId = string(value.get("runId"));
               String classification = string(value.get("classification"));
               if (caseId.isBlank() || runId.isBlank() || classification.isBlank()) {
                  continue;
               }
               FailureClassification parsed = canonicalClassification(classification);
               if (parsed == null) {
                  issues.add("diagnosis.invalid:" + runId);
                  continue;
               }
               String approvedCaseDigest = string(value.get("approvedCaseDigest"));
               String sourceDigest = string(value.get("sourceDigest"));
               String failedAssertionId = string(value.get("failedAssertionId"));
               String expected = string(value.get("expected"));
               String actual = string(value.get("actual"));
               List<String> refs = strings(value.get("evidenceRefs"));
               if (approvedCaseDigest.isBlank() || sourceDigest.isBlank()
                  || failedAssertionId.isBlank() || expected.isBlank()
                  || actual.isBlank() || refs.isEmpty()) {
                  issues.add("diagnosis.persistence.outcome:" + runId);
                  continue;
               }
               if (parsed == FailureClassification.PRODUCT_DEFECT_CANDIDATE
                  && (!"formal".equals(string(value.get("origin")))
                     || !(value.get("missingEvidence") instanceof List<?> missing)
                     || !missing.isEmpty()
                     || !strings(value.get("corroboratingEvidence"))
                        .contains("approved-expected-vs-real-actual")
                     || !strings(value.get("corroboratingEvidence"))
                        .contains("target-provider.provenance"))) {
                  issues.add("diagnosis.persistence.incomplete:" + runId);
                  continue;
               }
               addClassification(values, caseId, runId,
                  new DurableClassification(parsed.wire(), sourceDigest,
                     approvedCaseDigest, failedAssertionId, expected, actual, refs));
            } catch (RuntimeException e) {
               issues.add("diagnosis.persistence.unreadable:"
                  + BugDraftService.redact(file.getFileName().toString()));
            }
         }
      } catch (IOException e) {
         throw new UncheckedIOException("cannot list persisted failure diagnoses", e);
      }
      return values;
   }

   private static void addClassification(Map<String, List<DurableClassification>> values,
                                         String caseId, String runId,
                                         DurableClassification classification) {
      values.computeIfAbsent(caseId + "\n" + runId, key -> new ArrayList<>())
         .add(classification);
   }

   /**
    * The single canonical classification parser used by every durable source. Case and
    * whitespace variants are normalized before the stable wire lookup so a
    * {@code PRODUCT-DEFECT-CANDIDATE} repair can never be read as a non-product classification;
    * unknown values return {@code null} and become an integrity issue.
    */
   private static FailureClassification canonicalClassification(String value) {
      String normalized = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
      try {
         return FailureClassification.fromWire(normalized);
      } catch (RuntimeException e) {
         return null;
      }
   }

   /**
    * Returns the exact-run durable classification, or blank. Product classifications must bind the
    * exact current approved case/source digests; a stale/conflicting source fails closed. A
    * non-product value wins over product so no false business FAIL is published.
    */
   private static String exactRunClassification(
      Map<String, List<DurableClassification>> values, Workspace workspace, String caseId,
      String runId, ApprovedEvidenceIndex.CaseExpectation expectation, LinkInfo link,
      Map<String, Object> run, List<String> issues) {
      List<DurableClassification> classifications = values.get(caseId + "\n" + runId);
      if (classifications == null || classifications.isEmpty()) {
         return "";
      }
      Set<String> distinct = new LinkedHashSet<>();
      for (DurableClassification value : classifications) {
         if (expectation == null || !expectation.available()) {
            issues.add("diagnosis.binding.unavailable:" + runId);
            continue;
         }
         String scriptRef = run == null ? "" : string(run.get("scriptRef"));
         String evidenceSource = link.evidence() == null ? "" : link.evidence().sourceDigest();
         ApprovedEvidenceIndex.UnitExpectation unit =
            expectation.unitFor(scriptRef, evidenceSource);
         if (unit == null) {
            issues.add("diagnosis.binding.unit:" + runId);
            continue;
         }
         if (value.sourceDigest().isBlank() || value.approvedCaseDigest().isBlank()) {
            issues.add("diagnosis.binding.missing:" + runId);
            continue;
         }
         if (!value.approvedCaseDigest().equals(expectation.approvedCaseDigest())) {
            issues.add("diagnosis.stale-case:" + runId);
            continue;
         }
         if (!value.sourceDigest().equals(expectation.sourceDigest())) {
            issues.add("diagnosis.stale-source:" + runId);
            continue;
         }
         if (!outcomeBound(workspace, value, link, expectation, unit)) {
            issues.add("diagnosis.outcome.binding:" + runId);
            continue;
         }
         distinct.add(value.classification());
      }
      if (distinct.isEmpty()) {
         return "";
      }
      if (distinct.size() > 1) {
         issues.add("diagnosis.conflict:" + runId);
         for (String value : distinct) {
            if (!FailureClassification.PRODUCT_DEFECT_CANDIDATE.wire().equals(value)) {
               return value;
            }
         }
      }
      return distinct.iterator().next();
   }

   /**
    * The durable diagnosis must bind the exact failed assertion and scenario that the current
    * approved mapping expects, matching the persisted outcome's expected/actual. Every evidence
    * reference must also be an authenticated original artifact of the exact run; one conventional
    * reference plus arbitrary extras is rejected.
    */
   private static boolean outcomeBound(Workspace workspace, DurableClassification value,
                                       LinkInfo link,
                                       ApprovedEvidenceIndex.CaseExpectation expectation,
                                       ApprovedEvidenceIndex.UnitExpectation unit) {
      RunEvidence evidence = link.evidence();
      if (evidence == null || expectation == null || !expectation.available()
         || unit == null || !link.inventoryTrusted()
         || value.failedAssertionId().isBlank()
         || value.expected().isBlank() || value.actual().isBlank()
         || value.evidenceRefs().isEmpty()
         || !expectation.assertionIds().contains(value.failedAssertionId())) {
         return false;
      }
      for (String ref : value.evidenceRefs()) {
         if (!authenticatedRunRef(workspace, link, ref)) {
            return false;
         }
      }
      RunEvidence.AssertionOutcome outcome = null;
      for (RunEvidence.AssertionOutcome candidate : evidence.assertions()) {
         if (!candidate.actualAssertion()
            || !RunEvidence.STATUS_FAILED.equals(candidate.status())
            || !candidate.assertionId().equals(value.failedAssertionId())
            || !expectation.scenarioStableIds().contains(candidate.scenarioStableId())
            || !unit.approvesPair(candidate.scenarioStableId(), candidate.assertionId())) {
            continue;
         }
         if (candidate.expected().isBlank() || candidate.actual().isBlank()
            || candidate.expected().equals(candidate.actual())) {
            continue;
         }
         boolean expectedMatches = value.expected().equals(candidate.expected())
            || value.expected().equals(BugDraftService.redact(candidate.expected()));
         boolean actualMatches = value.actual().equals(candidate.actual())
            || value.actual().equals(BugDraftService.redact(candidate.actual()));
         if (expectedMatches && actualMatches) {
            outcome = candidate;
            break;
         }
      }
      return outcome != null;
   }

   /**
    * A diagnosis evidence reference is authentic only if it is the exact run evidence artifact
    * the link already verified, or a member of the persisted RunEvidence artifact inventory with
    * a matching on-disk digest. Paths are normalized and must belong to the exact run directory.
    */
   private static boolean authenticatedRunRef(Workspace workspace, LinkInfo link, String ref) {
      if (ref == null || ref.isBlank() || !runOwnedPath(ref, link.runId())
         || link.evidence() == null || !link.inventoryTrusted()) {
         return false;
      }
      if (ref.equals(link.evidenceRef())) {
         return true;
      }
      RunEvidence evidence = link.evidence();
      if (evidence == null) {
         return false;
      }
      for (ArtifactRef artifact : evidence.artifacts()) {
         if (!ref.equals(artifact.path()) || artifact.sha256().isBlank()) {
            continue;
         }
         try {
            Path path = workspace.resolve(ref);
            if (!safeRegular(path)) {
               return false;
            }
            return artifact.sha256().equals(Sha256.a(ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, LIMITS.maxStageOutputBytes())));
         } catch (IOException | RuntimeException e) {
            return false;
         }
      }
      return false;
   }

   /**
    * The link case identity must agree with the run evidence's own selected/executed units. A
    * foreign unit identity is never mapped onto this link's case.
    */
   private static boolean caseUnitMatches(String caseId, RunEvidence evidence) {
      for (RunEvidence.Unit unit : evidence.selectedUnits()) {
         if (!unit.caseId().isBlank() && !unit.caseId().equals(caseId)) {
            return false;
         }
      }
      for (RunEvidence.Unit unit : evidence.executedUnits()) {
         if (!unit.caseId().isBlank() && !unit.caseId().equals(caseId)) {
            return false;
         }
      }
      return true;
   }

   /**
    * True only for a normalized relative path owned by the exact run directory. A string prefix
    * alone is not ownership: {@code runs/<id>/../other/...} normalizes away from the run.
    */
   private static boolean runOwnedPath(String relative, String runId) {
      try {
         Path path = Path.of(relative);
         if (path.isAbsolute() || relative.indexOf('\\') >= 0) {
            return false;
         }
         String normalized = path.normalize().toString().replace('\\', '/');
         return normalized.equals(relative)
            && normalized.startsWith("runs/" + runId + "/");
      } catch (RuntimeException e) {
         return false;
      }
   }

   private record DurableClassification(String classification, String sourceDigest,
                                        String approvedCaseDigest, String failedAssertionId,
                                        String expected, String actual,
                                        List<String> evidenceRefs) {
   }

   private static List<ReportRequest.AnalysisSummary> readAnalyses(Workspace workspace,
                                                                  List<String> issues) {
      Path directory = sidecarPath(workspace, "analyses", issues);
      List<ReportRequest.AnalysisSummary> analyses = new ArrayList<>();
      if (directory == null || !safeDirectory(directory, "analyses", issues)) {
         return analyses;
      }
      try (Stream<Path> files = Files.walk(directory, 2)) {
         for (Path file : files.filter(ExecutionReportService::safeRegular)
               .filter(path -> path.getFileName().toString().endsWith(".json"))
               .filter(path -> !relative(workspace, path).startsWith("analyses/repairs/")
                  && !relative(workspace, path).startsWith("analyses/repair-budgets/"))
               .sorted().toList()) {
            String relative = relative(workspace, file);
            String kind = relative.split("/").length > 1 ? relative.split("/")[1] : "analysis";
            Map<String, Object> map;
            try {
               map = readObject(file);
            } catch (RuntimeException e) {
               map = Map.of();
            }
            analyses.add(new ReportRequest.AnalysisSummary(kind, relative,
               string(map.get("triggerOrigin")), stringOrDefault(map.get("reviewStatus"),
                  "unreviewed"), strings(map.get("inputEvidenceRefs")),
               strings(map.get("ruleHits")), strings(map.get("evidenceGaps"))));
         }
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read auxiliary analyses", e);
      }
      return analyses;
   }

   // ---- export ----

   public List<ArtifactRef> export(ReportRequest request) {
      return exportWithReport(request).artifacts();
   }

   /** Export plus the final, integrity-adjusted report (for control-surface status output). */
   public Exported exportWithReport(ReportRequest request) {
      Objects.requireNonNull(request, "request");
      Workspace workspace = request.workspace();
      if (workspace == null) {
         throw new IllegalArgumentException("an export requires the flow workspace");
      }
      try {
         return new io.karatelabs.ext.testflow.core.FlowStore(workspace)
            .withLock(() -> exportLocked(request));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("report export failed", e);
      }
   }

   private Exported exportLocked(ReportRequest request) {
      Workspace workspace = request.workspace();
      String base = safeOutputDir(request.outputDir()) + "/";
      assertSafeOutputPath(workspace, base);
      List<ExportManifest.SourceSnapshot> snapshots = inputSnapshots(request);
      List<String> issues = new ArrayList<>(request.integrityIssues());
      issues.addAll(verifyInputs(request));
      verifyApprovedScriptsIfAvailable(request, issues);
      NativeScan nativeScan = nativeArtifacts(workspace, request, issues);
      if (nativeScan.nativeRequired()) {
         issues.add("native.karate.artifact.missing");
      }
      List<NativeArtifact> nativeArtifacts = nativeScan.artifacts();
      ReportRequest verified = withIssues(request, issues);
      TestReport report = redaction.presentation(build(verified), TestReport.class);

      Map<String, byte[]> planned = new LinkedHashMap<>();
      planned.put(base + JSON_FILE, bytes(report.toMap()));
      planned.put(base + MARKDOWN_FILE, report.markdown().getBytes(StandardCharsets.UTF_8));
      planned.put(base + HTML_FILE, html(report, nativeArtifacts, nativeScan.nativeRequired())
         .getBytes(StandardCharsets.UTF_8));
      byte[] workbookBytes = XlsxSupport.write(workbook(report));
      XlsxSupport.validatePackage(workbookBytes, limits);
      planned.put(base + XLSX_FILE, workbookBytes);
      planned.put(base + JUNIT_FILE, junit(report).getBytes(StandardCharsets.UTF_8));
      planned.put(base + KARATE_SUMMARY_FILE, bytes(karateSummary(report)));
      for (NativeArtifact nativeArtifact : nativeArtifacts) {
         planned.put(base + NATIVE_DIRECTORY + "/" + nativeArtifact.target(),
            nativeArtifact.bytes());
      }
      planned.put(base + COVERAGE_JSON_FILE, bytes(coverage(report)));
      planned.put(base + COVERAGE_HTML_FILE, coverageHtml(report).getBytes(StandardCharsets.UTF_8));
      planned.put(base + TRACEABILITY_JSON_FILE, bytes(traceability(report)));
      planned.put(base + TRACEABILITY_HTML_FILE,
         traceabilityHtml(report).getBytes(StandardCharsets.UTF_8));
      planned.put(base + TRACEABILITY_CSV_FILE,
         traceabilityCsv(report).getBytes(StandardCharsets.UTF_8));
      for (Map.Entry<String, byte[]> entry : planned.entrySet()) {
         XlsxSupportSupport.requireSize(entry.getValue(), limits, entry.getKey());
      }

      planned.putAll(mindMaps(workspace, base, report));
      // The authoritative summary is committed last, inside the same rollback boundary.
      byte[] summary = planned.remove(base + JSON_FILE);
      planned.put(base + JSON_FILE, summary);
      List<ArtifactRef> artifacts = ExportPublisher.publishReplacingDirectory(workspace.root(), planned,
         snapshots, List.of(), workspace.root(), workspace.root(), List.copyOf(planned.keySet()), limits,
         base + NATIVE_DIRECTORY);
      return new Exported(report, artifacts);
   }

   private List<ExportManifest.SourceSnapshot> inputSnapshots(ReportRequest request) {
      Workspace workspace = request.workspace();
      List<ExportManifest.SourceSnapshot> snapshots = new ArrayList<>();
      for (ReportRequest.InputRecord input : request.summary().inputs()) {
         Path root = input.root() == ReportRequest.InputRoot.PROJECT ? workspace.projectRoot() : workspace.root();
         addValidSnapshot(snapshots, root, new ArtifactRef(input.path(), input.sha256(), input.size()));
      }
      for (ReportRequest.CaseInput input : request.cases()) for (ArtifactRef ref : input.evidenceRefs()) {
         addValidSnapshot(snapshots, workspace.root(), ref);
      }
      if (safeRegular(workspace.resolve("design/canonical-cases.json")))
         snapshots.add(ExportPublisher.snapshot(workspace.root(), "design/canonical-cases.json", limits));
      return List.copyOf(snapshots);
   }

   private void addValidSnapshot(List<ExportManifest.SourceSnapshot> snapshots, Path root, ArtifactRef ref) {
      var source = new ExportManifest.SourceSnapshot(root, ref);
      var manifest = new ExportManifest(root, root, root, List.of(source), List.of(), List.of(), List.of(), limits);
      // Invalid/missing inputs retain the established disclosed INCOMPLETE contract. Only valid
      // expected identities become commit-time snapshots; never normalize an invalid receipt.
      if (new ExportIntegrityValidator().validate(manifest).isEmpty()) snapshots.add(source);
   }

   private void verifyApprovedScriptsIfAvailable(ReportRequest request, List<String> issues) {
      Workspace workspace = request.workspace();
      if (workspace == null || request.cases().isEmpty()) {
         return;
      }
      ApprovalService approvals = new ApprovalService(workspace.projectRoot());
      ApprovalRecord approval;
      try {
         approval = approvals.casesApproval(workspace.flowId());
      } catch (RuntimeException e) {
         return;
      }
      if (approval == null) {
         return;
      }
      if (!approvals.isCurrentCasesReadOnly(approval)) {
         issues.add("approval.current.verification-unavailable");
         return;
      }
      List<CanonicalCase> canonical = readCanonical(workspace);
      Set<String> selected = new LinkedHashSet<>();
      for (ReportRequest.CaseInput input : request.cases()) {
         selected.add(input.approvedCase().caseId());
      }
      ApprovedEvidenceIndex index = ApprovedEvidenceIndex.load(workspace, canonical, selected);
      issues.addAll(index.issues());
      verifyApprovedScripts(workspace, index, new ArrayList<>(selected), issues);
   }

   private List<String> verifyInputs(ReportRequest request) {
      Workspace workspace = request.workspace();
      if (workspace == null) {
         return List.of();
      }
      Set<String> issues = new LinkedHashSet<>();
      for (ReportRequest.InputRecord input : request.summary().inputs()) {
         Path inputRoot = input.root() == ReportRequest.InputRoot.PROJECT ? workspace.projectRoot() : workspace.root();
         var manifest = new ExportManifest(workspace.root(), inputRoot, inputRoot,
            List.of(new ExportManifest.SourceSnapshot(inputRoot, new ArtifactRef(input.path(), input.sha256(), input.size()))),
            List.of(), List.of(), List.of(), limits);
         for (var issue : new ExportIntegrityValidator().validate(manifest))
            issues.add("integrity." + issue.code() + ":" + BugDraftService.redact(input.path()));
      }
      for (ReportRequest.CaseInput value : request.cases()) {
         for (ArtifactRef ref : value.evidenceRefs()) {
            verify(workspace, ref.path(), ref.sha256(), ref.size(), issues);
         }
      }
      for (BugDraft bug : request.bugs()) {
         for (BugEvidence.Evidence evidence : bug.evidence()) {
            if (evidence.relativePath().isBlank()) {
               if (BugEvidence.isRequiredType(evidence.type())) {
                  issues.add("integrity.bug-evidence.path:"
                     + BugDraftService.redact(bug.bugId()));
               }
               continue;
            }
            if (!evidence.sha256().matches("[0-9a-f]{64}")) {
               issues.add("integrity.bug-evidence.digest:"
                  + BugDraftService.redact(bug.bugId()));
               continue;
            }
            verify(workspace, evidence.relativePath(), evidence.sha256(), -1, issues);
         }
      }
      return List.copyOf(issues);
   }

   private NativeScan nativeArtifacts(Workspace workspace,
                                             ReportRequest request,
                                             List<String> issues) {
      List<NativeArtifact> artifacts = new ArrayList<>();
      Map<String, ArtifactRef> seen = new LinkedHashMap<>();
      long nativeBytes = 0;
      boolean nativeRequired = false;
      for (ReportRequest.CaseInput value : request.cases()) {
         String runId = value.execution().runId();
         if (runId.isBlank()) {
            continue;
         }
         // Any native-name artifact the link claims must be owned by this exact run; a traversal
         // or another run's directory is always invalid.
         for (ArtifactRef ref : value.evidenceRefs()) {
            if (nativeClaimedPath(ref.path()) && !runOwnedPath(ref.path(), runId)) {
               issues.add("native.karate.artifact.cross-run:" + ref.path());
            }
         }
         RunEvidence evidence = trustedRunEvidence(workspace, value, runId, issues);
         boolean web = (evidence != null
               && WebBrowserChannel.CHANNEL_ID.equals(string(evidence.attributes().get("channel"))))
            || (value.scriptRef() != null && value.scriptRef().endsWith(".js"))
            || "web".equalsIgnoreCase(value.approvedCase().metadataText("surface"));
         boolean added = false;
         if (evidence != null) {
            Map<String, ArtifactRef> trusted = new LinkedHashMap<>();
            for (ArtifactRef artifact : evidence.artifacts()) {
               if (runOwnedPath(artifact.path(), runId)
                  && nativeArtifactPath(artifact.path())) {
                  trusted.put(artifact.path(), artifact);
               }
            }
            for (Map.Entry<String, ArtifactRef> entry : trusted.entrySet()) {
               if (!nativeNameInRunDirectory(entry.getKey(), runId)) {
                  continue;
               }
               String relative = nativeRelativeInRun(entry.getKey(), runId);
               if (relative.startsWith("embeds/") && !safeAttachmentName(relative)) {
                  issues.add("native.karate.artifact.unsupported-attachment:" + entry.getKey());
                  continue;
               }
               try {
                  String target = nativeTarget(runId, relative, entry.getKey(), issues);
                  if (target == null) {
                     continue;
                  }
                  var receipt = entry.getValue();
                  var previous = seen.get(target);
                  if (previous != null) {
                     if (!previous.equals(receipt)) {
                        issues.add("native.karate.artifact.collision:" + entry.getKey());
                     } else if (relative.indexOf('/') < 0 && NATIVE_REPORT_NAMES.contains(relative)) {
                        added = true;
                     }
                     continue;
                  }
                  Path path = workspace.resolve(entry.getKey());
                  if (!safeRegular(path)) {
                     continue;
                  }
                  long remaining = limits.maxStageOutputBytes() - nativeBytes;
                  if (artifacts.size() >= limits.maxFiles() || receipt.size() > remaining || Files.size(path) > remaining) {
                     issues.add("native.karate.artifact.limit:" + entry.getKey());
                     continue;
                  }
                  byte[] bytes = ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, remaining);
                  if (receipt.size() != bytes.length || !Sha256.a(bytes).equals(receipt.sha256())) {
                     issues.add("native.karate.artifact.digest:" + entry.getKey());
                     continue;
                  }
                  if (hasNativeSecret(relative, bytes)) {
                     // Original native evidence remains byte-identical and independently owned.
                     // Do not leak a secret or manufacture a redacted native receipt as proof.
                     issues.add("native.karate.artifact.secret:" + BugDraftService.redact(entry.getKey()));
                     continue;
                  }
                  seen.put(target, receipt);
                  nativeBytes += bytes.length;
                  artifacts.add(new NativeArtifact(target, bytes));
                  if (relative.indexOf('/') < 0 && NATIVE_REPORT_NAMES.contains(relative)) {
                     added = true;
                  }
               } catch (IOException | RuntimeException e) {
                  issues.add("native.karate.artifact.unreadable:" + entry.getKey());
               }
            }
         }
         boolean terminal = RunEvidence.STATUS_PASSED.equals(value.execution().rawStatus())
            || RunEvidence.STATUS_FAILED.equals(value.execution().rawStatus());
         if (terminal && web) {
            // A desktop Web formal run is not a Karate runner run: it must never be failed for
            // lacking a Karate native summary, and no such file may be manufactured. Its own
            // persisted check/evidence artifacts and the flow-authored JUnit are required.
            requireWebExecutionEvidence(workspace, runId, evidence, issues);
            continue;
         }
         if (terminal && !added) {
            // Reconcile every executed Karate run, not one global native file.
            issues.add("native.karate.artifact.missing:" + runId);
            nativeRequired = true;
         }
      }
      verifyNativeDependencies(artifacts, seen.keySet(), issues);
      return new NativeScan(List.copyOf(artifacts), nativeRequired);
   }

   /**
    * A Web formal run's required real artifacts are its exact saved check bytes and the persisted
    * run evidence, both authenticated by the run evidence inventory/link digest. The standard
    * report JUnit output is generated for every report; a Web runner-owned native report, if one
    * genuinely exists, is copied with exact ownership - it is never required or fabricated.
    */
   private static void requireWebExecutionEvidence(Workspace workspace, String runId,
                                                    RunEvidence evidence,
                                                    List<String> issues) {
      if (evidence == null) {
         issues.add("web.evidence.missing:" + runId);
         return;
      }
      boolean check = false;
      String checkPath = "runs/" + runId + "/check.js";
      for (ArtifactRef artifact : evidence.artifacts()) {
         if (checkPath.equals(artifact.path()) && runOwnedPath(artifact.path(), runId)) {
            try {
               Path path = workspace.resolve(artifact.path());
               if (safeRegular(path)
                  && artifact.sha256().equals(Sha256.a(ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, LIMITS.maxStageOutputBytes())))) {
                  check = true;
               }
            } catch (IOException | RuntimeException ignored) {
               // Disclosed below.
            }
         }
      }
      if (!check) {
         issues.add("web.evidence.check.missing:" + runId);
      }
   }

   private record NativeScan(List<NativeArtifact> artifacts, boolean nativeRequired) {
   }

   /**
    * The exact run evidence file, trusted only when the link's artifact inventory records its
    * digest and that digest matches the persisted bytes. Native artifacts are drawn from this
    * evidence inventory, not from a link artifact path alone.
    */
   private static RunEvidence trustedRunEvidence(Workspace workspace,
                                                 ReportRequest.CaseInput value, String runId,
                                                 List<String> issues) {
      String relative = "runs/" + runId + "/testflow-run-evidence.json";
      String expected = null;
      for (ArtifactRef ref : value.evidenceRefs()) {
         if (ref.path().equals(relative)) {
            expected = ref.sha256();
            break;
         }
      }
      if (expected == null || expected.isBlank()) {
         issues.add("integrity.link.evidence-inventory:" + runId);
         return null;
      }
      Path path = workspace.resolve(relative);
      if (!safeRegular(path)) {
         return null;
      }
      try {
         byte[] bytes = ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, LIMITS.maxStageOutputBytes());
         if (!Sha256.a(bytes).equals(expected)) {
            issues.add("integrity.digest:" + relative);
            return null;
         }
         RunEvidence evidence = MAPPER.readValue(bytes, RunEvidence.class);
         if (!runId.equals(evidence.runId())) {
            issues.add("integrity.digest:" + relative);
            return null;
         }
         return evidence;
      } catch (IOException | RuntimeException e) {
         issues.add("integrity.digest:" + relative);
         return null;
      }
   }

   private static boolean nativeNameInRunDirectory(String path, String runId) {
      String relative = nativeRelativeInRun(path, runId);
      return relative != null && nativeReportClosure(relative);
   }

   private static final String NATIVE_REPORT_DATA = "<script id=\"karate-data\" type=\"application/json\">";
   private static final Set<String> NATIVE_ATTACHMENT_EXTENSIONS =
      Set.of("txt", "log", "json", "png", "jpg", "jpeg", "gif", "webp", "mp4", "webm", "wav", "mp3");
   private static final Set<String> ACTIVE_ATTACHMENT_MIMES =
      Set.of("text/html", "application/xhtml+xml", "image/svg+xml", "text/xml", "application/xml", "application/pdf");

   private static boolean safeAttachmentName(String path) {
      int dot = path.lastIndexOf('.');
      return dot >= 0 && NATIVE_ATTACHMENT_EXTENSIONS.contains(path.substring(dot + 1).toLowerCase(java.util.Locale.ROOT));
   }

   private record NativeDependency(String page, String target) {}

   private static void verifyNativeDependencies(List<NativeArtifact> artifacts, Set<String> available,
                                                List<String> issues) {
      List<NativeDependency> dependencies = new ArrayList<>();
      Set<String> omitted = new LinkedHashSet<>();
      for (NativeArtifact artifact : artifacts) {
         String page = artifact.target();
         if (!page.endsWith(".html")) {
            continue;
         }
         String html = new String(artifact.bytes(), StandardCharsets.UTF_8);
         Path pagePath = Path.of(page);
         String run = pagePath.getName(0).toString();
         if (page.endsWith("/index.html")) {
            dependencies.add(new NativeDependency(page, run + "/karate-summary.html"));
         }
         for (String link : nativeHtmlLinks(html, page, issues)) {
            try {
               var uri = java.net.URI.create(link);
               if (uri.isAbsolute() || uri.getRawAuthority() != null || uri.getPath() == null || uri.getPath().isEmpty())
                  continue;
               Path target = pagePath.getParent().resolve(uri.getPath()).normalize();
               dependencies.add(new NativeDependency(page, target.startsWith(run)
                  ? target.toString().replace('\\', '/') : ""));
            } catch (IllegalArgumentException invalid) {
               dependencies.add(new NativeDependency(page, ""));
            }
         }
         int start = html.indexOf(NATIVE_REPORT_DATA);
         if (start < 0) {
            continue;
         }
         start += NATIVE_REPORT_DATA.length();
         int end = html.indexOf("</script>", start);
         if (end < 0) {
            issues.add("native.karate.artifact.data:" + page);
            continue;
         }
         try {
            var data = MAPPER.readTree(html.substring(start, end));
            if (page.endsWith("/karate-summary.html")) {
               for (var feature : data.path("features")) {
                  String name = feature.path("fileName").asText();
                  dependencies.add(new NativeDependency(page, name.matches("[a-zA-Z0-9._-]+")
                     ? run + "/feature-html/" + name + ".html" : ""));
               }
            } else if (page.endsWith("/karate-timeline.html")) {
               for (var scenario : data.path("scenarios")) {
                  String name = scenario.path("featureHtmlName").asText();
                  dependencies.add(new NativeDependency(page, name.matches("[a-zA-Z0-9._-]+")
                     ? run + "/feature-html/" + name + ".html" : ""));
               }
            }
            for (var embeds : data.findValues("embeds")) {
               for (var embed : embeds) {
                  for (var part : embed.path("parts")) {
                     String reference = part.has("file") ? "embeds/" + part.path("file").asText() : part.path("url").asText();
                     if (reference.isEmpty()) {
                        continue;
                     }
                     String mime = part.path("mime").asText().split(";", 2)[0].strip().toLowerCase(java.util.Locale.ROOT);
                     boolean local = reference.matches("(?:res|embeds)/[a-zA-Z0-9._/-]+")
                        && nativeReportClosure(reference);
                     if (!local || !safeAttachmentName(reference) || ACTIVE_ATTACHMENT_MIMES.contains(mime)) {
                        // Preserve original runner evidence; a byte-identical viewer page cannot redact this link.
                        omitted.add(page);
                        if (local) omitted.add(run + "/" + reference);
                        issues.add("native.karate.artifact.unsupported-attachment:" + page);
                     } else {
                        dependencies.add(new NativeDependency(page, run + "/" + reference));
                     }
                  }
               }
            }
         } catch (RuntimeException e) {
            issues.add("native.karate.artifact.data:" + page);
         }
      }
      if (!omitted.isEmpty()) {
         available.removeAll(omitted);
         artifacts.removeIf(artifact -> omitted.contains(artifact.target()));
      }
      for (NativeDependency dependency : dependencies) {
         if (available.contains(dependency.page()) && !available.contains(dependency.target()))
            issues.add("native.karate.artifact.dependency:" + dependency.page());
      }
   }

   private static List<String> nativeHtmlLinks(String html, String page, List<String> issues) {
      List<String> links = new ArrayList<>();
      var callback = new javax.swing.text.html.HTMLEditorKit.ParserCallback() {
         @Override
         public void handleStartTag(javax.swing.text.html.HTML.Tag tag,
                                    javax.swing.text.MutableAttributeSet attributes, int position) {
            if (!attributes.isDefined(IMPLIED)) collectNativeLinkAttributes(html, position, links);
         }

         @Override
         public void handleSimpleTag(javax.swing.text.html.HTML.Tag tag,
                                     javax.swing.text.MutableAttributeSet attributes, int position) {
            if (!attributes.isDefined(IMPLIED)) collectNativeLinkAttributes(html, position, links);
         }
      };
      try {
         new javax.swing.text.html.parser.ParserDelegator().parse(new StringReader(html), callback, true);
      } catch (IOException | RuntimeException invalid) {
         issues.add("native.karate.artifact.html:" + page);
      }
      return links;
   }

   /** Keep exact attribute names; the legacy HTML parser normalizes Alpine's :href to href. */
   private static void collectNativeLinkAttributes(String html, int position, List<String> links) {
      if (position >= html.length() || html.charAt(position) != '<') return;
      int cursor = position + 1;
      while (cursor < html.length() && !Character.isWhitespace(html.charAt(cursor)) && html.charAt(cursor) != '>') {
         cursor++;
      }
      while (cursor < html.length()) {
         char next = html.charAt(cursor);
         if (next == '>') return;
         if (Character.isWhitespace(next) || next == '/') {
            cursor++;
            continue;
         }
         int start = cursor;
         while (cursor < html.length() && "=/>".indexOf(html.charAt(cursor)) < 0
            && !Character.isWhitespace(html.charAt(cursor))) cursor++;
         String name = html.substring(start, cursor);
         while (cursor < html.length() && Character.isWhitespace(html.charAt(cursor))) cursor++;
         if (cursor >= html.length() || html.charAt(cursor) != '=') continue;
         cursor++;
         while (cursor < html.length() && Character.isWhitespace(html.charAt(cursor))) cursor++;
         if (cursor >= html.length()) return;
         char quote = html.charAt(cursor);
         boolean quoted = quote == '"' || quote == '\'';
         if (quoted) cursor++;
         int valueStart = cursor;
         while (cursor < html.length() && (quoted ? html.charAt(cursor) != quote
            : !Character.isWhitespace(html.charAt(cursor)) && html.charAt(cursor) != '>')) cursor++;
         if (cursor > valueStart && ("href".equalsIgnoreCase(name) || "src".equalsIgnoreCase(name))) {
            links.add(html.substring(valueStart, cursor));
         }
         if (quoted && cursor < html.length()) cursor++;
      }
   }

   private boolean hasNativeSecret(String relative, byte[] bytes) throws IOException {
      String text = new String(bytes, StandardCharsets.UTF_8);
      if ("res/prism.min.js".equals(relative)) {
         try (var resource = io.karatelabs.output.HtmlReportWriter.class.getResourceAsStream(relative)) {
            // Prism's grammar trips the generic text heuristic. Verify exact packaged bytes first.
            if (resource != null && java.util.Arrays.equals(bytes, resource.readNBytes(bytes.length + 1))) {
               return redaction.hasConfiguredSecret(text);
            }
         }
      }
      return !redaction.text(text).equals(text);
   }

   private static String nativeRelativeInRun(String path, String runId) {
      String prefix = "runs/" + runId + "/";
      return path.startsWith(prefix) ? path.substring(prefix.length()) : null;
   }

   /** Same native report closure the gateway inventories: top files, feature-html, res and embeds. */
   private static boolean nativeReportClosure(String relative) {
      if (relative.isEmpty() || relative.startsWith("/") || relative.contains("\\")) {
         return false;
      }
      String[] parts = relative.split("/", -1);
      for (String part : parts) {
         if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
            return false;
         }
      }
      if (parts.length == 1) {
         return NATIVE_REPORT_NAMES.contains(parts[0]) || "index.html".equals(parts[0]);
      }
      if (parts.length == 2 && "feature-html".equals(parts[0])) {
         return parts[1].endsWith(".html");
      }
      if ("embeds".equals(parts[0])) {
         return parts.length == 2;
      }
      return "res".equals(parts[0]);
   }

   /** Preserve the run-relative layout so nested assets cannot flatten onto one another. */
   private static String nativeTarget(String runId, String relative, String source,
                                      List<String> issues) {
      List<String> parts = new ArrayList<>();
      for (String part : relative.split("/")) {
         String safe = ApprovedEvidenceIndex.safe(part);
         if (safe.isBlank() || ".".equals(safe) || "..".equals(safe)) {
            issues.add("native.karate.artifact.unsafe:" + source);
            return null;
         }
         parts.add(safe);
      }
      return ApprovedEvidenceIndex.safe(runId) + "/" + String.join("/", parts);
   }

   private static final List<String> NATIVE_REPORT_NAMES = List.of("karate-summary.html",
      "karate-summary.json", "karate-results.json", "karate-timeline.html",
      "karate-logs.html");

   private static boolean nativeArtifactPath(String path) {
      if (!path.startsWith("runs/")) {
         return false;
      }
      String rest = path.substring("runs/".length());
      int slash = rest.indexOf('/');
      if (slash <= 0 || slash == rest.length() - 1) {
         return false;
      }
      return nativeReportClosure(rest.substring(slash + 1));
   }

   /**
    * Whether a path claims a native closure artifact even when the path itself is malformed. Used
    * only for the cross-run ownership gate, never for export: a traversal hidden in a native claim
    * must still fail closed instead of silently ceasing to be a native claim.
    */
   private static boolean nativeClaimedPath(String path) {
      if (nativeArtifactPath(path)) {
         return true;
      }
      if (!path.startsWith("runs/")) {
         return false;
      }
      String name = path.substring(path.lastIndexOf('/') + 1);
      if (NATIVE_REPORT_NAMES.contains(name) || "index.html".equals(name)) {
         return true;
      }
      for (String part : path.split("/", -1)) {
         if ("feature-html".equals(part) || "res".equals(part) || "embeds".equals(part)) {
            return true;
         }
      }
      return false;
   }

   private record NativeArtifact(String target, byte[] bytes) {
   }

   private void verify(Workspace workspace, String relative, String sha, long size,
                       Set<String> issues) {
      Path path;
      try {
         path = resolveInput(workspace, relative);
      } catch (RuntimeException e) {
         issues.add("integrity.unsafe:" + BugDraftService.redact(relative));
         return;
      }
      if (Files.isSymbolicLink(path)) {
         issues.add("integrity.symlink:" + BugDraftService.redact(relative));
         return;
      }
      if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         issues.add("integrity.missing:" + BugDraftService.redact(relative));
         return;
      }
      try {
         long expectedSize = size < 0 ? Files.size(path) : size;
         ArtifactRef reference = new ArtifactRef(relative, sha, expectedSize);
         var manifest = new ExportManifest(workspace.root(), workspace.root(), workspace.root(),
            List.of(), List.of(), List.of(reference), List.of(), limits);
         if (!new io.karatelabs.ext.testflow.export.EvidenceLinkValidator().validate(reference, manifest).isEmpty())
            issues.add("integrity.digest:" + BugDraftService.redact(relative));
      } catch (IOException e) {
         issues.add("integrity.unreadable:" + BugDraftService.redact(relative));
      }
   }

   private static ReportRequest withIssues(ReportRequest request, List<String> issues) {
      return new ReportRequest(request.flowId(), request.workspace(), request.outputDir(),
         request.cases(), request.bugs(), request.notCreatedBugs(), request.summary(),
         request.repairs(), request.analyses(), issues, request.helperHistory());
   }

   /** Case/Bug evidence identities are workspace-relative; never substitute a project file. */
   private static Path resolveInput(Workspace workspace, String relative) {
      return workspace.resolve(relative);
   }

   private Map<String, byte[]> mindMaps(Workspace workspace, String base, TestReport report) {
      Path canonical = workspace.resolve("design/canonical-cases.json");
      if (!safeRegular(canonical)) {
         return Map.of();
      }
      List<CanonicalCase> cases;
      try {
         cases = new CanonicalCaseValidator().read(
            MAPPER.readTree(ArtifactIO.readChecked(canonical.toAbsolutePath().getParent(), canonical, LIMITS.maxStageOutputBytes())));
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read canonical cases for the mind map", e);
      }
      GroupedCases grouped = new CaseGrouper().group(cases);
      Map<String, MindMapExporter.Overlay> overlays = new LinkedHashMap<>();
      Map<String, BugDraft> bugs = new LinkedHashMap<>();
      for (BugDraft bug : report.bugs()) {
         bugs.put(bug.bugId(), bug);
      }
      for (TestReport.CaseReport value : report.cases()) {
         BugDraft bug = bugs.get(value.bugId());
         overlays.put(value.caseId(), new MindMapExporter.Overlay(value.executionResult(),
            value.bugId(), bug == null || bug.owner() == null ? "" : bug.owner()));
      }
      String stage = "reports/.mindmap-" + java.util.UUID.randomUUID() + "/";
      Map<String, byte[]> rendered = new LinkedHashMap<>();
      try {
         for (String file : List.of(MINDMAP_XMIND_FILE, MINDMAP_FREEMIND_FILE, MINDMAP_HTML_FILE)) {
            Path target = workspace.resolve(stage + file);
            new MindMapExporter(limits, redaction::text).write(grouped, target, overlays);
            rendered.put(base + file, ArtifactIO.read(workspace.root(), target, limits.maxStageOutputBytes()));
         }
         return rendered;
      } finally {
         Path directory = workspace.resolve(stage);
         if (Files.exists(directory)) try (var paths = Files.walk(directory)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(path);
         } catch (IOException ignored) { /* Private rendering only. */ }
      }
   }

   private static void assertSafeOutputPath(Workspace workspace, String base) {
      Path current = workspace.root();
      for (String segment : base.split("/")) {
         if (segment.isBlank()) {
            continue;
         }
         current = current.resolve(segment);
         if (Files.isSymbolicLink(current)) {
            throw new SecurityException(
               "report output path traverses a symbolic link: "
                  + workspace.root().relativize(current));
         }
      }
   }

   public static String normalizeOutputDir(String outputDir) {
      return safeOutputDir(outputDir);
   }

   private static String safeOutputDir(String outputDir) {
      String value = outputDir == null || outputDir.isBlank()
         ? ReportRequest.DEFAULT_OUTPUT_DIR : outputDir.replace('\\', '/');
      if (value.startsWith("/") || value.matches("^[A-Za-z]:/.*") || value.equals("..")
         || value.startsWith("../") || value.contains("/../") || value.endsWith("/..")
         || value.equals(".") || value.contains("//")) {
         throw new IllegalArgumentException("report output directory must stay inside the flow: "
            + outputDir);
      }
      return value;
   }

   private static void requireRegular(Path path, String label) {
      if (!safeRegular(path)) {
         throw new IllegalStateException(label + " is missing or not a regular file: " + path);
      }
   }

   private static boolean safeRegular(Path path) {
      return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)
         && !Files.isSymbolicLink(path);
   }

   private static boolean safeDirectory(Path path, String label, List<String> issues) {
      if (Files.isSymbolicLink(path)) {
         issues.add("integrity.symlink:" + label);
         return false;
      }
      return Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS);
   }

   private static Path sidecarPath(Workspace workspace, String relative, List<String> issues) {
      try {
         return workspace.resolve(relative);
      } catch (SecurityException e) {
         issues.add("integrity.symlink:" + relative);
         return null;
      }
   }

   // ---- native and offline renderers ----

   private String html(TestReport report, List<NativeArtifact> nativeArtifacts,
                       boolean nativeRequired) {
      String title = "测试执行报告 — " + report.flowId() + " — " + report.testVerdict();
      StringBuilder html = new StringBuilder();
      html.append("<!DOCTYPE html>\n<html lang=\"zh-CN\">\n<head>\n<meta charset=\"UTF-8\">\n");
      html.append("<meta http-equiv=\"Content-Security-Policy\" ")
         .append("content=\"default-src 'none'; style-src 'unsafe-inline'\">\n");
      html.append("<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n");
      html.append("<title>").append(esc(title)).append("</title>\n");
      html.append("<style>body{font-family:system-ui,sans-serif;margin:2rem;color:#1f2933}")
         .append("table{border-collapse:collapse;width:100%;margin:1rem 0}")
         .append("th,td{border:1px solid #d9e2ec;padding:.4rem;text-align:left}")
         .append(".verdict{font-size:1.4rem;font-weight:700}.FAIL{color:#b42318}")
         .append(".INCOMPLETE{color:#8a6100}.PASS{color:#067647}code{word-break:break-all}")
         .append("</style>\n</head>\n<body>\n");
      html.append("<h1>").append(esc(title)).append("</h1>\n");
      html.append("<p class=\"verdict ").append(esc(report.testVerdict())).append("\">testVerdict=")
         .append(esc(report.testVerdict())).append("</p>\n");
      html.append("<p>唯一已批准用例 ").append(report.uniqueApprovedCaseCount())
         .append("；通过/不通过/待定/未执行 ").append(report.passedCount()).append('/')
         .append(report.failedCount()).append('/').append(report.pendingCount()).append('/')
         .append(report.notRunCount()).append("</p>\n");
      html.append("<h2>用例结果</h2>\n<table><thead><tr><th>用例</th><th>标题</th>")
         .append("<th>结果</th><th>运行</th><th>分类</th><th>Bug</th></tr></thead><tbody>\n");
      for (TestReport.CaseReport value : report.cases()) {
         html.append("<tr><td>").append(esc(value.caseId())).append("</td><td>")
            .append(esc(value.title())).append("</td><td>")
            .append(esc(value.executionResult())).append("</td><td>")
            .append(esc(value.runId())).append("</td><td>")
            .append(esc(value.failureClassification())).append("</td><td>")
            .append(esc(value.bugId())).append("</td></tr>\n");
      }
      html.append("</tbody></table>\n");
      int index = 0;
      for (String key : TestReport.SECTION_KEYS) {
         html.append("<section><h2>").append(index + 1).append(". ")
            .append(esc(TestReport.SECTION_TITLES.get(index))).append("</h2>\n<pre>")
            .append(esc(String.valueOf(report.sections().get(key)))).append("</pre></section>\n");
         index++;
      }
      html.append("<h2>链接</h2>\n<ul>\n");
      html.append("<li>flow-generated JUnit: <a href=\"").append(esc(JUNIT_FILE))
         .append("\">").append(esc(JUNIT_FILE)).append("</a></li>\n");
      html.append("<li>flow summary (not native Karate): <a href=\"")
         .append(esc(KARATE_SUMMARY_FILE)).append("\">")
         .append(esc(KARATE_SUMMARY_FILE)).append("</a></li>\n");
      for (String link : List.of(COVERAGE_HTML_FILE, TRACEABILITY_HTML_FILE)) {
         html.append("<li><a href=\"").append(esc(link)).append("\">")
            .append(esc(link)).append("</a></li>\n");
      }
      html.append("<li>native Karate artifacts: ");
      if (nativeArtifacts.isEmpty()) {
         html.append(nativeRequired ? "MISSING (export is INCOMPLETE)"
            : "not applicable to this flow's formal channel");
      } else {
         html.append("<ul>");
         for (NativeArtifact nativeArtifact : nativeArtifacts) {
            String href = NATIVE_DIRECTORY + "/" + nativeArtifact.target();
            html.append("<li><a href=\"").append(esc(href)).append("\">")
               .append(esc(href)).append("</a></li>");
         }
         html.append("</ul>");
      }
      html.append("</li>\n");
      html.append("</ul>\n");
      html.append("</body>\n</html>\n");
      return html.toString();
   }

   private String junit(TestReport report) {
      int skipped = report.pendingCount() + report.notRunCount();
      int errors = report.integrityIssues().isEmpty() ? 0 : 1;
      StringBuilder xml = new StringBuilder();
      xml.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n");
      xml.append("<testsuite name=\"karate-test-flow\" tests=\"").append(report.totalCount() + errors)
         .append("\" failures=\"").append(report.failedCount())
         .append("\" errors=\"").append(errors).append("\" skipped=\"").append(skipped).append("\">\n");
      if (errors > 0) {
         xml.append("  <testcase classname=\"karate.testflow.report\" name=\"report integrity\">\n")
            .append("    <error type=\"ReportIntegrityError\" message=\"Report evidence failed integrity checks\">")
            .append(xmlText(String.join("\n", report.integrityIssues())))
            .append("</error>\n  </testcase>\n");
      }
      for (TestReport.CaseReport value : report.cases()) {
         xml.append("  <testcase classname=\"").append(xmlAttr(value.module()))
            .append("\" name=\"").append(xmlAttr(value.caseId())).append("\"");
         if (CaseExecutionResult.FAIL.equals(value.executionResult())) {
            xml.append(">\n    <failure message=\"")
               .append(xmlAttr(value.failureClassification().isBlank()
                  ? "business failure" : value.failureClassification()))
               .append("\">").append(xmlText(value.issues().toString()))
               .append("</failure>\n  </testcase>\n");
         } else if (!CaseExecutionResult.PASS.equals(value.executionResult())) {
            xml.append(">\n    <skipped message=\"")
               .append(xmlAttr(value.executionResult())).append("\"/>\n  </testcase>\n");
         } else {
            xml.append("/>\n");
         }
      }
      xml.append("</testsuite>\n");
      return xml.toString();
   }

   private Map<String, Object> karateSummary(TestReport report) {
      List<Map<String, Object>> runs = new ArrayList<>();
      for (TestReport.CaseReport value : report.cases()) {
         runs.add(map("caseId", value.caseId(), "runId", value.runId(),
            "runType", value.runType(), "executionResult", value.executionResult(),
            "evidenceRefs", value.evidenceRefs()));
      }
      return map("schema", "karate-test-flow-flow-summary/v1", "flowId", report.flowId(),
         "testVerdict", report.testVerdict(), "runs", runs,
         "note", "flow-authored summary, NOT a native Karate report",
         "flowGeneratedJunit", JUNIT_FILE);
   }

   private Map<String, Object> coverage(TestReport report) {
      return map("schema", "karate-test-flow-coverage/v1", "flowId", report.flowId(),
         "testVerdict", report.testVerdict(),
         "requirementMatrix", report.sections().get("7-coverage"),
         "counts", report.toMap().get("counts"),
         "note", "coverage/traceability are exported from saved evidence; no remote service "
            + "or runtime is started");
   }

   private String coverageHtml(TestReport report) {
      StringBuilder html = new StringBuilder();
      html.append("<!DOCTYPE html>\n<html lang=\"zh-CN\"><head><meta charset=\"UTF-8\">")
         .append("<meta http-equiv=\"Content-Security-Policy\" ")
         .append("content=\"default-src 'none'; style-src 'unsafe-inline'\">")
         .append("<title>覆盖报告 — ").append(esc(report.flowId())).append("</title></head><body>")
         .append("<h1>覆盖报告 — ").append(esc(report.flowId())).append("</h1>")
         .append("<pre>").append(esc(String.valueOf(report.sections().get("7-coverage"))))
         .append("</pre></body></html>\n");
      return html.toString();
   }

   private Map<String, Object> traceability(TestReport report) {
      List<Map<String, Object>> rows = new ArrayList<>();
      for (TestReport.CaseReport value : report.cases()) {
         rows.add(map("caseId", value.caseId(), "scriptRef", value.scriptRef(),
            "scenarioIds", value.scenarioIds(), "assertionIds", value.assertionIds(),
            "designTraceability", value.traceRows(),
            "runId", value.runId(), "failureClassification", value.failureClassification(),
            "bugId", value.bugId(), "evidenceRefs", value.evidenceRefs()));
      }
      return map("schema", "karate-test-flow-traceability/v1", "flowId", report.flowId(),
         "rows", rows);
   }

   private String traceabilityHtml(TestReport report) {
      StringBuilder html = new StringBuilder();
      html.append("<!DOCTYPE html>\n<html lang=\"zh-CN\"><head><meta charset=\"UTF-8\">")
         .append("<meta http-equiv=\"Content-Security-Policy\" ")
         .append("content=\"default-src 'none'; style-src 'unsafe-inline'\">")
         .append("<title>追踪报告 — ").append(esc(report.flowId())).append("</title></head><body>")
         .append("<h1>追踪报告 — ").append(esc(report.flowId())).append("</h1>")
         .append("<table><thead><tr><th>用例</th><th>脚本</th><th>运行</th><th>Bug</th>")
         .append("<th>需求准则 / 测试点 / 计划断言</th></tr></thead><tbody>\n");
      for (TestReport.CaseReport value : report.cases()) {
         html.append("<tr><td>").append(esc(value.caseId())).append("</td><td>")
            .append(esc(value.scriptRef())).append("</td><td>").append(esc(value.runId()))
            .append("</td><td>").append(esc(value.bugId())).append("</td><td>");
         for (TraceLink link : value.designTraceability()) {
            html.append("<div>").append(esc(link.requirementCriterion())).append(" / ")
               .append(esc(link.testPointId())).append(" / ")
               .append(esc(String.join(", ", link.plannedAssertions()))).append("</div>");
         }
         html.append("</td></tr>\n");
      }
      html.append("</tbody></table></body></html>\n");
      return html.toString();
   }

   private String traceabilityCsv(TestReport report) {
      StringBuilder csv = new StringBuilder("caseId,scriptRef,scenarioIds,assertionIds,runId,"
         + "failureClassification,bugId,evidenceRefs,designTraceability\n");
      for (TestReport.CaseReport value : report.cases()) {
         csv.append(csv(value.caseId())).append(',').append(csv(value.scriptRef())).append(',')
            .append(csv(String.join("|", value.scenarioIds()))).append(',')
            .append(csv(String.join("|", value.assertionIds()))).append(',')
            .append(csv(value.runId())).append(',')
            .append(csv(value.failureClassification())).append(',')
            .append(csv(value.bugId())).append(',')
            .append(csv(String.join("|", value.evidenceRefs()))).append(',')
            .append(csv(MAPPER.writeValueAsString(value.traceRows()))).append('\n');
      }
      return csv.toString();
   }

   private XlsxSupport.Workbook workbook(TestReport report) {
      List<XlsxSupport.Row> summary = new ArrayList<>();
      summary.add(XlsxSupport.row(XlsxSupport.STYLE_TITLE, "测试执行报告"));
      summary.add(XlsxSupport.row(XlsxSupport.STYLE_SUBTITLE,
         "testVerdict=" + report.testVerdict()));
      for (Map.Entry<String, Object> entry : ((Map<String, Object>) report.toMap()
            .get("counts")).entrySet()) {
         summary.add(XlsxSupport.row(XlsxSupport.STYLE_NORMAL,
            String.valueOf(entry.getKey()), String.valueOf(entry.getValue())));
      }
      List<XlsxSupport.Row> caseRows = new ArrayList<>();
      caseRows.add(XlsxSupport.row(XlsxSupport.STYLE_TITLE, "用例结果"));
      caseRows.add(XlsxSupport.row(XlsxSupport.STYLE_HEADER, "用例 ID", "模块", "标题",
         "执行结果", "rawStatus", "runType", "runId", "失败分类", "Bug", "issues"));
      for (TestReport.CaseReport value : report.cases()) {
         caseRows.add(XlsxSupport.row(XlsxSupport.STYLE_WRAP, value.caseId(), value.module(),
            value.title(), value.executionResult(), value.rawStatus(), value.runType(),
            value.runId(), value.failureClassification(), value.bugId(),
            String.join(";", value.issues())));
      }
      List<XlsxSupport.Row> bugRows = new ArrayList<>();
      bugRows.add(XlsxSupport.row(XlsxSupport.STYLE_TITLE, "Bug 草稿"));
      bugRows.add(XlsxSupport.row(XlsxSupport.STYLE_HEADER, "Bug ID", "status", "severity",
         "priority", "classification", "caseId", "runId", "title"));
      for (BugDraft bug : report.bugs()) {
         bugRows.add(XlsxSupport.row(XlsxSupport.STYLE_WRAP, bug.bugId(), bug.status(),
            bug.severity(), bug.priority(), bug.classification(), bug.caseId(), bug.runId(),
            bug.title()));
      }
      List<XlsxSupport.Row> analysisRows = new ArrayList<>();
      analysisRows.add(XlsxSupport.row(XlsxSupport.STYLE_TITLE, "修复与分析"));
      analysisRows.add(XlsxSupport.row(XlsxSupport.STYLE_HEADER, "类型", "标识", "状态", "说明"));
      Object failuresAndRepairs = report.sections().get("9-failures-repairs");
      if (failuresAndRepairs instanceof Map<?, ?> section
         && section.get("repairs") instanceof List<?> repairs) {
         for (Object element : repairs) {
            if (element instanceof Map<?, ?> repair) {
               analysisRows.add(XlsxSupport.row(XlsxSupport.STYLE_WRAP, "repair",
                  String.valueOf(repair.get("attemptId")),
                  String.valueOf(repair.get("decision")),
                  String.valueOf(repair.get("classification"))));
            }
         }
      }
      return new XlsxSupport.Workbook(List.of(
         new XlsxSupport.Sheet("报告摘要", 0, summary, List.of(30.0, 40.0), "", List.of()),
         new XlsxSupport.Sheet("用例结果", 1, caseRows,
            List.of(16.0, 16.0, 36.0, 14.0, 14.0, 10.0, 20.0, 24.0, 18.0, 50.0), "", List.of()),
         new XlsxSupport.Sheet("Bug 草稿", 1, bugRows,
            List.of(20.0, 10.0, 12.0, 12.0, 24.0, 16.0, 20.0, 40.0), "", List.of()),
         new XlsxSupport.Sheet("修复与分析", 1, analysisRows,
            List.of(12.0, 24.0, 16.0, 60.0), "", List.of())));
   }

   // ---- small helpers ----

   private static Map<String, Object> section(String title, Map<String, Object> data) {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("title", title);
      value.putAll(data);
      return value;
   }

   private static Map<String, Object> map(Object... pairs) {
      Map<String, Object> value = new LinkedHashMap<>();
      for (int index = 0; index < pairs.length; index += 2) {
         value.put(String.valueOf(pairs[index]), pairs[index + 1]);
      }
      return value;
   }

   private static Map<String, Object> inputMap(ReportRequest.InputRecord input) {
      return map("path", input.path(), "sha256", input.sha256(), "size", input.size(),
         "kind", input.kind(), "description", input.description());
   }

   private static Map<String, Object> redactObject(Map<String, Object> value) {
      Map<String, Object> redacted = new LinkedHashMap<>();
      value.forEach((key, item) -> redacted.put(BugDraftService.redact(key), redactValue(item)));
      return redacted;
   }

   private static Object redactValue(Object value) {
      if (value instanceof String text) {
         return BugDraftService.redact(text);
      }
      if (value instanceof Map<?, ?> map) {
         Map<String, Object> redacted = new LinkedHashMap<>();
         map.forEach((key, item) -> redacted.put(BugDraftService.redact(String.valueOf(key)),
            redactValue(item)));
         return redacted;
      }
      if (value instanceof List<?> list) {
         List<Object> redacted = new ArrayList<>();
         for (Object item : list) {
            redacted.add(redactValue(item));
         }
         return List.copyOf(redacted);
      }
      return value;
   }

   private static List<String> redactAll(List<String> values) {
      List<String> redacted = new ArrayList<>();
      for (String value : values) {
         redacted.add(BugDraftService.redact(value));
      }
      return List.copyOf(redacted);
   }

   private static byte[] bytes(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private static String esc(String value) {
      return ReportHtmlBuilder.b(value == null ? "" : value);
   }

   private static String xmlText(String value) {
      return INVALID_XML_CHARACTER.matcher(value == null ? "" : value).replaceAll("\uFFFD")
         .replace("&", "&amp;").replace("<", "&lt;")
         .replace(">", "&gt;");
   }

   private static String xmlAttr(String value) {
      return xmlText(value).replace("\"", "&quot;").replace("'", "&apos;");
   }

   private static String csv(String value) {
      String text = value == null ? "" : value;
      if (!text.isEmpty() && "=+-@\t\r".indexOf(text.charAt(0)) >= 0) {
         text = "'" + text;
      }
      if (text.contains(",") || text.contains("\"") || text.contains("\n")
         || text.contains("\r")) {
         return "\"" + text.replace("\"", "\"\"") + "\"";
      }
      return text;
   }

   private static boolean realProvider(RunEvidence evidence) {
      if (!RunEvidence.ORIGIN_FORMAL.equals(evidence.origin()) || !evidence.realRun()
         || evidence.modelInvoked()) {
         return false;
      }
      RunEvidence.TargetEvidence target = evidence.target();
      if (target.environment().isBlank() || target.provider().isBlank()
         || !target.navigationReached() || target.url().isBlank()
         || !target.url().equals(target.reachedUrl())) {
         return false;
      }
      String provider = target.provider().toLowerCase(Locale.ROOT);
      return !provider.contains("mock") && !provider.contains("oracle")
         && !provider.contains("model");
   }

   private static String relative(Workspace workspace, Path file) {
      return workspace.root().relativize(file.toAbsolutePath().normalize()).toString()
         .replace('\\', '/');
   }

   private static long lastModified(Path file) {
      try {
         return Files.getLastModifiedTime(file).toMillis();
      } catch (IOException e) {
         return 0L;
      }
   }

   private static Map<String, Object> readObjectBytes(byte[] bytes) {
      try {
         Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalStateException("coverage projection must contain a JSON object");
         }
         Map<String, Object> value = new LinkedHashMap<>();
         map.forEach((key, item) -> value.put(String.valueOf(key), item));
         return value;
      } catch (RuntimeException e) {
         throw e;
      }
   }

   private static Map<String, Object> readObject(Path path) {
      try {
         Object parsed = Json.parseStrict(new String(ArtifactIO.readChecked(path.toAbsolutePath().getParent(), path, LIMITS.maxStageOutputBytes()), StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?> map)) {
            throw new IllegalStateException(path + " must contain a JSON object");
         }
         Map<String, Object> value = new LinkedHashMap<>();
         map.forEach((key, item) -> value.put(String.valueOf(key), item));
         return value;
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read " + path, e);
      }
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

   private static String string(Object value) {
      return value instanceof String text ? text : "";
   }

   private static Map<String, String> stringMap(Object value) {
      Map<String, String> result = new LinkedHashMap<>();
      if (value instanceof Map<?, ?> map) {
         map.forEach((key, item) -> result.put(String.valueOf(key), string(item)));
      }
      return Map.copyOf(result);
   }

   private static String stringOrDefault(Object value, String fallback) {
      String text = string(value);
      return text.isBlank() ? fallback : text;
   }

   private static Map<String, Object> mapFrom(Object value) {
      Map<String, Object> result = new LinkedHashMap<>();
      if (value instanceof Map<?, ?> map) {
         map.forEach((key, item) -> result.put(String.valueOf(key), item));
      }
      return result;
   }

   private static int number(Object value) {
      return value instanceof Number number ? number.intValue() : 0;
   }

   private static long numberLong(Object value) {
      return value instanceof Number number ? number.longValue() : 0L;
   }

   private record BatchInfo(int blocked, int unimplemented,
                            Map<String, Map<String, Object>> runs, List<String> issues,
                            boolean incomplete) {
   }

   /** Final report plus the exact artifacts that were published. */
   public record Exported(TestReport report, List<ArtifactRef> artifacts) {
      public Exported {
         report = Objects.requireNonNull(report, "report");
         artifacts = List.copyOf(Objects.requireNonNull(artifacts, "artifacts"));
      }
   }

   private record LinkInfo(String caseId, String runId, String terminalStatus, boolean observed,
                           String sourceDigest, String approvedCaseDigest, String evidenceRef,
                           List<ArtifactRef> artifacts, List<String> issues,
                           RunEvidence evidence, long order,
                           String browser, String protocol, String configVersion,
                           boolean inventoryTrusted) {

      private List<ArtifactRef> asArtifacts() {
         return artifacts;
      }
   }

   /** Small size guard for generated text artifacts. */
   private static final class XlsxSupportSupport {
      private static void requireSize(byte[] bytes, ArtifactLimits limits, String name) {
         if (bytes.length > limits.maxStageOutputBytes()) {
            throw new IllegalArgumentException(
               "report artifact exceeds the configured size limit: " + name);
         }
      }
   }
}
