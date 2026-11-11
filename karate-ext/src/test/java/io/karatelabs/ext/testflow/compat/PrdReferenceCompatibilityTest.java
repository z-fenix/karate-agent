package io.karatelabs.ext.testflow.compat;

import org.junit.Test;
import static org.junit.Assert.*;

public class PrdReferenceCompatibilityTest {
   private final ReferenceCompatibility compatibility = new ReferenceCompatibility();

   @Test public void happyPathOnlyCannotSatisfyGeneralReferenceMinima() throws Exception {
      assertTrue(compatibility.comparePrd("prd/general").allMatch());
   }

   @Test public void specialtyCoverageAddsToRatherThanReplacesGeneralMethods() throws Exception {
      assertTrue(compatibility.comparePrd("prd/api").allMatch());
   }

   @Test public void unknownPerformanceThresholdRequiresCandidateGapNotInventedSla() throws Exception {
      assertTrue(compatibility.comparePrd("prd/performance").allMatch());
   }

   @Test public void markdownHierarchyIsRootModuleGroupCaseWithDetailsOnlyUnderCase() throws Exception {
      assertTrue(compatibility.comparePrd("prd/xmind-hierarchy").allMatch());
   }
}
