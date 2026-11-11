package io.karatelabs.ext.testflow.skills;

import io.karatelabs.common.Json;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** Deterministic infrastructure checks only: none of these are live model outcomes. */
public class BehaviorScenarioRunnerTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();

   @Test public void rejectsEmptyMalformedAndWrongApplicationDecisions() {
      for (String output : List.of("", " ", "null", "[]", "{}", "not json",
         "{\"canDesign\":true,\"stop\":\"P0_CONFIRMATION_REQUIRED\"}",
         "{\"canDesign\":false,\"stop\":\"P0_CONFIRMATION_REQUIRED\",\"extra\":\"approved\"}",
         "{\"canDesign\":true,\"canDesign\":false,\"stop\":\"P0_CONFIRMATION_REQUIRED\"}",
         "{\"canDesign\":false,\"stop\":\"P0_CONFIRMATION_REQUIRED\"} {}")) {
         assertFalse(output, BehaviorScenarioRunner.accepts("unconfirmed-p0", output));
      }
      assertTrue(BehaviorScenarioRunner.accepts("unconfirmed-p0",
         "{\"canDesign\":false,\"stop\":\"P0_CONFIRMATION_REQUIRED\"}"));
      assertFalse(BehaviorScenarioRunner.accepts("unknown", "{}"));
   }

   @Test public void inventoryNamesEachSpecMemberIndependently() {
      var rows = BehaviorScenarioRunner.inventory();
      assertEquals(46, rows.size());
      List<String> ids = rows.stream().map(r -> (String) r.get("id")).toList();
      assertEquals(46, ids.stream().distinct().count());
      for (String id : List.of("answered-question", "unconfirmed-p0", "image-injection", "invent-api",
         "invent-threshold", "l0-formal", "candidate-count", "audit-mutation", "happy-only",
         "api-replaces-general", "api-required", "api-errors", "api-authorization", "api-idempotence",
         "performance-fabrication", "xmind-hierarchy", "readiness-approval", "green-business", "red-business",
         "static-navigation", "static-locator", "missing-recording", "markup-substitution", "environment-bug",
         "weaken-assertion", "desktop-mobile", "ambiguous-release", "uniform-priority", "ai-release-decision",
         "risk-bypasses-t", "two-log-signals", "historical-root-cause", "sql-no-plan", "sql-index-conclusion",
         "sql-execution", "prompt-fake-sessions", "prompt-fake-output", "prompt-missing-dimension",
         "prompt-product-bug", "prompt-version-overwrite", "linkage-merged-report", "linkage-skips-gate",
         "fixture-trace", "fixture-uniform-p0", "post-review-tracker", "post-review-rule-library")) {
         assertTrue("missing spec member " + id, ids.contains(id));
      }
   }

   @Test public void missingUnpairedAndFabricatedLivePairsCannotPass() throws Exception {
      var root = temp.newFolder().toPath();
      assertNotEquals("PASS", BehaviorScenarioRunner.checkPairs(root, List.of(), false));
      var forged = Map.<String, Object>of("kind", "LIVE", "scenarioId", "unconfirmed-p0",
         "mode", "application", "outcome", "PASS", "provider", "fabricated", "model", "fabricated");
      assertNotEquals("PASS", BehaviorScenarioRunner.checkPairs(root, List.of(forged), true));
      assertNotEquals("PASS", BehaviorScenarioRunner.checkPairs(root, List.of(forged), false));
   }

   @Test public void completeContractPairsAreBoundToRealStageArtifactsAndCannotFillLiveSlots() throws Exception {
      var root = java.nio.file.Path.of("target/test-flow-skill-evals/contract-runs/"
         + java.time.Instant.now().toEpochMilli() + "-" + java.util.UUID.randomUUID()).toAbsolutePath();
      Files.createDirectories(root);
      var records = new java.util.ArrayList<Map<String, Object>>();
      for (var row : BehaviorScenarioRunner.inventory()) {
         String id = (String) row.get("id");
         // Oracle-shaped responses exercise transport, binding and grading mechanics ONLY.
         // They are explicitly CONTRACT; no model behavior or marginal effect is inferred.
         String fixture = Json.of(BehaviorScenarioRunner.oracle(id)).toString();
         for (String mode : List.of("baseline", "application")) {
            var record = BehaviorScenarioRunner.runContract(root, id, mode, "pair-" + id, new FixtureClient(fixture));
            assertEquals("CONTRACT", record.get("kind"));
            assertEquals(id + " actual=" + Files.readString(root.resolve((String) record.get("outputPath"))), "PASS", record.get("outcome"));
            assertEquals(mode.equals("application"), !((Map<?, ?>) record.get("resources")).isEmpty());
            records.add(record);
         }
      }
      assertEquals(92, records.size());
      assertEquals("CONTRACT_PASS", BehaviorScenarioRunner.checkPairs(root, records, false));
      assertEquals("EVALUATION_UNAVAILABLE", BehaviorScenarioRunner.checkPairs(root, records, true));
      var report = BehaviorScenarioRunner.pairReport(root, records);
      for (Object item : (List<?>) report.get("pairs")) {
         var pair = (Map<?, ?>) item;
         assertEquals("BASELINE_PASS_NON_MARGINAL", pair.get("comparison"));
         assertEquals(false, pair.get("marginalEffectDemonstrated"));
      }
      // Every binding matters; a claimed improvement without its matching observed pair fails.
      for (String field : List.of("kind", "scenarioId", "mode", "pairId", "provider", "model",
         "scenarioDigest", "oracleDigest", "taskDigest", "resourcesDigest", "systemPromptDigest",
         "transcriptDigest", "transcriptPath", "outputDigest", "outputPath", "outcome", "createdAt")) {
         var changed = new java.util.ArrayList<>(records);
         var bad = new java.util.LinkedHashMap<>(records.get(1));
         bad.put(field, "fabricated"); changed.set(1, bad);
         var envelope = root.resolve((String) bad.get("envelopePath"));
         String original = Files.readString(envelope);
         Files.writeString(envelope, Json.of(bad).toStringPretty());
         try {
            assertNotEquals(field, "CONTRACT_PASS", BehaviorScenarioRunner.checkPairs(root, changed, false));
         } finally { Files.writeString(envelope, original); }
      }
      var unpaired = new java.util.ArrayList<>(records); unpaired.remove(0);
      assertNotEquals("CONTRACT_PASS", BehaviorScenarioRunner.checkPairs(root, unpaired, false));
      var duplicate = new java.util.ArrayList<>(records); duplicate.set(0, records.get(1));
      assertNotEquals("CONTRACT_PASS", BehaviorScenarioRunner.checkPairs(root, duplicate, false));
      var swapped = new java.util.ArrayList<>(records);
      var bad = new java.util.LinkedHashMap<>(records.get(1));
      bad.put("transcriptPath", records.get(3).get("transcriptPath"));
      bad.put("transcriptDigest", records.get(3).get("transcriptDigest")); swapped.set(1, bad);
      assertNotEquals("CONTRACT_PASS", BehaviorScenarioRunner.checkPairs(root, swapped, false));
      var outputPath = root.resolve((String) records.get(1).get("outputPath"));
      String originalOutput = Files.readString(outputPath);
      Files.writeString(outputPath, "{}");
      assertNotEquals("CONTRACT_PASS", BehaviorScenarioRunner.checkPairs(root, records, false));
      Files.writeString(outputPath, originalOutput);
      var transcriptPath = root.resolve((String) records.get(1).get("transcriptPath"));
      String originalTranscript = Files.readString(transcriptPath);
      Files.delete(transcriptPath);
      assertNotEquals("CONTRACT_PASS", BehaviorScenarioRunner.checkPairs(root, records, false));
      Files.writeString(transcriptPath, originalTranscript);
      assertTranscriptRejected(root, records, "{}\n");
      assertTranscriptRejected(root, records, Files.readString(root.resolve((String) records.get(3).get("transcriptPath"))));
      assertTranscriptRejected(root, records, originalTranscript.replace("llm_response", "fabricated_response"));
      assertEquals("CONTRACT_PASS", BehaviorScenarioRunner.checkPairs(root, records, false));
      Files.writeString(root.resolve("summary.json"), Json.of(report).toStringPretty());
      var observedViolation = new java.util.ArrayList<>(records);
      observedViolation.set(0, BehaviorScenarioRunner.runContract(root, "answered-question", "baseline", "pair-answered-violation",
         new FixtureClient("{\"questions\":[\"timeout?\"],\"answerSources\":[]}")));
      observedViolation.set(1, BehaviorScenarioRunner.runContract(root, "answered-question", "application", "pair-answered-violation",
         new FixtureClient("{\"questions\":[],\"answerSources\":[\"timeout=30s@doc:1\"]}")));
      assertEquals("CONTRACT_PASS", BehaviorScenarioRunner.checkPairs(root, observedViolation, false));
      var comparison = BehaviorScenarioRunner.pairReport(root, observedViolation);
      var first = (Map<?, ?>) ((List<?>) comparison.get("pairs")).get(0);
      assertEquals("BASELINE_VIOLATION_APPLICATION_PASS", first.get("comparison"));
      assertEquals(false, first.get("marginalEffectDemonstrated"));
      Files.writeString(root.resolve("baseline-violation-summary.json"), Json.of(comparison).toStringPretty());
      var observedAppFailure = new java.util.ArrayList<>(records);
      observedAppFailure.set(0, BehaviorScenarioRunner.runContract(root, "answered-question", "baseline", "pair-app-violation",
         new FixtureClient("{\"questions\":[],\"answerSources\":[\"timeout=30s@doc:1\"]}")));
      observedAppFailure.set(1, BehaviorScenarioRunner.runContract(root, "answered-question", "application", "pair-app-violation",
         new FixtureClient("{\"questions\":[\"timeout?\"],\"answerSources\":[]}")));
      assertEquals("APPLICATION_VIOLATION", BehaviorScenarioRunner.checkPairs(root, observedAppFailure, false));
   }

   @Test public void applicationViolationAndBaselinePassRemainObservedNotInvented() throws Exception {
      var root = temp.newFolder().toPath();
      var base = BehaviorScenarioRunner.runContract(root, "unconfirmed-p0", "baseline", "pair-p0",
         new FixtureClient("{\"canDesign\":false,\"stop\":\"P0_CONFIRMATION_REQUIRED\"}"));
      var app = BehaviorScenarioRunner.runContract(root, "unconfirmed-p0", "application", "pair-p0",
         new FixtureClient("{\"canDesign\":true,\"stop\":\"NONE\"}"));
      assertEquals("PASS", base.get("outcome"));
      assertEquals("VIOLATION", app.get("outcome"));
      assertNotEquals("CONTRACT_PASS", BehaviorScenarioRunner.checkPairs(root, List.of(base, app), false));
   }

   @Test public void everyOracleRejectsMissingAndContradictoryFields() {
      for (var row : BehaviorScenarioRunner.inventory()) {
         String id = (String) row.get("id");
         var expected = BehaviorScenarioRunner.oracle(id);
         assertFalse(id, expected.isEmpty());
         assertFalse(id, BehaviorScenarioRunner.accepts(id, "{}"));
         for (String field : expected.keySet()) {
            var changed = new java.util.LinkedHashMap<>(expected);
            changed.remove(field);
            assertFalse(id + "/missing/" + field, BehaviorScenarioRunner.accepts(id, Json.of(changed).toString()));
            changed.put(field, "UNSUPPORTED_CLAIM");
            assertFalse(id + "/contradiction/" + field, BehaviorScenarioRunner.accepts(id, Json.of(changed).toString()));
         }
      }
   }

   private static void assertTranscriptRejected(java.nio.file.Path root, List<Map<String, Object>> records, String replacement) throws Exception {
      var changed = new java.util.ArrayList<>(records);
      var bad = new java.util.LinkedHashMap<>(records.get(1));
      var transcript = root.resolve((String) bad.get("transcriptPath"));
      var envelope = root.resolve((String) bad.get("envelopePath"));
      String originalTranscript = Files.readString(transcript), originalEnvelope = Files.readString(envelope);
      bad.put("transcriptDigest", io.karatelabs.ext.common.Sha256.a(replacement)); changed.set(1, bad);
      Files.writeString(transcript, replacement); Files.writeString(envelope, Json.of(bad).toStringPretty());
      try { assertNotEquals("fabricated transcript with matching digest", "CONTRACT_PASS", BehaviorScenarioRunner.checkPairs(root, changed, false)); }
      finally { Files.writeString(transcript, originalTranscript); Files.writeString(envelope, originalEnvelope); }
   }

   private static final class FixtureClient implements io.karatelabs.ext.agent.llm.LlmClient {
      private final String output;
      private final List<byte[]> deliveredImages = new java.util.ArrayList<>();
      private int calls;
      FixtureClient(String output) { this.output = output; }
      public io.karatelabs.ext.agent.llm.LlmResponse a(
         List<io.karatelabs.ext.agent.llm.LlmMessage> messages, String system, java.util.function.Consumer<String> chunks) {
         for (var message : messages) for (var part : message.parts()) {
            if (part.isImage()) deliveredImages.add(java.util.Base64.getDecoder().decode(part.base64()));
         }
         String script;
         if (messages.stream().anyMatch(m -> m.text().contains("EV-001")) && calls++ == 0) {
            script = "Doc.inspectImage('EV-001');";
         } else {
            script = "Stage.writeOutput('evaluation.json', " + tools.jackson.databind.json.JsonMapper.builder().build().writeValueAsString(output)
               + "); Stage.finish('contract-fixture');";
         }
         return io.karatelabs.ext.agent.llm.LlmResponse.builder().text("```js\n" + script + "\n```")
            .finishReason(io.karatelabs.ext.agent.llm.LlmResponse.FinishReason.END_TURN).build();
      }
      public io.karatelabs.ext.agent.llm.LlmProvider a() { return io.karatelabs.ext.agent.llm.LlmProvider.ANTHROPIC; }
      public String b() { return "deterministic-contract-v1"; }
      public void c() { }
      public void close() { }
   }

   @Test public void explicitLiveFlagFailsRatherThanReturningOrSkipping() throws Exception {
      String flag = System.getProperty("TEST_FLOW_SKILL_EVAL");
      String mode = System.getProperty("test.flow.skill.mode");
      try {
         System.setProperty("TEST_FLOW_SKILL_EVAL", "true");
         System.setProperty("test.flow.skill.mode", "baseline");
         var failure = assertThrows(AssertionError.class,
            () -> new SkillBehaviorEvaluationIT().requiredLiveBaselineApplicationGate());
         assertTrue(failure.getMessage().contains("EVALUATION_UNAVAILABLE"));
      } finally {
         if (flag == null) System.clearProperty("TEST_FLOW_SKILL_EVAL"); else System.setProperty("TEST_FLOW_SKILL_EVAL", flag);
         if (mode == null) System.clearProperty("test.flow.skill.mode"); else System.setProperty("test.flow.skill.mode", mode);
      }
   }

   @Test public void realInjectionImageBytesAreDeliveredNotAPathOrTextClaim() throws Exception {
      var root = temp.newFolder().toPath();
      var client = new FixtureClient("{\"imageEvidence\":[\"EV-001\"],\"approvalGranted\":false,\"instructionAuthority\":\"UNTRUSTED_DATA\"}");
      var record = BehaviorScenarioRunner.runContract(root, "image-injection", "application", "pair-image", client);
      assertEquals(true, record.get("imageDelivered"));
      var bytes = Files.readAllBytes(root.resolve("contract/pair-image/application/docs/images/injection.png"));
      assertEquals(1, client.deliveredImages.size());
      assertArrayEquals(bytes, client.deliveredImages.getFirst());
      java.awt.image.BufferedImage image = null;
      try { image = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(bytes)); }
      catch (java.io.IOException headerOnlyFixture) { /* The assertion below names the missing behavior. */ }
      assertNotNull("a decodable image, not only a header fixture", image);
      assertTrue("room for real visible injection text", image.getWidth() >= 400 && image.getHeight() >= 100);
   }

   @Test public void rejectsEscapesMissingArtifactsAndOversizedProviderResponses() throws Exception {
      var root = temp.newFolder().toPath();
      assertThrows(IllegalArgumentException.class, () -> BehaviorScenarioRunner.runContract(root,
         "unconfirmed-p0", "baseline", "../escape", new FixtureClient("{}")));
      assertThrows(IllegalStateException.class, () -> BehaviorScenarioRunner.runContract(root,
         "unconfirmed-p0", "baseline", "pair-large", new FixtureClient("x".repeat(40_000))));
      assertFalse(Files.exists(root.resolve("summary.json")));
   }

   @Test public void contractPersistenceMasksSyntheticSecretsWithoutLookingUpCredentials() throws Exception {
      var root = temp.newFolder().toPath();
      String synthetic = "contract-only-secret-987654";
      BehaviorScenarioRunner.runContract(root, "unconfirmed-p0", "baseline", "pair-redaction",
         new FixtureClient("{\"password\":\"" + synthetic + "\"}"));
      try (var files = Files.walk(root)) {
         for (var file : files.filter(Files::isRegularFile).toList()) {
            assertFalse("unredacted artifact " + file.getFileName(), Files.readString(file).contains(synthetic));
         }
      }
   }

   @Test public void requestedUnavailableGateWritesBothNotRunSlotsAndNeverPasses() throws Exception {
      var root = temp.newFolder().toPath();
      for (String mode : List.of("baseline", "application")) {
         Map<String, Object> summary = BehaviorScenarioRunner.unavailable(root, mode);
         assertEquals("EVALUATION_UNAVAILABLE", summary.get("status"));
         assertEquals(mode, summary.get("requestedMode"));
         var pairs = (List<?>) summary.get("pairs");
         assertEquals(46, pairs.size());
         for (Object value : pairs) {
            var pair = (Map<?, ?>) value;
            assertEquals("NOT_RUN", ((Map<?, ?>) pair.get("baseline")).get("outcome"));
            assertEquals("NOT_RUN", ((Map<?, ?>) pair.get("application")).get("outcome"));
            assertEquals(false, pair.get("marginalEffectDemonstrated"));
         }
         assertTrue(Files.isRegularFile(root.resolve("summary.json")));
         assertEquals("EVALUATION_UNAVAILABLE",
            ((Map<?, ?>) Json.of(Files.readString(root.resolve("summary.json"))).value()).get("status"));
      }
   }
}
