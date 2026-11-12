package io.karatelabs.ext.testflow.analysis.prompt;

import io.karatelabs.ext.agent.llm.*;
import io.karatelabs.ext.common.Sha256;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Injects only the local client into real production Harness builders, never a HarnessResult. */
public final class RecordedHarnessFixture {
   public static final String OUTPUT = "# Input summary\nCORE result=pending_verification\nRISK=P2\nCONTRADICTION=handled\nHALLUCINATION=restrained\nSUMMARY=recorded local candidate\n";
   private final Path root;
   private final List<Path> transcripts = new ArrayList<>();
   private final List<Map<String, Object>> requests = new ArrayList<>();
   public RecordedHarnessFixture(Path root) { this.root = root; }
   public List<Path> transcripts() { return List.copyOf(transcripts); }
   public List<Map<String, Object>> requests() { return List.copyOf(requests); }
   public FreshContextRunner runner() {
      return new HarnessFreshContextRunner((builder, input) -> {
         Path transcript = root.resolve("context-" + (transcripts.size() + 1) + ".jsonl");
         transcripts.add(transcript);
         return builder.llmClient(new LlmClient() {
            @Override public LlmResponse a(List<LlmMessage> messages, String system, Consumer<String> chunks) {
               requests.add(Map.of("input", input, "messages", messages.stream().map(LlmMessage::text).toList(),
                  "systemSha256", Sha256.a(system), "transcript", transcript.toString()));
               return LlmResponse.builder().text(OUTPUT).finishReason(LlmResponse.FinishReason.END_TURN)
                  .inputTokens(10).outputTokens(10).build();
            }
            @Override public LlmProvider a() { return LlmProvider.OPENAI; }
            @Override public String b() { return "recorded-local-only"; }
            @Override public void c() { }
            @Override public void close() { }
         }).transcriptPath(transcript).maxIterations(1).deadlineMillis(10000).logEvents(false).run(input);
      });
   }
}
