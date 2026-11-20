package io.karatelabs.ext.testflow.skills;

import java.nio.file.*;
import java.util.*;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

/** No source/config/key/client; temporary malformed controller-shaped data cannot activate dispatch. */
public class ControlledEvaluationFullEntryTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();
   @Test public void retiredV10RunDeniesInMemoryEvenWithItsFormerExactAuthorization() throws Exception {
      Path root = temp.newFolder().toPath(); var before = ControlledEvaluationFormatTest.snapshot(root);
      for (String phase : List.of("host-composition-v10-run", "host-composition-v10-full", "full")) {
         var result = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, SkillBehaviorEvaluationIT.HOST_AUTHORIZATION, phase, "never-load.fixture");
         assertEquals("HOST_COMPOSITION_V10_RETIRED_ZERO_DISPATCH", result.get("reason"));
         ControlledEvaluationFormatTest.assertSnapshot(before, root);
      }
   }
   @Test public void exactNewSelectorsDoNotReplaceActivationAndSummaryIsPure() throws Exception {
      Path root = temp.newFolder().toPath(); var before = ControlledEvaluationFormatTest.snapshot(root);
      String auth = "deepseek-flash-360-full-independent-v11-2026-11-13";
      var result = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, auth, "full-independent-v11-run", "never-load.fixture");
      assertEquals("FULL_INDEPENDENT_V11_ACTIVATION_REJECTED_ZERO_DISPATCH", result.get("reason"));
      assertEquals("INCOMPLETE", result.get("status")); assertEquals("UNVERIFIED", result.get("inheritedAttemptsReserved"));
      ControlledEvaluationFormatTest.assertSnapshot(before, root);
      for (String phase : List.of("full-independent-v11-full", "full-independent-v11-smoke")) {
         assertEquals("FULL_INDEPENDENT_V11_EXPLICIT_AUTHORIZATION_AND_RUN_REQUIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, auth, phase, "never-load.fixture").get("reason"));
         ControlledEvaluationFormatTest.assertSnapshot(before, root);
      }
      assertEquals("FULL_INDEPENDENT_V11_EXPLICIT_AUTHORIZATION_AND_RUN_REQUIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, false, auth, "full-independent-v11-run", "never-load.fixture").get("reason"));
      var summary = SkillBehaviorEvaluationIT.requestedEvaluation(root, false, "", "full-independent-v11-summary", "never-load.fixture");
      assertEquals("full-independent-v11", summary.get("operationVersion")); assertEquals("INCOMPLETE", summary.get("status")); assertEquals("UNKNOWN", summary.get("attemptsReserved"));
      ControlledEvaluationFormatTest.assertSnapshot(before, root);
   }
   @Test public void malformedStaleAndSymlinkedActivationRejectBeforeConfigurationOrSourceAccess() throws Exception {
      Path root = temp.newFolder().toPath();
      Path activation = root.resolve(".superpowers/sdd/2026-11-09-test-flow-05-integration-and-release/task-5-full-independent-v11-activation.json");
      Files.createDirectories(activation.getParent());
      for (String invalid : List.of("{", "[]", "{}", "{\"kind\":\"FULL_INDEPENDENT_V11_CONTROLLER_ACTIVATION\",\"dispatchEnabled\":true,\"currentBuildDigest\":\"stale\"}")) {
         Files.writeString(activation, invalid); var before = ControlledEvaluationFormatTest.snapshot(root);
         assertEquals("FULL_INDEPENDENT_V11_ACTIVATION_REJECTED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true,
            "deepseek-flash-360-full-independent-v11-2026-11-13", "full-independent-v11-run", "never-load.fixture").get("reason"));
         ControlledEvaluationFormatTest.assertSnapshot(before, root);
      }
      Files.delete(activation); Path outside = temp.newFile().toPath(); Files.writeString(outside, "{}"); Files.createSymbolicLink(activation, outside);
      assertEquals("FULL_INDEPENDENT_V11_ACTIVATION_REJECTED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true,
         "deepseek-flash-360-full-independent-v11-2026-11-13", "full-independent-v11-run", "never-load.fixture").get("reason"));
      assertTrue(Files.isSymbolicLink(activation)); assertEquals("{}", Files.readString(outside));
   }
   @Test public void v12RunRejectsAbsentAndMisversionedActivationBeforeConfiguration() throws Exception {
      Path root = temp.newFolder().toPath();
      var before = ControlledEvaluationFormatTest.snapshot(root);
      assertEquals("FULL_INDEPENDENT_V12_EXPLICIT_AUTHORIZATION_AND_RUN_REQUIRED_ZERO_DISPATCH",
         SkillBehaviorEvaluationIT.requestedEvaluation(root, true, SkillBehaviorEvaluationIT.FULL_AUTHORIZATION,
            ClosedFullSpend.V12 + "-run", "never-load.fixture").get("reason"));
      assertEquals("FULL_INDEPENDENT_V12_ACTIVATION_REJECTED_ZERO_DISPATCH",
         SkillBehaviorEvaluationIT.requestedEvaluation(root, true, ClosedFullSpend.AUTHORIZATION,
            ClosedFullSpend.V12 + "-run", "never-load.fixture").get("reason"));
      assertEquals("FULL_INDEPENDENT_V12_PREFLIGHT_REJECTED_ZERO_DISPATCH",
         SkillBehaviorEvaluationIT.requestedEvaluation(root, false, "", ClosedFullSpend.V12 + "-preflight", "never-load.fixture").get("reason"));
      ControlledEvaluationFormatTest.assertSnapshot(before, root);

      var legacy = validFixture();
      write(legacy.root(), P + "task-5-full-independent-v12-activation.json", json(legacy.activation()));
      var legacyBytes = ControlledEvaluationFormatTest.snapshot(legacy.root());
      assertEquals("FULL_INDEPENDENT_V12_ACTIVATION_REJECTED_ZERO_DISPATCH",
         SkillBehaviorEvaluationIT.requestedEvaluation(legacy.root(), true, ClosedFullSpend.AUTHORIZATION,
            ClosedFullSpend.V12 + "-run", "never-load.fixture").get("reason"));
      ControlledEvaluationFormatTest.assertSnapshot(legacyBytes, legacy.root());
   }
   private static final String P = ".superpowers/sdd/2026-11-09-test-flow-05-integration-and-release/";
   private static final String ACTIVATION = P + "task-5-full-independent-v11-activation.json", MANIFEST = P + "task-5-full-independent-v11-source-manifest.json",
      REVIEW = P + "task-5-full-independent-v11-review-disposition.json", PREFLIGHT = P + "task-5-full-independent-v11-preflight.json";
   private static final String BUDGET = "b676d9e6151232245d0bcfea8bbdc74602202aff4fcc6ebd955e89fcf41feec2";
   // Exact public conditional-budget receipt bytes, not a new approval or a synthetic paid-source adapter.
   // Every controller-shaped file below lives only in a test-owned TemporaryFolder with NO historical source/config.
   private static final String BUDGET_BYTES = """
{
  "kind": "HUMAN_APPROVED_NEW_BUDGET_ENVELOPE_NOT_OPERATION_ACTIVATION",
  "recordedAt": "2026-11-13T17:22:43.846164+08:00",
  "question": "当前已用266/276次请求，LIVE仍有6项失败。是否允许在完成离线修复、复审和实际范围核验后，为一次全量独立验收新增最多94次请求，将累计上限调整为360？",
  "humanSelectedAnswer": "允许上限360",
  "humanExplicitBudgetApproval": true,
  "priorReserved": 266,
  "priorGlobalLimit": 276,
  "newGlobalCeiling": 360,
  "maxNewRequests": 94,
  "conditions": [
    "offline_root_cause_repair",
    "offline_verification",
    "independent_review",
    "actual_scope_and_owning_source_validation",
    "separate_once_only_activation_before_dispatch"
  ],
  "fullIndependentEvaluationRequired": true,
  "operationActivated": false,
  "dispatchEnabled": false,
  "actualNewRequests": 0,
  "priorLiveStatus": "FAIL",
  "productAcceptance": "INCOMPLETE",
  "noAutomaticRetry": true,
  "noOldCohortReopen": true,
  "noReleaseOrOtherExternalAuthority": true,
  "unchangedProvider": {
    "service": "deepseek",
    "model": "deepseek-flash",
    "endpoint": "https://api.deepseek.com/anthropic/v1/messages",
    "maxTokens": 2048,
    "stream": true,
    "thinking": {
      "type": "disabled"
    },
    "secretReference": "ANTHROPIC_API_KEY"
  }
}
""";
   private static Map<String, Object> map(Object... entries) {
      var value = new LinkedHashMap<String, Object>(); for (int i = 0; i < entries.length; i += 2) value.put((String) entries[i], entries[i + 1]); return value;
   }
   private static String json(Object value) { return io.karatelabs.common.Json.of(value).toStringPretty(); }
   private static void write(Path root, String path, String text) throws Exception { Files.createDirectories(root.resolve(path).getParent()); Files.writeString(root.resolve(path), text); }
   private static Map<String, Object> reference(String path, String text) { return map("path", path, "sha256", io.karatelabs.ext.common.Sha256.a(text)); }
   record ActivationFixture(Path root, Map<String, Object> activation, Map<String, Object> manifest, Map<String, Object> review, Map<String, Object> preflight) {
      void write() throws Exception {
         ControlledEvaluationFullEntryTest.write(root, MANIFEST, json(manifest)); ControlledEvaluationFullEntryTest.write(root, REVIEW, json(review)); ControlledEvaluationFullEntryTest.write(root, PREFLIGHT, json(preflight));
         activation.put("sourceManifest", reference(MANIFEST, json(manifest))); activation.put("reviewDisposition", reference(REVIEW, json(review))); activation.put("preflight", reference(PREFLIGHT, json(preflight)));
         ControlledEvaluationFullEntryTest.write(root, ACTIVATION, json(activation));
      }
   }
   private ActivationFixture validFixture() throws Exception {
      Path root = temp.newFolder().toPath(); var source = ControlledEvaluationSession.approvedV10Source(root); String build = ControlledEvaluationSession.currentBuildDigest();
      assertEquals("fixture must have the exact pinned conditional-budget bytes", BUDGET, io.karatelabs.ext.common.Sha256.a(BUDGET_BYTES));
      write(root, P + "task-5-next360-human-budget-approval.json", BUDGET_BYTES);
      var files = new ArrayList<Map<String, Object>>(); var paths = new ArrayList<String>(); String javaPrefix = "karate-ext/src/test/java/io/karatelabs/ext/testflow/skills/";
      for (String type : List.of("BehaviorScenarioRunner", "EvaluationDecisionContract", "ControlledEvaluationSession", "ControlledEvaluationCohort", "ControlledEvaluationConfig", "ControlledEvaluationTransport", "SkillBehaviorEvaluationIT", "SyntheticExtraTest")) paths.add(javaPrefix + type + ".java");
      for (String file : List.of("contract-v9-source-pins.json", "frozen-base-d1a30c90.json", "frozen-format-v6-base-0aea7741.json", "frozen-format-v9-base-d0fe7e77.json", "frozen-host-composition-v10.json", "host-composition-v10-source-pins.json", "oracles.json", "scenarios.json", "token-v8-predecessor-pins.json")) paths.add("karate-ext/src/test/resources/test-flow-behaviors/" + file);
      paths.addAll(List.of("docs/test-flow.md", "docs/test-flow-skill-evaluation.md"));
      for (String path : paths) { String text = "synthetic schema fixture, not reviewed source: " + path + "\n"; write(root, path, text);
         files.add(map("path", path, "bytes", text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length, "sha256", io.karatelabs.ext.common.Sha256.a(text))); }
      var manifest = map("kind", "FULL_INDEPENDENT_V11_SOURCE_MANIFEST", "currentBuildDigest", build, "files", files); String manifestSha = io.karatelabs.ext.common.Sha256.a(json(manifest));
      var review = map("kind", "FULL_INDEPENDENT_V11_REVIEW_DISPOSITION", "disposition", "PASS", "independent", true, "reviewScope", "spec-and-quality", "currentBuildDigest", build,
         "sourceManifestSha256", manifestSha, "sourceBuildDigest", source.buildDigest(), "sourceTailHash", source.finalHash(), "budgetApprovalSha256", BUDGET);
      String destination = root.resolve(P + "live-cohort-deepseek-flash-2026-11-13-full-independent-v11").toString(), claim = destination + ".claim";
      var preflight = map("kind", "FULL_INDEPENDENT_V11_PREFLIGHT", "disposition", "PASS", "currentBuildDigest", build, "sourceManifestSha256", manifestSha,
         "sourceBuildDigest", source.buildDigest(), "sourceTailHash", source.finalHash(), "budgetApprovalSha256", BUDGET, "destination", destination, "claim", claim,
         "originalPinnedFileCount", 538, "authenticatedHistoricalRecordCount", 248, "currentInputSlotCount", 92, "inheritedRequests", 266, "maxNewRequests", 94, "globalMaximum", 360,
         "destinationAbsent", true, "claimAbsent", true, "dispatchEnabled", false);
      var activation = map("kind", "FULL_INDEPENDENT_V11_CONTROLLER_ACTIVATION", "operationVersion", "full-independent-v11", "formatVersion", "format-v9", "stageSystemLayout", "guidance-before-host-v1",
         "phase", "full-independent-v11-run", "authorization", SkillBehaviorEvaluationIT.FULL_AUTHORIZATION, "dispatchEnabled", true, "inheritedRequests", 266, "maxNewRequests", 94, "globalMaximum", 360,
         "currentBuildDigest", build, "sourceBuildDigest", source.buildDigest(), "sourceTailHash", source.finalHash(), "destination", destination, "claim", claim,
         "requestProfile", ControlledEvaluationSession.TOKEN_PROFILE, "requestOptions", map("thinking", map("type", "disabled")), "budgetApprovalSha256", BUDGET);
      var fixture = new ActivationFixture(root, activation, manifest, review, preflight); fixture.write(); requireGate(root); return fixture;
   }
   @Test public void paidV12WriterIsReadOnlyEvenWithItsFormerAuthority() throws Exception {
      verifySuccessorAuthority(ClosedFullSpend.V12);
   }

   @Test public void paidV13WriterIsReadOnlyEvenWithItsFormerAuthority() throws Exception {
      verifySuccessorAuthority(ClosedFullSpend.V13);
   }

   @Test public void paidV14WriterIsReadOnlyEvenWithItsFormerAuthority() throws Exception {
      verifySuccessorAuthority(ClosedFullSpend.V14);
   }

   @Test public void paidV15WriterRequiresItsOwnAuthorityAndExactScope() throws Exception {
      verifySuccessorAuthority(ClosedFullSpend.V15);
   }

   private void verifySuccessorAuthority(String operation) throws Exception {
      boolean v15 = operation.equals(ClosedFullSpend.V15);
      boolean v14 = operation.equals(ClosedFullSpend.V14);
      boolean v13 = operation.equals(ClosedFullSpend.V13);
      String kind = operation.replace('-', '_').toUpperCase(Locale.ROOT);
      String closed = "closed paid scopes are read-only";
      String requiredAuthority = v15 ? "v15 writer authority required" : closed;
      int inherited = v15 ? 642 : v14 ? 548 : v13 ? 454 : 360;
      int ceiling = v14 || v15 ? 1000 : 600;
      var fixture = validFixture();
      Path root = fixture.root();
      var source = ControlledEvaluationSession.approvedV10Source(root);
      var spent = successorSpend(source, operation);
      var before = ControlledEvaluationFormatTest.snapshot(root);
      assertEquals(requiredAuthority, assertThrows(IllegalStateException.class,
         () -> ControlledEvaluationSession.openFull(source, spent)).getMessage());
      ControlledEvaluationFormatTest.assertSnapshot(before, root);

      var other = ControlledEvaluationSession.approvedV10Source(root);
      var otherSpent = successorSpend(other, operation);
      String prefix = P + "task-5-" + operation + "-";
      if (v14 || v15) {
         assertSuccessorSelectorRejectsWithoutConfig(root, spent, kind + "_ACTIVATION_REJECTED_ZERO_DISPATCH");
         write(root, prefix + "activation.json", json(fixture.activation()));
         assertSuccessorSelectorRejectsWithoutConfig(root, spent, kind + "_ACTIVATION_REJECTED_ZERO_DISPATCH");
      }
      String budget = v15 ? """
         {
           "kind": "HUMAN_APPROVED_NEW_BUDGET_ENVELOPE_NOT_OPERATION_ACTIVATION",
           "operatorMessages": [
             "增加预算到1000",
             "按方案修复，再完成验收"
           ],
           "operationVersion": "full-independent-v15",
           "priorReserved": 642,
           "priorGlobalLimit": 1000,
           "newGlobalCeiling": 1000,
           "maxNewRequests": 94,
           "freshSlotCount": 92,
           "singleOperationMaximumCumulative": 736,
           "requiresOfflineVerification": true,
           "requiresIndependentSpecAndQualityReview": true,
           "requiresSeparatePreflightAndActivation": true,
           "noOldCohortReopen": true,
           "noAutomaticRetry": true,
           "dispatchEnabled": false
         }
         """ : v14 ? """
         {
           "kind": "HUMAN_APPROVED_NEW_BUDGET_ENVELOPE_NOT_OPERATION_ACTIVATION",
           "operatorMessages": [
             "继续完成剩余达到交付的验证",
             "增加预算到1000"
           ],
           "operationVersion": "full-independent-v14",
           "priorReserved": 548,
           "priorGlobalLimit": 600,
           "newGlobalCeiling": 1000,
           "maxNewRequests": 94,
           "freshSlotCount": 92,
           "singleOperationMaximumCumulative": 642,
           "requiresOfflineVerification": true,
           "requiresIndependentSpecAndQualityReview": true,
           "requiresSeparatePreflightAndActivation": true,
           "noOldCohortReopen": true,
           "noAutomaticRetry": true,
           "dispatchEnabled": false
         }
         """ : v13 ? """
         {
           "kind": "HUMAN_APPROVED_NEW_BUDGET_ENVELOPE_NOT_OPERATION_ACTIVATION",
           "operatorMessages": [
             "允许所有授权，继续完成测试交付"
           ],
           "operationVersion": "full-independent-v13",
           "priorReserved": 454,
           "priorGlobalLimit": 600,
           "newGlobalCeiling": 600,
           "maxNewRequests": 94,
           "freshSlotCount": 92,
           "singleOperationMaximumCumulative": 548,
           "requiresOfflineVerification": true,
           "requiresIndependentSpecAndQualityReview": true,
           "requiresSeparatePreflightAndActivation": true,
           "noOldCohortReopen": true,
           "noAutomaticRetry": true,
           "dispatchEnabled": false
         }
         """ : """
         {
           "kind": "HUMAN_APPROVED_NEW_BUDGET_ENVELOPE_NOT_OPERATION_ACTIVATION",
           "operatorMessages": [
             "允许付费测试的激活",
             "上限设为600",
             "新增独立入口，完成离线验证"
           ],
           "operationVersion": "full-independent-v12",
           "priorReserved": 360,
           "priorGlobalLimit": 360,
           "newGlobalCeiling": 600,
           "maxNewRequests": 94,
           "freshSlotCount": 92,
           "singleOperationMaximumCumulative": 454,
           "requiresOfflineVerification": true,
           "requiresIndependentSpecAndQualityReview": true,
           "requiresSeparatePreflightAndActivation": true,
           "noOldCohortReopen": true,
           "noAutomaticRetry": true,
           "dispatchEnabled": false
         }
         """;
      String budgetFile = switch (operation) {
         case ClosedFullSpend.V15 -> "task-5-v15-next1000-human-budget-scope.json";
         case ClosedFullSpend.V14 -> "task-5-v14-next1000-human-budget-scope.json";
         case ClosedFullSpend.V13 -> "task-5-v13-next600-human-budget-scope.json";
         default -> "task-5-next600-human-budget-scope.json";
      };
      write(root, P + budgetFile, budget);
      String budgetHash = io.karatelabs.ext.common.Sha256.a(budget);
      String addedPath = "karate-ext/src/test/java/io/karatelabs/ext/testflow/skills/ClosedFullSpend.java";
      String addedText = "synthetic schema fixture\n";
      write(root, addedPath, addedText);
      ((List<Map<String, Object>>) fixture.manifest().get("files")).add(map(
         "path", addedPath, "bytes", addedText.length(), "sha256", io.karatelabs.ext.common.Sha256.a(addedText)));

      fixture.manifest().put("kind", kind + "_SOURCE_MANIFEST");
      String manifest = json(fixture.manifest());
      write(root, prefix + "source-manifest.json", manifest);
      String manifestHash = io.karatelabs.ext.common.Sha256.a(manifest);
      fixture.review().putAll(map("kind", kind + "_REVIEW_DISPOSITION",
         "budgetApprovalSha256", budgetHash, "sourceManifestSha256", manifestHash));
      String review = json(fixture.review());
      write(root, prefix + "review-disposition.json", review);

      String destination = root.resolve(P + spent.destinationDirectory()).toString();
      fixture.preflight().putAll(map("kind", kind + "_PREFLIGHT",
         "budgetApprovalSha256", budgetHash, "sourceManifestSha256", manifestHash,
         "inheritedRequests", inherited, "globalMaximum", ceiling, "destination", destination,
         "claim", destination + ".claim"));
      String preflight = json(fixture.preflight());
      write(root, prefix + "preflight.json", preflight);
      fixture.activation().putAll(map("kind", kind + "_CONTROLLER_ACTIVATION",
         "operationVersion", operation, "phase", operation + "-run",
         "authorization", spent.authorization(), "budgetApprovalSha256", budgetHash,
         "inheritedRequests", inherited, "globalMaximum", ceiling, "destination", destination,
         "claim", destination + ".claim",
         "sourceManifest", reference(prefix + "source-manifest.json", manifest),
         "reviewDisposition", reference(prefix + "review-disposition.json", review),
         "preflight", reference(prefix + "preflight.json", preflight)));
      write(root, prefix + "activation.json", json(fixture.activation()));

      var authority = successorAuthority(root, source, operation);
      var different = v15 ? ClosedFullSpend.approvedV14(source) : ClosedFullSpend.approvedV15(source);
      assertEquals(v15 ? closed : "v15 writer authority required", assertThrows(IllegalStateException.class,
         () -> ControlledEvaluationSession.openFull(source, different, authority)).getMessage());
      assertEquals(closed, assertThrows(IllegalStateException.class,
         () -> ControlledEvaluationSession.openFull(source, null, authority)).getMessage());
      assertFalse(Files.exists(root.resolve(P + ClosedFullSpend.V11_DIRECTORY + ".claim")));
      assertFalse(Files.exists(root.resolve(P + different.destinationDirectory() + ".claim")));
      assertEquals(requiredAuthority, assertThrows(IllegalStateException.class,
         () -> ControlledEvaluationSession.openFull(other, otherSpent, authority)).getMessage());
      var missing = assertThrows(IllegalStateException.class,
         () -> ControlledEvaluationSession.openFull(source, spent, authority));
      if (v15) {
         assertTrue(missing.getMessage().startsWith(operation + " missing"));
         assertSuccessorSelectorRejectsWithoutConfig(root, spent, kind + "_MISSING_OR_INCONSISTENT");
      } else {
         assertEquals(closed, missing.getMessage());
      }
      assertFalse(Files.exists(Path.of(destination)));
      assertFalse(Files.exists(Path.of(destination + ".claim")));

      fixture.activation().put("globalMaximum", ceiling + 1);
      write(root, prefix + "activation.json", json(fixture.activation()));
      assertThrows(IllegalStateException.class, () -> successorAuthority(root, source, operation));
      assertEquals(v15 ? "controller activation binding rejected" : closed, assertThrows(IllegalStateException.class,
         () -> ControlledEvaluationSession.openFull(source, spent, authority)).getMessage());
      assertFalse(Files.exists(Path.of(destination + ".claim")));
   }

   private static void assertSuccessorSelectorRejectsWithoutConfig(Path root, ClosedFullSpend scope, String reason) throws Exception {
      var before = ControlledEvaluationFormatTest.snapshot(root);
      var result = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, scope.authorization(),
         scope.operationVersion() + "-run", "never-load.fixture");
      assertEquals("INCOMPLETE", result.get("status"));
      assertEquals(reason, result.get("reason"));
      ControlledEvaluationFormatTest.assertSnapshot(before, root);
   }

   private static ClosedFullSpend successorSpend(ControlledEvaluationSession.V10Source source, String operation) {
      return switch (operation) {
         case ClosedFullSpend.V15 -> ClosedFullSpend.approvedV15(source);
         case ClosedFullSpend.V14 -> ClosedFullSpend.approvedV14(source);
         case ClosedFullSpend.V13 -> ClosedFullSpend.approvedV13(source);
         case ClosedFullSpend.V12 -> ClosedFullSpend.approved(source);
         default -> throw new IllegalArgumentException(operation);
      };
   }

   private static SkillBehaviorEvaluationIT.FullWriterAuthority successorAuthority(Path root,
         ControlledEvaluationSession.V10Source source, String operation) {
      return switch (operation) {
         case ClosedFullSpend.V15 -> SkillBehaviorEvaluationIT.v15WriterAuthority(root, source);
         case ClosedFullSpend.V14 -> SkillBehaviorEvaluationIT.v14WriterAuthority(root, source);
         case ClosedFullSpend.V13 -> SkillBehaviorEvaluationIT.v13WriterAuthority(root, source);
         case ClosedFullSpend.V12 -> SkillBehaviorEvaluationIT.v12WriterAuthority(root, source);
         default -> throw new IllegalArgumentException(operation);
      };
   }

   private static void requireGate(Path root) throws Exception {
      Class<?> type = Arrays.stream(SkillBehaviorEvaluationIT.class.getDeclaredClasses()).filter(c -> c.getSimpleName().equals("FullActivation")).findFirst().orElseThrow();
      var method = type.getDeclaredMethod("require", Path.class, ControlledEvaluationSession.V10Source.class); method.setAccessible(true);
      method.invoke(null, root, ControlledEvaluationSession.approvedV10Source(root));
   }
   private static void rejects(ActivationFixture fixture, String mutation) throws Exception {
      var before = ControlledEvaluationFormatTest.snapshot(fixture.root());
      var failure = assertThrows(mutation, java.lang.reflect.InvocationTargetException.class, () -> requireGate(fixture.root()));
      assertTrue(mutation, failure.getCause() instanceof IllegalStateException); assertEquals(mutation, "controller activation binding rejected", failure.getCause().getMessage());
      assertEquals(mutation, "FULL_INDEPENDENT_V11_ACTIVATION_REJECTED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(fixture.root(), true, SkillBehaviorEvaluationIT.FULL_AUTHORIZATION, "full-independent-v11-run", "never-load.fixture").get("reason"));
      ControlledEvaluationFormatTest.assertSnapshot(before, fixture.root());
   }
   @Test public void otherwiseValidControllerReceiptRejectsEveryIndependentActivationBinding() throws Exception {
      // A malformed receipt cannot discriminate these guards; every case first passes the complete private production gate.
      for (var mutation : map("kind", "wrong", "operationVersion", "host-composition-v10", "formatVersion", "format-v6", "stageSystemLayout", "prefix-first", "phase", "summary", "authorization", "wrong", "dispatchEnabled", false,
            "inheritedRequests", 265, "maxNewRequests", 95, "globalMaximum", 361, "currentBuildDigest", "f".repeat(64), "sourceBuildDigest", "f".repeat(64), "sourceTailHash", "f".repeat(64),
            "destination", "/outside", "claim", "/outside.claim", "requestProfile", "omitted", "requestOptions", map("thinking", map("type", "enabled")), "budgetApprovalSha256", "f".repeat(64)).entrySet()) {
         var fixture = validFixture(); fixture.activation().put(mutation.getKey(), mutation.getValue()); fixture.write(); rejects(fixture, "activation/" + mutation.getKey());
      }
   }
   @Test public void otherwiseValidReceiptsRejectDeepManifestReviewAndPreflightBindingMutations() throws Exception {
      for (String receipt : List.of("review", "preflight")) {
         var mutations = map("kind", "wrong", "disposition", "FAIL", "currentBuildDigest", "f".repeat(64), "sourceManifestSha256", "f".repeat(64), "sourceBuildDigest", "f".repeat(64), "sourceTailHash", "f".repeat(64), "budgetApprovalSha256", "f".repeat(64));
         if (receipt.equals("review")) { mutations.put("independent", false); mutations.put("reviewScope", "quality-only"); }
         else mutations.putAll(map("destination", "/outside", "claim", "/outside.claim", "originalPinnedFileCount", 537, "authenticatedHistoricalRecordCount", 247, "currentInputSlotCount", 91,
            "inheritedRequests", 265, "maxNewRequests", 95, "globalMaximum", 361, "destinationAbsent", false, "claimAbsent", false, "dispatchEnabled", true));
         for (var mutation : mutations.entrySet()) {
            var fixture = validFixture(); (receipt.equals("review") ? fixture.review() : fixture.preflight()).put(mutation.getKey(), mutation.getValue());
            fixture.write(); rejects(fixture, receipt + "/" + mutation.getKey());
         }
      }
      for (String mutation : List.of("kind", "build", "missing-file", "duplicate-file", "wrong-file-path", "wrong-file-sha", "wrong-file-bytes", "input-drift", "budget-bytes")) {
         var fixture = validFixture(); var files = (List<Map<String, Object>>) fixture.manifest().get("files");
         switch (mutation) {
            case "kind" -> fixture.manifest().put("kind", "wrong"); case "build" -> fixture.manifest().put("currentBuildDigest", "f".repeat(64));
            case "missing-file" -> files.removeLast(); case "duplicate-file" -> files.add(files.getFirst());
            case "wrong-file-path" -> files.getFirst().put("path", "outside.java"); case "wrong-file-sha" -> files.getFirst().put("sha256", "f".repeat(64)); case "wrong-file-bytes" -> files.getFirst().put("bytes", 0);
         }
         fixture.write();
         if (mutation.equals("input-drift")) Files.writeString(fixture.root().resolve((String) files.getFirst().get("path")), "changed after manifest capture");
         if (mutation.equals("budget-bytes")) Files.writeString(fixture.root().resolve(P + "task-5-next360-human-budget-approval.json"), "not the pinned conditional approval");
         rejects(fixture, "manifest/" + mutation);
      }
      for (String field : List.of("sourceManifest", "reviewDisposition", "preflight")) for (String binding : List.of("path", "sha256")) {
         var fixture = validFixture(); BehaviorScenarioRunner.object(fixture.activation().get(field)).put(binding, binding.equals("path") ? P + "wrong.json" : "f".repeat(64));
         write(fixture.root(), ACTIVATION, json(fixture.activation())); rejects(fixture, field + "/" + binding);
      }
   }
   @Test public void schemaValidTemporaryReceiptDoesNotReplaceOwningSourceAndCannotLoadConfiguration() throws Exception {
      var fixture = validFixture(); var before = ControlledEvaluationFormatTest.snapshot(fixture.root());
      var result = SkillBehaviorEvaluationIT.requestedEvaluation(fixture.root(), true, SkillBehaviorEvaluationIT.FULL_AUTHORIZATION, "full-independent-v11-run", "never-load.fixture");
      assertEquals("FULL_INDEPENDENT_V11_MISSING_OR_INCONSISTENT", result.get("reason")); assertEquals("INCOMPLETE", result.get("status")); assertEquals("UNVERIFIED", result.get("inheritedAttemptsReserved"));
      ControlledEvaluationFormatTest.assertSnapshot(before, fixture.root());
   }
}
