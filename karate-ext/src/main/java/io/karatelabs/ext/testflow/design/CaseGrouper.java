package io.karatelabs.ext.testflow.design;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Deterministic grouping of canonical cases into primary suites, automation reference views and
 * explicit suite references.
 *
 * <p>Primary suites partition unique verification targets and therefore contain every canonical
 * case exactly once. Automation views and smoke/regression suites only reference existing IDs.
 * Every count is by unique case ID, and formal and candidate totals stay separate.</p>
 *
 * <p>The {@code JsonNode} overload accepts a canonical document or a raw legacy table, validates
 * the normalized result before grouping, and retains the top-level {@code analysis[]} projection.
 * Raw {@link CanonicalCaseValidator#normalizeLegacy(JsonNode)} output is not automatically valid;
 * this method fails closed until the normalized document passes validation.</p>
 */
public final class CaseGrouper {

   private static final CanonicalCaseValidator VALIDATOR = new CanonicalCaseValidator();
   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private static final List<String> PRIMARY_VIEWS = List.of(
      "functional", "api", "performance", "ui", "unclassified");
   private static final List<String> AUTOMATION_VIEWS = List.of(
      "ui-e2e", "ui-e2e-api", "performance-automation");
   private static final Set<String> RESERVED_VIEW_NAMES = reservedNames();

   public GroupedCases group(List<CanonicalCase> cases) {
      return group(new Input(cases, List.of()));
   }

   public GroupedCases group(List<CanonicalCase> cases, List<SuiteReference> suites) {
      return group(new Input(cases, suites));
   }

   public GroupedCases group(Input input) {
      Objects.requireNonNull(input, "input");
      List<JsonNode> analysis = analysisRows(input.analysis());
      validateCases(input.cases(), analysis);
      return build(input.cases(), input.suites(), analysis);
   }

   /**
    * Validate a canonical or legacy document and group its cases while retaining analysis rows.
    * Any contract violation fails closed; no partially trusted subset is grouped.
    */
   public GroupedCases group(JsonNode document) {
      Objects.requireNonNull(document, "document");
      MergeSupplement.rejectDerivedIndexes(document);
      JsonNode canonical = canonicalDocument(document);
      List<ValidationIssue> issues = VALIDATOR.validate(canonical);
      if (!issues.isEmpty()) {
         throw new IllegalArgumentException("canonical cases violate the contract: "
            + summarize(issues));
      }
      List<CanonicalCase> cases = VALIDATOR.read(canonical);
      return build(cases, List.of(), analysisRows(canonical.get("analysis")));
   }

   private JsonNode canonicalDocument(JsonNode document) {
      if (isLegacy(document)) {
         return VALIDATOR.normalizeLegacy(document);
      }
      return document;
   }

   /**
    * The List/Input APIs have no document to validate, so serialize through the same canonical
    * contract used for persistence. This closes bypasses such as an invalid {@code caseSet} or a
    * malformed {@code Input.analysis} row reaching view/accounting logic.
    */
   private void validateCases(List<CanonicalCase> cases, List<JsonNode> analysis) {
      Set<String> ids = new LinkedHashSet<>();
      for (CanonicalCase value : cases) {
         if (!ids.add(value.caseId())) {
            throw new DuplicateCaseException("duplicate case ID: " + value.caseId());
         }
      }
      ObjectNode document = MAPPER.createObjectNode();
      document.put("schema", CanonicalCaseValidator.SCHEMA);
      ArrayNode caseArray = document.putArray("cases");
      for (CanonicalCase value : cases) {
         caseArray.add(CaseMerger.toNode(value));
      }
      ArrayNode analysisArray = document.putArray("analysis");
      for (JsonNode row : analysis) {
         analysisArray.add(row.deepCopy());
      }
      List<ValidationIssue> issues = VALIDATOR.validate(document);
      if (!issues.isEmpty()) {
         throw new IllegalArgumentException("canonical cases violate the contract: "
            + summarize(issues));
      }
   }

   private GroupedCases build(List<CanonicalCase> cases, List<SuiteReference> suites,
                              List<JsonNode> analysis) {
      List<CanonicalCase> ordered = List.copyOf(cases);
      Map<String, CanonicalCase> byId = new LinkedHashMap<>();
      for (CanonicalCase value : ordered) {
         if (byId.putIfAbsent(value.caseId(), value) != null) {
            throw new DuplicateCaseException("duplicate case ID: " + value.caseId());
         }
      }

      List<GroupedCases.SuiteView> views = new ArrayList<>();

      Map<String, List<String>> primary = new LinkedHashMap<>();
      for (String name : PRIMARY_VIEWS) {
         primary.put(name, new ArrayList<>());
      }
      for (CanonicalCase value : ordered) {
         primary.get(primaryView(value)).add(value.caseId());
      }
      for (String name : PRIMARY_VIEWS) {
         views.add(view(name, GroupedCases.PRIMARY, primary.get(name), byId,
            Collections.emptyMap()));
      }

      Map<String, List<String>> automation = new LinkedHashMap<>();
      Map<String, Map<String, String>> automationReasons = new LinkedHashMap<>();
      for (String name : AUTOMATION_VIEWS) {
         automation.put(name, new ArrayList<>());
         automationReasons.put(name, new LinkedHashMap<>());
      }
      for (CanonicalCase value : ordered) {
         if (!value.formal()) {
            continue;
         }
         Map<String, Object> metadata = value.metadataMap("automation");
         if (!"yes".equals(text(metadata.get("candidate")))) {
            continue;
         }
         String name = automationView(text(metadata.get("layer")));
         if (name == null) {
            continue;
         }
         automation.get(name).add(value.caseId());
         String reason = text(metadata.get("reason"));
         if (reason != null && !reason.isBlank()) {
            automationReasons.get(name).put(value.caseId(), reason);
         }
      }
      for (String name : AUTOMATION_VIEWS) {
         if (!automation.get(name).isEmpty()) {
            views.add(view(name, GroupedCases.AUTOMATION, automation.get(name), byId,
               automationReasons.get(name)));
         }
      }

      Set<String> suiteNames = new LinkedHashSet<>();
      for (SuiteReference reference : suites) {
         Objects.requireNonNull(reference, "suite reference");
         if (!suiteNames.add(reference.name())) {
            throw new IllegalArgumentException(
               "duplicate suite view: " + reference.name());
         }
         if (RESERVED_VIEW_NAMES.contains(reference.name())) {
            throw new IllegalArgumentException(
               "suite view name is reserved: " + reference.name());
         }
         Set<String> ids = new LinkedHashSet<>();
         for (String caseId : reference.caseIds()) {
            if (!ids.add(caseId)) {
               throw new IllegalArgumentException("suite view " + reference.name()
                  + " contains duplicate case ID: " + caseId);
            }
            if (!byId.containsKey(caseId)) {
               throw new IllegalArgumentException("suite view " + reference.name()
                  + " references unknown case ID: " + caseId);
            }
         }
         for (String caseId : reference.selectionReasons().keySet()) {
            if (!ids.contains(caseId)) {
               throw new IllegalArgumentException("suite view " + reference.name()
                  + " gives a reason for unselected case ID: " + caseId);
            }
         }
         views.add(view(reference.name(), GroupedCases.SUITE, List.copyOf(ids), byId,
            reference.selectionReasons()));
      }

      return new GroupedCases(ordered, views, analysis);
   }

   private GroupedCases.SuiteView view(String name, String kind, List<String> ids,
                                       Map<String, CanonicalCase> byId,
                                       Map<String, String> reasons) {
      List<String> formal = new ArrayList<>();
      List<String> candidate = new ArrayList<>();
      for (String caseId : ids) {
         CanonicalCase value = byId.get(caseId);
         if (value.formal()) {
            formal.add(caseId);
         } else if (value.candidate()) {
            candidate.add(caseId);
         }
      }
      return new GroupedCases.SuiteView(name, kind, ids, formal, candidate, reasons);
   }

   private static String primaryView(CanonicalCase value) {
      String caseType = value.metadataText("caseType");
      return PRIMARY_VIEWS.contains(caseType) ? caseType : "unclassified";
   }

   private static String automationView(String layer) {
      if ("ui".equals(layer)) {
         return "ui-e2e";
      }
      if ("api".equals(layer)) {
         return "ui-e2e-api";
      }
      if ("performance".equals(layer)) {
         return "performance-automation";
      }
      return null;
   }

   private static List<JsonNode> analysisRows(JsonNode analysis) {
      if (analysis == null || !analysis.isArray()) {
         return List.of();
      }
      List<JsonNode> rows = new ArrayList<>();
      for (JsonNode row : analysis) {
         rows.add(row.deepCopy());
      }
      return List.copyOf(rows);
   }

   private static String text(Object value) {
      return value instanceof String text ? text : null;
   }

   private static boolean isLegacy(JsonNode input) {
      return !input.has("cases")
         && (input.has("columns") || input.has("rows") || input.has("sheets"));
   }

   private static Set<String> reservedNames() {
      Set<String> names = new LinkedHashSet<>(PRIMARY_VIEWS);
      names.addAll(AUTOMATION_VIEWS);
      return Collections.unmodifiableSet(names);
   }

   private static String summarize(List<ValidationIssue> issues) {
      return issues.stream().map(issue -> issue.code()
            + (issue.path() == null ? "" : " at " + issue.path())
            + ": " + issue.message())
         .collect(Collectors.joining("; "));
   }

   /**
    * A canonical case list plus explicit smoke/regression suite references and optional analysis
    * rows. This keeps the required {@code group(List<CanonicalCase>)} signature while letting
    * callers declare selection reasons without inventing case metadata keys.
    */
   public record Input(List<CanonicalCase> cases, List<SuiteReference> suites,
                       JsonNode analysis) {

      public Input {
         cases = List.copyOf(cases);
         suites = List.copyOf(suites);
         analysis = analysis == null ? MAPPER.createArrayNode() : analysis.deepCopy();
      }

      public Input(List<CanonicalCase> cases, List<SuiteReference> suites) {
         this(cases, suites, null);
      }
   }

   /** References existing case IDs with a deterministic reason per selected ID. */
   public record SuiteReference(String name, List<String> caseIds,
                                Map<String, String> selectionReasons) {

      public SuiteReference {
         name = Objects.requireNonNull(name, "name");
         if (name.isBlank()) {
            throw new IllegalArgumentException("suite view name must not be blank");
         }
         caseIds = List.copyOf(caseIds);
         selectionReasons = Collections.unmodifiableMap(
            new LinkedHashMap<>(selectionReasons));
      }
   }
}
