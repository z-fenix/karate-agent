package io.karatelabs.ext.max;

import io.karatelabs.common.Json;
import io.karatelabs.ext.agent.llm.LlmProvider;
import io.karatelabs.ext.max.jsapi.TestFlow;
import io.karatelabs.ext.testflow.StartRequest;
import io.karatelabs.ext.testflow.TestFlowService;
import io.karatelabs.ext.testflow.analysis.AnalysisBlockedException;
import io.karatelabs.ext.testflow.analysis.AnalysisKind;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisRequest;
import io.karatelabs.ext.testflow.analysis.AnalysisResult;
import io.karatelabs.ext.testflow.analysis.AnalysisReviewStaleException;
import io.karatelabs.ext.testflow.analysis.ReviewRecord;
import io.karatelabs.ext.testflow.analysis.ReviewRequest;
import io.karatelabs.ext.testflow.analysis.linkage.LinkageProjection;
import io.karatelabs.ext.testflow.analysis.prompt.PromptScopeParser;
import io.karatelabs.ext.testflow.analysis.regression.RegressionImport;
import io.karatelabs.ext.testflow.analysis.regression.RegressionLink;
import io.karatelabs.ext.testflow.core.PromptRequirementScope;
import io.karatelabs.ext.testflow.core.PromptTestScope;
import io.karatelabs.ext.testflow.clarification.ResolutionRequest;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalRequest;
import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.core.ArtifactIO;
import io.karatelabs.ext.testflow.core.ArtifactLimits;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CaseRevisionService;
import io.karatelabs.ext.testflow.design.RevisionRequest;
import io.karatelabs.ext.testflow.design.RevisionResult;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Function;
import picocli.CommandLine.Command;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;

/**
 * {@code karate test-flow} — the shared CLI control surface for the built-in QA test flow.
 *
 * <p>The command exposes only the implemented operations ({@code start}, {@code status},
 * {@code resolve}, {@code approve}, {@code resume}, {@code revise}, {@code export},
 * {@code analyze} and {@code review}) over the same {@link TestFlowService} the JavaScript
 * namespace uses. Approval binds explicit external values into the approval service; nothing is
 * inferred from model or document text. Export re-reads saved evidence and never reruns a test or
 * adds an approval. Analyze runs one analysis-only workflow without a model/network/SQL/tracker
 * action; review is digest-bound and grants no side-effect permission.</p>
 *
 * <p>Exit codes: {@code 0} success, {@code 1} error, {@code 2} usage/contract error, {@code 3}
 * blocked flow/analysis, {@code 4} approval required, {@code 5} client conflict such as a stale
 * analysis review (HTTP 409 {@code ANALYSIS_REVIEW_STALE}).</p>
 */
@Command(
   name = "test-flow",
   mixinStandardHelpOptions = true,
   description = {"Drive the built-in end-to-end QA test flow: "
      + "start|status|resolve|approve|revise|resume|export|analyze|review|link-regression|"
      + "import-regression|prompt-test|prompt-test-status|prompt-review|"
      + "prompt-review-status. "
      + "Exit codes: 0 success, 1 error, 2 usage, 3 blocked, 4 approval required, "
      + "5 conflict (EXIT_CONFLICT, e.g. stale analysis review)",
      "Control JSON (--input-file, --revision-file, --prompt-r-scope-file, --prompt-t-scope-file): "
         + "relative to --root or absolute inside it; no symlinks; byte ceiling "
         + ArtifactLimits.DEFAULT_MAX_STAGE_OUTPUT_BYTES + "."}
)
public class TestFlowCommand implements Callable<Integer> {

   static final int EXIT_OK = 0;
   static final int EXIT_ERROR = 1;
   static final int EXIT_USAGE = 2;
   static final int EXIT_BLOCKED = 3;
   static final int EXIT_APPROVAL_REQUIRED = 4;
   static final int EXIT_CONFLICT = 5;

   @Parameters(
      index = "0",
      arity = "1",
      description = {"operation: start, status, resolve, approve, revise, resume, export, "
         + "analyze, review, link-regression, import-regression, prompt-test, "
         + "prompt-test-status, prompt-review or prompt-review-status"}
   )
   String operation;

   @Parameters(
      index = "1",
      arity = "0..1",
      description = {"the test flow id (required except when start creates a new flow)"}
   )
   String flowId;

   @Option(names = {"--root"}, description = {"Project root (default: ${DEFAULT-VALUE})"})
   String root = ".";

   @Option(names = {"--document"}, split = ",",
      description = {"Explicit Markdown product document(s); no sample is ever selected"})
   List<String> documents = List.of();

   @Option(names = {"--auxiliary"}, split = ",",
      description = {"Explicit auxiliary input(s) for intake"})
   List<String> auxiliaryInputs = List.of();

   @Option(names = {"--model"},
      description = {"Model for the controlled clarification stage (default: provider/model env)"})
   String model;

   @Option(names = {"--provider"},
      description = {"LLM provider: anthropic, openai, openrouter or ollama (default: env auto)"})
   String provider;

   @Option(names = {"--actor"}, description = {"External human approver identity"})
   String actor;

   @Option(names = {"--origin"}, description = {"External approval origin, e.g. cli or ui"})
   String origin;

   @Option(names = {"--expected-digest"},
      description = {"The exact requirements digest the human reviewed"})
   String digest;

   @Option(names = {"--accept-risk"}, split = ",",
      description = {"P1/P2 question id(s) the human explicitly accepted"})
   List<String> acceptedRiskIds = List.of();

   @Option(names = {"--accept-exclusion"}, split = ",",
      description = {"Scope exclusion and evidence-gap id(s) the human explicitly accepted"})
   List<String> acceptedExclusionIds = List.of();

   @Option(names = {"--accept-audit-finding"}, split = ",",
      description = {"Non-blocking audit finding id(s) the human explicitly accepted"})
   List<String> acceptedAuditFindingIds = List.of();

   @Option(names = {"--accept-candidate"}, split = ",",
      description = {"Actual candidate case id(s) and nonempty gaps the human explicitly accepted"})
   List<String> acceptedCandidateCaseIds = List.of();

   @Option(names = {"--select-case"}, split = ",",
      description = {"Exact formal case id(s) authorized for authoring and execution"})
   List<String> selectedCaseIds = List.of();

   @Option(names = {"--target-environment"},
      description = {"T execution policy: target environment"})
   String targetEnvironment;

   @Option(names = {"--allowed-host"}, split = ",",
      description = {"T execution policy: allowed URL/host range"})
   List<String> allowedHosts = List.of();

   @Option(names = {"--protocol"}, split = ",",
      description = {"T execution policy: allowed protocols"})
   List<String> protocols = List.of();

   @Option(names = {"--browser"}, split = ",",
      description = {"T execution policy: allowed browsers"})
   List<String> browsers = List.of();

   @Option(names = {"--account-role"}, split = ",",
      description = {"T execution policy: allowed account/role scope"})
   List<String> accountRoles = List.of();

   @Option(names = {"--secret-ref"}, split = ",",
      description = {"T execution policy: secret references (never values)"})
   List<String> secretReferences = List.of();

   @Option(names = {"--allowed-write-case"}, split = ",",
      description = {"T execution policy: case id(s) authorized to write real data"})
   List<String> allowedWriteCaseIds = List.of();

   @Option(names = {"--allowed-cleanup-case"}, split = ",",
      description = {"T execution policy: case id(s) authorized to clean up data"})
   List<String> allowedCleanupCaseIds = List.of();

   @Option(names = {"--mock-policy"}, description = {"T execution policy: mock policy"})
   String mockPolicy;

   @Option(names = {"--max-retries"}, description = {"T execution policy: retry ceiling"})
   Integer maxRetries;

   @Option(names = {"--max-repairs"}, description = {"T execution policy: repair ceiling"})
   Integer maxRepairs;

   @Option(names = {"--revision-file"},
      description = {"Path to the explicit revision JSON (old->new case mappings)"})
   String revisionFile;

   @Option(names = {"--output-dir"},
      description = {"Report output directory inside the flow workspace (default: reports)"})
   String outputDir;

   @Option(names = {"--workflow-kind"},
      description = {"analyze: regression, log, bug, sql, prompt or linkage"})
   String workflowKind;

   @Option(names = {"--trigger-origin"},
      description = {"analyze: formal_run or user_supplied"})
   String triggerOrigin;

   @Option(names = {"--formal-failure-ref"},
      description = {"analyze: <sourceFlowId>:failures/<file>.json for a formal_run analysis"})
   String formalFailureRef;

   @Option(names = {"--input-file"},
      description = {"analyze: path to a JSON object of explicit runtime inputs"})
   String analysisInputFile;

   @Option(names = {"--analysis-id"}, description = {"review: persisted analysis id"})
   String analysisId;

   @Option(names = {"--reviewer"}, description = {"review: external human reviewer reference"})
   String reviewer;

   @Option(names = {"--expected-report-digest"},
      description = {"review/prompt-review: the exact report digest the human reviewed"})
   String expectedReportDigest;

   @Option(names = {"--prompt-sample-matrix"}, split = ",",
      description = {"prompt-test: bounded sample-matrix ids (must match the T approval)"})
   List<String> promptSampleMatrix;

   @Option(names = {"--prompt-r-scope-file"},
      description = {"status/approve: bounded JSON object with the exact R prompt scope "
         + "(prompt, promptVersion, six goals, samples)"})
   String promptRScopeFile;

   @Option(names = {"--prompt-t-scope-file"},
      description = {"status/approve: bounded JSON object with the exact T prompt scope "
         + "(sampleMatrix, provider, model, independentRuns, budget)"})
   String promptTScopeFile;

   @Option(names = {"--prompt-provider"},
      description = {"prompt-test: provider (must match the T approval)"})
   String promptProvider;

   @Option(names = {"--prompt-model"},
      description = {"prompt-test: model (must match the T approval)"})
   String promptModel;

   @Option(names = {"--prompt-runs"},
      description = {"prompt-test: independent run count (must match the T approval)"})
   Integer promptRuns;

   @Option(names = {"--prompt-budget"},
      description = {"prompt-test: aggregate token budget (must match the T approval)"})
   Long promptBudget;

   @Option(names = {"--prompt-draft"},
      description = {"prompt-test: optional v2 draft prompt text (never overwrites v1)"})
   String promptDraft;

   @Option(names = {"--prompt-draft-version"},
      description = {"prompt-test: optional v2 draft version label"})
   String promptDraftVersion;

   @Option(names = {"--conclusion"},
      description = {"prompt-review: explicit confirmed conclusion 通过/基本可用/不通过"})
   String conclusion;

   @Option(names = {"--reason"}, description = {"Human reason for an authorized revision"})
   String reason;

   @Option(names = {"--comments"},
      description = {"Required review comments for analysis review; also used as approval audit "
         + "comments"})
   String comments;

   @Option(names = {"--action"}, description = {"resolve action: ANSWER, CONFIRM or FOLLOW_UP"})
   String action;

   @Option(names = {"--question-id"}, description = {"Question id for ANSWER/CONFIRM"})
   String questionId;

   @Option(names = {"--product-answer"}, description = {"Raw product answer"})
   String productAnswer;

   @Option(names = {"--basis"}, description = {"Confirmation basis for CONFIRM"})
   String basis;

   @Option(names = {"--category"}, description = {"Follow-up category"})
   String category;

   @Option(names = {"--question-text"}, description = {"Follow-up question text"})
   String questionText;

   @Option(names = {"--impact-scope"}, description = {"Follow-up impact scope"})
   String impactScope;

   @Option(names = {"--priority"}, description = {"Follow-up priority: P0, P1 or P2"})
   String priority;

   private final io.karatelabs.ext.testflow.export.ExportRedactor redaction;

   public TestFlowCommand() {
      this(java.util.function.UnaryOperator.identity());
   }

   public TestFlowCommand(java.util.function.UnaryOperator<String> redactor) {
      this.redaction = new io.karatelabs.ext.testflow.export.ExportRedactor(redactor);
   }

   PrintStream out = System.out;
   PrintStream err = System.err;
   Function<String, String> env = System::getenv;
   Function<Path, TestFlowService> serviceFactory;

   @Override
   public Integer call() {
      return run();
   }

   int run() {
      try {
         TestFlowService service = service();
         String op = operation == null ? "" : operation.trim().toLowerCase(Locale.ROOT);
         return switch (op) {
            case "start" -> start(service);
            case "status" -> status(service);
            case "resolve" -> resolve(service);
            case "approve" -> approve(service);
            case "revise" -> revise(service);
            case "resume" -> resume(service);
            case "export" -> export(service);
            case "analyze" -> analyze(service);
            case "review" -> review(service);
            case "link-regression" -> linkRegression(service);
            case "import-regression" -> importRegression(service);
            case "prompt-test" -> promptTest(service);
            case "prompt-test-status" -> promptTestStatus(service);
            case "prompt-review" -> promptReview(service);
            case "prompt-review-status" -> promptReviewStatus(service);
            default -> usage("unknown test-flow operation '" + operation
               + "'; expected start, status, resolve, approve, revise, resume, export, analyze, "
               + "review, link-regression, import-regression, prompt-test, prompt-test-status, "
               + "prompt-review or prompt-review-status");
         };
      } catch (ApprovalRequiredException e) {
         return failure(EXIT_APPROVAL_REQUIRED, 409, "APPROVAL_REQUIRED", e);
      } catch (AnalysisBlockedException e) {
         return blockedAnalysis(e);
      } catch (AnalysisReviewStaleException e) {
         return failure(EXIT_CONFLICT, 409, "ANALYSIS_REVIEW_STALE", e);
      } catch (io.karatelabs.ext.testflow.analysis.prompt.PromptReviewStaleException e) {
         return failure(EXIT_CONFLICT, 409, "PROMPT_REVIEW_STALE", e);
      } catch (IllegalArgumentException e) {
         return failure(EXIT_USAGE, 400, "BAD_REQUEST", e);
      } catch (SecurityException e) {
         return failure(EXIT_USAGE, 403, "FORBIDDEN", e);
      } catch (RuntimeException e) {
         return failure(EXIT_ERROR, 500, "ERROR", e);
      }
   }

   private int start(TestFlowService service) {
      StartRequest request = new StartRequest(blankToNull(flowId), paths(documents),
         paths(auxiliaryInputs), null);
      return emit(service.start(request));
   }

   private int status(TestFlowService service) throws ApprovalRequiredException {
      requireFlowId("status");
      PromptRequirementScope requirementScope = promptRequirementScope();
      PromptTestScope testScope = promptTestScope();
      TestFlowState state = service.status(flowId).state();
      if (requirementScope != null && state != TestFlowState.AWAITING_REQUIREMENTS_APPROVAL) {
         throw new IllegalArgumentException(
            "--prompt-r-scope-file is only valid at AWAITING_REQUIREMENTS_APPROVAL, not "
               + state.name());
      }
      if (testScope != null && state != TestFlowState.AWAITING_CASE_APPROVAL) {
         throw new IllegalArgumentException(
            "--prompt-t-scope-file is only valid at AWAITING_CASE_APPROVAL, not "
               + state.name());
      }
      TestFlowService.Status status = safe(selectedCaseIds).isEmpty()
         ? service.status(flowId)
         : service.status(flowId, safe(selectedCaseIds), executionPolicy());
      if (!safe(selectedCaseIds).isEmpty() && status.casesDigest() == null) {
         throw new IllegalArgumentException(
            "the requested T proposal is incomplete: a complete execution policy and an "
               + "可执行 audit are required to obtain casesDigest");
      }
      Map<String, Object> value = statusMap(status);
      if (requirementScope != null) {
         value.put("requirementsDigest", service.approvals()
            .proposedRequirementsDigest(flowId, requirementScope));
         value.put("promptRequirementScope", requirementScope.toMap());
      }
      if (testScope != null) {
         if (safe(selectedCaseIds).isEmpty()) {
            throw new IllegalArgumentException(
               "--prompt-t-scope-file requires a nonempty --select-case selection");
         }
         value.put("casesDigest", service.approvals().currentCasesDigest(flowId,
            safe(selectedCaseIds), executionPolicy(), testScope));
         value.put("promptTestScope", testScope.toMap());
      }
      print(value);
      return EXIT_OK;
   }

   private PromptRequirementScope promptRequirementScope() {
      if (promptRScopeFile == null || promptRScopeFile.isBlank()) {
         return null;
      }
      return PromptScopeParser.parseRequirementScope(readControlJson(promptRScopeFile));
   }

   private PromptTestScope promptTestScope() {
      if (promptTScopeFile == null || promptTScopeFile.isBlank()) {
         return null;
      }
      return PromptScopeParser.parseTestScope(readControlJson(promptTScopeFile));
   }

   /** CLI control files share the artifact root/no-alias/stream-bound contract, before parsing. */
   private Map<String, Object> readControlJson(String file) {
      byte[] bytes = ArtifactIO.read(Path.of(root), Path.of(file),
         ArtifactLimits.defaults().maxStageOutputBytes());
      try {
         return asMap(Json.parseStrict(new String(bytes, StandardCharsets.UTF_8)));
      } catch (RuntimeException invalid) {
         // Parser diagnostics can quote untrusted file contents; never surface them to the CLI.
         throw new IllegalArgumentException("control JSON must be a valid JSON object");
      }
   }

   private int resolve(TestFlowService service) throws ApprovalRequiredException {
      requireFlowId("resolve");
      return emit(service.resolve(flowId, resolution()));
   }

   private int approve(TestFlowService service) throws ApprovalRequiredException {
      requireFlowId("approve");
      // Validate supplied control files before status can reconcile stale approval state.
      PromptRequirementScope requirementScope = promptRequirementScope();
      PromptTestScope testScope = promptTestScope();
      TestFlowState state = service.status(flowId).state();
      ApprovalRecord approval;
      if (state == TestFlowState.AWAITING_REQUIREMENTS_APPROVAL) {
         if (promptTScopeFile != null && !promptTScopeFile.isBlank()) {
            throw new IllegalArgumentException(
               "--prompt-t-scope-file is not valid at AWAITING_REQUIREMENTS_APPROVAL");
         }
         ApprovalRequest request = new ApprovalRequest(required("actor", actor),
            required("origin", origin), required("expectedDigest", digest),
            safe(acceptedRiskIds), safe(acceptedExclusionIds), comments,
            requirementScope);
         approval = service.approvals().approveRequirements(flowId, request);
      } else if (state == TestFlowState.AWAITING_CASE_APPROVAL) {
         if (promptRScopeFile != null && !promptRScopeFile.isBlank()) {
            throw new IllegalArgumentException(
               "--prompt-r-scope-file is not valid at AWAITING_CASE_APPROVAL");
         }
         CaseApprovalRequest request = new CaseApprovalRequest(required("actor", actor),
            required("origin", origin), required("expectedDigest", digest),
            safe(acceptedAuditFindingIds), safe(acceptedCandidateCaseIds),
            safe(selectedCaseIds), executionPolicy(), comments, testScope);
         approval = service.approvals().approveCases(flowId, request);
      } else {
         throw new ApprovalRequiredException(
            "approve is only available at a human gate, not " + state.name());
      }

      Map<String, Object> result = new LinkedHashMap<>();
      result.put("approval", approvalMap(approval));
      result.put("status", statusMap(service.status(flowId)));
      print(result);
      return EXIT_OK;
   }

   private int revise(TestFlowService service) throws ApprovalRequiredException {
      requireFlowId("revise");
      String file = required("revisionFile", revisionFile);
      RevisionRequest request = new RevisionRequest(Workspace.open(
         Path.of(root).toAbsolutePath().normalize(), flowId),
         required("actor", actor), required("origin", origin),
         required("expectedDigest", digest), revisions(file), reason, comments);
      RevisionResult result = new CaseRevisionService().revise(request);
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("revisionId", result.revisionId());
      value.put("flowId", result.flowId());
      value.put("previousDigest", result.previousDigest());
      value.put("canonicalDigest", result.canonicalDigest());
      value.put("auditDigest", result.auditDigest());
      value.put("state", result.state().name());
      List<Map<String, Object>> mappings = new ArrayList<>();
      for (RevisionResult.Mapping mapping : result.mappings()) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("oldCaseId", mapping.oldCaseId());
         row.put("newCaseId", mapping.newCaseId());
         row.put("changeReason", mapping.changeReason());
         mappings.add(row);
      }
      value.put("mappings", mappings);
      value.put("audit", result.audit().toMap());
      value.put("status", statusMap(service.status(flowId)));
      print(value);
      return EXIT_OK;
   }

   private int resume(TestFlowService service) throws ApprovalRequiredException {
      requireFlowId("resume");
      return emit(service.resume(flowId));
   }

   private int export(TestFlowService service) throws ApprovalRequiredException {
      requireFlowId("export");
      TestFlowService.ExportResult result = service.export(flowId, outputDir);
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("flowId", result.flowId());
      value.put("outputDir", result.outputDir());
      value.put("testVerdict", result.testVerdict());
      value.put("integrityIssues", result.integrityIssues());
      List<Map<String, Object>> artifacts = new ArrayList<>();
      for (io.karatelabs.ext.testflow.core.ArtifactRef ref : result.artifacts()) {
         Map<String, Object> row = new LinkedHashMap<>();
         row.put("path", ref.path());
         row.put("sha256", ref.sha256());
         row.put("size", ref.size());
         artifacts.add(row);
      }
      value.put("artifacts", artifacts);
      print(value);
      return switch (result.testVerdict()) {
         case "PASS" -> EXIT_OK;
         case "FAIL" -> EXIT_ERROR;
         default -> EXIT_BLOCKED;
      };
   }

   private int analyze(TestFlowService service) {
      AnalysisRequest request = new AnalysisRequest(blankToNull(flowId),
         AnalysisKind.fromWire(required("workflowKind", workflowKind)),
         analysisInputs(), required("triggerOrigin", triggerOrigin),
         blankToNull(formalFailureRef));
      AnalysisResult result = service.analyze(request);
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("flowId", result.flowId());
      value.put("analysisId", result.report().analysisId());
      value.put("workflow", result.report().envelope().workflow().wireName());
      value.put("workflowVersion", result.report().envelope().workflowVersion());
      value.put("triggerOrigin", result.report().envelope().triggerOrigin());
      value.put("reviewStatus", result.report().envelope().reviewStatus());
      value.put("reportDigest", result.report().reportDigest());
      value.put("jsonPath", result.report().jsonPath());
      value.put("markdownPath", result.report().markdownPath());
      value.put("linkageStatus", result.report().linkageStatus());
      value.put("regression", result.report().regressionDocument());
      value.put("log", result.report().logDocument());
      value.put("bug", result.report().bugDocument());
      value.put("sql", result.report().sqlDocument());
      if (result.report().linkageDocument() != null) {
         value.put("linkage", result.report().linkageDocument());
         value.put("childWorkflowOrder", result.report().childWorkflowOrder());
         value.put("childReports", result.report().linkage().childReports().stream()
            .map(LinkageProjection.ChildReport::toMap).toList());
         value.put("consistencyFindings", result.report().consistencyFindings().stream()
            .map(LinkageProjection.ConsistencyFinding::toMap).toList());
      }
      if (result.report().regressionAnalysisId() != null) {
         value.put("regressionAnalysisId", result.report().regressionAnalysisId());
         value.put("regressionDigest", result.report().regressionDigest());
      }
      if (result.report().promptDocument() != null) {
         value.put("prompt", result.report().promptDocument());
         value.put("status", result.report().status());
         value.put("conclusion", result.report().conclusion());
         value.put("missingDimensions", result.report().missingDimensions());
      }
      value.put("bugId", result.report().bugId());
      value.put("envelope", result.report().envelope().toMap());
      value.put("businessTestVerdict", result.businessTestVerdict());
      print(value);
      return EXIT_OK;
   }

   private int review(TestFlowService service) {
      ReviewRecord record = service.review(new ReviewRequest(
         required("analysisId", analysisId), required("reviewer", reviewer),
         required("expectedReportDigest", expectedReportDigest),
         comments == null ? "" : comments, "cli"));
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("analysisId", record.analysisId());
      value.put("reportDigest", record.reportDigest());
      value.put("reviewStatus", record.reviewStatus());
      value.put("reviewerRef", record.reviewerRef());
      value.put("reviewedAt", record.reviewedAt());
      value.put("comments", record.comments());
      value.put("source", record.source());
      value.put("permissions", record.permissions().toMap());
      print(value);
      return EXIT_OK;
   }

   private int promptTest(TestFlowService service) {
      requireFlowId("prompt-test");
      io.karatelabs.ext.testflow.analysis.prompt.PromptTestOptions options =
         new io.karatelabs.ext.testflow.analysis.prompt.PromptTestOptions(
            promptSampleMatrix, promptProvider, promptModel, promptRuns, promptBudget,
            promptDraft, promptDraftVersion, null, null);
      AnalysisReport report = service.promptTest(flowId, options);
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("flowId", flowId);
      value.put("analysisId", report.analysisId());
      value.put("workflow", report.envelope().workflow().wireName());
      value.put("status", report.status());
      value.put("conclusion", report.conclusion());
      value.put("missingDimensions", report.missingDimensions());
      value.put("reportDigest", report.reportDigest());
      value.put("jsonPath", report.jsonPath());
      value.put("markdownPath", report.markdownPath());
      value.put("prompt", report.promptDocument());
      value.put("businessTestVerdict", null);
      print(value);
      return "BLOCKED".equals(report.status()) ? EXIT_BLOCKED : EXIT_OK;
   }

   private int promptReview(TestFlowService service) {
      requireFlowId("prompt-review");
      io.karatelabs.ext.testflow.analysis.prompt.PromptReviewRequest request =
         new io.karatelabs.ext.testflow.analysis.prompt.PromptReviewRequest(flowId,
            required("analysisId", analysisId),
            required("expectedReportDigest", expectedReportDigest),
            required("reviewer", reviewer), required("comments", comments),
            required("conclusion", conclusion), "cli");
      io.karatelabs.ext.testflow.analysis.prompt.PromptReviewRecord record =
         service.confirmPrompt(request);
      print(record.toMap());
      return EXIT_OK;
   }

   private int promptReviewStatus(TestFlowService service) {
      requireFlowId("prompt-review-status");
      print((analysisId == null || analysisId.isBlank()
         ? service.promptReviewStatus(flowId)
         : service.promptReviewStatus(flowId, analysisId)).toMap());
      return EXIT_OK;
   }

   private int promptTestStatus(TestFlowService service) {
      requireFlowId("prompt-test-status");
      print(service.promptTestStatus(flowId).toMap());
      return EXIT_OK;
   }

   private int linkRegression(TestFlowService service) throws ApprovalRequiredException {
      requireFlowId("link-regression");
      RegressionLink link = service.linkRegression(flowId,
         required("analysisId", analysisId),
         required("expectedReportDigest", expectedReportDigest),
         required("actor", actor), required("origin", origin));
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("flowId", link.flowId());
      value.put("analysisId", link.analysisId());
      value.put("reportDigest", link.reportDigest());
      value.put("changeDigest", link.changeDigest());
      value.put("requirementsApprovalId", link.requirementsApprovalId());
      value.put("requirementsDigest", link.requirementsDigest());
      value.put("reviewStatus", link.reviewStatus());
      value.put("linkedAt", link.linkedAt());
      value.put("linked", true);
      value.put("executed", false);
      print(value);
      return EXIT_OK;
   }

   private int importRegression(TestFlowService service) {
      requireFlowId("import-regression");
      RegressionImport imported = service.importRegression(flowId,
         required("analysisId", analysisId),
         required("expectedReportDigest", expectedReportDigest));
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("flowId", imported.flowId());
      value.put("analysisId", imported.analysisId());
      value.put("reportDigest", imported.reportDigest());
      value.put("scopeDigest", imported.scopeDigest());
      value.put("changeDigest", imported.changeDigest());
      value.put("mergedCaseIds", imported.mergedCaseIds());
      value.put("addedCaseIds", imported.addedCaseIds());
      value.put("scopeChanged", imported.scopeChanged());
      value.put("caseApprovalInvalidated", imported.caseApprovalInvalidated());
      value.put("state", imported.state());
      value.put("requiresAudit", imported.requiresAudit());
      value.put("requiresCaseApproval", imported.requiresCaseApproval());
      value.put("executed", imported.executed());
      value.put("businessTestVerdict", imported.businessTestVerdict());
      print(value);
      return EXIT_OK;
   }

   private int blockedAnalysis(AnalysisBlockedException exception) {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("error", redaction.text(message(exception)));
      value.put("code", "ANALYSIS_BLOCKED");
      value.put("status", 409);
      value.put("flowId", exception.flowId());
      List<String> blockers = new ArrayList<>();
      for (String blocker : exception.blockers()) {
         blockers.add(redaction.text(blocker));
      }
      value.put("blockers", blockers);
      print(value);
      return EXIT_BLOCKED;
   }

   private Map<String, Object> analysisInputs() {
      if (analysisInputFile == null || analysisInputFile.isBlank()) {
         return Map.of();
      }
      return readControlJson(analysisInputFile);
   }

   private int emit(TestFlowService.Status status) {
      print(statusMap(status));
      return status.state() == TestFlowState.BLOCKED ? EXIT_BLOCKED : EXIT_OK;
   }

   private TestFlowService service() {
      Path projectRoot = Path.of(root).toAbsolutePath().normalize();
      if (serviceFactory != null) {
         return serviceFactory.apply(projectRoot);
      }
      return TestFlow.service(projectRoot, model, provider(), env, redaction::text);
   }

   private LlmProvider provider() {
      if (provider == null || provider.isBlank()) {
         return null;
      }
      try {
         return LlmProvider.valueOf(provider.trim().toUpperCase(Locale.ROOT));
      } catch (IllegalArgumentException e) {
         throw new IllegalArgumentException("unknown LLM provider '" + provider
            + "'; expected anthropic, openai, openrouter or ollama");
      }
   }

   private ResolutionRequest resolution() {
      String actionValue = required("action", action).trim().toUpperCase(Locale.ROOT);
      String actorValue = required("actor", actor);
      return switch (actionValue) {
         case "ANSWER" -> ResolutionRequest.answer(required("questionId", questionId),
            required("productAnswer", productAnswer), actorValue);
         case "CONFIRM" -> ResolutionRequest.confirm(required("questionId", questionId),
            productAnswer == null ? "" : productAnswer, required("basis", basis), actorValue);
         case "FOLLOW_UP" -> ResolutionRequest.followUp(required("category", category),
            required("question", questionText), required("impactScope", impactScope),
            required("priority", priority), actorValue);
         default -> throw new IllegalArgumentException(
            "resolve action must be ANSWER, CONFIRM or FOLLOW_UP, not " + actionValue);
      };
   }

   private void requireFlowId(String op) {
      if (flowId == null || flowId.isBlank()) {
         throw new IllegalArgumentException("flowId is required for test-flow " + op);
      }
   }

   private static String required(String name, String value) {
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(name + " is required");
      }
      return value;
   }

   private static String blankToNull(String value) {
      return value == null || value.isBlank() ? null : value;
   }

   private static List<String> safe(List<String> values) {
      return values == null ? List.of() : values;
   }

   private static List<Path> paths(List<String> values) {
      List<String> safe = safe(values);
      List<Path> paths = new ArrayList<>(safe.size());
      for (String value : safe) {
         if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("document path must not be blank");
         }
         paths.add(Path.of(value));
      }
      return paths;
   }

   private CaseApprovalRequest.ExecutionPolicy executionPolicy() {
      return new CaseApprovalRequest.ExecutionPolicy(
         targetEnvironment == null ? "" : targetEnvironment,
         safe(allowedHosts), safe(protocols), safe(browsers), safe(accountRoles),
         safe(secretReferences), safe(allowedWriteCaseIds), safe(allowedCleanupCaseIds),
         mockPolicy == null ? "" : mockPolicy,
         maxRetries == null ? 0 : maxRetries, maxRepairs == null ? 0 : maxRepairs);
   }

   private List<RevisionRequest.CaseRevision> revisions(String file) {
      if (file == null || file.isBlank()) {
         throw new IllegalArgumentException("revision file is required");
      }
      Map<String, Object> document = readControlJson(file);
      Object raw = document.get("revisions");
      if (!(raw instanceof List<?> list)) {
         throw new IllegalArgumentException("revision file must contain a revisions array");
      }
      List<RevisionRequest.CaseRevision> revisions = new ArrayList<>();
      for (Object element : list) {
         Map<String, Object> row = asMap(element);
         CanonicalCase replacement = canonicalCase(asMap(row.get("replacement")));
         revisions.add(new RevisionRequest.CaseRevision(required("oldCaseId",
            stringOf(row.get("oldCaseId"))), required("newCaseId",
            stringOf(row.get("newCaseId"))), replacement,
            stringOf(row.get("changeReason"))));
      }
      return revisions;
   }

   private static CanonicalCase canonicalCase(Map<String, Object> value) {
      Map<String, Object> metadata = asMap(value.get("metadata"));
      return new CanonicalCase(required("caseId", stringOf(value.get("caseId"))),
         required("module", stringOf(value.get("module"))),
         required("title", stringOf(value.get("title"))),
         required("preconditions", stringOf(value.get("preconditions"))),
         required("steps", stringOf(value.get("steps"))),
         required("expectedResult", stringOf(value.get("expectedResult"))),
         required("priority", stringOf(value.get("priority"))),
         required("executionResult", stringOf(value.get("executionResult"))),
         required("caseSet", stringOf(value.get("caseSet"))),
         stringOf(value.get("gap")), metadata);
   }

   private static String stringOf(Object value) {
      return value instanceof String text ? text : null;
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> asMap(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         throw new IllegalArgumentException("expected a JSON object");
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }

   private static Map<String, Object> statusMap(TestFlowService.Status status) {
      Map<String, Object> values = new LinkedHashMap<>();
      values.put("flowId", status.flowId());
      values.put("state", status.state().name());
      values.put("version", status.version());
      values.put("requirementsDigest", status.requirementsDigest());
      values.put("requirementsApprovalCurrent", status.requirementsApprovalCurrent());
      values.put("requirementsApprovalId", status.requirementsApprovalId());
      values.put("blockers", status.blockers());
      values.put("pendingInput", status.pendingInput());
      values.put("casesDigest", status.casesDigest());
      values.put("canonicalCasesDigest", status.canonicalCasesDigest());
      values.put("caseAuditAdmission", status.caseAuditAdmission());
      values.put("casesApprovalCurrent", status.casesApprovalCurrent());
      values.put("casesApprovalId", status.casesApprovalId());
      return values;
   }

   private static Map<String, Object> approvalMap(ApprovalRecord approval) {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("approvalId", approval.approvalId());
      value.put("kind", approval.kind());
      value.put("actor", approval.actor());
      value.put("origin", approval.origin());
      value.put("approvedAt", approval.approvedAt());
      value.put("digest", approval.digest());
      Map<String, Object> snapshot = new LinkedHashMap<>();
      snapshot.put("path", approval.snapshot().path());
      snapshot.put("sha256", approval.snapshot().sha256());
      snapshot.put("size", approval.snapshot().size());
      value.put("snapshot", snapshot);
      return value;
   }

   private void print(Map<String, Object> value) {
      out.println(Json.of(value).toStringPretty());
   }

   private int usage(String message) {
      return failure(EXIT_USAGE, 400, "BAD_REQUEST", new IllegalArgumentException(message));
   }

   private int failure(int exitCode, int httpStatus, String code, Throwable throwable) {
      Map<String, Object> error = new LinkedHashMap<>();
      error.put("error", redaction.text(message(throwable)));
      error.put("code", code);
      error.put("status", httpStatus);
      err.println(Json.of(error).toStringPretty());
      return exitCode;
   }

   private static String message(Throwable throwable) {
      String message = throwable == null ? null : throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable == null ? "unknown error" : throwable.getClass().getSimpleName()
         : message;
   }
}
