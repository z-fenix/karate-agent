package io.karatelabs.ext.testflow;

import io.karatelabs.common.Json;
import io.karatelabs.ext.agent.llm.LlmClient;
import io.karatelabs.ext.agent.llm.LlmMessage;
import io.karatelabs.ext.agent.llm.LlmProvider;
import io.karatelabs.ext.agent.llm.LlmResponse;
import io.karatelabs.ext.common.Sha256;
import io.karatelabs.ext.testflow.clarification.ClarificationFixtures;
import io.karatelabs.ext.testflow.core.ApprovalRequiredException;
import io.karatelabs.ext.testflow.core.TestFlowState;
import io.karatelabs.ext.testflow.core.Workspace;
import io.karatelabs.ext.testflow.intake.ImageInspectionLedger;
import io.karatelabs.ext.testflow.stage.TestFlowStageRunner;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/**
 * End-to-end intake acceptance: explicit Markdown plus a prototype PNG reaches the human R gate
 * with real hashes, real image delivery to the provider, and without auto-approval or a formal run.
 */
public class CoreIntakeIT {

   private static final String FIXTURE_DIR = "test-flow-core/";

   @Rule
   public TemporaryFolder temp = new TemporaryFolder();

   private Path root;
   private byte[] markdown;
   private byte[] png;

   @Before
   public void setUp() throws Exception {
      root = temp.newFolder("project").toPath();
      markdown = resource("requirements.md");
      png = resource("prototype.png");
      write(root, "docs/requirements.md", markdown);
      write(root, "docs/prototype.png", png);
      // A candidate the user did NOT select: it must never be delivered to the stage model.
      write(root, "docs/decoy-sample.md",
         ("# Decoy sample\n\nDECOY-SAMPLE-TEXT must never reach the provider.\n")
            .getBytes(StandardCharsets.UTF_8));
   }

   @Test
   public void explicitMarkdownAndPngReachTheRequirementsGateWithoutAutoApprovalOrFormalRun()
      throws Exception {
      RecordingLlmClient client = new RecordingLlmClient();
      client.enqueue("```js\nDoc.inspectImage('EV-001');\n```", 0);
      client.enqueue("```js\nStage.writeOutput('clarification-report.json', \""
         + Json.escape(reportJson())
         + "\");\nStage.finish('clarification candidate')\n```", 0);

      TestFlowService service = new TestFlowService(root, new TestFlowStageRunner(client));
      TestFlowService.Status status = service.start(new StartRequest("flow-1",
         List.of(Path.of("docs/requirements.md")), List.of(), null));

      assertEquals(String.valueOf(status.blockers()), TestFlowState.AWAITING_REQUIREMENTS_APPROVAL,
         status.state());
      assertNotNull(status.requirementsDigest());
      assertEquals(status.requirementsDigest(),
         service.approvals().currentRequirementsDigest("flow-1"));
      assertNull("R must never be auto-approved", status.requirementsApprovalId());
      assertFalse(status.requirementsApprovalCurrent());
      assertTrue(status.pendingInput().isEmpty());

      // The image was actually attached to a provider request with its real bytes and media type.
      LlmMessage imageMessage = client.firstRequestWithImages();
      assertNotNull("the prototype image was never delivered to the provider", imageMessage);
      LlmMessage.Part image = imageMessage.parts().stream()
         .filter(LlmMessage.Part::isImage)
         .findFirst()
         .orElse(null);
      assertNotNull(image);
      assertEquals("image/png", image.mediaType());
      assertArrayEquals(png, Base64.getDecoder().decode(image.base64()));

      Workspace workspace = Workspace.open(root, "flow-1");
      String pngSha = Sha256.a(png);
      String markdownSha = Sha256.a(markdown);
      assertTrue(new ImageInspectionLedger(workspace).inspected("EV-001", pngSha));

      // The actual selected Markdown content, bound to its manifest hash, reached the provider.
      String providerText = client.allText();
      assertTrue("the provider request did not contain the requirement body",
         providerText.contains("THE SYSTEM SHALL show the pending-order list to supervisors."));
      assertTrue("the provider request did not contain the selected document's scope text",
         providerText.contains("Supervisors can delete pending orders from the order list."));
      assertTrue("the delivered document was not bound to its intake hash",
         providerText.contains(markdownSha));
      assertTrue(providerText.contains("docs/requirements.md"));
      assertEquals("exactly the explicitly selected document must be delivered in the first request",
         1, occurrences(client.firstRequestText(), "<<<KARATE-SOURCE "));
      assertFalse("an unselected candidate sample leaked into the provider request",
         providerText.contains("DECOY-SAMPLE-TEXT"));
      assertFalse(providerText.contains("docs/decoy-sample.md"));

      // Persisted source/evidence manifests carry the exact bytes the intake actually read.
      Map<String, Object> sourceManifest = readJson(
         workspace.resolve("source/source-manifest.json"));
      assertEquals("exactly one source document was selected", 1,
         asMaps(sourceManifest.get("documents")).size());
      Map<String, Object> document = first(asMaps(sourceManifest.get("documents")));
      assertEquals("docs/requirements.md", document.get("path"));
      assertEquals(markdownSha, document.get("sha256"));
      assertEquals((long) markdown.length, ((Number) document.get("size")).longValue());

      Map<String, Object> evidenceManifest = readJson(
         workspace.resolve("source/evidence-manifest.json"));
      Map<String, Object> evidence = first(asMaps(evidenceManifest.get("evidence")));
      assertEquals("EV-001", evidence.get("evidenceId"));
      assertEquals("image/png", evidence.get("mediaType"));
      assertEquals(pngSha, evidence.get("sha256"));
      assertEquals((long) png.length, ((Number) evidence.get("size")).longValue());
      assertEquals("docs/prototype.png", evidence.get("resolvedPath"));

      // The flow records the manifest content hashes, not a sample or a placeholder.
      Map<String, Object> flow = readJson(workspace.resolve("flow.json"));
      Map<String, Object> intake = asMap(asMap(flow.get("data")).get("intake"));
      assertEquals("READY", intake.get("status"));
      assertEquals(Sha256.a(Files.readAllBytes(
         workspace.resolve("source/source-manifest.json"))), intake.get("sourceManifestSha256"));
      assertEquals(Sha256.a(Files.readAllBytes(
         workspace.resolve("source/evidence-manifest.json"))), intake.get("evidenceManifestSha256"));

      // No external R approval and no formal execution authorization were created.
      assertTrue(status.blockers().isEmpty());
      assertEquals(0, approvalFileCount(workspace));
      assertFalse(Files.exists(workspace.resolve("runs/formal")));
      assertThrows(ApprovalRequiredException.class, () -> service.resume("flow-1"));
   }

   private String reportJson() {
      Map<String, Object> report = ClarificationFixtures.confirmedP0();
      @SuppressWarnings("unchecked")
      Map<String, Object> confirmed = (Map<String, Object>)
         ((List<?>) report.get("confirmed_items")).get(0);
      confirmed.put("source", "docs/requirements.md#L10");
      @SuppressWarnings("unchecked")
      Map<String, Object> meta = (Map<String, Object>) report.get("report_meta");
      meta.put("source_name", "docs/requirements.md");
      meta.put("requirement_name", "Orders");
      return Json.of(report).toStringPretty() + "\n";
   }

   private byte[] resource(String name) throws IOException {
      try (InputStream stream = getClass().getClassLoader()
         .getResourceAsStream(FIXTURE_DIR + name)) {
         assertNotNull("fixture missing: " + FIXTURE_DIR + name, stream);
         return stream.readAllBytes();
      }
   }

   private static void write(Path root, String relative, byte[] bytes) throws IOException {
      Path target = root.resolve(relative);
      Files.createDirectories(target.getParent());
      Files.write(target, bytes);
   }

   private static Map<String, Object> readJson(Path path) {
      try {
         return asMap(Json.parseStrict(Files.readString(path, StandardCharsets.UTF_8)));
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   @SuppressWarnings("unchecked")
   private static Map<String, Object> asMap(Object value) {
      assertTrue("expected a map but was " + value, value instanceof Map);
      return (Map<String, Object>) value;
   }

   @SuppressWarnings("unchecked")
   private static List<Map<String, Object>> asMaps(Object value) {
      assertTrue("expected a list but was " + value, value instanceof List);
      return (List<Map<String, Object>>) value;
   }

   private static Map<String, Object> first(List<Map<String, Object>> values) {
      assertFalse("expected at least one row", values.isEmpty());
      return values.get(0);
   }

   private static int occurrences(String text, String needle) {
      int count = 0;
      int index = 0;
      while ((index = text.indexOf(needle, index)) >= 0) {
         count++;
         index += needle.length();
      }
      return count;
   }

   private static long approvalFileCount(Workspace workspace) {
      Path directory = workspace.resolve("approvals");
      if (!Files.isDirectory(directory)) {
         return 0;
      }
      try (var stream = Files.list(directory)) {
         return stream.filter(Files::isRegularFile).count();
      } catch (IOException e) {
         throw new UncheckedIOException(e);
      }
   }

   private static final class RecordingLlmClient implements LlmClient {
      private final Deque<PendingResponse> pending = new ArrayDeque<>();
      private final List<List<LlmMessage>> requests = new CopyOnWriteArrayList<>();
      private final List<String> systemPrompts = new CopyOnWriteArrayList<>();

      void enqueue(String text, int inputTokens) {
         pending.add(new PendingResponse(text, inputTokens));
      }

      LlmMessage firstRequestWithImages() {
         for (List<LlmMessage> request : requests) {
            for (LlmMessage message : request) {
               if (message.hasImages()) {
                  return message;
               }
            }
         }
         return null;
      }

      String allText() {
         StringBuilder builder = new StringBuilder();
         for (String prompt : systemPrompts) {
            builder.append(prompt).append('\n');
         }
         for (List<LlmMessage> request : requests) {
            for (LlmMessage message : request) {
               builder.append(message.text()).append('\n');
            }
         }
         return builder.toString();
      }

      String firstRequestText() {
         if (requests.isEmpty()) {
            return "";
         }
         StringBuilder builder = new StringBuilder();
         for (LlmMessage message : requests.get(0)) {
            builder.append(message.text()).append('\n');
         }
         return builder.toString();
      }

      @Override
      public LlmResponse a(List<LlmMessage> messages, String systemPrompt,
                           Consumer<String> chunks) {
         requests.add(List.copyOf(messages));
         systemPrompts.add(systemPrompt == null ? "" : systemPrompt);
         PendingResponse response = pending.poll();
         if (response == null) {
            throw new IllegalStateException("no scripted model response remains");
         }
         return LlmResponse.builder()
            .text(response.text)
            .finishReason(LlmResponse.FinishReason.END_TURN)
            .inputTokens(response.inputTokens)
            .outputTokens(1)
            .build();
      }

      @Override
      public LlmProvider a() {
         return LlmProvider.ANTHROPIC;
      }

      @Override
      public String b() {
         return "recording";
      }

      @Override
      public void c() {
      }

      @Override
      public void close() {
      }
   }

   private record PendingResponse(String text, int inputTokens) {
   }
}
