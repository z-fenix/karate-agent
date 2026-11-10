package io.karatelabs.ext.testflow.design;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;

/**
 * Deterministic supplement for {@link CaseMerger}.
 *
 * <p>The supplement is a canonical or normalized Jackson document. It may contain new cases and
 * analysis rows but it can never replace a base case: reusing a base ID fails with
 * {@link DuplicateCaseException}. Only defaults explicitly declared through
 * {@link #withMetadataDefault(String, Object)} are applied, and only to supplement cases whose
 * metadata value is absent or null; an existing value is never overwritten.</p>
 *
 * <p>A supplement must not carry derived indexes (counts, groups or views). Those are rebuilt from
 * validated merged canonical input; trusting a stale snapshot would let a caller inflate or
 * corrupt totals.</p>
 */
public final class MergeSupplement {

   /** Fields that represent derived indexes and must never be supplied as merge input. */
   public static final Set<String> DERIVED_INDEX_KEYS = Set.of(
      "views", "groups", "grouped", "groupedCases", "uniqueFormalCount",
      "uniqueCandidateCount", "counts", "caseIndex", "caseIndexes", "index", "indexes");

   private static final Set<String> ALLOWED_TOP_LEVEL = Set.of(
      "schema", "evidenceLevel", "cases", "analysis");

   private static final JsonMapper MAPPER = JsonMapper.builder().build();

   private final ArrayNode cases;
   private final ArrayNode analysis;
   private final Map<String, JsonNode> metadataDefaults;

   private MergeSupplement(ArrayNode cases, ArrayNode analysis,
                           Map<String, JsonNode> metadataDefaults) {
      this.cases = cases;
      this.analysis = analysis;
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
      return new MergeSupplement(casesCopy, analysisCopy,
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
      return new MergeSupplement(cases.deepCopy(), analysis.deepCopy(),
         Collections.unmodifiableMap(copy));
   }

   ArrayNode casesDocument() {
      return cases.deepCopy();
   }

   ArrayNode analysisDocument() {
      return analysis.deepCopy();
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
