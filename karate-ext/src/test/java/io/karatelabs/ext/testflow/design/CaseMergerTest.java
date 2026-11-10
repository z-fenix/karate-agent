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
