package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.common.Json;
import io.karatelabs.ext.jsonschema.validation.CompiledSchema;
import io.karatelabs.ext.testflow.analysis.bug.BugAnalysisProjection;
import io.karatelabs.ext.testflow.analysis.linkage.LinkageProjection;
import io.karatelabs.ext.testflow.analysis.log.LogProjection;
import io.karatelabs.ext.testflow.analysis.prompt.PromptProjection;
import io.karatelabs.ext.testflow.analysis.regression.HistoricalSearchResult;
import io.karatelabs.ext.testflow.analysis.regression.RegressionProjection;
import io.karatelabs.ext.testflow.analysis.sql.SqlProjection;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The persisted common report projection of one auxiliary analysis.
 *
 * <p>{@code reportDigest} is the SHA-256 of the exact persisted JSON sidecar. The digest binds the
 * report content (including the Markdown digest recorded in the sidecar) for review; a report that
 * changes after review becomes unreviewed again. {@code linkageStatus} is only populated by the
 * linkage workflow; for standalone workflows it is null rather than a fabricated domain result.
 * Workflow-specific typed projections are added by Tasks 2–7 without changing these fields.
 * {@code markdown} is the rendered Markdown captured when the report was freshly written; it is
 * not part of the persisted sidecar and is {@code null} for a report reconstructed from storage.</p>
 */
public record AnalysisReport(
   String analysisId,
   AnalysisEnvelope envelope,
   String markdownPath,
   String jsonPath,
   String reportDigest,
   String linkageStatus,
   Map<String, Object> regressionProjection,
   Map<String, Object> logProjection,
   Map<String, Object> bugProjection,
   Map<String, Object> sqlProjection,
   Map<String, Object> promptProjection,
   Map<String, Object> linkageProjection,
   String markdown
) {

   public static final String SCHEMA = "karate-test-flow-analysis-report/v1";

   private static final Pattern DIGEST = Pattern.compile("[0-9a-f]{64}");

   public AnalysisReport {
      Objects.requireNonNull(analysisId, "analysisId");
      if (analysisId.isBlank()) {
         throw new IllegalArgumentException("analysisId must not be blank");
      }
      Objects.requireNonNull(envelope, "envelope");
      Objects.requireNonNull(markdownPath, "markdownPath");
      Objects.requireNonNull(jsonPath, "jsonPath");
      Objects.requireNonNull(reportDigest, "reportDigest");
      if (!DIGEST.matcher(reportDigest).matches()) {
         throw new IllegalArgumentException(
            "reportDigest must be 64 lowercase hexadecimal characters");
      }
      regressionProjection = regressionProjection == null
         ? null : java.util.Collections.unmodifiableMap(
            new LinkedHashMap<>(regressionProjection));
      logProjection = logProjection == null
         ? null : java.util.Collections.unmodifiableMap(
            new LinkedHashMap<>(logProjection));
      bugProjection = bugProjection == null
         ? null : java.util.Collections.unmodifiableMap(
            new LinkedHashMap<>(bugProjection));
      sqlProjection = sqlProjection == null
         ? null : java.util.Collections.unmodifiableMap(
            new LinkedHashMap<>(sqlProjection));
      promptProjection = promptProjection == null
         ? null : java.util.Collections.unmodifiableMap(
            new LinkedHashMap<>(promptProjection));
      linkageProjection = linkageProjection == null
         ? null : java.util.Collections.unmodifiableMap(
            new LinkedHashMap<>(linkageProjection));
   }

   /**
    * Builds the JSON sidecar that is persisted at {@code jsonPath}. {@code reportDigest} is not a
    * field of the sidecar; it is the SHA-256 of the exact bytes this map serializes to.
    */
   public Map<String, Object> toDocument(String flowId, String markdownSha256) {
      Map<String, Object> document = new LinkedHashMap<>();
      document.put("schema", SCHEMA);
      document.put("analysisId", analysisId);
      document.put("flowId", flowId);
      document.put("envelope", envelope.toMap());
      document.put("markdownPath", markdownPath);
      document.put("markdownSha256", markdownSha256);
      document.put("jsonPath", jsonPath);
      document.put("linkageStatus", linkageStatus);
      if (regressionProjection != null) {
         document.put("regression", regressionProjection);
      }
      if (logProjection != null) {
         document.put("log", logProjection);
      }
      if (bugProjection != null) {
         document.put("bug", bugProjection);
      }
      if (sqlProjection != null) {
         document.put("sql", sqlProjection);
      }
      if (promptProjection != null) {
         document.put("prompt", promptProjection);
      }
      if (linkageProjection != null) {
         document.put("linkage", linkageProjection);
      }
      // Analysis-only reports never carry a business verdict or a release decision.
      document.put("businessTestVerdict", null);
      return document;
   }

   /**
    * Applies the shipped report and envelope schemas to the actual persisted sidecar shape. This
    * is the runtime enforcement point; the hand-written envelope validator adds semantic rules on
    * top of it.
    */
   public static void validateDocument(Map<String, Object> document) {
      Objects.requireNonNull(document, "document");
      validateWith("analysis-report.schema.json", document, "analysis report");
      validateWith("analysis-envelope.schema.json", document.get("envelope"),
         "analysis envelope");
      Map<String, Object> envelope = object(document.get("envelope"));
      if (document.get("sql") != null && !"sql".equals(envelope.get("workflow"))) {
         throw new IllegalStateException(
            "a typed SQL projection is only valid for workflow=sql, not "
               + envelope.get("workflow"));
      }
      Map<String, Object> bug = optionalObject(document.get("bug"));
      boolean incompleteBug = "bug".equals(envelope.get("workflow")) && bug != null
         && BugAnalysisProjection.REPORT_KIND_INCOMPLETE.equals(string(bug.get("reportKind")));
      validateTarget(envelope, "environment", incompleteBug);
      validateTarget(envelope, "version", incompleteBug);
      if ("log".equals(envelope.get("workflow"))) {
         Map<String, Object> typed = optionalObject(document.get("log"));
         if (typed == null) {
            throw new IllegalStateException(
               "a workflow=log report requires the typed log projection");
         }
         LogProjection projection = LogProjection.fromMap(typed);
         List<String> violations = projection.contractViolations();
         if (!violations.isEmpty()) {
            throw new IllegalStateException(
               "a workflow=log report violates the typed log gate: " + violations);
         }
      }
      if ("bug".equals(envelope.get("workflow"))) {
         Map<String, Object> typed = optionalObject(document.get("bug"));
         if (typed == null) {
            throw new IllegalStateException(
               "a workflow=bug report requires the typed bug projection");
         }
         BugAnalysisProjection projection = BugAnalysisProjection.fromMap(typed);
         List<String> violations = projection.contractViolations();
         if (!violations.isEmpty()) {
            throw new IllegalStateException(
               "a workflow=bug report violates the typed bug contract: " + violations);
         }
      }
      if ("sql".equals(envelope.get("workflow"))) {
         Map<String, Object> typed = optionalObject(document.get("sql"));
         if (typed == null) {
            throw new IllegalStateException(
               "a workflow=sql report requires the typed SQL projection");
         }
         SqlProjection projection = SqlProjection.fromMap(typed);
         List<String> violations = projection.contractViolations();
         if (!violations.isEmpty()) {
            throw new IllegalStateException(
               "a workflow=sql report violates the typed SQL contract: " + violations);
         }
      }
      if (document.get("prompt") != null && !"prompt".equals(envelope.get("workflow"))) {
         throw new IllegalStateException(
            "a typed Prompt projection is only valid for workflow=prompt, not "
               + envelope.get("workflow"));
      }
      if ("prompt".equals(envelope.get("workflow"))) {
         Map<String, Object> typed = optionalObject(document.get("prompt"));
         if (typed == null) {
            throw new IllegalStateException(
               "a workflow=prompt report requires the typed Prompt projection");
         }
         PromptProjection projection = PromptProjection.fromMap(typed);
         List<String> violations = projection.contractViolations();
         if (!violations.isEmpty()) {
            throw new IllegalStateException(
               "a workflow=prompt report violates the typed Prompt contract: " + violations);
         }
      }
      validateLinkage(document, envelope);
   }

   /**
    * Validates the typed linkage index and its relationship to the common envelope. The index is
    * an index only: every mandatory child reference must be a derived evidence ref in this exact
    * envelope, no child report may be replaced by an aggregate projection, and the optional Prompt
    * branch can never be mandatory or supply the mandatory regression reference.
    *
    * <p>Legacy migration note: a {@code workflow=linkage} report persisted before this typed index
    * existed (envelope plus {@code linkageStatus=incomplete} only) is deliberately not readable as
    * a linkage report. It must be regenerated; inventing a child index for it is forbidden.</p>
    */
   private static void validateLinkage(Map<String, Object> document,
                                       Map<String, Object> envelope) {
      Object raw = document.get("linkage");
      boolean linkage = "linkage".equals(envelope.get("workflow"));
      if (raw != null && !linkage) {
         throw new IllegalStateException(
            "a typed linkage projection is only valid for workflow=linkage, not "
               + envelope.get("workflow"));
      }
      if (!linkage) {
         if (document.get("linkageStatus") != null) {
            throw new IllegalStateException(
               "linkageStatus is only valid for workflow=linkage");
         }
         return;
      }
      Map<String, Object> typed = optionalObject(raw);
      if (typed == null) {
         throw new IllegalStateException(
            "a workflow=linkage report requires the typed linkage projection");
      }
      LinkageProjection projection = LinkageProjection.fromMap(typed);
      List<String> violations = projection.contractViolations();
      if (!violations.isEmpty()) {
         throw new IllegalStateException(
            "a workflow=linkage report violates the linkage contract: " + violations);
      }
      if (!projection.linkageStatus().equals(string(document.get("linkageStatus")))) {
         throw new IllegalStateException(
            "the top-level linkageStatus must match the typed linkage projection");
      }
      List<String> derived = new java.util.ArrayList<>();
      Object evidence = envelope.get("evidenceRefs");
      if (evidence instanceof List<?> list) {
         for (Object element : list) {
            if (element instanceof Map<?, ?> row
               && EvidenceRef.ORIGIN_DERIVED.equals(string(row.get("origin")))
               && row.get("ref") instanceof String ref) {
               derived.add(ref);
            }
         }
      }
      for (LinkageProjection.ChildReport child : projection.childReports()) {
         if (child.evidenceRef() != null && !derived.contains(child.evidenceRef())) {
            throw new IllegalStateException(
               "a linkage child reference must be a derived evidence ref in its envelope: "
                  + child.evidenceRef());
         }
      }
   }

   private static void validateWith(String resource, Object value, String label) {
      Object schema = schema(resource);
      var result = CompiledSchema.compile(schema).validate(value);
      if (!result.valid) {
         throw new IllegalStateException(
            label + " violates " + resource + ": " + result.message());
      }
   }

   private static Object schema(String name) {
      String path = "META-INF/karate/test-flow/" + name;
      try (InputStream stream = AnalysisReport.class.getClassLoader()
         .getResourceAsStream(path)) {
         if (stream == null) {
            throw new IllegalStateException("missing schema resource: " + path);
         }
         Object parsed = Json.parseStrict(new String(stream.readAllBytes(),
            java.nio.charset.StandardCharsets.UTF_8));
         if (!(parsed instanceof Map<?, ?>)) {
            throw new IllegalStateException("schema resource is not a JSON object: " + path);
         }
         return parsed;
      } catch (IOException e) {
         throw new UncheckedIOException("cannot read schema resource: " + path, e);
      }
   }

   public static AnalysisReport fromDocument(Map<String, Object> document, String reportDigest) {
      Objects.requireNonNull(document, "document");
      if (!SCHEMA.equals(document.get("schema"))) {
         throw new IllegalStateException(
            "unsupported analysis report schema: " + document.get("schema"));
      }
      validateDocument(document);
      return new AnalysisReport(string(document.get("analysisId")),
         AnalysisEnvelope.fromMap(object(document.get("envelope"))),
         string(document.get("markdownPath")), string(document.get("jsonPath")),
         reportDigest, string(document.get("linkageStatus")),
         optionalObject(document.get("regression")),
         optionalObject(document.get("log")),
         optionalObject(document.get("bug")),
         optionalObject(document.get("sql")),
         optionalObject(document.get("prompt")),
         optionalObject(document.get("linkage")), null);
   }

   /** The typed log projection, or {@code null} for another workflow. */
   public LogProjection log() {
      return logProjection == null ? null : LogProjection.fromMap(logProjection);
   }

   public Map<String, Object> logDocument() {
      return logProjection;
   }

   /** The gated/full report kind, or {@code null} for another workflow. */
   public String reportKind() {
      LogProjection projection = log();
      return projection == null ? null : projection.reportKind();
   }

   public boolean hasCompleteSections() {
      LogProjection projection = log();
      return projection != null && projection.completeSections();
   }

   public java.util.List<String> collectionSuggestions() {
      LogProjection projection = log();
      return projection == null ? java.util.List.of() : projection.collectionSuggestions();
   }

   public java.util.List<String> missingInformation() {
      LogProjection logProjection = log();
      if (logProjection != null) {
         return logProjection.missingInformation();
      }
      SqlProjection sqlProjection = sql();
      return sqlProjection == null ? java.util.List.of()
         : sqlProjection.missingInformation();
   }

   public String rootCauseService() {
      LogProjection projection = log();
      return projection == null ? null : projection.rootCauseService();
   }

   public java.util.List<LogProjection.CallChainNode> failureNodes() {
      LogProjection projection = log();
      return projection == null ? java.util.List.of() : projection.failureNodes();
   }

   /** The typed regression projection, or {@code null} for another workflow. */
   public RegressionProjection regression() {
      return regressionProjection == null ? null
         : RegressionProjection.fromMap(regressionProjection);
   }

   public Map<String, Object> regressionDocument() {
      return regressionProjection;
   }

   public List<RegressionProjection.Row> regressionRows() {
      RegressionProjection projection = regression();
      return projection == null ? List.of() : projection.rows();
   }

   /** The regression row for the exact scenario name, or {@code null}. */
   public RegressionProjection.Row row(String scenario) {
      for (RegressionProjection.Row row : regressionRows()) {
         if (Objects.equals(scenario, row.scenario())) {
            return row;
         }
      }
      return null;
   }

   public List<String> clarificationItems() {
      RegressionProjection projection = regression();
      return projection == null ? List.of() : projection.clarificationItems();
   }

   public HistoricalSearchResult historySearch() {
      RegressionProjection projection = regression();
      return projection == null
         ? HistoricalSearchResult.notPerformed() : projection.historySearch();
   }

   /** The typed Bug projection, or {@code null} for another workflow. */
   public BugAnalysisProjection bug() {
      return bugProjection == null ? null : BugAnalysisProjection.fromMap(bugProjection);
   }

   public Map<String, Object> bugDocument() {
      return bugProjection;
   }

   /** The formal-gated Bug draft id, or {@code null} when no handoff was authorized. */
   public String bugId() {
      BugAnalysisProjection projection = bug();
      return projection == null ? null : projection.bugId();
   }

   /** True only for a complete Bug report carrying exactly the ten fixed sections. */
   public boolean hasTenRequiredSections() {
      BugAnalysisProjection projection = bug();
      return projection != null && projection.hasTenRequiredSections();
   }

   /** The typed static SQL projection, or {@code null} for another workflow. */
   public SqlProjection sql() {
      return sqlProjection == null ? null : SqlProjection.fromMap(sqlProjection);
   }

   public Map<String, Object> sqlDocument() {
      return sqlProjection;
   }

   /** The deterministic static SQL signal kinds for this report, or an empty list. */
   public List<String> signals() {
      SqlProjection projection = sql();
      return projection == null ? List.of() : projection.signalNames();
   }

   /** Evidence-backed optimization suggestions; fewer than three means a partial analysis. */
   public List<String> suggestions() {
      SqlProjection projection = sql();
      return projection == null ? List.of() : projection.suggestions();
   }

   /** Evidence-collection actions (never executed); includes {@code EXPLAIN} when no plan exists. */
   public List<String> collectionActions() {
      SqlProjection projection = sql();
      return projection == null ? List.of() : projection.collectionActions();
   }

   public boolean completeOptimization() {
      SqlProjection projection = sql();
      return projection != null && projection.completeOptimization();
   }

   /** True when the typed SQL report carries the eight fixed sections plus final review. */
   public boolean hasEightRequiredSections() {
      SqlProjection projection = sql();
      return projection != null && projection.hasEightSections();
   }

   /** The typed Prompt stability-test projection, or {@code null} for another workflow. */
   public PromptProjection prompt() {
      return promptProjection == null ? null : PromptProjection.fromMap(promptProjection);
   }

   public Map<String, Object> promptDocument() {
      return promptProjection;
   }

   /** The typed Prompt workflow status, or {@code null} for another workflow. */
   public String status() {
      PromptProjection projection = prompt();
      return projection == null ? null : projection.status();
   }

   /** The proposed Prompt conclusion; always requires human confirmation. */
   public String conclusion() {
      PromptProjection projection = prompt();
      return projection == null ? null : projection.conclusion();
   }

   /** Coverage dimensions not proven by the approved sample matrix. */
   public List<String> missingDimensions() {
      PromptProjection projection = prompt();
      return projection == null ? List.of() : projection.missingDimensions();
   }

   /** True when the typed Prompt report carries the nine fixed sections plus final review. */
   public boolean hasNineRequiredSections() {
      PromptProjection projection = prompt();
      return projection != null && projection.hasNineSections();
   }

   /** The typed linkage index, or {@code null} for another workflow. */
   public LinkageProjection linkage() {
      return linkageProjection == null ? null : LinkageProjection.fromMap(linkageProjection);
   }

   public Map<String, Object> linkageDocument() {
      return linkageProjection;
   }

   /** The fixed mandatory child order carried by a linkage index, or an empty list. */
   public List<String> childWorkflowOrder() {
      LinkageProjection projection = linkage();
      return projection == null ? List.of() : projection.childWorkflowOrder();
   }

   /** The independently readable child report references of a linkage index. */
   public List<LinkageProjection.ChildReport> childReports() {
      LinkageProjection projection = linkage();
      return projection == null ? List.of() : projection.childReports();
   }

   /** The module/risk consistency findings of a linkage index. */
   public List<LinkageProjection.ConsistencyFinding> consistencyFindings() {
      LinkageProjection projection = linkage();
      return projection == null ? List.of() : projection.consistencyFindings();
   }

   /** The independently readable regression child analysis id carried by linkage. */
   public String regressionAnalysisId() {
      LinkageProjection projection = linkage();
      if (projection != null) {
         return projection.regressionAnalysisId();
      }
      return envelope.workflow() == AnalysisKind.REGRESSION ? analysisId : null;
   }

   /**
    * The digest that identifies the regression scope carried by this report. For a standalone
    * regression report this is its own digest; for a linkage index it is the exact committed
    * regression child report digest.
    */
   public String regressionDigest() {
      LinkageProjection projection = linkage();
      if (projection != null) {
         return projection.regressionDigest();
      }
      return envelope.workflow() == AnalysisKind.REGRESSION ? reportDigest : null;
   }

   private static void validateTarget(Map<String, Object> envelope, String name,
                                      boolean allowNull) {
      Object value = envelope.get(name);
      if (value == null) {
         if (!allowNull) {
            throw new IllegalStateException(
               "analysis envelope must record a nonblank " + name);
         }
         return;
      }
      if (!(value instanceof String text) || text.isBlank()) {
         throw new IllegalStateException(
            "analysis envelope " + name + " must be a nonblank string");
      }
   }

   private static String string(Object value) {
      return value instanceof String text ? text : null;
   }

   private static Map<String, Object> object(Object value) {
      if (!(value instanceof Map<?, ?> map)) {
         throw new IllegalStateException("analysis report envelope must be a JSON object");
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }

   private static Map<String, Object> optionalObject(Object value) {
      if (value == null) {
         return null;
      }
      if (!(value instanceof Map<?, ?> map)) {
         throw new IllegalStateException("analysis typed projection must be a JSON object");
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }
}
