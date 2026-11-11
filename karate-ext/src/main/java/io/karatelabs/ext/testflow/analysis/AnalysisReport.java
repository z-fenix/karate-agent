package io.karatelabs.ext.testflow.analysis;

import io.karatelabs.common.Json;
import io.karatelabs.ext.jsonschema.validation.CompiledSchema;
import io.karatelabs.ext.testflow.analysis.regression.HistoricalSearchResult;
import io.karatelabs.ext.testflow.analysis.regression.RegressionProjection;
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
 * Workflow-specific typed projections are added by Tasks 2–7 without changing these fields.</p>
 */
public record AnalysisReport(
   String analysisId,
   AnalysisEnvelope envelope,
   String markdownPath,
   String jsonPath,
   String reportDigest,
   String linkageStatus,
   Map<String, Object> regressionProjection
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
         optionalObject(document.get("regression")));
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
         throw new IllegalStateException("analysis regression projection must be a JSON object");
      }
      Map<String, Object> copy = new LinkedHashMap<>();
      map.forEach((key, item) -> copy.put(String.valueOf(key), item));
      return copy;
   }
}
