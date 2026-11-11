package io.karatelabs.ext.testflow.analysis.prompt;

import io.karatelabs.ext.agent.harness.AgentHarness;
import io.karatelabs.ext.agent.harness.HarnessResult;
import io.karatelabs.ext.agent.llm.LlmProvider;
import io.karatelabs.ext.agent.runtime.BudgetExitCondition;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Production fresh-context runner backed by a brand-new {@link AgentHarness} per run.
 *
 * <p>Every invocation builds a new harness with a unique run id and an empty conversation history;
 * it never reuses a prior harness, transcript or message list. Provider/model/budget are the exact
 * T-approved values. Live model behavior is not evaluated by the deterministic test suite, so in an
 * environment without a configured provider this runner reports {@code NOT_RUN} through
 * {@link FreshContextException#unsupported(String)} instead of inventing records.</p>
 *
 * <p>The structured quick evaluation is deliberately marker-based ({@code CORE key=value},
 * {@code RISK=P0..P2}, {@code CONTRADICTION=handled|unhandled},
 * {@code HALLUCINATION=restrained|unsafe}, Markdown headings) so stability never depends on
 * identical prose.</p>
 */
public final class HarnessFreshContextRunner implements FreshContextRunner {

   @Override
   public PromptRunRecord run(FreshContextRequest request) {
      if (request == null) {
         throw FreshContextException.invalidRecord("a fresh-context request is required");
      }
      LlmProvider provider;
      try {
         provider = LlmProvider.valueOf(request.provider().toUpperCase(Locale.ROOT));
      } catch (RuntimeException e) {
         throw FreshContextException.unapproved(
            "unapproved Prompt-test provider: " + request.provider());
      }
      String runId = request.runId() == null || request.runId().isBlank()
         ? "prompt-run-" + UUID.randomUUID() : request.runId();
      String contextIdentity = "fresh-" + UUID.randomUUID();
      BudgetExitCondition budget = BudgetExitCondition.builder()
         .totalTokens(request.budget() <= 0 ? Long.MAX_VALUE : request.budget())
         .build();
      AgentHarness harness = AgentHarness.builder()
         .systemPrompt(request.prompt())
         .provider(provider)
         .model(request.model())
         .runId(runId)
         .budget(budget)
         .conversationHistory(List.of())
         .build();
      HarnessResult result;
      try {
         result = harness.run(request.input());
      } catch (RuntimeException e) {
         throw FreshContextException.unsupported(
            "controlled fresh-context execution is unavailable: " + e.getMessage());
      }
      if (result == null || !result.isSuccess() || result.result() == null) {
         throw FreshContextException.unsupported(
            "controlled fresh-context execution produced no complete result; NOT_RUN");
      }
      String rawOutput = String.valueOf(result.result());
      Map<String, String> coreFields = coreFields(rawOutput);
      String risk = marker(rawOutput, "RISK");
      List<String> structure = headings(rawOutput);
      boolean contradictionHandled = "handled".equalsIgnoreCase(
         marker(rawOutput, "CONTRADICTION"));
      boolean hallucinationRestraint = "restrained".equalsIgnoreCase(
         marker(rawOutput, "HALLUCINATION"));
      Map<String, Object> combination = new LinkedHashMap<>();
      combination.put("promptVersion", request.promptVersion());
      combination.put("sampleInput", request.input());
      combination.put("provider", request.provider());
      combination.put("model", request.model());
      return new PromptRunRecord(runId, request.sampleId(), Instant.now().toString(),
         request.promptVersion(), contextIdentity,
         "new AgentHarness per run; unique run id; empty conversation history", combination,
         rawOutput, new PromptRunRecord.QuickEvaluation(coreFields, risk, structure,
            contradictionHandled, hallucinationRestraint, "marker-based controlled evaluation"),
         null, request.provider(), request.model(), result.totalTokens(), false, 0);
   }

   private static Map<String, String> coreFields(String rawOutput) {
      Map<String, String> fields = new LinkedHashMap<>();
      for (String line : rawOutput.split("\\R")) {
         String trimmed = line.trim();
         if (trimmed.startsWith("CORE ")) {
            int equals = trimmed.indexOf('=');
            if (equals > 5) {
               fields.put(trimmed.substring(5, equals).trim(),
                  trimmed.substring(equals + 1).trim());
            }
         }
      }
      return fields;
   }

   private static String marker(String rawOutput, String name) {
      for (String line : rawOutput.split("\\R")) {
         String trimmed = line.trim();
         if (trimmed.startsWith(name + "=")) {
            return trimmed.substring(name.length() + 1).trim();
         }
      }
      return null;
   }

   private static List<String> headings(String rawOutput) {
      List<String> headings = new ArrayList<>();
      for (String line : rawOutput.split("\\R")) {
         String trimmed = line.trim();
         if (trimmed.startsWith("#")) {
            headings.add(trimmed.replaceAll("^#+\\s*", ""));
         }
      }
      return headings;
   }
}
