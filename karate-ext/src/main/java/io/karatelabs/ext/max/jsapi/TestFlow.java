package io.karatelabs.ext.max.jsapi;

import io.karatelabs.ext.agent.harness.AgentHarness;
import io.karatelabs.ext.agent.llm.LlmClient;
import io.karatelabs.ext.agent.llm.LlmProvider;
import io.karatelabs.ext.agent.llm.SecretRedactor;
import io.karatelabs.ext.common.jsapi.JsApi;
import io.karatelabs.ext.common.jsapi.JsDispatch;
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
import io.karatelabs.ext.testflow.analysis.prompt.PromptReviewRecord;
import io.karatelabs.ext.testflow.analysis.prompt.PromptReviewRequest;
import io.karatelabs.ext.testflow.analysis.prompt.PromptReviewStaleException;
import io.karatelabs.ext.testflow.analysis.prompt.PromptScopeParser;
import io.karatelabs.ext.testflow.analysis.prompt.PromptTestOptions;
import io.karatelabs.ext.testflow.core.PromptRequirementScope;
import io.karatelabs.ext.testflow.core.PromptTestScope;
import io.karatelabs.ext.testflow.analysis.regression.RegressionImport;
import io.karatelabs.ext.testflow.analysis.regression.RegressionLink;
import io.karatelabs.ext.testflow.clarification.ResolutionRequest;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalRequest;
import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.core.CaseApprovalRequest;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CaseRevisionService;
import io.karatelabs.ext.testflow.design.RevisionRequest;
import io.karatelabs.ext.testflow.design.RevisionResult;
import io.karatelabs.ext.testflow.stage.TestFlowStageRunner;
import io.karatelabs.js.JavaInvokable;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Pattern;

/**
 * External JavaScript control surface for the built-in end-to-end QA test flow.
 *
 * <p>This namespace exposes only the implemented verbs ({@code start}, {@code status},
 * {@code resolve}, {@code approve}, {@code revise}, {@code resume}, {@code export},
 * {@code analyze}, {@code review}, {@code linkRegression} and {@code importRegression}) over the
 * same {@link TestFlowService} the CLI uses. Export
 * re-reads saved evidence and never reruns a test or adds an approval. Analyze runs one isolated
 * analysis-only workflow without a model, network, SQL or tracker action; review is digest-bound
 * and grants no side-effect permission. It is a control surface, not a stage capability: a
 * restricted stage run has no binding for it. Human approval requires an explicit external actor,
 * origin and expected digest; document or model text can never supply or imply an approval.</p>
 */
public final class TestFlow extends JsDispatch {

   private static final SecretRedactor SECRETS = new SecretRedactor(Map::of);
   private static final Pattern ASSIGNED_SECRET = Pattern.compile(
      "(?i)(\\b(?:token|password|passwd|secret|api[_-]?key)\\s*=\\s*)[^\\s&,;]+");

   private final TestFlowService fixedService;
   private final java.util.function.Supplier<TestFlowService> serviceSupplier;
   private volatile TestFlowService lazyService;
   private final io.karatelabs.ext.testflow.export.ExportRedactor redaction;

   public TestFlow(TestFlowService service) {
      this.redaction = new io.karatelabs.ext.testflow.export.ExportRedactor(java.util.function.UnaryOperator.identity());
      this.fixedService = Objects.requireNonNull(service, "service");
      this.serviceSupplier = null;
      fn("start", (JavaInvokable) args -> start(JsApi.arg(args, 0)));
      fn("status", (JavaInvokable) args -> status(JsApi.str(args, 0), JsApi.arg(args, 1)));
      fn("resolve", (JavaInvokable) args -> resolve(JsApi.str(args, 0), JsApi.arg(args, 1)));
      fn("approve", (JavaInvokable) args -> approve(JsApi.str(args, 0), JsApi.arg(args, 1)));
      fn("revise", (JavaInvokable) args -> revise(JsApi.str(args, 0), JsApi.arg(args, 1)));
      fn("resume", (JavaInvokable) args -> resume(JsApi.str(args, 0)));
      fn("export", (JavaInvokable) args -> export(JsApi.str(args, 0), JsApi.arg(args, 1)));
      fn("analyze", (JavaInvokable) args -> analyze(JsApi.arg(args, 0)));
      fn("review", (JavaInvokable) args -> review(JsApi.arg(args, 0)));
      fn("promptTest", (JavaInvokable) args -> promptTest(JsApi.arg(args, 0)));
      fn("promptTestStatus", (JavaInvokable) args -> promptTestStatus(JsApi.str(args, 0)));
      fn("promptReview", (JavaInvokable) args -> promptReview(JsApi.arg(args, 0)));
      fn("promptReviewStatus", (JavaInvokable) args -> promptReviewStatus(
         JsApi.str(args, 0), JsApi.str(args, 1)));
      fn("linkRegression", (JavaInvokable) args -> linkRegression(JsApi.arg(args, 0)));
      fn("importRegression", (JavaInvokable) args -> importRegression(JsApi.arg(args, 0)));
   }

   /**
    * Namespace form that builds the production service on first use. Merely registering the
    * namespace never requires an existing flow workspace or an API key.
    */
   public TestFlow(Path projectRoot) {
      this(projectRoot, java.util.function.UnaryOperator.identity());
   }

   public TestFlow(Path projectRoot, java.util.function.UnaryOperator<String> redactor) {
      this.redaction = new io.karatelabs.ext.testflow.export.ExportRedactor(redactor);
      this.fixedService = null;
      Path root = Objects.requireNonNull(projectRoot, "projectRoot");
      this.serviceSupplier = () -> service(root, null, null, System::getenv, redactor);
      fn("start", (JavaInvokable) args -> start(JsApi.arg(args, 0)));
      fn("status", (JavaInvokable) args -> status(JsApi.str(args, 0), JsApi.arg(args, 1)));
      fn("resolve", (JavaInvokable) args -> resolve(JsApi.str(args, 0), JsApi.arg(args, 1)));
      fn("approve", (JavaInvokable) args -> approve(JsApi.str(args, 0), JsApi.arg(args, 1)));
      fn("revise", (JavaInvokable) args -> revise(JsApi.str(args, 0), JsApi.arg(args, 1)));
      fn("resume", (JavaInvokable) args -> resume(JsApi.str(args, 0)));
      fn("export", (JavaInvokable) args -> export(JsApi.str(args, 0), JsApi.arg(args, 1)));
      fn("analyze", (JavaInvokable) args -> analyze(JsApi.arg(args, 0)));
      fn("review", (JavaInvokable) args -> review(JsApi.arg(args, 0)));
      fn("promptTest", (JavaInvokable) args -> promptTest(JsApi.arg(args, 0)));
      fn("promptTestStatus", (JavaInvokable) args -> promptTestStatus(JsApi.str(args, 0)));
      fn("promptReview", (JavaInvokable) args -> promptReview(JsApi.arg(args, 0)));
      fn("promptReviewStatus", (JavaInvokable) args -> promptReviewStatus(
         JsApi.str(args, 0), JsApi.str(args, 1)));
      fn("linkRegression", (JavaInvokable) args -> linkRegression(JsApi.arg(args, 0)));
      fn("importRegression", (JavaInvokable) args -> importRegression(JsApi.arg(args, 0)));
   }

   private TestFlowService serviceInstance() {
      TestFlowService current = fixedService;
      if (current != null) {
         return current;
      }
      current = lazyService;
      if (current == null) {
         synchronized (this) {
            if (lazyService == null) {
               lazyService = Objects.requireNonNull(serviceSupplier.get(), "test flow service");
            }
            current = lazyService;
         }
      }
      return current;
   }

   /**
    * Production wiring shared with the CLI and the serve/MCP profile. The provider client is built
    * with the existing harness construction path on first stage use, so merely exposing the
    * namespace does not require an API key.
    */
   public static TestFlowService service(Path projectRoot) {
      return service(projectRoot, null, null, System::getenv);
   }

   public static TestFlowService service(Path projectRoot, String model, LlmProvider provider,
                                         Function<String, String> env) {
      return service(projectRoot, model, provider, env, java.util.function.UnaryOperator.identity());
   }

   public static TestFlowService service(Path projectRoot, String model, LlmProvider provider,
         Function<String, String> env, java.util.function.UnaryOperator<String> redactor) {
      return new TestFlowService(projectRoot, redactor,
         new TestFlowStageRunner(productionClient(model, provider, env)));
   }

   /**
    * A real provider client built through {@link AgentHarness}'s existing model/provider
    * resolution, with the API key read from the supplied environment. It makes no network call
    * until a stage actually sends a request.
    */
   static LlmClient productionClient(String model, LlmProvider provider,
                                     Function<String, String> env) {
      return new LazyLlmClient(model, provider, env);
   }

   public static String redact(String value) {
      if (value == null || value.isBlank()) {
         return "unknown error";
      }
      String masked = SECRETS.apply(value);
      return ASSIGNED_SECRET.matcher(masked).replaceAll("$1‹masked›");
   }

   private Map<String, Object> start(Object options) {
      Map<String, Object> values = map(options);
      if (values == null) {
         return missing("TestFlow.start({flowId?, documents: [...], auxiliaryInputs?: [...]}) needs "
            + "an explicit options object; an empty documents list waits for input and never "
            + "selects a sample document");
      }
      try {
         StartRequest request = new StartRequest(string(values, "flowId"),
            paths(values, "documents"), paths(values, "auxiliaryInputs"), null);
         return statusMap(serviceInstance().start(request));
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> status(String flowId, Object options) {
      try {
         Map<String, Object> values = map(options);
         TestFlowService service = serviceInstance();
         PromptRequirementScope requirementScope = values == null ? null
            : promptRequirementScope(values);
         PromptTestScope testScope = values == null ? null : promptTestScope(values);
         TestFlowState state = service.status(flowId).state();
         if (requirementScope != null && state != TestFlowState.AWAITING_REQUIREMENTS_APPROVAL) {
            throw new IllegalArgumentException(
               "promptRequirementScope is only valid at AWAITING_REQUIREMENTS_APPROVAL, not "
                  + state.name());
         }
         if (testScope != null && state != TestFlowState.AWAITING_CASE_APPROVAL) {
            throw new IllegalArgumentException(
               "promptTestScope is only valid at AWAITING_CASE_APPROVAL, not " + state.name());
         }
         Map<String, Object> result;
         if (values == null || values.isEmpty()) {
            result = statusMap(service.status(flowId));
         } else {
            List<String> selected = strings(values, "selectedCaseIds");
            CaseApprovalRequest.ExecutionPolicy policy = executionPolicy(values);
            result = statusMap(service.status(flowId, selected, policy));
            if (testScope != null) {
               if (selected.isEmpty()) {
                  throw new IllegalArgumentException(
                     "promptTestScope requires a nonempty selectedCaseIds selection");
               }
               result.put("casesDigest", service.approvals()
                  .currentCasesDigest(flowId, selected, policy, testScope));
               result.put("promptTestScope", testScope.toMap());
            }
         }
         if (requirementScope != null) {
            result.put("requirementsDigest", service.approvals()
               .proposedRequirementsDigest(flowId, requirementScope));
            result.put("promptRequirementScope", requirementScope.toMap());
         }
         return result;
      } catch (ApprovalRequiredException e) {
         return error(409, "APPROVAL_REQUIRED", e);
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private static PromptRequirementScope promptRequirementScope(Map<String, Object> values) {
      if (!values.containsKey("promptRequirementScope")) {
         return null;
      }
      return PromptScopeParser.parseRequirementScope(values.get("promptRequirementScope"));
   }

   private static PromptTestScope promptTestScope(Map<String, Object> values) {
      if (!values.containsKey("promptTestScope")) {
         return null;
      }
      return PromptScopeParser.parseTestScope(values.get("promptTestScope"));
   }

   private Map<String, Object> resolve(String flowId, Object options) {
      Map<String, Object> values = map(options);
      if (values == null) {
         return missing("TestFlow.resolve(flowId, {action, questionId?, productAnswer?, basis?, "
            + "actor, ...}) needs an explicit resolution object");
      }
      try {
         return statusMap(serviceInstance().resolve(flowId, resolution(values)));
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> approve(String flowId, Object options) {
      Map<String, Object> values = map(options);
      if (values == null) {
         return missing("TestFlow.approve(flowId, {actor, origin, expectedDigest, ...}) requires "
            + "an explicit external approval object; approval is never inferred from model or "
            + "document text");
      }
      try {
         TestFlowService service = serviceInstance();
         TestFlowState state = service.status(flowId).state();
         ApprovalRecord record;
         if (state == TestFlowState.AWAITING_REQUIREMENTS_APPROVAL) {
            if (values.containsKey("promptTestScope")) {
               throw new IllegalArgumentException(
                  "promptTestScope is not valid at AWAITING_REQUIREMENTS_APPROVAL");
            }
            ApprovalRequest request = new ApprovalRequest(
               require(values, "actor"),
               require(values, "origin"),
               require(values, "expectedDigest"),
               strings(values, "acceptedRiskIds"),
               strings(values, "acceptedExclusionIds"),
               string(values, "comments"),
               promptRequirementScope(values));
            record = service.approvals().approveRequirements(flowId, request);
         } else if (state == TestFlowState.AWAITING_CASE_APPROVAL) {
            if (values.containsKey("promptRequirementScope")) {
               throw new IllegalArgumentException(
                  "promptRequirementScope is not valid at AWAITING_CASE_APPROVAL");
            }
            CaseApprovalRequest request = new CaseApprovalRequest(
               require(values, "actor"),
               require(values, "origin"),
               require(values, "expectedDigest"),
               strings(values, "acceptedAuditFindingIds"),
               strings(values, "acceptedCandidateCaseIds"),
               strings(values, "selectedCaseIds"),
               executionPolicy(values),
               string(values, "comments"),
               promptTestScope(values));
            record = service.approvals().approveCases(flowId, request);
         } else {
            throw new ApprovalRequiredException(
               "approve is only available at a human gate, not " + state.name());
         }
         Map<String, Object> result = new LinkedHashMap<>();
         result.put("approval", approvalMap(record));
         result.put("status", statusMap(service.status(flowId)));
         return result;
      } catch (ApprovalRequiredException e) {
         return error(409, "APPROVAL_REQUIRED", e);
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> revise(String flowId, Object options) {
      Map<String, Object> values = map(options);
      if (values == null) {
         return missing("TestFlow.revise(flowId, {actor, origin, expectedDigest, revisions:[...]}) "
            + "requires an explicit external revision authorization");
      }
      try {
         TestFlowService service = serviceInstance();
         Workspace workspace = Workspace.open(service.projectRoot(), flowId);
         RevisionRequest request = new RevisionRequest(workspace, require(values, "actor"),
            require(values, "origin"), require(values, "expectedDigest"),
            revisions(values.get("revisions")), string(values, "reason"),
            string(values, "comments"));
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
         return value;
      } catch (ApprovalRequiredException e) {
         return error(409, "APPROVAL_REQUIRED", e);
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> resume(String flowId) {
      try {
         return statusMap(serviceInstance().resume(flowId));
      } catch (ApprovalRequiredException e) {
         return error(409, "APPROVAL_REQUIRED", e);
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   /**
    * Re-exports already saved formal evidence; it never executes a test or adds an approval.
    */
   private Map<String, Object> export(String flowId, Object options) {
      try {
         Map<String, Object> values = map(options);
         String outputDir = values == null ? null : string(values, "outputDir");
         TestFlowService.ExportResult result = serviceInstance().export(flowId, outputDir);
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
         return value;
      } catch (ApprovalRequiredException e) {
         return error(409, "APPROVAL_REQUIRED", e);
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> analyze(Object options) {
      Map<String, Object> values = map(options);
      if (values == null) {
         return missing("TestFlow.analyze({flowId?, workflowKind, triggerOrigin, inputs?, "
            + "formalFailureRef?}) needs an explicit analysis object; a formal_run analysis "
            + "must name a real persisted main-flow formal failure");
      }
      try {
         Map<String, Object> inputs = values.get("inputs") == null
            ? Map.of() : map(values.get("inputs"));
         if (inputs == null) {
            throw new IllegalArgumentException("inputs must be an object");
         }
         AnalysisRequest request = new AnalysisRequest(string(values, "flowId"),
            AnalysisKind.fromWire(require(values, "workflowKind")),
            inputs,
            require(values, "triggerOrigin"), string(values, "formalFailureRef"));
         AnalysisResult result = serviceInstance().analyze(request);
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
               .map(io.karatelabs.ext.testflow.analysis.linkage.LinkageProjection
                  .ChildReport::toMap).toList());
            value.put("consistencyFindings", result.report().consistencyFindings().stream()
               .map(io.karatelabs.ext.testflow.analysis.linkage.LinkageProjection
                  .ConsistencyFinding::toMap).toList());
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
         return value;
      } catch (AnalysisBlockedException e) {
         return analysisBlocked(e);
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> linkRegression(Object options) {
      Map<String, Object> values = map(options);
      if (values == null) {
         return missing("TestFlow.linkRegression({flowId, analysisId, reportDigest, actor, "
            + "origin}) needs an explicit link object");
      }
      try {
         RegressionLink link = serviceInstance().linkRegression(
            require(values, "flowId"), require(values, "analysisId"),
            require(values, "reportDigest"), require(values, "actor"),
            require(values, "origin"));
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
         return value;
      } catch (AnalysisReviewStaleException e) {
         return error(409, "ANALYSIS_REVIEW_STALE", e);
      } catch (ApprovalRequiredException e) {
         return error(409, "APPROVAL_REQUIRED", e);
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> importRegression(Object options) {
      Map<String, Object> values = map(options);
      if (values == null) {
         return missing("TestFlow.importRegression({flowId, analysisId, reportDigest}) needs an "
            + "explicit import object");
      }
      try {
         RegressionImport imported = serviceInstance().importRegression(
            require(values, "flowId"), require(values, "analysisId"),
            require(values, "reportDigest"));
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
         return value;
      } catch (AnalysisReviewStaleException e) {
         return error(409, "ANALYSIS_REVIEW_STALE", e);
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> review(Object options) {
      Map<String, Object> values = map(options);
      if (values == null) {
         return missing("TestFlow.review({analysisId, reviewerRef, expectedReportDigest, "
            + "comments}) needs an explicit digest-bound human review object; comments are "
            + "required");
      }
      try {
         ReviewRecord record = serviceInstance().review(new ReviewRequest(
            require(values, "analysisId"), require(values, "reviewerRef"),
            require(values, "expectedReportDigest"), stringOrEmpty(values, "comments"),
            "jsapi"));
         Map<String, Object> value = new LinkedHashMap<>();
         value.put("analysisId", record.analysisId());
         value.put("reportDigest", record.reportDigest());
         value.put("reviewStatus", record.reviewStatus());
         value.put("reviewerRef", record.reviewerRef());
         value.put("reviewedAt", record.reviewedAt());
         value.put("comments", record.comments());
         value.put("source", record.source());
         value.put("permissions", record.permissions().toMap());
         return value;
      } catch (AnalysisReviewStaleException e) {
         return error(409, "ANALYSIS_REVIEW_STALE", e);
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> promptTest(Object options) {
      Map<String, Object> values = map(options);
      if (values == null) {
         return missing("TestFlow.promptTest({flowId, sampleMatrix?, provider?, model?, "
            + "independentRuns?, budget?, draftPrompt?, draftVersion?}) needs an explicit object; "
            + "prompt/version/goals/samples and R/T identities are derived from current approvals");
      }
      try {
         List<String> matrix = null;
         Object rawMatrix = values.get("sampleMatrix");
         if (rawMatrix instanceof List<?> list) {
            matrix = new ArrayList<>();
            for (Object element : list) {
               if (element instanceof String text) {
                  matrix.add(text);
               }
            }
         }
         Integer runs = values.get("independentRuns") instanceof Number number
            ? number.intValue() : null;
         Long budget = values.get("budget") instanceof Number number
            ? number.longValue() : null;
         PromptTestOptions testOptions = new PromptTestOptions(matrix,
            string(values, "provider"), string(values, "model"), runs, budget,
            string(values, "draftPrompt"), string(values, "draftVersion"), null, null);
         String flowId = require(values, "flowId");
         AnalysisReport report = serviceInstance().promptTest(flowId, testOptions);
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
         return value;
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> promptReview(Object options) {
      Map<String, Object> values = map(options);
      if (values == null) {
         return missing("TestFlow.promptReview({flowId, analysisId, expectedReportDigest, "
            + "reviewerRef, comments, conclusion}) needs an explicit confirmation object");
      }
      try {
         PromptReviewRecord record = serviceInstance().confirmPrompt(new PromptReviewRequest(
            require(values, "flowId"), require(values, "analysisId"),
            require(values, "expectedReportDigest"), require(values, "reviewerRef"),
            require(values, "comments"), require(values, "conclusion"), "jsapi"));
         return record.toMap();
      } catch (PromptReviewStaleException e) {
         return error(409, "PROMPT_REVIEW_STALE", e);
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> promptTestStatus(String flowId) {
      try {
         return serviceInstance().promptTestStatus(flowId).toMap();
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> promptReviewStatus(String flowId, String analysisId) {
      try {
         return (analysisId == null || analysisId.isBlank()
            ? serviceInstance().promptReviewStatus(flowId)
            : serviceInstance().promptReviewStatus(flowId, analysisId)).toMap();
      } catch (RuntimeException e) {
         return error(e);
      }
   }

   private Map<String, Object> analysisBlocked(AnalysisBlockedException exception) {
      Map<String, Object> error = new LinkedHashMap<>();
      error.put("error", redaction.text(message(exception)));
      error.put("code", "ANALYSIS_BLOCKED");
      error.put("status", 409);
      error.put("flowId", exception.flowId());
      List<String> blockers = new ArrayList<>();
      for (String blocker : exception.blockers()) {
         blockers.add(redaction.text(blocker));
      }
      error.put("blockers", blockers);
      return error;
   }

   private static ResolutionRequest resolution(Map<String, Object> values) {
      String action = require(values, "action").trim().toUpperCase(Locale.ROOT);
      return switch (action) {
         case "ANSWER" -> ResolutionRequest.answer(require(values, "questionId"),
            require(values, "productAnswer"), require(values, "actor"));
         case "CONFIRM" -> ResolutionRequest.confirm(require(values, "questionId"),
            stringOrEmpty(values, "productAnswer"), require(values, "basis"),
            require(values, "actor"));
         case "FOLLOW_UP" -> ResolutionRequest.followUp(require(values, "category"),
            require(values, "question"), require(values, "impactScope"),
            require(values, "priority"), require(values, "actor"));
         default -> throw new IllegalArgumentException(
            "resolve action must be ANSWER, CONFIRM or FOLLOW_UP, not " + action);
      };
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

   private static Map<String, Object> missing(String message) {
      Map<String, Object> error = new LinkedHashMap<>();
      error.put("error", message);
      error.put("code", "BAD_REQUEST");
      error.put("status", 400);
      return error;
   }

   private Map<String, Object> error(RuntimeException exception) {
      if (exception instanceof IllegalArgumentException) {
         return error(400, "BAD_REQUEST", exception);
      }
      if (exception instanceof SecurityException) {
         return error(403, "FORBIDDEN", exception);
      }
      return error(500, "ERROR", exception);
   }

   private Map<String, Object> error(int httpStatus, String code, Throwable throwable) {
      Map<String, Object> error = new LinkedHashMap<>();
      error.put("error", redaction.text(message(throwable)));
      error.put("code", code);
      error.put("status", httpStatus);
      return error;
   }

   private static Map<String, Object> map(Object value) {
      if (!(value instanceof Map<?, ?> raw)) {
         return null;
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      raw.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }

   private static String string(Map<String, Object> values, String key) {
      Object value = values.get(key);
      return value instanceof String text ? text : null;
   }

   private static String stringOrEmpty(Map<String, Object> values, String key) {
      String value = string(values, key);
      return value == null ? "" : value;
   }

   private static String require(Map<String, Object> values, String key) {
      String value = string(values, key);
      if (value == null || value.isBlank()) {
         throw new IllegalArgumentException(key + " is required and must not be blank");
      }
      return value;
   }

   private static List<String> strings(Map<String, Object> values, String key) {
      Object value = values.get(key);
      if (value == null) {
         return List.of();
      }
      if (!(value instanceof List<?> list)) {
         throw new IllegalArgumentException(key + " must be an array of strings");
      }
      List<String> strings = new ArrayList<>(list.size());
      for (Object element : list) {
         if (!(element instanceof String text) || text.isBlank()) {
            throw new IllegalArgumentException(key + " must not contain blank values");
         }
         strings.add(text);
      }
      return strings;
   }

   private static List<Path> paths(Map<String, Object> values, String key) {
      List<String> strings = strings(values, key);
      List<Path> paths = new ArrayList<>(strings.size());
      for (String value : strings) {
         paths.add(Path.of(value));
      }
      return paths;
   }

   private static CaseApprovalRequest.ExecutionPolicy executionPolicy(Map<String, Object> values) {
      Object raw = values.get("executionPolicy");
      Map<String, Object> policy = raw instanceof Map<?, ?> map ? map(map) : values;
      return new CaseApprovalRequest.ExecutionPolicy(
         string(policy, "targetEnvironment"),
         strings(policy, "allowedHosts"),
         strings(policy, "protocols"),
         strings(policy, "browsers"),
         strings(policy, "accountRoles"),
         strings(policy, "secretReferences"),
         strings(policy, "allowedWriteCaseIds"),
         strings(policy, "allowedCleanupCaseIds"),
         stringOrEmpty(policy, "mockPolicy"),
         intValue(policy, "maxRetries"),
         intValue(policy, "maxRepairs"));
   }

   private static int intValue(Map<String, Object> values, String key) {
      Object value = values.get(key);
      if (value == null) {
         return 0;
      }
      if (value instanceof Number number) {
         return number.intValue();
      }
      try {
         return Integer.parseInt(String.valueOf(value));
      } catch (NumberFormatException e) {
         throw new IllegalArgumentException(key + " must be an integer");
      }
   }

   private static List<RevisionRequest.CaseRevision> revisions(Object value) {
      if (!(value instanceof List<?> list)) {
         throw new IllegalArgumentException("revisions must be an array");
      }
      List<RevisionRequest.CaseRevision> revisions = new ArrayList<>();
      for (Object element : list) {
         Map<String, Object> row = map(element);
         if (row == null) {
            throw new IllegalArgumentException("each revision must be an object");
         }
         Map<String, Object> replacement = map(row.get("replacement"));
         if (replacement == null) {
            throw new IllegalArgumentException("each revision requires a replacement case object");
         }
         revisions.add(new RevisionRequest.CaseRevision(require(row, "oldCaseId"),
            require(row, "newCaseId"), canonicalCase(replacement), string(row, "changeReason")));
      }
      return revisions;
   }

   private static CanonicalCase canonicalCase(Map<String, Object> value) {
      Map<String, Object> metadata = map(value.get("metadata"));
      return new CanonicalCase(require(value, "caseId"), require(value, "module"),
         require(value, "title"), require(value, "preconditions"), require(value, "steps"),
         require(value, "expectedResult"), require(value, "priority"),
         require(value, "executionResult"), require(value, "caseSet"),
         string(value, "gap"), metadata == null ? Map.of() : metadata);
   }

   private static String message(Throwable throwable) {
      String message = throwable == null ? null : throwable.getMessage();
      return message == null || message.isBlank()
         ? throwable == null ? "unknown error" : throwable.getClass().getSimpleName()
         : message;
   }

   /**
    * Builds the real provider client with the same model/provider resolution the harness uses.
    * Construction is side-effect free; the first stage request performs the network call.
    */
   private static final class LazyLlmClient implements LlmClient {
      private final String model;
      private final LlmProvider provider;
      private final Function<String, String> env;
      private volatile LlmClient delegate;

      private LazyLlmClient(String model, LlmProvider provider, Function<String, String> env) {
         Objects.requireNonNull(env, "env");
         this.model = model;
         this.provider = provider;
         this.env = env;
      }

      private LlmClient delegate() {
         LlmClient current = delegate;
         if (current != null) {
            return current;
         }
         synchronized (this) {
            if (delegate == null) {
               delegate = build();
            }
            return delegate;
         }
      }

      private LlmClient build() {
         Object[] resolved = AgentHarness.b(model, provider, env);
         LlmProvider actual = (LlmProvider) resolved[0];
         String apiKey = env.apply(actual.getEnvVar());
         var builder = AgentHarness.a(model, provider, env)
            .stopSequences(List.of("\n```\n"))
            .extraTokenHeadroom(24576);
         if (apiKey != null && !apiKey.isBlank()) {
            builder.apiKey(apiKey);
         }
         return builder.build();
      }

      @Override
      public io.karatelabs.ext.agent.llm.LlmResponse a(
         List<io.karatelabs.ext.agent.llm.LlmMessage> messages, String systemPrompt,
         java.util.function.Consumer<String> chunks) {
         return delegate().a(messages, systemPrompt, chunks);
      }

      @Override
      public LlmProvider a() {
         return delegate().a();
      }

      @Override
      public String b() {
         return delegate().b();
      }

      @Override
      public void c() {
         delegate().c();
      }

      @Override
      public void close() throws Exception {
         LlmClient current = delegate;
         if (current != null) {
            current.close();
         }
      }
   }
}
