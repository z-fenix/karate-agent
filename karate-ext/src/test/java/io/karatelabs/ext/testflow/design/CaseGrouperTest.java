package io.karatelabs.ext.testflow.design;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic grouping contract: primary suites partition cases, reference views only point at
 * existing IDs, and unique totals never count a view as another case.
 */
public class CaseGrouperTest {

   private final CaseGrouper grouper = new CaseGrouper();

   @Test
   public void automationViewsDoNotInflateUniqueCaseCount() {
      GroupedCases grouped =
         grouper.group(DesignFixtures.oneApiCaseInPrimarySmokeAndAutomationViews());

      assertEquals(1, grouped.uniqueFormalCount());
      assertEquals(0, grouped.uniqueCandidateCount());
      assertEquals(List.of("API-001"), grouped.view("api").caseIds());
      assertEquals(List.of("API-001"), grouped.view("ui-e2e-api").caseIds());
      assertEquals(List.of("API-001"), grouped.view("smoke").caseIds());
      assertEquals("critical API path selected for smoke",
         grouped.view("smoke").selectionReasons().get("API-001"));
   }

   @Test
   public void primarySuitesPartitionCasesAndKeepFormalAndCandidateCountsSeparate() {
      GroupedCases grouped = grouper.group(DesignFixtures.primaryPartitionCases());

      assertEquals(5, grouped.uniqueFormalCount());
      assertEquals(1, grouped.uniqueCandidateCount());

      List<String> primaryIds = new ArrayList<>();
      for (GroupedCases.SuiteView view : grouped.views()) {
         if (GroupedCases.PRIMARY.equals(view.kind())) {
            primaryIds.addAll(view.caseIds());
            assertEquals(view.caseIds().size(),
               view.formalCaseIds().size() + view.candidateCaseIds().size());
         }
      }
      assertEquals(6, primaryIds.size());
      assertEquals(6, new HashSet<>(primaryIds).size());

      assertEquals(List.of("FUN-001", "CAND-001"), grouped.view("functional").caseIds());
      assertEquals(List.of("FUN-001"), grouped.view("functional").formalCaseIds());
      assertEquals(List.of("CAND-001"), grouped.view("functional").candidateCaseIds());
      assertEquals(List.of("API-001"), grouped.view("api").caseIds());
      assertEquals(List.of("PERF-001"), grouped.view("performance").caseIds());
      assertEquals(List.of("UI-001"), grouped.view("ui").caseIds());
      assertEquals(List.of("UNC-001"), grouped.view("unclassified").caseIds());
   }

   @Test
   public void automationViewsReferenceOnlyFormalCases() {
      GroupedCases grouped = grouper.group(DesignFixtures.primaryPartitionCases());

      assertEquals(List.of("FUN-001", "UI-001", "UNC-001"),
         grouped.view("ui-e2e").caseIds());
      assertEquals(List.of("API-001"), grouped.view("ui-e2e-api").caseIds());
      assertEquals(List.of("PERF-001"), grouped.view("performance-automation").caseIds());
      assertEquals(List.of(), grouped.view("ui-e2e-api").candidateCaseIds());
   }

   @Test
   public void normalizedLegacyExtrasSurviveGroupingWithExactProvenance() {
      for (int columnCount : List.of(10, 11)) {
         GroupedCases grouped = grouper.group(DesignFixtures.normalizedLegacy(columnCount));

         assertEquals(columnCount + " columns", 1, grouped.uniqueCandidateCount());
         assertEquals(0, grouped.uniqueFormalCount());
         assertEquals(columnCount - 8, grouped.analysis().size());
         for (int index = 0; index < grouped.analysis().size(); index++) {
            JsonNode row = grouped.analysis().get(index);
            assertEquals(Set.of("sheet", "row", "column", "value"),
               new HashSet<>(row.propertyNames()));
            assertEquals("", row.get("sheet").asText());
            assertEquals(1, row.get("row").asInt());
            assertEquals("附加列" + (index + 1), row.get("column").asText());
            assertEquals("legacy-" + (8 + index), row.get("value").asText());
         }
      }
   }

   @Test
   public void dividerAndAnalysisRowsAreNeverCases() {
      GroupedCases grouped = grouper.group(DesignFixtures.dividerLegacyDocument());

      assertEquals(1, grouped.cases().size());
      assertEquals(1, grouped.uniqueCandidateCount());
      assertEquals(2, grouped.analysis().size());

      GroupedCases analysisOnly = grouper.group(DesignFixtures.analysisOnlyDocument());
      assertEquals(0, analysisOnly.cases().size());
      assertEquals(0, analysisOnly.uniqueFormalCount());
      assertEquals(1, analysisOnly.analysis().size());
   }

   @Test
   public void repeatedGroupingIsDeterministic() {
      ObjectNode document = DesignFixtures.normalizedLegacy(11);

      assertEquals(grouper.group(document), grouper.group(document));
      assertEquals(grouper.group(DesignFixtures.primaryPartitionCases()),
         grouper.group(DesignFixtures.primaryPartitionCases()));
      assertEquals(grouper.group(DesignFixtures.oneApiCaseInPrimarySmokeAndAutomationViews()),
         grouper.group(DesignFixtures.oneApiCaseInPrimarySmokeAndAutomationViews()));
   }

   @Test
   public void malformedNormalizedDocumentsFailClosed() {
      IllegalArgumentException malformed = assertThrows(IllegalArgumentException.class,
         () -> grouper.group(DesignFixtures.malformedNormalizedDocument()));
      assertTrue(malformed.getMessage(), malformed.getMessage().contains("analysis.value.required"));

      IllegalArgumentException formal = assertThrows(IllegalArgumentException.class,
         () -> grouper.group(DesignFixtures.invalidNormalizedFormalDocument()));
      assertTrue(formal.getMessage(), formal.getMessage().contains("canonical cases violate"));

      IllegalArgumentException stale = assertThrows(IllegalArgumentException.class,
         () -> grouper.group(DesignFixtures.withStaleIndex(DesignFixtures.normalizedLegacy(10))));
      assertTrue(stale.getMessage(), stale.getMessage().contains("derived index"));
   }

   @Test
   public void duplicateCaseIdsInGroupingInputAreRejected() {
      CanonicalCase first = DesignFixtures.formalCase("DUP-001", DesignFixtures.MODULE_ORDER,
         "functional", "TP-GEN-MAIN");
      CanonicalCase second = DesignFixtures.formalCase("DUP-001", DesignFixtures.MODULE_ORDER,
         "api", "TP-API-SUCCESS");

      assertThrows(DuplicateCaseException.class, () -> grouper.group(List.of(first, second)));
   }

   @Test
   public void suiteReferencesMustResolveToExistingCases() {
      CanonicalCase existing = DesignFixtures.formalCase("API-001", DesignFixtures.MODULE_USER,
         "api", "TP-API-SUCCESS");
      CaseGrouper.Input input = new CaseGrouper.Input(List.of(existing),
         List.of(new CaseGrouper.SuiteReference("smoke", List.of("MISSING-001"), Map.of())));

      IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
         () -> grouper.group(input));
      assertTrue(failure.getMessage(), failure.getMessage().contains("MISSING-001"));
   }

   @Test
   public void multiSheetLegacyProvenanceSurvivesGrouping() {
      GroupedCases grouped = grouper.group(DesignFixtures.multiSheetLegacyDocument());

      assertEquals(3, grouped.uniqueCandidateCount());
      assertEquals(0, grouped.uniqueFormalCount());
      List<JsonNode> rows = grouped.analysis();
      assertEquals(6, rows.size());
      assertAnalysisRow(rows.get(0), "订单用例", 1, "附加列1", "order-a1");
      assertAnalysisRow(rows.get(1), "订单用例", 1, "附加列2", "order-a2");
      assertAnalysisRow(rows.get(2), "订单用例", 3, "附加列1", "order-b1");
      assertAnalysisRow(rows.get(3), "订单用例", 3, "附加列2", "order-b2");
      assertAnalysisRow(rows.get(4), "候选用例", 1, "附加列1", "cand-c1");
      assertAnalysisRow(rows.get(5), "候选用例", 1, "附加列2", "cand-c2");
      for (JsonNode row : rows) {
         assertFalse("divider row leaked into analysis",
            "订单用例".equals(row.get("sheet").asText()) && row.get("row").asInt() == 2);
      }
   }

   @Test
   public void canonicalListAndInputAnalysisAreValidatedBeforeGrouping() {
      IllegalArgumentException invalidCaseSet = assertThrows(IllegalArgumentException.class,
         () -> grouper.group(List.of(DesignFixtures.invalidCaseSetCase())));
      assertTrue(invalidCaseSet.getMessage(),
         invalidCaseSet.getMessage().contains("caseSet.value"));

      IllegalArgumentException malformedAnalysis = assertThrows(IllegalArgumentException.class,
         () -> grouper.group(DesignFixtures.groupingInputWithMalformedAnalysis()));
      assertTrue(malformedAnalysis.getMessage(),
         malformedAnalysis.getMessage().contains("analysis.unknown-field"));
   }

   @Test
   public void duplicateIdsInsideSuiteReferenceAreRejected() {
      CanonicalCase api = DesignFixtures.formalCase("API-001", DesignFixtures.MODULE_USER,
         "api", "TP-API-SUCCESS");
      CaseGrouper.SuiteReference reference = new CaseGrouper.SuiteReference("smoke",
         List.of("API-001", "API-001"), Map.of());

      IllegalArgumentException failure = assertThrows(IllegalArgumentException.class,
         () -> grouper.group(new CaseGrouper.Input(List.of(api), List.of(reference))));
      assertTrue(failure.getMessage(), failure.getMessage().contains("duplicate"));
   }

   @Test
   public void automationEligibleCandidateStaysOutOfAutomationViews() {
      GroupedCases grouped = grouper.group(DesignFixtures.automationEligibleCandidateInput());

      assertEquals(0, grouped.uniqueFormalCount());
      assertEquals(1, grouped.uniqueCandidateCount());
      assertEquals(List.of("CAND-AUTO-001"), grouped.view("functional").caseIds());
      assertFalse(grouped.viewNames().contains("ui-e2e"));
      assertFalse(grouped.viewNames().contains("ui-e2e-api"));
      assertThrows(IllegalArgumentException.class, () -> grouped.view("ui-e2e"));
   }

   private static void assertAnalysisRow(JsonNode row, String sheet, int rowNumber,
                                         String column, String value) {
      assertEquals(sheet, row.get("sheet").asText());
      assertEquals(rowNumber, row.get("row").asInt());
      assertEquals(column, row.get("column").asText());
      assertEquals(value, row.get("value").asText());
      assertEquals(4, row.propertyNames().size());
   }

   @Test
   public void unknownViewsFailClosed() {
      GroupedCases grouped = grouper.group(DesignFixtures.primaryPartitionCases());
      assertThrows(IllegalArgumentException.class, () -> grouped.view("not-a-view"));
   }
}
