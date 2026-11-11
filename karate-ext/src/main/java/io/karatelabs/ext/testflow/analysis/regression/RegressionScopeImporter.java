package io.karatelabs.ext.testflow.analysis.regression;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.analysis.AnalysisKind;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisReviewService;
import io.karatelabs.ext.testflow.analysis.ReviewRecord;
import io.karatelabs.ext.testflow.core.ApprovalDigest;
import io.karatelabs.ext.testflow.core.ApprovalRecord;
import io.karatelabs.ext.testflow.core.ApprovalService;
import io.karatelabs.ext.testflow.core.FlowStore;
import io.karatelabs.ext.testflow.core.IllegalTransitionException;
import io.karatelabs.ext.testflow.core.TestFlowMode;
import io.karatelabs.ext.testflow.core.TestFlowSnapshot;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.TestFlowStateMachine;
import io.karatelabs.ext.testflow.core.ValidationIssue;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.design.CanonicalCase;
import io.karatelabs.ext.testflow.design.CanonicalCaseValidator;
import io.karatelabs.ext.testflow.design.CaseMerger;
import io.karatelabs.ext.testflow.design.CaseRevisionService;
import io.karatelabs.ext.testflow.design.DesignBinding;
import io.karatelabs.ext.testflow.design.MergeResult;
import io.karatelabs.ext.testflow.design.MergeSupplement;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Digest-bound import of one standalone regression analysis into an existing main flow.
 *
 * <p>The main flow must carry an explicit association created at Intake/R for the exact
 * {@code analysisId}, {@code reportDigest} and change digest, and the current R approval must
 * still match that association. Import happens only after initial Design: it recomputes the scope
 * against the current canonical cases, merges new suggestions as candidate cases, writes the
 * {@code design/regression-scope} sidecars and returns to {@code AUDITING}. A changed/new scope
 * invalidates T and never starts authoring, automation or a formal run.</p>
 */
public final class RegressionScopeImporter {

   public static final String ASSOCIATION_KEY = "regressionAnalysis";
   public static final String SCOPE_DATA_KEY = "regressionScope";
   public static final String SCOPE_STATE_SCHEMA = RegressionProjection.SCHEMA;
   public static final String SCOPE_JSON = "design/regression-scope.json";
   public static final String SCOPE_MARKDOWN = "design/regression-scope.md";

   private static final String CANONICAL_CASES = "design/canonical-cases.json";
   private static final TestFlowStateMachine STATE_MACHINE = new TestFlowStateMachine();
   private static final JsonMapper MAPPER = JsonMapper.builder().build();
   private static final Pattern FLOW_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Pattern ANALYSIS_ID =
      Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
   private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");
   private static final Set<TestFlowState> PRE_DESIGN = Set.of(
      TestFlowState.NEW, TestFlowState.INTAKING, TestFlowState.CLARIFYING,
      TestFlowState.AWAITING_REQUIREMENTS_APPROVAL, TestFlowState.DESIGNING);

   private final Path projectRoot;
   private final ApprovalService approvals;
   private final AnalysisReviewService reviews;

   public RegressionScopeImporter(Path projectRoot) {
      Objects.requireNonNull(projectRoot, "projectRoot");
      Path absolute = projectRoot.toAbsolutePath().normalize();
      this.projectRoot = absolute;
      this.approvals = new ApprovalService(absolute);
      this.reviews = new AnalysisReviewService(absolute);
   }

   public RegressionImport importIntoMain(String flowId, String analysisId,
                                          String reportDigest) {
      validate(flowId, FLOW_ID, "flowId");
      validate(analysisId, ANALYSIS_ID, "analysisId");
      validate(reportDigest, DIGEST, "reportDigest");
      Workspace workspace = Workspace.open(projectRoot, flowId);
      FlowStore store = new FlowStore(workspace);
      try {
         return store.withLock(() -> importLocked(workspace, store, flowId, analysisId,
            reportDigest));
      } catch (RuntimeException e) {
         throw e;
      } catch (Exception e) {
         throw new IllegalStateException("regression scope import failed", e);
      }
   }

   private RegressionImport importLocked(Workspace workspace, FlowStore store, String flowId,
                                         String analysisId, String reportDigest) {
      TestFlowSnapshot flow = store.load();
      if (flow.mode() != TestFlowMode.REQUIREMENT_TO_AUTOMATION) {
         throw new IllegalStateException(
            "regression scope can only be imported into a main requirement-to-automation flow");
      }
      if (flow.state().isTerminal()) {
         throw new IllegalStateException(
            "a " + flow.state().name() + " flow cannot receive a regression scope");
      }
      AnalysisReport report = verifiedReport(analysisId, reportDigest);
      if (report.envelope().workflow() != AnalysisKind.REGRESSION) {
         throw new IllegalStateException(
            "only a regression analysis report can be imported, not "
               + report.envelope().workflow().wireName());
      }
      RegressionProjection projection = report.regression();
      if (projection == null) {
         throw new IllegalStateException(
            "the analysis report has no typed regression projection");
      }
      if (projection.rows().isEmpty()) {
         throw new IllegalStateException(
            "the regression analysis has no substantive rows; insufficient evidence cannot be "
               + "imported as scope");
      }
      ApprovalRecord requirements = currentRequirements(workspace);
      verifyAssociation(flow, analysisId, reportDigest, projection, requirements);
      DesignBinding currentBinding = verifyInitialDesign(workspace, flow, requirements);
      TestFlowState target = auditingState(flow);

      Rescope rescope = recompute(workspace, projection, flow.data());
      DesignBinding binding = currentBinding;
      if (rescope.canonicalChanged()) {
         byte[] canonical = rescope.canonicalBytes();
         binding = DesignBinding.create(workspace, requirements,
            "regression-" + UUID.randomUUID(), canonical);
         workspace.replaceAtomic(CANONICAL_CASES, canonical);
         binding.write(workspace);
      }
      Map<String, Object> scopeData = scopeData(flowId, report, requirements, rescope);
      workspace.replaceAtomic(SCOPE_JSON, pretty(scopeData));
      workspace.replaceAtomic(SCOPE_MARKDOWN,
         scopeMarkdown(report, projection, rescope).getBytes(StandardCharsets.UTF_8));

      boolean hadCaseApproval = flow.data().containsKey("casesApproval");
      boolean invalidateCaseApproval = hadCaseApproval && rescope.scopeChanged();
      DesignBinding writtenBinding = binding;
      store.update(current -> {
         TestFlowSnapshot next = current.state() == target
            ? current : transitionToAuditing(current);
         Map<String, Object> data = new LinkedHashMap<>(next.data());
         data.put(SCOPE_DATA_KEY, scopeData);
         if (rescope.canonicalChanged()) {
            data.put("designBinding", writtenBinding.toMap());
         }
         if (rescope.scopeChanged() || rescope.canonicalChanged()) {
            data.remove("designAudit");
            data.remove("designExport");
            Map<String, Object> invalidated = new LinkedHashMap<>();
            invalidated.put("reason", "regression-scope-changed");
            invalidated.put("analysisId", analysisId);
            invalidated.put("reportDigest", reportDigest);
            data.put("designAuditInvalidated", invalidated);
         }
         if (invalidateCaseApproval) {
            data.remove("casesApproval");
            Map<String, Object> marker = new LinkedHashMap<>();
            marker.put("reason", "regression-scope-changed");
            marker.put("analysisId", analysisId);
            marker.put("reportDigest", reportDigest);
            data.put("casesApprovalInvalidated", marker);
         }
         return next.withData(data);
      });

      return new RegressionImport(flowId, analysisId, reportDigest,
         rescope.scopeDigest(), projection.changeDigest(), rescope.mergedCaseIds(),
         rescope.addedCaseIds(), rescope.scopeChanged(), invalidateCaseApproval,
         TestFlowState.AUDITING.name(), true, true, false, null);
   }

   private AnalysisReport verifiedReport(String analysisId, String reportDigest) {
      Workspace analysis;
      try {
         analysis = AnalysisReviewService.workspaceFor(projectRoot, analysisId);
      } catch (RuntimeException e) {
         throw new IllegalStateException(
            "the analysis report is missing or is not a committed analysis-only report: "
               + e.getMessage(), e);
      }
      TestFlowSnapshot analysisFlow = new FlowStore(analysis).load();
      if (analysisFlow.mode() != TestFlowMode.ANALYSIS) {
         throw new IllegalStateException(
            "the analysis id does not belong to an analysis-only flow");
      }
      if (analysisFlow.state() != TestFlowState.REPORTING
         && analysisFlow.state() != TestFlowState.COMPLETED) {
         throw new IllegalStateException(
            "the analysis flow has no settled report: " + analysisFlow.state());
      }
      ReviewRecord status = reviews.status(analysisId);
      if (!reportDigest.equals(status.reportDigest())) {
         throw new IllegalStateException(
            "the report digest does not match the committed analysis report pointer");
      }
      Path path = AnalysisReviewService.reportPath(projectRoot, analysisId);
      byte[] bytes = read(path);
      if (!reportDigest.equals(Sha256.a(bytes))) {
         throw new IllegalStateException(
            "the analysis report digest is stale or the report was tampered with");
      }
      AnalysisReport report;
      try {
         report = AnalysisReport.fromDocument(parseObject(bytes), reportDigest);
      } catch (RuntimeException e) {
         throw new IllegalStateException(
            "the persisted analysis report is not schema-valid: " + e.getMessage(), e);
      }
      if (!analysisId.equals(report.analysisId())) {
         throw new IllegalStateException(
            "the persisted analysis report identity does not match the requested analysis id");
      }
      return report;
   }

   private ApprovalRecord currentRequirements(Workspace workspace) {
      ApprovalRecord approval = approvals.requirementsApproval(workspace.flowId());
      if (approval == null) {
         throw new IllegalStateException(
            "the main flow has no requirements approval; the change is not confirmed at R");
      }
      String current;
      try {
         current = ApprovalDigest.requirements(workspace).digest();
      } catch (RuntimeException e) {
         throw new IllegalStateException(
            "the current requirements definition cannot be verified at R: "
               + e.getMessage(), e);
      }
      if (!approval.digest().equals(current)) {
         throw new IllegalStateException(
            "the requirements approval is stale; the change is not confirmed at the current R");
      }
      verifySnapshot(workspace, approval);
      return approval;
   }

   private void verifySnapshot(Workspace workspace, ApprovalRecord approval) {
      Path path = workspace.resolve(approval.snapshot().path());
      if (Files.isSymbolicLink(path)
         || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         throw new IllegalStateException("the current requirements approval snapshot is missing");
      }
      byte[] bytes = read(path);
      if (!approval.snapshot().sha256().equals(Sha256.a(bytes))
         || approval.snapshot().size() != bytes.length) {
         throw new IllegalStateException(
            "the current requirements approval snapshot bytes changed");
      }
      Map<String, Object> snapshot = parseObject(bytes);
      if (!ApprovalDigest.COMPLETED_SCHEMA.equals(string(snapshot.get("schema")))
         || !approval.kind().equals(string(snapshot.get("kind")))
         || !approval.digest().equals(string(snapshot.get("digest")))) {
         throw new IllegalStateException(
            "the current requirements approval snapshot identity is stale");
      }
   }

   private void verifyAssociation(TestFlowSnapshot flow, String analysisId,
                                  String reportDigest, RegressionProjection projection,
                                  ApprovalRecord requirements) {
      Map<String, Object> association = map(flow.data().get(ASSOCIATION_KEY));
      if (association.isEmpty()) {
         throw new IllegalStateException(
            "the main flow has no verified regression analysis association");
      }
      if (!analysisId.equals(string(association.get("analysisId")))) {
         throw new IllegalStateException(
            "the analysis id does not match the main-flow regression association");
      }
      if (!reportDigest.equals(string(association.get("reportDigest")))) {
         throw new IllegalStateException(
            "the report digest does not match the main-flow regression association");
      }
      if (!projection.changeDigest().equals(string(association.get("changeDigest")))) {
         throw new IllegalStateException(
            "the regression change digest does not match the main-flow association");
      }
      if (!requirements.approvalId().equals(
            string(association.get("requirementsApprovalId")))
         || !requirements.digest().equals(string(association.get("requirementsDigest")))) {
         throw new IllegalStateException(
            "the regression analysis is not confirmed by the current R approval");
      }
   }

   private DesignBinding verifyInitialDesign(Workspace workspace, TestFlowSnapshot flow,
                                             ApprovalRecord requirements) {
      if (PRE_DESIGN.contains(flow.state())) {
         throw new IllegalStateException(
            "regression scope is imported after initial Design; the flow is " + flow.state());
      }
      if (!DesignBinding.exists(workspace)) {
         throw new IllegalStateException(
            "initial Design is not complete: the durable design binding is missing");
      }
      DesignBinding binding = DesignBinding.read(workspace);
      if (!workspace.flowId().equals(binding.flowId()) || !binding.matches(requirements)) {
         throw new IllegalStateException(
            "the current design binding does not belong to the current R approval");
      }
      Object dataValue = flow.data().get("designBinding");
      if (!(dataValue instanceof Map<?, ?> dataBinding)
         || !binding.toMap().equals(stringMap(dataBinding))) {
         throw new IllegalStateException(
            "the flow design binding is missing or does not match the durable manifest");
      }
      byte[] canonical = read(workspace.resolve(CANONICAL_CASES));
      if (!Sha256.a(canonical).equals(binding.canonicalSha256())) {
         throw new IllegalStateException(
            "the current canonical cases do not match the durable design binding");
      }
      try {
         if (!CaseRevisionService.definitionDigest(MAPPER.readTree(canonical))
            .equals(binding.canonicalDefinitionDigest())) {
            throw new IllegalStateException(
               "the canonical definition digest does not match the durable design binding");
         }
      } catch (IllegalStateException e) {
         throw e;
      } catch (RuntimeException e) {
         throw new IllegalStateException("the canonical cases are not valid JSON", e);
      }
      return binding;
   }

   private TestFlowState auditingState(TestFlowSnapshot flow) {
      if (flow.state() == TestFlowState.AUDITING) {
         return TestFlowState.AUDITING;
      }
      if (flow.state() == TestFlowState.AWAITING_CASE_REVIEW) {
         return TestFlowState.AUDITING;
      }
      try {
         return STATE_MACHINE.transition(flow, TestFlowState.AUDITING).state();
      } catch (IllegalTransitionException e) {
         throw new IllegalStateException(
            "the flow state " + flow.state() + " cannot return to AUDITING", e);
      }
   }

   private TestFlowSnapshot transitionToAuditing(TestFlowSnapshot flow) {
      if (flow.state() == TestFlowState.AUDITING) {
         return flow;
      }
      try {
         if (flow.state() == TestFlowState.AWAITING_CASE_REVIEW) {
            TestFlowSnapshot revising =
               STATE_MACHINE.transition(flow, TestFlowState.CASE_REVISING);
            return STATE_MACHINE.transition(revising, TestFlowState.AUDITING);
         }
         return STATE_MACHINE.transition(flow, TestFlowState.AUDITING);
      } catch (IllegalTransitionException e) {
         throw new IllegalStateException(
            "the flow state " + flow.state() + " cannot return to AUDITING", e);
      }
   }

   // ------------------------------------------------------------------
   // Re-scope and merge
   // ------------------------------------------------------------------

   private Rescope recompute(Workspace workspace, RegressionProjection projection,
                             Map<String, Object> flowData) {
      byte[] baseBytes = read(workspace.resolve(CANONICAL_CASES));
      Map<String, Object> base = parseObject(baseBytes);
      JsonNode baseNode = MAPPER.readTree(baseBytes);
      Map<String, String> byKey = new LinkedHashMap<>();
      Set<String> ids = new LinkedHashSet<>();
      for (Map<String, Object> value : maps(base.get("cases"))) {
         String caseId = string(value.get("caseId"));
         if (caseId == null || caseId.isBlank()) {
            continue;
         }
         ids.add(caseId);
         byKey.putIfAbsent(string(value.get("module")) + "\u0000"
            + string(value.get("title")), caseId);
      }
      Map<String, Object> priorScope = map(flowData.get(SCOPE_DATA_KEY));
      Map<String, String> priorRowCase = stringMap(priorScope.get("rowCaseIndex"));

      List<String> mergedIds = new ArrayList<>();
      List<String> addedIds = new ArrayList<>();
      Map<String, String> rowCaseIndex = new LinkedHashMap<>();
      List<Map<String, Object>> supplements = new ArrayList<>();
      for (RegressionProjection.Row row : projection.rows()) {
         String key = row.module() + "\u0000" + row.scenario();
         String caseId = byKey.get(key);
         if (caseId == null) {
            caseId = priorRowCase.get(key);
         }
         if (caseId != null && ids.contains(caseId)) {
            mergedIds.add(caseId);
            rowCaseIndex.put(key, caseId);
            continue;
         }
         caseId = newCaseId(key, ids);
         ids.add(caseId);
         mergedIds.add(caseId);
         addedIds.add(caseId);
         rowCaseIndex.put(key, caseId);
         supplements.add(caseMap(caseId, row, projection));
      }

      byte[] canonical = baseBytes;
      if (!supplements.isEmpty()) {
         Map<String, Object> supplementDocument = new LinkedHashMap<>();
         supplementDocument.put("schema", CanonicalCaseValidator.SCHEMA);
         supplementDocument.put("cases", supplements);
         MergeSupplement supplement = MergeSupplement.fromDocument(
            MAPPER.valueToTree(supplementDocument));
         MergeResult merged = new CaseMerger().merge(baseNode, supplement);
         Map<String, Object> document = new LinkedHashMap<>();
         document.put("schema", CanonicalCaseValidator.SCHEMA);
         if (merged.evidenceLevel() != null) {
            document.put("evidenceLevel", merged.evidenceLevel());
         }
         List<Map<String, Object>> cases = new ArrayList<>();
         for (CanonicalCase value : merged.cases()) {
            cases.add(caseMap(value));
         }
         document.put("cases", cases);
         List<Map<String, Object>> analysis = new ArrayList<>();
         for (JsonNode row : merged.analysis()) {
            analysis.add(map(Json.parseStrict(row.toString())));
         }
         document.put("analysis", analysis);
         JsonNode mergedNode = MAPPER.valueToTree(document);
         List<ValidationIssue> issues = new CanonicalCaseValidator().validate(mergedNode);
         if (!issues.isEmpty()) {
            throw new IllegalStateException(
               "merged canonical cases violate the contract: " + summarize(issues));
         }
         canonical = pretty(document);
      }

      String scopeDigest = projection.scopeDigest();
      boolean scopeChanged = !scopeDigest.equals(string(priorScope.get("scopeDigest")));
      return new Rescope(canonical, !supplements.isEmpty(), mergedIds, addedIds,
         rowCaseIndex, scopeDigest, scopeChanged);
   }

   private Map<String, Object> caseMap(String caseId, RegressionProjection.Row row,
                                       RegressionProjection projection) {
      Map<String, Object> value = new LinkedHashMap<>();
      value.put("caseId", caseId);
      value.put("module", row.module());
      value.put("title", row.scenario());
      value.put("preconditions", "");
      value.put("steps", "");
      value.put("expectedResult", "");
      value.put("priority", "待确认");
      value.put("executionResult", "未执行");
      value.put("caseSet", CanonicalCase.CANDIDATE);
      value.put("gap", "回归建议场景，需 Audit/T 审阅；不得自动执行");
      Map<String, Object> metadata = new LinkedHashMap<>();
      metadata.put("requirementCriteria",
         List.of("regression-scope/" + projection.changeDigest()));
      metadata.put("testPointIds", List.of("regression-scope"));
      metadata.put("sourceCitations", List.of());
      metadata.put("sourceVersions", List.of("regression-report"));
      metadata.put("changeIds", List.of(CanonicalCaseValidator.NO_CHANGE));
      metadata.put("priorityRationale", row.riskReason());
      metadata.put("protocol", "unknown");
      metadata.put("surface", "unknown");
      metadata.put("target", row.module());
      metadata.put("fixtures", List.of());
      metadata.put("assertionPlan",
         List.of(row.testSuggestion() == null || row.testSuggestion().isBlank()
            ? "验证回归场景" : row.testSuggestion()));
      metadata.put("oracle", "Audit/T 必须批准可观察的预期结果");
      metadata.put("mockPolicy", "none");
      metadata.put("destructive", false);
      metadata.put("evidencePlan", List.of(SCOPE_JSON));
      metadata.put("caseType", "unclassified");
      Map<String, Object> automation = new LinkedHashMap<>();
      automation.put("candidate", "unassessed");
      automation.put("layer", "none");
      automation.put("status", "not_implemented");
      automation.put("reason", "回归建议场景需 Audit/T 批准后方可进入 authoring");
      automation.put("script_ref", "");
      automation.put("evidence_ref", "");
      metadata.put("automation", automation);
      value.put("metadata", metadata);
      return value;
   }

   private static Map<String, Object> caseMap(CanonicalCase value) {
      Map<String, Object> caseValue = new LinkedHashMap<>();
      caseValue.put("caseId", value.caseId());
      caseValue.put("module", value.module());
      caseValue.put("title", value.title());
      caseValue.put("preconditions", value.preconditions());
      caseValue.put("steps", value.steps());
      caseValue.put("expectedResult", value.expectedResult());
      caseValue.put("priority", value.priority());
      caseValue.put("executionResult", value.executionResult());
      caseValue.put("caseSet", value.caseSet());
      if (value.gap() != null) {
         caseValue.put("gap", value.gap());
      }
      caseValue.put("metadata", new LinkedHashMap<>(value.metadata()));
      return caseValue;
   }

   private static String newCaseId(String key, Set<String> ids) {
      String base = "REG-" + Sha256.a(key).substring(0, 12).toUpperCase(Locale.ROOT);
      String candidate = base;
      int index = 2;
      while (ids.contains(candidate)) {
         candidate = base + "-" + index++;
      }
      return candidate;
   }

   // ------------------------------------------------------------------
   // Scope artifacts
   // ------------------------------------------------------------------

   private Map<String, Object> scopeData(String flowId, AnalysisReport report,
                                         ApprovalRecord requirements, Rescope rescope) {
      Map<String, Object> scope = new LinkedHashMap<>();
      scope.put("schema", SCOPE_STATE_SCHEMA);
      scope.put("flowId", flowId);
      scope.put("analysisId", report.analysisId());
      scope.put("reportDigest", report.reportDigest());
      scope.put("scopeDigest", rescope.scopeDigest());
      scope.put("changeDigest", report.regression().changeDigest());
      scope.put("requirementsApprovalId", requirements.approvalId());
      scope.put("requirementsDigest", requirements.digest());
      scope.putAll(report.regression().toMap());
      scope.put("mergedCaseIds", rescope.mergedCaseIds());
      scope.put("addedCaseIds", rescope.addedCaseIds());
      scope.put("rowCaseIndex", rescope.rowCaseIndex());
      scope.put("auditRequired", true);
      scope.put("caseApprovalRequired", true);
      scope.put("releaseDecision", null);
      scope.put("executionResult", null);
      scope.put("businessTestVerdict", null);
      return scope;
   }

   private String scopeMarkdown(AnalysisReport report, RegressionProjection projection,
                                Rescope rescope) {
      StringBuilder out = new StringBuilder();
      out.append("# 回归范围导入\n\n");
      out.append("> 主流程导入范围。仅在 initial Design 后合并 canonical cases，必须重新 Audit 并由 T ")
         .append("批准后才能进入 authoring/执行；本文件不产生发布决定或业务测试判定。\n\n");
      out.append("## 导入身份\n\n");
      out.append("| Field | Value |\n|---|---|\n");
      out.append("| analysisId | ").append(cell(report.analysisId())).append(" |\n");
      out.append("| reportDigest | ").append(cell(report.reportDigest())).append(" |\n");
      out.append("| scopeDigest | ").append(cell(rescope.scopeDigest())).append(" |\n");
      out.append("| changeDigest | ")
         .append(cell(projection.changeDigest())).append(" |\n\n");
      out.append(projection.markdown()).append('\n');
      out.append("已合并用例：")
         .append(cell(String.join(", ", rescope.mergedCaseIds()))).append("\n");
      return out.toString();
   }

   // ------------------------------------------------------------------
   // Helpers
   // ------------------------------------------------------------------

   private record Rescope(byte[] canonicalBytes, boolean canonicalChanged,
                          List<String> mergedCaseIds, List<String> addedCaseIds,
                          Map<String, String> rowCaseIndex, String scopeDigest,
                          boolean scopeChanged) {
   }

   private static void validate(String value, Pattern pattern, String name) {
      if (value == null || !pattern.matcher(value).matches()) {
         throw new IllegalArgumentException("invalid " + name + ": " + value);
      }
   }

   private static String summarize(List<ValidationIssue> issues) {
      List<String> values = new ArrayList<>();
      for (ValidationIssue issue : issues) {
         values.add(issue.code() + ": " + issue.message());
      }
      return String.join("; ", values);
   }

   private static byte[] read(Path path) {
      if (Files.isSymbolicLink(path)
         || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
         throw new IllegalStateException("regression import artifact is missing: " + path);
      }
      try {
         return Files.readAllBytes(path);
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read regression import artifact: " + path, e);
      }
   }

   private static Map<String, Object> parseObject(byte[] bytes) {
      Object parsed = Json.parseStrict(new String(bytes, StandardCharsets.UTF_8));
      if (!(parsed instanceof Map<?, ?> map)) {
         throw new IllegalStateException("regression import artifact is not a JSON object");
      }
      return stringMap(map);
   }

   private static byte[] pretty(Map<String, Object> value) {
      return (Json.of(value).toStringPretty() + "\n").getBytes(StandardCharsets.UTF_8);
   }

   private static Map<String, Object> map(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         return Map.of();
      }
      return stringMap(map);
   }

   private static List<Map<String, Object>> maps(Object value) {
      if (!(value instanceof List<?> list)) {
         return List.of();
      }
      List<Map<String, Object>> values = new ArrayList<>();
      for (Object element : list) {
         if (element instanceof Map<?, ?> map) {
            values.add(stringMap(map));
         }
      }
      return values;
   }

   private static Map<String, Object> stringMap(Map<?, ?> map) {
      Map<String, Object> values = new LinkedHashMap<>();
      map.forEach((key, value) -> values.put(String.valueOf(key), value));
      return values;
   }

   private static Map<String, String> stringMap(Object value) {
      Map<String, String> values = new LinkedHashMap<>();
      if (value instanceof Map<?, ?> map) {
         map.forEach((key, item) -> {
            if (item instanceof String text) {
               values.put(String.valueOf(key), text);
            }
         });
      }
      return values;
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static String cell(Object value) {
      if (value == null) {
         return "";
      }
      return String.valueOf(value)
         .replace("&", "&amp;")
         .replace("<", "&lt;")
         .replace(">", "&gt;")
         .replace("\r", " ")
         .replace("\n", " ")
         .replace("|", "\\|");
   }
}
