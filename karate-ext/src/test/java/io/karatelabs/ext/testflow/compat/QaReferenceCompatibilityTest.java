package io.karatelabs.ext.testflow.compat;

import io.karatelabs.ext.testflow.clarification.ClarificationValidator;
import java.util.*;
import org.junit.Test;
import static org.junit.Assert.*;

public class QaReferenceCompatibilityTest {
   private final ReferenceCompatibility compatibility = new ReferenceCompatibility();

   @Test public void zeroQuestionCompatibilityUsesCorrectedDropdownExpectation() throws Exception {
      CompatibilityResult result = compatibility.compareClarification("qa/zero-questions");
      assertTrue(result.toString(), result.matches("schema", "sheet-names", "headers", "answers", "zip-crc", "dropdown-ranges", "rows", "styles"));
      assertEquals("E5:E4/F5:F4 omitted intentionally", result.intentionalDifference("dropdown-ranges"));
   }

   @Test public void smallAndLargeReportsPreserveRowsAnswersStylesAndDropdowns() throws Exception {
      for (String name : List.of("small", "large")) {
         CompatibilityResult result = compatibility.compareClarification("qa/" + name);
         assertTrue(result.toString(), result.allMatch());
      }
   }

   @Test public void changedWorkbookHeaderIsARealSemanticMismatch() throws Exception {
      CompatibilityResult result = compatibility.compareClarification("qa/small", path ->
         ReferenceCompatibility.replaceZipText(path, "xl/worksheets/sheet1.xml", "问题 ID", "错误 ID"));
      assertFalse("changed production workbook must not match", result.matches("headers"));
      assertTrue(result.toString(), result.matches("sheet-names", "answers", "rows"));
      assertFalse(result.matches("unknown-check"));
   }

   @Test public void schemaRejectsExtraFieldsAndUnconfirmedP0CannotClose() {
      Map<String,Object> input = ReferenceCompatibility.payload("qa/small");
      input.put("unexpected", "fixture injection");
      assertTrue(new ClarificationValidator().validate(input).stream()
         .anyMatch(issue -> issue.code().equals("contract.top-level-keys")));
      input = ReferenceCompatibility.payload("qa/small");
      ReferenceCompatibility.object(input.get("report_meta")).put("unexpected", "extra");
      assertTrue(new ClarificationValidator().validate(input).stream()
         .anyMatch(issue -> issue.code().equals("contract.additional-properties")));
      input = ReferenceCompatibility.payload("qa/small");
      ReferenceCompatibility.object(input.get("admission")).put("has_p0_blocking", false);
      assertTrue(new ClarificationValidator().validate(input).stream()
         .anyMatch(issue -> issue.code().equals("admission.has-p0-blocking.inconsistent")));
   }

   @Test public void legacyColumnsPreserveTheEightValuesAndAllExtras() throws Exception {
      assertCaseFixture("legacy-10");
      assertCaseFixture("legacy-11");
   }

   @Test public void groupingCountsUniqueCasesWithoutAddingAutomationViews() throws Exception {
      assertCaseFixture("grouping");
   }

   @Test public void mergePreservesOrderRejectsDuplicatesAndRebuildsIndices() throws Exception {
      assertCaseFixture("merge");
   }

   @Test public void mindmapsPreserveSemanticNodesAndAutomationMetadata() throws Exception {
      assertCaseFixture("mind-map");
   }

   private void assertCaseFixture(String name) throws Exception {
      CompatibilityResult result = compatibility.compareCases("qa/" + name);
      assertTrue(result.toString(), result.allMatch());
   }

   @Test public void sourceIndexPreservesHashesLinesAndExportedPencilInventory() throws Exception {
      CompatibilityResult result = compatibility.compareSourceAndPencil();
      assertTrue(result.toString(), result.allMatch());
   }

   @Test public void sourceAttachmentDigestAndCrcTamperingFailClosed() throws Exception {
      compatibility.verifySourceIntegrityDiscrimination();
   }

   @Test public void browserStateIsNotAnExecutionResultAndNamesNeverOverwrite() throws Exception {
      compatibility.verifyDisplayAndImportCorrections();
   }

   @Test public void intentionalDifferencesAreNineExplicitScopedCorrections() {
      Map<String,Object> differences = ReferenceCompatibility.fixture("expected-differences");
      assertEquals(Set.of("schema-additional-properties", "dropdown-ranges", "safe-filenames", "legacy-normalizer", "filled-xlsx-import", "missing-final-assets", "stale-doc-paths", "browser-display-state", "xmind-uuid"), differences.keySet());
      for (Object entry : differences.values()) {
         Map<String,Object> row = ReferenceCompatibility.object(entry);
         assertNotNull(row.get("reference"));
         assertNotNull(row.get("correction"));
         assertNotNull(row.get("verification"));
         assertNotNull(row.get("status"));
      }
   }
}
