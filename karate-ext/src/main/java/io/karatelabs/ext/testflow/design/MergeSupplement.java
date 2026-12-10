package io.karatelabs.ext.testflow.design;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

/**
 * Deterministic supplement for {@link CaseMerger}.
 *
 * <p>The supplement is a canonical or normalized Jackson document with the exact canonical
 * schema. It may contain new cases and analysis rows but it can never replace a base case: reusing
 * a base ID fails with {@link DuplicateCaseException}. Only defaults explicitly declared through
 * {@link #withMetadataDefault(String, Object)} are applied, and only to supplement cases whose
 * metadata value is absent or null; an existing value is never overwritten.</p>
 *
 * <p>A supplement must not carry derived indexes (counts, groups or views). Those are rebuilt from
 * validated merged canonical input; trusting a stale snapshot would let a caller inflate or
 * corrupt totals. Its declared {@code evidenceLevel}, if present, is validated and carried into
 * the merged document when the base does not declare one.</p>
 */
public final class MergeSupplement {

   /** Fields that represent derived indexes and must never be supplied as merge input. */
   public static final Set<String> DERIVED_INDEX_KEYS = Set.of(
      "views", "groups", "grouped", "groupedCases", "uniqueFormalCount",
      "uniqueCandidateCount", "counts", "caseIndex", "caseIndexes", "index", "indexes");

   private static final Set<String> ALLOWED_TOP_LEVEL = Set.of(
      "schema", "evidenceLevel", "cases", "analysis");

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private final String schema;
   private final ArrayNode cases;
   private final ArrayNode analysis;
   private final String evidenceLevel;
   private final Map<String, JsonNode> metadataDefaults;

   private MergeSupplement(String schema, ArrayNode cases, ArrayNode analysis, String evidenceLevel,
                           Map<String, JsonNode> metadataDefaults) {
      this.schema = schema;
      this.cases = cases;
      this.analysis = analysis;
      this.evidenceLevel = evidenceLevel;
      this.metadataDefaults = metadataDefaults;
   }

   public static MergeSupplement fromDocument(JsonNode document) {
      rejectDerivedIndexes(document);
      if (document == null || !document.isObject()) {
         throw new IllegalArgumentException("merge supplement must be a JSON object");
      }
      for (String field : document.propertyNames()) {
         if (!ALLOWED_TOP_LEVEL.contains(field)) {
            throw new IllegalArgumentException(
               "merge supplement has unsupported field: " + field);
         }
      }
      JsonNode schema = document.get("schema");
      if (!CanonicalCaseValidator.supportedSchema(schema)) {
         throw new IllegalArgumentException("merge supplement schema must be "
            + CanonicalCaseValidator.SCHEMA);
      }
      JsonNode levelNode = document.get("evidenceLevel");
      String level = null;
      if (levelNode != null && !levelNode.isNull()) {
         if (!levelNode.isTextual()
               || !CanonicalCaseValidator.EVIDENCE_LEVELS.contains(levelNode.asText())) {
            throw new IllegalArgumentException("merge supplement evidenceLevel must be one of "
               + CanonicalCaseValidator.EVIDENCE_LEVELS);
         }
         level = levelNode.asText();
      }
      JsonNode casesNode = document.get("cases");
      if (casesNode == null || !casesNode.isArray()) {
         throw new IllegalArgumentException("merge supplement requires a cases array");
      }
      ArrayNode casesCopy = MAPPER.createArrayNode();
      for (JsonNode value : casesNode) {
         casesCopy.add(value.deepCopy());
      }
      ArrayNode analysisCopy = MAPPER.createArrayNode();
      JsonNode analysisNode = document.get("analysis");
      if (analysisNode != null) {
         if (!analysisNode.isArray()) {
            throw new IllegalArgumentException("merge supplement analysis must be an array");
         }
         for (JsonNode row : analysisNode) {
            analysisCopy.add(row.deepCopy());
         }
      }
      return new MergeSupplement(schema.asText(), casesCopy, analysisCopy, level,
         Collections.emptyMap());
   }

   /** Declare a fallback for a missing supplement metadata value; never a replacement. */
   public MergeSupplement withMetadataDefault(String key, Object value) {
      Objects.requireNonNull(key, "key");
      Objects.requireNonNull(value, "value");
      if (!CanonicalCaseValidator.METADATA_KEYS.contains(key)) {
         throw new IllegalArgumentException("unknown metadata default: " + key);
      }
      Map<String, JsonNode> copy = new LinkedHashMap<>(metadataDefaults);
      copy.put(key, MAPPER.valueToTree(value));
      return new MergeSupplement(schema, cases.deepCopy(), analysis.deepCopy(), evidenceLevel,
         Collections.unmodifiableMap(copy));
   }

   String schema() {
      return schema;
   }

   ArrayNode casesDocument() {
      return cases.deepCopy();
   }

   ArrayNode analysisDocument() {
      return analysis.deepCopy();
   }

   String evidenceLevel() {
      return evidenceLevel;
   }

   Map<String, JsonNode> metadataDefaults() {
      return metadataDefaults;
   }

   static void rejectDerivedIndexes(JsonNode document) {
      if (document == null || !document.isObject()) {
         return;
      }
      for (String field : document.propertyNames()) {
         if (DERIVED_INDEX_KEYS.contains(field)) {
            throw new IllegalArgumentException("stale derived index \"" + field
               + "\" must be rebuilt from canonical input");
         }
      }
   }
}
