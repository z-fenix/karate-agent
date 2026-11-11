package io.karatelabs.ext.testflow.analysis.bug;

import java.util.List;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Deterministic historical-Bug similarity exactly as §9.10.3 defines it:
 * high = two symptom tags + two overlapping modules + the same log signature;
 * medium = one symptom tag + one common module; low = module overlap only.
 */
public class HistoricalSimilarityScorerTest {

   private final HistoricalSimilarityScorer scorer = new HistoricalSimilarityScorer();

   @Test
   public void highRequiresTwoTagsTwoModulesAndTheSameSignature() {
      Similarity similarity = scorer.score(BugAnalysisFixtures.current(),
         BugAnalysisFixtures.twoTagsTwoModulesSameSignature());

      assertEquals(Similarity.HIGH, similarity.level());
      assertTrue(similarity.symptomOverlap() >= 2);
      assertTrue(similarity.moduleOverlap() >= 2);
      assertTrue(similarity.sameLogSignature());
      assertTrue(similarity.matchedSymptoms().containsAll(List.of("超时", "500")));
      assertTrue(similarity.matchedModules().containsAll(List.of("支付", "订单")));
   }

   @Test
   public void twoTagsAndTwoModulesWithoutTheSameSignatureFallBackToMedium() {
      Similarity similarity = scorer.score(BugAnalysisFixtures.current(),
         BugAnalysisFixtures.twoTagsTwoModulesDifferentSignature());

      assertEquals(Similarity.MEDIUM, similarity.level());
      assertFalse(similarity.sameLogSignature());
   }

   @Test
   public void mediumRequiresAtLeastOneTagAndOneOverlappingModule() {
      assertEquals(Similarity.MEDIUM, scorer.score(BugAnalysisFixtures.current(),
         BugAnalysisFixtures.oneTagOneModule()).level());
   }

   @Test
   public void lowIsModuleOverlapOnly() {
      Similarity similarity = scorer.score(BugAnalysisFixtures.current(),
         BugAnalysisFixtures.moduleOnly());

      assertEquals(Similarity.LOW, similarity.level());
      assertEquals(0, similarity.symptomOverlap());
      assertTrue(similarity.moduleOverlap() >= 1);
   }

   @Test
   public void noOverlappingModuleIsNotAHistoricalMatch() {
      Similarity similarity = scorer.score(BugAnalysisFixtures.current(),
         BugAnalysisFixtures.noOverlap());

      assertEquals(Similarity.NONE, similarity.level());
      assertFalse(similarity.matched());
   }

   @Test
   public void tagOnlyOverlapWithoutAModuleIsNotAMatch() {
      Similarity similarity = scorer.score(BugAnalysisFixtures.current(),
         BugAnalysisFixtures.tagOnlyNoModule());

      assertEquals(Similarity.NONE, similarity.level());
   }

   @Test
   public void blankLogSignaturesNeverCountAsTheSameSignature() {
      BugObservation current = new BugObservation("x", List.of("超时", "500"),
         List.of("支付", "订单"), "  ");
      HistoricalBug historical = new HistoricalBug("H", "x", List.of("超时", "500"),
         List.of("支付", "订单"), "", "hypothesis", "P1");

      Similarity similarity = scorer.score(current, historical);

      assertEquals(Similarity.MEDIUM, similarity.level());
      assertFalse(similarity.sameLogSignature());
   }

   @Test
   public void scoringIsCaseAndWhitespaceNormalizedAndDeterministic() {
      BugObservation current = new BugObservation("x", List.of(" Timeout ", "500"),
         List.of(" Payment ", "订单"), "Lock Wait Timeout");
      HistoricalBug historical = new HistoricalBug("H", "x",
         List.of("timeout", "500"), List.of("payment", "订单"),
         "lock wait timeout", "hypothesis", "P1");

      Similarity first = scorer.score(current, historical);
      Similarity second = scorer.score(current, historical);

      assertEquals(Similarity.HIGH, first.level());
      assertEquals(first, second);
   }
}
