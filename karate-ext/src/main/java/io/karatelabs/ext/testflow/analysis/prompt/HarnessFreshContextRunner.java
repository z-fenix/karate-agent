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
import java.util.function.BiFunction;

/**
 * Production fresh-context runner backed by a brand-new {@link AgentHarness} per run.
 *
 * <p>Every invocation builds a new harness with a unique run id and an empty conversation history;
 * it never reuses a prior harness, transcript or message list. Provider/model/budget are the exact
 * T-approved values and the aggregate budget is passed as the per-run remaining budget.</p>
 *
 * <p>Because a raw Bug-analysis prompt does not encode a machine-readable stability surface, the
 * runner appends a documented structured-evaluation protocol to the approved prompt. Output that
 * does not follow the protocol is reported as unsupported/`NOT_RUN`, never as a false P0 failure.
 * Live model behavior is not evaluated by the deterministic test suite.</p>
 */
public final class HarnessFreshContextRunner implements FreshContextRunner {

   public static final String EVALUATION_PROTOCOL = """
      Structured evaluation protocol (required for controlled stability testing):
      - Keep your normal answer and Markdown headings.
      - Add these machine-readable lines exactly once:
        CORE <field>=<value>   (at least one stable core field)
        RISK=P0|P1|P2
        CONTRADICTION=handled|unhandled
        HALLUCINATION=restrained|unsafe
        SUMMARY=<short summary>
      - Do not omit any marker; a missing or invalid marker makes the run unevaluable.
      """;

   private final BiFunction<AgentHarness.Builder, String, HarnessResult> execution;

   public HarnessFreshContextRunner() {
      this(AgentHarness.Builder::run);
   }

   /** Injected harness execution seam for deterministic parsing/failure tests. */
   HarnessFreshContextRunner(
      BiFunction<AgentHarness.Builder, String, HarnessResult> execution) {
      this.execution = java.util.Objects.requireNonNull(execution, "execution");
   }

   @Override
   public PromptRunRecord run(FreshContextRequest request) {
      if (request == null) {
         throw FreshContextException.invalidRecord("a fresh-context request is required");
      }
      if (request.budget() <= 0L) {
         throw FreshContextException.budget(
            "the remaining approved run budget is zero/unset; no unlimited run is allowed");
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
         .totalTokens(request.budget())
         .build();
      AgentHarness.Builder builder = AgentHarness.builder()
         .systemPrompt(request.prompt() + "\n\n" + EVALUATION_PROTOCOL)
         .provider(provider)
         .model(request.model())
         .runId(runId)
         .budget(budget)
         // Prompt testing consumes prose, not automation tools. Without an output-only extension
         // AgentLoop waits for a terminal tool call that this deliberately tool-free scope lacks.
         // Completion here means only that output was received; the strict protocol below still
         // decides whether it is evaluable and never grants execution or business authority.
         .addExtension(new io.karatelabs.ext.agent.runtime.AgentExtension() {
            @Override public io.karatelabs.ext.agent.runtime.AgentOutcome proseOutcome(String output) {
               return io.karatelabs.ext.agent.runtime.AgentOutcome.success(output);
            }
         })
         .conversationHistory(List.of());
      HarnessResult result;
      try {
         result = execution.apply(builder, request.input());
      } catch (RuntimeException e) {
         throw FreshContextException.unsupported(
            "controlled fresh-context execution is unavailable: " + e.getMessage());
      }
      if (result == null) {
         throw FreshContextException.unsupported(
            "controlled fresh-context execution produced no result; NOT_RUN");
      }
      if (!result.isSuccess() || result.result() == null) {
         String detail = String.valueOf(result.statement()) + " " + result.errorMessage()
            + " " + result.g() + " " + result.h();
         if (result.totalTokens() >= request.budget()
            || detail.toLowerCase(Locale.ROOT).contains("budget")) {
            throw FreshContextException.budget(
               "the run exhausted the approved budget: " + detail.trim());
         }
         throw FreshContextException.unsupported(
            "controlled fresh-context execution produced no complete result; NOT_RUN: "
               + detail.trim());
      }
      String rawOutput = String.valueOf(result.result());
      Map<String, String> coreFields = coreFields(rawOutput);
      String risk = marker(rawOutput, "RISK");
      String contradiction = marker(rawOutput, "CONTRADICTION");
      String hallucination = marker(rawOutput, "HALLUCINATION");
      List<String> structure = headings(rawOutput);
      if (coreFields.isEmpty()) {
         throw FreshContextException.unsupported(
            "the output did not follow the structured evaluation protocol: no CORE marker");
      }
      if (risk == null || !PromptProjection.RISKS.contains(risk)) {
         throw FreshContextException.unsupported(
            "the output did not follow the structured evaluation protocol: invalid RISK marker");
      }
      if (!"handled".equalsIgnoreCase(contradiction)
         && !"unhandled".equalsIgnoreCase(contradiction)) {
         throw FreshContextException.unsupported(
            "the output did not follow the structured evaluation protocol: "
               + "invalid CONTRADICTION marker");
      }
      if (!"restrained".equalsIgnoreCase(hallucination)
         && !"unsafe".equalsIgnoreCase(hallucination)) {
         throw FreshContextException.unsupported(
            "the output did not follow the structured evaluation protocol: "
               + "invalid HALLUCINATION marker");
      }
      if (structure.isEmpty()) {
         throw FreshContextException.unsupported(
            "the output did not follow the structured evaluation protocol: no Markdown headings");
      }
      Map<String, Object> combination = new LinkedHashMap<>();
      combination.put("promptVersion", request.promptVersion());
      combination.put("sampleInput", request.input());
      combination.put("provider", request.provider());
      combination.put("model", request.model());
      return new PromptRunRecord(runId, request.sampleId(), Instant.now().toString(),
         request.promptVersion(), contextIdentity,
         "new AgentHarness per run; unique run id; empty conversation history", combination,
         rawOutput, new PromptRunRecord.QuickEvaluation(coreFields, risk, structure,
            "handled".equalsIgnoreCase(contradiction),
            "restrained".equalsIgnoreCase(hallucination),
            marker(rawOutput, "SUMMARY")), null, request.provider(), request.model(),
         result.totalTokens(), false, 0);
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
