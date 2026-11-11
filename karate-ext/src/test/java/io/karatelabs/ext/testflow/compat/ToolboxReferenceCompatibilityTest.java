package io.karatelabs.ext.testflow.compat;

import org.junit.Test;

import static org.junit.Assert.*;

/** Reports come from real offline workflows, not template-label assertions. */
public class ToolboxReferenceCompatibilityTest {

   private final ReferenceCompatibility compatibility = new ReferenceCompatibility();

   @Test public void toolboxTemplateValuesCannotBecomeCurrentEvidence() throws Exception {
      CompatibilityResult result = compatibility.analyzeToolboxFixture("toolbox/linkage-payment");
      assertFalse(result.currentFacts().contains("abc123"));
      assertFalse(result.currentFacts().contains("sample-table-volume"));
      assertFalse("fact projection must not be vacuously empty", result.currentFacts().isEmpty());
      assertTrue(result.fixtureInputs().stream().allMatch(CompatibilityResult.FixtureRef::fixture));
      assertTrue(result.toString(), result.allMatch());
   }

   @Test public void regressionKeepsSevenColumnsHistoricalSearchAndRiskRationale() throws Exception {
      check("regression");
   }

   @Test public void logKeepsElevenSectionsAndOriginalSignals() throws Exception {
      check("log");
   }

   @Test public void externalBugAnalysisCannotAllocateProductBugOrAssertRootCause() throws Exception {
      check("bug");
   }

   @Test public void sqlRemainsPartialWithoutRealVolumeDdlOrExplain() throws Exception {
      check("sql");
   }

   @Test public void standalonePromptProducesPlanNotFakeIndependentRuns() throws Exception {
      check("prompt");
   }

   @Test public void oneSignalLogOnlyProducesMissingEvidenceChecklist() throws Exception {
      check("log-missing");
   }

   @Test public void missingExpectedResultBugCannotProduceFullReport() throws Exception {
      check("bug-missing");
   }

   @Test public void sqlWithoutPlanCannotClaimCompleteOptimization() throws Exception {
      check("sql-missing");
   }

   @Test public void missingPromptCannotClaimPass() throws Exception {
      check("prompt-missing");
   }

   @Test public void missingSqlKeepsLinkageIncompleteWithoutSkippingOtherChildren() throws Exception {
      check("linkage-missing");
   }

   private void check(String fixture) throws Exception {
      CompatibilityResult result = compatibility.analyzeToolboxFixture("toolbox/" + fixture);
      assertTrue(result.toString(), result.allMatch());
      assertTrue(result.fixtureInputs().stream().allMatch(CompatibilityResult.FixtureRef::fixture));
   }
}
