package io.karatelabs.ext.testflow.analysis.prompt;

import io.karatelabs.ext.agent.harness.AgentHarness;
import io.karatelabs.ext.agent.harness.HarnessResult;
import io.karatelabs.ext.agent.runtime.AgentRunState;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

public class HarnessFreshContextRunnerTest {

   @Test
   public void structuredProtocolOutputIsParsedIntoTheStabilitySurface() {
      String output = """
         # 输入摘要
         boundary sample
         CORE symptom=order rejected
         CORE rootCauseState=pending_verification
         RISK=P2
         CONTRADICTION=handled
         HALLUCINATION=restrained
         SUMMARY=stable
         """;
      HarnessFreshContextRunner runner = new HarnessFreshContextRunner(
         success(output));

      PromptRunRecord record = runner.run(request(1000));

      assertEquals("P2", record.quickEvaluation().risk());
      assertEquals("order rejected", record.quickEvaluation().coreFields().get("symptom"));
      assertTrue(record.quickEvaluation().contradictionHandled());
      assertTrue(record.quickEvaluation().hallucinationRestraint());
      assertTrue(record.quickEvaluation().structure().contains("输入摘要"));
      assertFalse(record.conversationHistoryReused());
      assertEquals(0, record.conversationHistoryEntries());
      assertNotNull(record.freshContextIdentity());
   }

   @Test
   public void unparsableOutputMapsToUnsupportedNotAFalseP0() {
      HarnessFreshContextRunner runner = new HarnessFreshContextRunner(
         success("A normal answer without any protocol markers."));

      FreshContextException error = assertThrows(FreshContextException.class,
         () -> runner.run(request(1000)));

      assertEquals(FreshContextException.Kind.UNSUPPORTED, error.kind());
      assertTrue(error.notRun());
   }

   @Test
   public void budgetFailureMapsToBudgetExceededAndZeroBudgetIsRejected() {
      HarnessFreshContextRunner runner = new HarnessFreshContextRunner((builder, input) -> {
         AgentRunState state = new AgentRunState();
         state.setStatus(AgentRunState.Status.TERMINATED);
         state.setSuccess(false);
         state.setStatement("budget exceeded: total tokens 100 >= 100");
         return new HarnessResult("run", state, null);
      });

      FreshContextException budget = assertThrows(FreshContextException.class,
         () -> runner.run(request(1000)));
      assertEquals(FreshContextException.Kind.BUDGET_EXCEEDED, budget.kind());

      AtomicInteger invoked = new AtomicInteger();
      HarnessFreshContextRunner zero = new HarnessFreshContextRunner((builder, input) -> {
         invoked.incrementAndGet();
         return null;
      });
      FreshContextException zeroError = assertThrows(FreshContextException.class,
         () -> zero.run(request(0)));
      assertEquals(FreshContextException.Kind.BUDGET_EXCEEDED, zeroError.kind());
      assertEquals(0, invoked.get());
   }

   @Test
   public void theDocumentedProtocolNamesAllRequiredMarkers() {
      for (String marker : java.util.List.of("CORE ", "RISK=", "CONTRADICTION=",
         "HALLUCINATION=", "SUMMARY=")) {
         assertTrue(marker, HarnessFreshContextRunner.EVALUATION_PROTOCOL.contains(marker));
      }
   }

   private static BiFunction<AgentHarness.Builder, String, HarnessResult> success(String output) {
      return (builder, input) -> {
         AgentRunState state = new AgentRunState();
         state.setStatus(AgentRunState.Status.COMPLETED);
         state.setSuccess(true);
         state.setFinalResult(output);
         return new HarnessResult("run", state, null);
      };
   }

   private static FreshContextRequest request(long budget) {
      return new FreshContextRequest("flow-1", "sample-1", "run-1", 1,
         "approved prompt", "v1", "sample input", "openai", "gpt-test", budget, 3);
   }
}
