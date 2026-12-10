package io.karatelabs.ext.testflow.design;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic merge contract: base order is untouched, duplicate IDs fail closed, supplement
 * defaults are explicit, analysis rows keep provenance and derived indexes are rebuilt.
 */
public class CaseMergerTest {

   private final CaseMerger merger = new CaseMerger();

   @Test
   public void mergeRejectsDuplicateIdsAndRebuildsFromCanonicalInput() {
      assertThrows(DuplicateCaseException.class,
         () -> merger.merge(DesignFixtures.baseCases(),
            DesignFixtures.supplementWithExistingId()));
      assertThrows(DuplicateCaseException.class,
         () -> merger.merge(DesignFixtures.baseCases(),
            DesignFixtures.supplementWithDuplicateWithin()));
   }

   @Test
   public void mergePreservesBaseOrderAndAppendsSupplementInOrder() {
      MergeResult result =
         merger.merge(DesignFixtures.baseCases(), DesignFixtures.supplementWithNewCases());

      assertEquals(List.of("BASE-001", "CAND-001", "SUP-001", "SUP-C-001"),
         ids(result.cases()));
      assertEquals(result.cases(), result.grouped().cases());
      assertEquals(2, result.grouped().uniqueFormalCount());
      assertEquals(2, result.grouped().uniqueCandidateCount());
      assertEquals(List.of("BASE-001", "SUP-001"),
         result.grouped().view("functional").formalCaseIds());
   }

   @Test
   public void mergeAppliesOnlySpecifiedSupplementDefaults() {
      MergeResult withDefault =
         merger.merge(DesignFixtures.baseCases(), DesignFixtures.supplementWithDefaults());
      assertEquals("none", byId(withDefault.cases(), "SUP-C-001").metadataText("mockPolicy"));

      MergeResult withExisting =
         merger.merge(DesignFixtures.baseCases(),
            DesignFixtures.supplementWithExistingMetadataValue());
      assertEquals("existing-policy",
         byId(withExisting.cases(), "SUP-C-001").metadataText("mockPolicy"));

      IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
         () -> merger.merge(DesignFixtures.baseCases(),
            DesignFixtures.supplementWithUnspecifiedMetadataGap()));
      assertTrue(missing.getMessage(), missing.getMessage().contains("protocol.required"));
   }

   @Test
   public void mergeCombinesAnalysisRowsWithoutLosingValuesOrCorrelation() {
      ObjectNode base = DesignFixtures.normalizedLegacy(11);
      MergeResult result =
         merger.merge(base, DesignFixtures.supplementWithAnalysis());

      assertEquals(5, result.analysis().size());
      assertEquals(result.analysis(), result.grouped().analysis());
      assertEquals("附加列1", result.analysis().get(0).get("column").asText());
      assertEquals("legacy-8", result.analysis().get(0).get("value").asText());

      List<String> valuesAtSameCell = new ArrayList<>();
      for (JsonNode row : result.analysis()) {
         if ("附加列1".equals(row.get("column").asText()) && row.get("row").asInt() == 1
               && row.get("sheet").asText().isEmpty()) {
            valuesAtSameCell.add(row.get("value").asText());
         }
      }
      assertEquals(List.of("legacy-8", "supplement-value"), valuesAtSameCell);

      JsonNode supplementRow = result.analysis().get(4);
      assertEquals("", supplementRow.get("sheet").asText());
      assertEquals(1, supplementRow.get("row").asInt());
      JSONAssert.expectKeys(Set.of("sheet", "row", "column", "value"), supplementRow);
   }

   @Test
   public void exactDuplicateAnalysisRowsAreNotDoubleCounted() {
      MergeResult result = merger.merge(DesignFixtures.normalizedLegacy(10),
         DesignFixtures.supplementWithDuplicateAnalysisRow());

      assertEquals(2, result.analysis().size());
      assertEquals("附加列1", result.analysis().get(0).get("column").asText());
      assertEquals("附加列2", result.analysis().get(1).get("column").asText());
   }

   @Test
   public void mergeRejectsStaleDerivedIndexes() {
      IllegalArgumentException supplement = assertThrows(IllegalArgumentException.class,
         () -> MergeSupplement.fromDocument(DesignFixtures.staleIndexSupplementDocument()));
      assertTrue(supplement.getMessage(), supplement.getMessage().contains("derived index"));

      IllegalArgumentException views = assertThrows(IllegalArgumentException.class,
         () -> MergeSupplement.fromDocument(DesignFixtures.staleIndexViewsDocument()));
      assertTrue(views.getMessage(), views.getMessage().contains("derived index"));

      IllegalArgumentException base = assertThrows(IllegalArgumentException.class,
         () -> merger.merge(DesignFixtures.withStaleIndex(DesignFixtures.normalizedLegacy(10)),
            DesignFixtures.supplementWithNewCases()));
      assertTrue(base.getMessage(), base.getMessage().contains("derived index"));
   }

   @Test
   public void malformedSupplementAndNormalizedBaseFailClosed() {
      IllegalArgumentException supplement = assertThrows(IllegalArgumentException.class,
         () -> merger.merge(DesignFixtures.baseCases(), DesignFixtures.malformedSupplement()));
      assertTrue(supplement.getMessage(),
         supplement.getMessage().contains("expectedResult.required"));

      IllegalArgumentException base = assertThrows(IllegalArgumentException.class,
         () -> merger.merge(DesignFixtures.malformedNormalizedDocument(),
            DesignFixtures.supplementWithNewCases()));
      assertTrue(base.getMessage(), base.getMessage().contains("analysis.value.required"));
   }

   @Test
   public void mergeDoesNotMutateBaseCasesOrExecutionProjection() {
      List<CanonicalCase> base = DesignFixtures.baseCases();
      List<CanonicalCase> snapshot = List.copyOf(base);

      MergeResult result = merger.merge(base, DesignFixtures.supplementWithDefaults());

      assertEquals(snapshot, base);
      for (CanonicalCase original : snapshot) {
         CanonicalCase merged = byId(result.cases(), original.caseId());
         assertEquals(original.caseSet(), merged.caseSet());
         assertEquals(original.executionResult(), merged.executionResult());
         assertEquals(original.metadata(), merged.metadata());
      }
      assertNotNull(result.grouped().view("functional"));
   }

   @Test
   public void repeatedMergeIsDeterministic() {
      ObjectNode base = DesignFixtures.normalizedLegacy(10);

      MergeResult first = merger.merge(base, DesignFixtures.supplementWithAnalysis());
      MergeResult second = merger.merge(base, DesignFixtures.supplementWithAnalysis());

      assertEquals(first, second);
      assertEquals(first.analysis(), second.analysis());
      assertEquals(first.grouped(), second.grouped());
   }

   @Test
   public void malformedSupplementAnalysisCannotHideBehindBaseCollision() {
      ObjectNode base = DesignFixtures.normalizedLegacy(10);

      IllegalArgumentException unknown = assertThrows(IllegalArgumentException.class,
         () -> merger.merge(base,
            DesignFixtures.supplementWithUnknownAnalysisFieldCollision()));
      assertTrue(unknown.getMessage(),
         unknown.getMessage().contains("analysis.unknown-field"));

      IllegalArgumentException textual = assertThrows(IllegalArgumentException.class,
         () -> merger.merge(base,
            DesignFixtures.supplementWithTextualRowCollision()));
      assertTrue(textual.getMessage(),
         textual.getMessage().contains("analysis.row.value"));
   }

   @Test
   public void l0SupplementCannotContributeFormalCases() {
      IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
         () -> merger.merge(DesignFixtures.baseCases(),
            DesignFixtures.supplementWithL0FormalCase()));
      assertTrue(failure.getMessage(),
         failure.getMessage().contains("evidenceLevel.L0.formal.forbidden"));
   }

   @Test
   public void differingBaseAndSupplementEvidenceLevelsAreRejected() {
      IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
         () -> merger.merge(DesignFixtures.baseDocumentWithEvidenceLevel("L2"),
            DesignFixtures.supplementWithEvidenceLevel("L1")));
      assertTrue(failure.getMessage(),
         failure.getMessage().contains("evidenceLevel"));
      assertTrue(failure.getMessage(), failure.getMessage().contains("L2"));
      assertTrue(failure.getMessage(), failure.getMessage().contains("L1"));
   }

   @Test
   public void soleDeclaredEvidenceLevelIsCarriedIntoTheMergedDocument() {
      assertEquals("L1", merger.merge(DesignFixtures.baseCases(),
         DesignFixtures.supplementWithEvidenceLevel("L1")).evidenceLevel());
      assertNull(merger.merge(DesignFixtures.baseCases(),
         DesignFixtures.supplementWithoutEvidenceLevel()).evidenceLevel());
      assertEquals("L2", merger.merge(
         DesignFixtures.baseDocumentWithEvidenceLevel("L2"),
         DesignFixtures.supplementWithoutEvidenceLevel()).evidenceLevel());
      assertEquals("L1", merger.merge(DesignFixtures.normalizedLegacy(10),
         DesignFixtures.supplementWithEvidenceLevel("L1")).evidenceLevel());
   }

   @Test
   public void mixedVersionMergePreservesValidatedLinksAndHonorsTheInputsDeclaredSchemas() {
      ObjectNode base = CanonicalCaseFixtures.oneFormalCase();
      ObjectNode supplement = CanonicalCaseFixtures.document(CanonicalCaseFixtures.candidateCase("SUP-001"));
      ObjectNode metadata = CanonicalCaseFixtures.metadataAt(supplement, 0);
      metadata.putArray("requirementCriteria").add("B");
      metadata.putArray("testPointIds").add("Y");
      metadata.putArray("assertionPlan").add("check B");
      metadata.putArray("traceLinks").addObject().put("requirementCriterion", "B")
         .put("testPointId", "Y").putArray("plannedAssertions").add("check B");
      assertThrows(IllegalArgumentException.class,
         () -> merger.merge(base, MergeSupplement.fromDocument(supplement)));
      supplement.put("schema", CanonicalCaseValidator.SCHEMA);
      MergeResult result = merger.merge(base, MergeSupplement.fromDocument(supplement));
      assertEquals(List.of(new TraceLink("B", "Y", List.of("check B"))),
         TraceLink.forCase(result.grouped().cases().get(1)));
      assertEquals(result.cases().get(1), merger.merge(supplement,
         MergeSupplement.fromDocument(base)).cases().getFirst());
      metadata.putArray("testPointIds").add("Z");
      assertThrows(IllegalArgumentException.class,
         () -> merger.merge(base, MergeSupplement.fromDocument(supplement)));
   }

   @Test
   public void invalidSchemasFailClosed() {
      IllegalArgumentException supplement = assertThrows(IllegalArgumentException.class,
         () -> MergeSupplement.fromDocument(
            DesignFixtures.invalidSchemaSupplementDocument()));
      assertTrue(supplement.getMessage(),
         supplement.getMessage().contains("schema"));

      IllegalArgumentException base = assertThrows(IllegalArgumentException.class,
         () -> merger.merge(DesignFixtures.invalidSchemaBaseDocument(),
            DesignFixtures.supplementWithNewCases()));
      assertTrue(base.getMessage(), base.getMessage().contains("schema"));
   }

   @Test
   public void multiSheetProvenanceSurvivesMerge() {
      ObjectNode base = DesignFixtures.multiSheetLegacyDocument();
      MergeResult result = merger.merge(base,
         DesignFixtures.supplementWithMultiSheetAnalysis());

      List<JsonNode> rows = result.analysis();
      assertEquals(8, rows.size());
      assertEquals(result.analysis(), result.grouped().analysis());
      assertAnalysisRow(rows.get(0), "订单用例", 1, "附加列1", "order-a1");
      assertAnalysisRow(rows.get(1), "订单用例", 1, "附加列2", "order-a2");
      assertAnalysisRow(rows.get(2), "订单用例", 3, "附加列1", "order-b1");
      assertAnalysisRow(rows.get(3), "订单用例", 3, "附加列2", "order-b2");
      assertAnalysisRow(rows.get(4), "候选用例", 1, "附加列1", "cand-c1");
      assertAnalysisRow(rows.get(5), "候选用例", 1, "附加列2", "cand-c2");
      assertAnalysisRow(rows.get(6), "补充", 7, "备注", "补7");
      assertAnalysisRow(rows.get(7), "订单用例", 1, "附加列1", "supplement-order-a1");

      List<String> sameCell = new ArrayList<>();
      for (JsonNode row : rows) {
         if ("订单用例".equals(row.get("sheet").asText())
               && row.get("row").asInt() == 1
               && "附加列1".equals(row.get("column").asText())) {
            sameCell.add(row.get("value").asText());
         }
      }
      assertEquals(List.of("order-a1", "supplement-order-a1"), sameCell);
   }

   private static void assertAnalysisRow(JsonNode row, String sheet, int rowNumber,
                                         String column, String value) {
      assertEquals(sheet, row.get("sheet").asText());
      assertEquals(rowNumber, row.get("row").asInt());
      assertEquals(column, row.get("column").asText());
      assertEquals(value, row.get("value").asText());
      assertEquals(4, row.propertyNames().size());
   }

   private static List<String> ids(List<CanonicalCase> cases) {
      List<String> result = new ArrayList<>();
      for (CanonicalCase value : cases) {
         result.add(value.caseId());
      }
      return result;
   }

   private static CanonicalCase byId(List<CanonicalCase> cases, String caseId) {
      return cases.stream().filter(value -> caseId.equals(value.caseId()))
         .findFirst().orElseThrow();
   }

   /** Local assertion helpers keep Jackson key-set checks explicit and deterministic. */
   private static final class JSONAssert {
      private static void expectKeys(Set<String> expected, JsonNode row) {
         Set<String> actual = new LinkedHashSet<>(row.propertyNames());
         assertEquals(expected, actual);
      }
   }
}
