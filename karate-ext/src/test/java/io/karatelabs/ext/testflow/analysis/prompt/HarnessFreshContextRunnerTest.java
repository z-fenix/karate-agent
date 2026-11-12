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
   @org.junit.Rule public org.junit.rules.TemporaryFolder temp = new org.junit.rules.TemporaryFolder();

   @Test public void realHarnessRetainsFencedAnswersBeforeAnyCodeInterpretation() throws Exception {
      String answer = RecordedHarnessFixture.OUTPUT.strip() + "\n```js\nthrow new Error('ANSWER_CODE_EXECUTED');\n```";
      var calls = new AtomicInteger(); var transcript = temp.newFile().toPath();
      var runner = realRunner(answer, io.karatelabs.ext.agent.llm.LlmResponse.FinishReason.END_TURN, calls, transcript);
      var record = runner.run(request(1000));
      assertEquals(answer, record.rawOutput());
      assertEquals(1, calls.get()); assertNoTools(transcript);
   }

   @Test public void fenceOnlyCannotExecuteBeforeALaterAcceptedResponse() throws Exception {
      var calls = new AtomicInteger(); var transcript = temp.newFile().toPath();
      var runner = realRunner("```js\n21 * 2\n```", io.karatelabs.ext.agent.llm.LlmResponse.FinishReason.END_TURN, calls, transcript);
      var failure = assertThrows(FreshContextException.class, () -> runner.run(request(1000)));
      assertEquals(FreshContextException.Kind.UNSUPPORTED, failure.kind());
      assertEquals(1, calls.get()); assertNoTools(transcript);
   }

   @Test public void malformedTruncatedRefusedAndOverBudgetAnswersStayInert() throws Exception {
      for (var reason : java.util.List.of(io.karatelabs.ext.agent.llm.LlmResponse.FinishReason.END_TURN,
            io.karatelabs.ext.agent.llm.LlmResponse.FinishReason.MAX_TOKENS, io.karatelabs.ext.agent.llm.LlmResponse.FinishReason.REFUSAL)) {
         var calls = new AtomicInteger(); var transcript = temp.newFile().toPath();
         String answer = (reason == io.karatelabs.ext.agent.llm.LlmResponse.FinishReason.END_TURN ? "malformed" : RecordedHarnessFixture.OUTPUT)
            + "\n```js\n21 * 2\n```";
         assertThrows(FreshContextException.class, () -> realRunner(answer, reason, calls, transcript).run(request(1000)));
         assertEquals(reason.toString(), 1, calls.get()); assertNoTools(transcript);
      }
      var calls = new AtomicInteger(); var transcript = temp.newFile().toPath();
      var error = assertThrows(FreshContextException.class, () -> realRunner(RecordedHarnessFixture.OUTPUT,
         io.karatelabs.ext.agent.llm.LlmResponse.FinishReason.END_TURN, calls, transcript).run(request(10)));
      assertEquals(FreshContextException.Kind.BUDGET_EXCEEDED, error.kind()); assertEquals(1, calls.get()); assertNoTools(transcript);
   }

   @Test public void defaultHarnessStillExecutesItsOrdinaryAgentCodePath() throws Exception {
      var calls = new AtomicInteger(); var transcript = temp.newFile().toPath();
      var result = AgentHarness.builder().llmClient(localClient("```js\n21 * 2\n```",
         io.karatelabs.ext.agent.llm.LlmResponse.FinishReason.END_TURN, calls))
         .addExtension(new io.karatelabs.ext.agent.runtime.AgentExtension() {
            @Override public io.karatelabs.ext.agent.runtime.AgentOutcome proseOutcome(String text) {
               return io.karatelabs.ext.agent.runtime.AgentOutcome.success(text);
            }
         }).transcriptPath(transcript).maxIterations(3).deadlineMillis(10000).logEvents(false).run("local compatibility");
      assertTrue(result.isSuccess()); assertEquals(2, calls.get());
      String events = java.nio.file.Files.readString(transcript);
      assertTrue(events, events.contains("tool_request")); assertTrue(events, events.contains("42"));
   }

   private HarnessFreshContextRunner realRunner(String first, io.karatelabs.ext.agent.llm.LlmResponse.FinishReason reason,
                                                AtomicInteger calls, java.nio.file.Path transcript) {
      return new HarnessFreshContextRunner((builder, input) -> builder.llmClient(localClient(first, reason, calls))
         .transcriptPath(transcript).maxIterations(3).deadlineMillis(10000).logEvents(false).run(input));
   }
   private io.karatelabs.ext.agent.llm.LlmClient localClient(String first,
      io.karatelabs.ext.agent.llm.LlmResponse.FinishReason reason, AtomicInteger calls) {
      return new io.karatelabs.ext.agent.llm.LlmClient() {
         @Override public io.karatelabs.ext.agent.llm.LlmResponse a(java.util.List<io.karatelabs.ext.agent.llm.LlmMessage> messages,
            String system, java.util.function.Consumer<String> chunks) {
            boolean initial = calls.getAndIncrement() == 0;
            return io.karatelabs.ext.agent.llm.LlmResponse.builder().text(initial ? first : RecordedHarnessFixture.OUTPUT)
               .finishReason(initial ? reason : io.karatelabs.ext.agent.llm.LlmResponse.FinishReason.END_TURN).inputTokens(10).outputTokens(10).build();
         }
         @Override public io.karatelabs.ext.agent.llm.LlmProvider a() { return io.karatelabs.ext.agent.llm.LlmProvider.OPENAI; }
         @Override public String b() { return "recorded-local-only"; }
         @Override public void c() { }
         @Override public void close() { }
      };
   }
   private void assertNoTools(java.nio.file.Path transcript) throws Exception {
      String events = java.nio.file.Files.readString(transcript);
      assertFalse(events, events.contains("tool_request")); assertFalse(events, events.contains("tool_result"));
   }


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
