package io.karatelabs.ext.testflow.analysis.regression;

import io.karatelabs.common.Json;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.analysis.AnalysisEnvelope;
import io.karatelabs.ext.testflow.analysis.AnalysisKind;
import io.karatelabs.ext.testflow.analysis.AnalysisReport;
import io.karatelabs.ext.testflow.analysis.AnalysisRequest;
import io.karatelabs.ext.testflow.analysis.AnalysisResult;
import io.karatelabs.ext.testflow.analysis.AuxiliaryAnalysisService;
import io.karatelabs.ext.testflow.bug.BugDraftService;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Standalone evidence-based regression scoping.
 *
 * <p>This workflow runs only in an analysis-only flow and never writes main-flow design/approval
 * state, automation, a Bug, a tracker key, SQL, a database or a network request. The deterministic
 * risk floors and historical search run before any wording; a vague input produces clarification
 * items and {@code insufficient_evidence} instead of guessed modules.</p>
 */
public final class RegressionWorkflow {

   private final AuxiliaryAnalysisService analyses;

   public RegressionWorkflow(Path projectRoot) {
      this.analyses = new AuxiliaryAnalysisService(projectRoot);
   }

   public AnalysisReport analyze(RegressionInput input) {
      Objects.requireNonNull(input, "input");
      AnalysisRequest request = new AnalysisRequest(input.flowId(), AnalysisKind.REGRESSION,
         input.toInputs(), input.triggerOrigin(), input.formalFailureRef());
      Prepared prepared = prepare(request);
      AnalysisResult result = analyses.analyze(prepared.request(), prepared.projection());
      return result.report();
   }

   /**
    * Deterministically prepares one regression request: computes the typed projection, the
    * envelope verification status and the derived evidence refs before the common analysis
    * service persists anything.
    */
   public static Prepared prepare(AnalysisRequest request) {
      Objects.requireNonNull(request, "request");
      if (request.workflowKind() != AnalysisKind.REGRESSION) {
         throw new IllegalArgumentException(
            "regression preparation requires the regression workflow kind");
      }
      RegressionInput input = RegressionInput.from(request);
      Plan plan = plan(input);
      Map<String, Object> inputs = new LinkedHashMap<>(request.inputs());
      inputs.put("verificationStatus", plan.verificationStatus());
      inputs.put("evidenceRefs", plan.evidenceRefs());
      addHistoryLibraryMatches(inputs, plan.projection());
      AnalysisRequest prepared = new AnalysisRequest(request.flowId(), AnalysisKind.REGRESSION,
         inputs, request.triggerOrigin(), request.formalFailureRef(), request.limits());
      return new Prepared(prepared, new ProjectionAdapter(plan.projection(), prepared.bindingDigest()));
   }

   /**
    * The common envelope's libraryMatches are populated honestly from the persisted historical
    * search hits; they are references/hypotheses, not current-defect evidence.
    */
   private static void addHistoryLibraryMatches(Map<String, Object> inputs,
                                                RegressionProjection projection) {
      Object raw = inputs.get("libraryMatches");
      if (raw != null && !(raw instanceof List)) {
         return;
      }
      List<Map<String, Object>> matches = new ArrayList<>();
      Set<String> ids = new LinkedHashSet<>();
      if (raw instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof Map<?, ?> map) {
               Map<String, Object> row = new LinkedHashMap<>();
               map.forEach((key, value) -> row.put(String.valueOf(key), value));
               matches.add(row);
               if (row.get("libraryId") instanceof String id) {
                  ids.add(id);
               }
            }
         }
      }
      for (HistoricalSearchResult.Match match : projection.historySearch().matches()) {
         String libraryId = "historical-bug/" + match.bugId();
         if (ids.add(libraryId)) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("libraryId", libraryId);
            row.put("libraryVersion", "persisted");
            row.put("matchedEvidenceRef", "change");
            matches.add(row);
         }
      }
      inputs.put("libraryMatches", matches);
   }

   private static Plan plan(RegressionInput input) {
      String releaseNote = redact(input.releaseNote());
      String requirementChange = redact(input.requirementChange());
      String apiPath = redact(input.apiPath());
      String bugFixDescription = redact(input.bugFixDescription());
      String changeType = redact(input.changeType());
      List<String> directModules = redact(input.directModules());
      List<String> impactedModules = redact(input.impactedModules());
      List<RegressionScenario> scenarios = new ArrayList<>();
      for (RegressionScenario scenario : input.scenarios()) {
         scenarios.add(new RegressionScenario(redact(scenario.module()),
            redact(scenario.scenario()), redact(scenario.triggerReason()),
            scenario.relation(), redact(scenario.testSuggestion()), scenario.risk()));
      }
      List<HistoricalBug> bugs = new ArrayList<>();
      for (HistoricalBug bug : input.historicalBugs()) {
         bugs.add(new HistoricalBug(redact(bug.bugId()), redact(bug.title()),
            redact(bug.module()), bug.risk(), redact(bug.tags()), redact(bug.keywords())));
      }
      RegressionInput clean = new RegressionInput(input.flowId(), releaseNote,
         requirementChange, apiPath, bugFixDescription, changeType, directModules,
         impactedModules, scenarios, bugs, input.environment(), input.version(),
         input.triggerOrigin(), input.formalFailureRef(),
         redact(input.approvedRequirementRef()), redact(input.approvedRuleRef()),
         input.evidenceRefs());

      String summary = clean.changeSummary();
      boolean substantive = clean.substantive();
      String changeDigest = changeDigest(clean);
      List<ScenarioSpec> specs = scenarioSpecs(clean, summary);
      HistoricalSearchResult history = search(clean, specs);
      List<RegressionProjection.Row> rows = rows(specs, history, clean.approvedLinkRef());
      List<RegressionProjection.ModuleRelation> relations =
         moduleRelations(clean, specs, clean.approvedLinkRef());
      List<String> clarifications = clarifications(clean, specs, substantive);
      List<RegressionProjection.HumanReviewItem> humanReview = List.of(
         new RegressionProjection.HumanReviewItem("复核核心业务链与直接改动的一致性", false),
         new RegressionProjection.HumanReviewItem("复核全部 P0 场景与历史衍生场景", false),
         new RegressionProjection.HumanReviewItem("复核过度回归与资源范围", false),
         new RegressionProjection.HumanReviewItem("复核性能/安全专项是否必要", false));
      RegressionProjection projection = new RegressionProjection(summary, clean.changeType(),
         clean.directModules(), clean.impactedModules(), changeDigest, relations, history,
         rows, clarifications, humanReview, null, null);
      String verificationStatus = rows.isEmpty()
         ? AnalysisEnvelope.VERIFICATION_INSUFFICIENT
         : AnalysisEnvelope.VERIFICATION_PENDING;
      return new Plan(projection, verificationStatus, evidenceRefs(clean, projection));
   }

   private static List<ScenarioSpec> scenarioSpecs(RegressionInput input, String summary) {
      List<ScenarioSpec> specs = new ArrayList<>();
      Set<String> covered = new LinkedHashSet<>();
      if (!input.scenarios().isEmpty()) {
         for (RegressionScenario scenario : input.scenarios()) {
            String relation = scenario.relation() != null
               ? approvedRelation(scenario.relation(), input.approvedLinkRef())
               : relationFor(scenario.module(), input.directModules(),
                  input.impactedModules());
            specs.add(new ScenarioSpec(scenario.module(), scenario.scenario(),
               scenario.triggerReason(), relation, scenario.testSuggestion(), scenario.risk()));
            covered.add(scenario.module());
         }
         // A direct change without a scenario is never silently narrowed.
         for (String module : input.directModules()) {
            if (!covered.contains(module)) {
               specs.add(new ScenarioSpec(module, module,
                  "直接改动模块：" + module,
                  RegressionScenario.DIRECT, defaultSuggestion(module), null));
            }
         }
         return specs;
      }
      if (!input.directModules().isEmpty()) {
         for (String module : input.directModules()) {
            specs.add(new ScenarioSpec(module, module,
               "直接改动模块：" + module,
               RegressionScenario.DIRECT, defaultSuggestion(module), null));
         }
         return specs;
      }
      if (input.apiPath() != null && !input.apiPath().isBlank()
         && input.changeType() != null && !input.changeType().isBlank()) {
         specs.add(new ScenarioSpec(input.apiPath(), input.apiPath(),
            summary.isBlank() ? "API 变更" : summary, RegressionScenario.UNCONFIRMED,
            "验证该 API 变更后的行为", null));
         return specs;
      }
      if (input.concreteStatement()) {
         String module = input.moduleHint() == null ? "待确认" : input.moduleHint();
         specs.add(new ScenarioSpec(module, summary,
            summary, RegressionScenario.UNCONFIRMED, defaultSuggestion(module), null));
      }
      return specs;
   }

   private static String approvedRelation(String relation, String approvedLinkRef) {
      if (RegressionScenario.INFERRED.equals(relation) && approvedLinkRef == null) {
         return RegressionScenario.UNCONFIRMED;
      }
      return relation;
   }

   private static String relationFor(String module, List<String> direct,
                                     List<String> impacted) {
      if (direct.contains(module)) {
         return RegressionScenario.DIRECT;
      }
      if (impacted.contains(module)) {
         return RegressionScenario.IMPACTED;
      }
      return RegressionScenario.UNCONFIRMED;
   }

   private static HistoricalSearchResult search(RegressionInput input,
                                                List<ScenarioSpec> specs) {
      Set<String> terms = new LinkedHashSet<>();
      addTerm(terms, input.changeType());
      addTerm(terms, input.changeSummary());
      for (String module : input.directModules()) {
         addTerm(terms, module);
      }
      for (String module : input.impactedModules()) {
         addTerm(terms, module);
      }
      for (ScenarioSpec spec : specs) {
         addTerm(terms, spec.module());
         addTerm(terms, spec.scenario());
         addTerm(terms, spec.triggerReason());
      }
      Set<String> modules = new LinkedHashSet<>();
      modules.addAll(input.directModules());
      modules.addAll(input.impactedModules());
      for (ScenarioSpec spec : specs) {
         modules.add(spec.module());
      }
      return new LocalHistoricalBugSearch(input.historicalBugs())
         .search(new HistoricalQuery(new ArrayList<>(terms),
            new ArrayList<>(modules), input.changeType()));
   }

   private static List<RegressionProjection.Row> rows(List<ScenarioSpec> specs,
                                                      HistoricalSearchResult history,
                                                      String approvedLinkRef) {
      List<RegressionProjection.Row> rows = new ArrayList<>();
      for (ScenarioSpec spec : specs) {
         List<HistoricalSearchResult.Match> relevant = relevantMatches(history, spec);
         String historicalRisk = null;
         for (HistoricalSearchResult.Match match : relevant) {
            if (RegressionRiskPolicy.P0.equals(match.risk())) {
               historicalRisk = RegressionRiskPolicy.P0;
               break;
            }
            if (historicalRisk == null) {
               historicalRisk = match.risk();
            }
         }
         RegressionRiskPolicy.RiskEvaluation evaluation = RegressionRiskPolicy.evaluate(
            spec.module(), spec.scenario(), spec.triggerReason(), spec.relation(),
            historicalRisk, spec.explicitRisk());
         String evidenceRef = evidenceRef(spec.relation(), spec.module(), approvedLinkRef);
         rows.add(new RegressionProjection.Row(spec.module(), spec.scenario(),
            spec.triggerReason(), relatedBugs(relevant), evaluation.risk(),
            evaluation.priority(), suggestion(spec), spec.relation(), evaluation.reason(),
            List.of(evidenceRef)));
      }
      return rows;
   }

   private static List<HistoricalSearchResult.Match> relevantMatches(
      HistoricalSearchResult history, ScenarioSpec spec) {
      List<HistoricalSearchResult.Match> relevant = new ArrayList<>();
      for (HistoricalSearchResult.Match match : history.matches()) {
         boolean moduleMatch = spec.module().equalsIgnoreCase(match.module());
         boolean termMatch = false;
         String haystack = nullToEmpty(spec.module()) + "\u0000"
            + nullToEmpty(spec.scenario()) + "\u0000"
            + nullToEmpty(spec.triggerReason());
         for (String term : match.matchedTerms()) {
            if (!term.isBlank() && haystack.contains(term)) {
               termMatch = true;
               break;
            }
         }
         if (moduleMatch || termMatch) {
            relevant.add(match);
         }
      }
      return relevant;
   }

   private static String relatedBugs(List<HistoricalSearchResult.Match> matches) {
      if (matches.isEmpty()) {
         return HistoricalSearchResult.NO_MATCH;
      }
      List<String> ids = new ArrayList<>();
      for (HistoricalSearchResult.Match match : matches) {
         ids.add(match.bugId());
      }
      return String.join(", ", ids);
   }

   private static List<RegressionProjection.ModuleRelation> moduleRelations(
      RegressionInput input, List<ScenarioSpec> specs, String approvedLinkRef) {
      Map<String, RegressionProjection.ModuleRelation> relations = new LinkedHashMap<>();
      for (String module : input.directModules()) {
         relations.put(module, new RegressionProjection.ModuleRelation(module,
            RegressionScenario.DIRECT, "change"));
      }
      for (String module : input.impactedModules()) {
         relations.put(module, new RegressionProjection.ModuleRelation(module,
            RegressionScenario.IMPACTED,
            evidenceRef(RegressionScenario.IMPACTED, module, approvedLinkRef)));
      }
      for (ScenarioSpec spec : specs) {
         relations.put(spec.module(), new RegressionProjection.ModuleRelation(spec.module(),
            spec.relation(), evidenceRef(spec.relation(), spec.module(), approvedLinkRef)));
      }
      return new ArrayList<>(relations.values());
   }

   private static List<String> clarifications(RegressionInput input,
                                              List<ScenarioSpec> specs, boolean substantive) {
      Set<String> items = new LinkedHashSet<>();
      if (!substantive) {
         items.add("请提供 release note、需求变化、含模块的 Bug-fix 描述或含 path/change type "
            + "的 API 变化之一；当前输入没有直接改动，不能猜测模块");
      }
      if (blank(input.changeType())) {
         items.add("请确认 change type（release/hotfix/requirement/api/bug_fix）");
      }
      if (specs.isEmpty() && substantive) {
         items.add("请提供具体的回归场景，当前输入缺少可追踪的场景");
      }
      for (ScenarioSpec spec : specs) {
         if (RegressionScenario.INFERRED.equals(spec.relation())) {
            items.add("模块 " + spec.module() + " 的 inferred 关系需链接已批准需求或命名规则");
         } else if (RegressionScenario.UNCONFIRMED.equals(spec.relation())) {
            items.add("模块 " + spec.module() + " 缺少模块映射，影响关系 unconfirmed，需人工确认");
         }
      }
      return new ArrayList<>(items);
   }

   private static String changeDigest(RegressionInput input) {
      Map<String, Object> content = new LinkedHashMap<>();
      content.put("changeType", input.changeType());
      content.put("summary", input.changeSummary());
      content.put("directModules", input.directModules());
      content.put("impactedModules", input.impactedModules());
      List<Map<String, Object>> scenarios = new ArrayList<>();
      for (RegressionScenario scenario : input.scenarios()) {
         scenarios.add(scenario.toMap());
      }
      content.put("scenarios", scenarios);
      return Sha256.a(Json.of(content).toString());
   }

   private static List<Map<String, Object>> evidenceRefs(RegressionInput input,
                                                         RegressionProjection projection) {
      Map<String, Map<String, Object>> byRef = new LinkedHashMap<>();
      Map<String, Object> change = new LinkedHashMap<>();
      change.put("ref", "change");
      change.put("origin", "user_supplied");
      change.put("sha256", projection.changeDigest());
      byRef.put("change", change);
      for (RegressionProjection.ModuleRelation relation : projection.moduleRelations()) {
         if (RegressionScenario.DIRECT.equals(relation.relation())) {
            continue;
         }
         Map<String, Object> derived = new LinkedHashMap<>();
         derived.put("ref", relation.evidenceRef());
         derived.put("origin", "derived");
         derived.put("parentEvidenceRefs", List.of("change"));
         byRef.putIfAbsent(relation.evidenceRef(), derived);
      }
      for (Map<String, Object> supplied : input.evidenceRefs()) {
         Object ref = supplied.get("ref");
         if (ref instanceof String text && !text.isBlank()) {
            byRef.putIfAbsent(text, supplied);
         } else {
            byRef.put("input-" + byRef.size(), supplied);
         }
      }
      return new ArrayList<>(byRef.values());
   }

   private static String evidenceRef(String relation, String module, String approvedLinkRef) {
      if (RegressionScenario.DIRECT.equals(relation)) {
         return "change";
      }
      if (RegressionScenario.INFERRED.equals(relation) && approvedLinkRef != null) {
         return approvedLinkRef;
      }
      return "relation/" + module;
   }

   private static String suggestion(ScenarioSpec spec) {
      return blank(spec.testSuggestion()) ? defaultSuggestion(spec.module())
         : spec.testSuggestion();
   }

   private static String defaultSuggestion(String module) {
      return "验证 " + module + " 的直接改动及相邻业务链行为";
   }

   private static void addTerm(Set<String> terms, String value) {
      if (value != null && !value.isBlank()) {
         terms.add(value);
      }
   }

   private static List<String> redact(List<String> values) {
      List<String> result = new ArrayList<>();
      for (String value : values) {
         result.add(redact(value));
      }
      return result;
   }

   private static String redact(String value) {
      return value == null ? null : BugDraftService.redact(value);
   }

   private static boolean blank(String value) {
      return value == null || value.isBlank();
   }

   private static String nullToEmpty(String value) {
      return value == null ? "" : value;
   }

   private record ScenarioSpec(String module, String scenario, String triggerReason,
                               String relation, String testSuggestion, String explicitRisk) {
   }

   private record Plan(RegressionProjection projection, String verificationStatus,
                       List<Map<String, Object>> evidenceRefs) {
   }

   /** The prepared request plus the typed projection the common service must persist. */
   public record Prepared(AnalysisRequest request,
                          AuxiliaryAnalysisService.Projection projection) {
   }

   private record ProjectionAdapter(RegressionProjection projection, String requestBinding)
      implements AuxiliaryAnalysisService.Projection {

      @Override
      public Map<String, Object> documentFields() {
         Map<String, Object> fields = new LinkedHashMap<>();
         fields.put("regression", projection.toMap());
         return fields;
      }

      @Override
      public void appendMarkdown(StringBuilder out) {
         out.append(projection.markdown());
      }
   }
}
