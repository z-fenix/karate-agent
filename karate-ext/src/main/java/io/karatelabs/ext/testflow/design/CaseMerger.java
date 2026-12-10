package io.karatelabs.ext.testflow.design;

import io.karatelabs.ext.testflow.core.ValidationIssue;
import java.util.ArrayList;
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
 * Deterministic merge of canonical base cases with a supplement.
 *
 * <p>Base order and base source provenance are preserved. A supplement may add new cases and
 * analysis rows but cannot replace an existing case ID, so duplicate IDs fail closed with
 * {@link DuplicateCaseException}. Only explicitly declared supplement defaults are applied, and
 * only where the supplement metadata value is absent. The merged document is validated before its
 * cases are read, and all derived indexes are rebuilt by {@link CaseGrouper} from that validated
 * input; stale derived indexes supplied by a caller are rejected instead of trusted.</p>
 */
public final class CaseMerger {

   private static final CanonicalCaseValidator VALIDATOR = new CanonicalCaseValidator();
   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private final CaseGrouper grouper = new CaseGrouper();

   public MergeResult merge(List<CanonicalCase> base, MergeSupplement supplement) {
      Objects.requireNonNull(base, "base");
      Objects.requireNonNull(supplement, "supplement");
      return mergeInternal(null, base, supplement);
   }

   /**
    * Merge against a canonical or legacy document, validating the base and retaining its
    * top-level {@code analysis[]} rows alongside the supplement rows.
    */
   public MergeResult merge(JsonNode baseDocument, MergeSupplement supplement) {
      Objects.requireNonNull(baseDocument, "baseDocument");
      Objects.requireNonNull(supplement, "supplement");
      MergeSupplement.rejectDerivedIndexes(baseDocument);
      JsonNode canonical = canonicalDocument(baseDocument);
      requireSchema(canonical, "base");
      List<ValidationIssue> issues = VALIDATOR.validate(canonical);
      if (!issues.isEmpty()) {
         throw new IllegalArgumentException("canonical cases violate the contract: "
            + summarize(issues));
      }
      List<CanonicalCase> base = VALIDATOR.read(canonical);
      return mergeInternal(canonical, base, supplement);
   }

   private MergeResult mergeInternal(JsonNode baseDocument, List<CanonicalCase> base,
                                     MergeSupplement supplement) {
      Set<String> ids = new LinkedHashSet<>();
      ArrayNode baseCases = MAPPER.createArrayNode();
      for (CanonicalCase value : base) {
         if (!ids.add(value.caseId())) {
            throw new DuplicateCaseException("duplicate case ID: " + value.caseId());
         }
         baseCases.add(toNode(value));
      }

      ArrayNode supplementCases = MAPPER.createArrayNode();
      for (JsonNode raw : supplement.casesDocument()) {
         if (!raw.isObject()) {
            supplementCases.add(raw.deepCopy());
            continue;
         }
         ObjectNode value = prepareSupplementCase(raw, supplement.metadataDefaults());
         JsonNode idNode = value.get("caseId");
         if (idNode != null && idNode.isTextual() && !idNode.asText().isBlank()
               && !ids.add(idNode.asText())) {
            throw new DuplicateCaseException("duplicate case ID: " + idNode.asText());
         }
         supplementCases.add(value);
      }

      String baseLevel = baseDocument == null ? null
         : textOrNull(baseDocument.get("evidenceLevel"));
      String supplementLevel = supplement.evidenceLevel();
      if (baseLevel != null && supplementLevel != null
            && !baseLevel.equals(supplementLevel)) {
         throw new IllegalArgumentException("base and supplement evidenceLevel disagree: base="
            + baseLevel + ", supplement=" + supplementLevel);
      }
      String evidenceLevel = baseLevel != null ? baseLevel : supplementLevel;

      // Validate the prepared supplement on its own before any analysis dedup/combine.
      ObjectNode supplementDocument = buildDocument(supplementLevel, supplementCases,
         supplement.analysisDocument());
      supplementDocument.put("schema", supplement.schema());
      List<ValidationIssue> supplementIssues = VALIDATOR.validate(supplementDocument);
      if (!supplementIssues.isEmpty()) {
         throw new IllegalArgumentException("merge supplement violates the contract: "
            + summarize(supplementIssues));
      }

      List<JsonNode> analysis = combineAnalysis(
         baseDocument == null ? null : baseDocument.get("analysis"),
         supplementDocument.get("analysis"));

      ArrayNode mergedCases = MAPPER.createArrayNode();
      for (JsonNode value : baseCases) {
         mergedCases.add(value.deepCopy());
      }
      for (JsonNode value : supplementCases) {
         mergedCases.add(value.deepCopy());
      }
      ArrayNode mergedAnalysis = MAPPER.createArrayNode();
      for (JsonNode row : analysis) {
         mergedAnalysis.add(row.deepCopy());
      }
      ObjectNode document = buildDocument(evidenceLevel, mergedCases, mergedAnalysis);
      List<ValidationIssue> issues = VALIDATOR.validate(document);
      if (!issues.isEmpty()) {
         throw new IllegalArgumentException("merged cases violate the contract: "
            + summarize(issues));
      }
      List<CanonicalCase> merged = VALIDATOR.read(document);
      GroupedCases grouped = grouper.group(
         new CaseGrouper.Input(merged, List.of(), document.get("analysis")));
      return new MergeResult(merged, grouped, grouped.analysis(), evidenceLevel);
   }

   private static ObjectNode buildDocument(String evidenceLevel, ArrayNode cases,
                                      JsonNode analysis) {
      ObjectNode document = MAPPER.createObjectNode();
      document.put("schema", CanonicalCaseValidator.SCHEMA);
      if (evidenceLevel != null) {
         document.put("evidenceLevel", evidenceLevel);
      }
      document.set("cases", cases.deepCopy());
      ArrayNode analysisNode = document.putArray("analysis");
      if (analysis != null && analysis.isArray()) {
         for (JsonNode row : analysis) {
            analysisNode.add(row.deepCopy());
         }
      }
      return document;
   }

   private static void requireSchema(JsonNode document, String role) {
      JsonNode schema = document.get("schema");
      if (!CanonicalCaseValidator.supportedSchema(schema)) {
         throw new IllegalArgumentException(role + " schema must be "
            + CanonicalCaseValidator.SCHEMA);
      }
   }

   private static ObjectNode prepareSupplementCase(JsonNode raw,
                                                   Map<String, JsonNode> defaults) {
      ObjectNode value = (ObjectNode) raw.deepCopy();
      JsonNode metadataNode = value.get("metadata");
      ObjectNode metadata;
      if (metadataNode == null || metadataNode.isNull()) {
         metadata = value.putObject("metadata");
      } else if (metadataNode.isObject()) {
         metadata = (ObjectNode) metadataNode;
      } else {
         return value;
      }
      for (Map.Entry<String, JsonNode> entry : defaults.entrySet()) {
         JsonNode current = metadata.get(entry.getKey());
         if (current == null || current.isNull()) {
            metadata.set(entry.getKey(), entry.getValue().deepCopy());
         }
      }
      return value;
   }

   private static List<JsonNode> combineAnalysis(JsonNode baseAnalysis,
                                                 JsonNode supplementAnalysis) {
      Map<String, JsonNode> rows = new LinkedHashMap<>();
      addAnalysisRows(rows, baseAnalysis);
      addAnalysisRows(rows, supplementAnalysis);
      return List.copyOf(rows.values());
   }

   private static void addAnalysisRows(Map<String, JsonNode> rows, JsonNode analysis) {
      if (analysis == null || !analysis.isArray()) {
         return;
      }
      for (JsonNode row : analysis) {
         String key = textOrEmpty(row.get("sheet")) + "\u0000" + textOrEmpty(row.get("row"))
            + "\u0000" + textOrEmpty(row.get("column")) + "\u0000"
            + textOrEmpty(row.get("value"));
         rows.putIfAbsent(key, row.deepCopy());
      }
   }

   private static JsonNode canonicalDocument(JsonNode document) {
      if (isLegacy(document)) {
         return VALIDATOR.normalizeLegacy(document);
      }
      return document;
   }

   private static boolean isLegacy(JsonNode input) {
      return !input.has("cases")
         && (input.has("columns") || input.has("rows") || input.has("sheets"));
   }

   static ObjectNode toNode(CanonicalCase value) {
      ObjectNode node = MAPPER.createObjectNode();
      node.put("caseId", value.caseId());
      node.put("module", value.module());
      node.put("title", value.title());
      node.put("preconditions", value.preconditions());
      node.put("steps", value.steps());
      node.put("expectedResult", value.expectedResult());
      node.put("priority", value.priority());
      node.put("executionResult", value.executionResult());
      node.put("caseSet", value.caseSet());
      if (value.gap() != null) {
         node.put("gap", value.gap());
      }
      node.set("metadata", MAPPER.valueToTree(value.metadata()));
      return node;
   }

   private static String textOrNull(JsonNode node) {
      if (node == null || node.isNull()) {
         return null;
      }
      return node.isTextual() ? node.asText() : node.toString();
   }

   private static String textOrEmpty(JsonNode node) {
      String text = textOrNull(node);
      return text == null ? "" : text;
   }

   private static String summarize(List<ValidationIssue> issues) {
      return issues.stream().map(issue -> issue.code()
            + (issue.path() == null ? "" : " at " + issue.path())
            + ": " + issue.message())
         .collect(Collectors.joining("; "));
   }
}
