package io.karatelabs.ext.testflow.skills;

import java.nio.file.Files;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class ControlledEvaluationEntryTest {
   @Rule public TemporaryFolder temp = new TemporaryFolder();

   @Test public void hostV10WrongAuthorizationOrPhaseRejectsBeforeAnySourceOrConfigAccess() throws Exception {
      var root = temp.newFolder().toPath(); Files.writeString(root.resolve("fixture.env"), "INVALID MUST NOT LOAD");
      var old = root.resolve(SkillBehaviorEvaluationIT.COHORT).resolveSibling("live-cohort-deepseek-flash-2026-11-13-contract-v9");
      Files.createDirectories(old); Files.writeString(old.resolve("journal.jsonl"), "stopped source; must not open");
      var snapshot = ControlledEvaluationFormatTest.snapshot(old);
      String auth = "deepseek-flash-276-host-composition-v10-2026-11-13";
      for (String phase : new String[]{"host-composition-v10-full", "host-composition-v10-smoke", "full", "contract-v9-run"})
         assertEquals("HOST_COMPOSITION_V10_RETIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, auth, phase, "fixture.env").get("reason"));
      for (String wrong : new String[]{"", "wrong", SkillBehaviorEvaluationIT.CONTRACT_AUTHORIZATION})
         assertEquals("HOST_COMPOSITION_V10_RETIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, wrong, "host-composition-v10-run", "fixture.env").get("reason"));
      assertEquals("HOST_COMPOSITION_V10_RETIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, false, auth, "host-composition-v10-run", "fixture.env").get("reason"));
      ControlledEvaluationFormatTest.assertSnapshot(snapshot, old); assertFalse(Files.exists(old.resolve("cohort.lock")));
      assertFalse(Files.exists(old.resolveSibling("live-cohort-deepseek-flash-2026-11-13-host-composition-v10")));
      assertFalse(Files.exists(old.resolveSibling("live-cohort-deepseek-flash-2026-11-13-host-composition-v10.claim")));
      assertEquals("INVALID MUST NOT LOAD", Files.readString(root.resolve("fixture.env")));
   }

   @Test public void hostV10RetiresBeforeSourceAndDestinationAccessAndSummaryNeverLoadsConfig() throws Exception {
      var root = temp.newFolder().toPath(); Files.writeString(root.resolve("fixture.env"), "INVALID MUST NOT LOAD");
      String auth = "deepseek-flash-276-host-composition-v10-2026-11-13";
      var result = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, auth, "host-composition-v10-run", "fixture.env");
      assertEquals("HOST_COMPOSITION_V10_RETIRED_ZERO_DISPATCH", result.get("reason"));
      assertEquals("UNKNOWN", result.get("attemptsReserved")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
      var summary = SkillBehaviorEvaluationIT.requestedEvaluation(root, false, "", "host-composition-v10-summary", "fixture.env");
      assertEquals("HOST_COMPOSITION_V10_LOCKED_MISSING_OR_INCONSISTENT", summary.get("reason"));
      assertEquals("host-composition-v10", summary.get("operationVersion")); assertEquals("UNKNOWN", summary.get("attemptsReserved"));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT)));
      var target = root.resolve(SkillBehaviorEvaluationIT.COHORT).resolveSibling("live-cohort-deepseek-flash-2026-11-13-host-composition-v10");
      assertFalse(Files.exists(target)); assertFalse(Files.exists(target.resolveSibling(target.getFileName() + ".claim")));
      assertEquals("INVALID MUST NOT LOAD", Files.readString(root.resolve("fixture.env")));
   }

   @Test public void contractV9RetiresBeforeSourceConfigAndKeepsPureSummary() throws Exception {
      var root = temp.newFolder().toPath(); Files.writeString(root.resolve("fixture.env"), "INVALID MUST NOT LOAD");
      String auth = "deepseek-flash-276-contract-v9-2026-11-13";
      assertEquals("CONTRACT_V9_RETIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, auth, "contract-v9-run", "fixture.env").get("reason"));
      for (String phase : new String[]{"contract-v9-full", "token-v8-run", "full"})
         assertEquals("CONTRACT_V9_RETIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, auth, phase, "fixture.env").get("reason"));
      var old = root.resolve(SkillBehaviorEvaluationIT.COHORT).resolveSibling("live-cohort-deepseek-flash-2026-11-13-token-v8");
      Files.createDirectories(old); Files.writeString(old.resolve("journal.jsonl"), "must not inspect");
      var before = ControlledEvaluationFormatTest.snapshot(old);
      assertEquals("CONTRACT_V9_REQUIRED_V8_RETIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, SkillBehaviorEvaluationIT.TOKEN_AUTHORIZATION, "token-v8-run", "fixture.env").get("reason"));
      ControlledEvaluationFormatTest.assertSnapshot(before, old); assertFalse(Files.exists(old.resolve("cohort.lock")));
      assertEquals("UNKNOWN", SkillBehaviorEvaluationIT.requestedEvaluation(root, false, "", "contract-v9-summary", "fixture.env").get("attemptsReserved"));
   }

   @Test public void tokenV8AuthenticatesBeforeConfigAndRetiresCurrentV7InMemory() throws Exception {
      var root = temp.newFolder().toPath(); Files.writeString(root.resolve("fixture.env"), "INVALID MUST NOT LOAD");
      String auth = "deepseek-flash-276-token-v8-2026-11-13";
      assertEquals("CONTRACT_V9_REQUIRED_V8_RETIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, auth, "token-v8-run", "fixture.env").get("reason"));
      for (String phase : new String[]{"token-v8-full", "current-v7-run", "full"})
         assertEquals("CONTRACT_V9_REQUIRED_V8_RETIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, auth, phase, "fixture.env").get("reason"));
      assertEquals("CONTRACT_V9_REQUIRED_V8_RETIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, false, auth, "token-v8-run", "fixture.env").get("reason"));
      assertEquals("UNKNOWN", SkillBehaviorEvaluationIT.requestedEvaluation(root, false, "", "token-v8-summary", "fixture.env").get("attemptsReserved"));
      var old = root.resolve(SkillBehaviorEvaluationIT.COHORT).resolveSibling("live-cohort-deepseek-flash-2026-11-13-current-v7"); Files.createDirectories(old); Files.writeString(old.resolve("journal.jsonl"), "must not open");
      var before = ControlledEvaluationFormatTest.snapshot(old);
      assertEquals("TOKEN_V8_REQUIRED_V7_RETIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, SkillBehaviorEvaluationIT.CURRENT_AUTHORIZATION, "current-v7-run", "fixture.env").get("reason"));
      ControlledEvaluationFormatTest.assertSnapshot(before, old); assertFalse(Files.exists(old.resolve("cohort.lock")));
   }

   @Test public void currentV7AuthenticatesCarryBeforeConfigAndRetiresV6WithoutPredecessorAccess() throws Exception {
      var root = temp.newFolder().toPath(); Files.writeString(root.resolve("fixture.env"), "INVALID MUST NOT LOAD");
      String auth = "deepseek-flash-276-current-v7-2026-11-13";
      assertEquals("TOKEN_V8_REQUIRED_V7_RETIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, auth, "current-v7-run", "fixture.env").get("reason"));
      for (String phase : new String[]{"current-v7-full", "format-v6-run", "full", "image-injection"})
         assertEquals("TOKEN_V8_REQUIRED_V7_RETIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, auth, phase, "fixture.env").get("reason"));
      assertEquals("CURRENT_V7_REQUIRED_V6_RETIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, SkillBehaviorEvaluationIT.FORMAT_AUTHORIZATION, "format-v6-run", "fixture.env").get("reason"));
      assertEquals("UNKNOWN", SkillBehaviorEvaluationIT.requestedEvaluation(root, false, "", "current-v7-summary", "fixture.env").get("attemptsReserved"));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT))); // Not even an old lock/directory.
      var stopped = root.resolve(SkillBehaviorEvaluationIT.COHORT + "-format-v6"); Files.createDirectories(stopped); Files.writeString(stopped.resolve("journal.jsonl"), "untrusted stopped predecessor; must not inspect for retired run");
      var before = ControlledEvaluationFormatTest.snapshot(stopped);
      assertEquals("CURRENT_V7_REQUIRED_V6_RETIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, SkillBehaviorEvaluationIT.FORMAT_AUTHORIZATION, "full", "fixture.env").get("reason"));
      assertEquals("TOKEN_V8_REQUIRED_V7_RETIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, auth, "full", "fixture.env").get("reason"));
      ControlledEvaluationFormatTest.assertSnapshot(before, stopped); assertFalse(Files.exists(stopped.resolve("cohort.lock")));
   }

   @Test public void retiredFormatV6DeniesBeforeConfigAndRetainsPureHistoricalSummary() throws Exception {
      var root = temp.newFolder().toPath(); Files.writeString(root.resolve("fixture.env"), "INVALID MUST NOT LOAD");
      var result = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, "deepseek-flash-276-format-v6-2026-11-12", "format-v6-run", "fixture.env");
      assertEquals("CURRENT_V7_REQUIRED_V6_RETIRED_ZERO_DISPATCH", result.get("reason"));
      var old = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, SkillBehaviorEvaluationIT.PAIR_AUTHORIZATION, "image-pair-v5-run", "fixture.env");
      assertEquals("FORMAT_V6_REQUIRED_V5_RETIRED_ZERO_DISPATCH", old.get("reason"));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT + "-image-pair-v5")));
      for (String phase : new String[]{"format-v6-full", "image-v4-full", "image-pair-v5-run", "full", "candidate-count"}) {
         assertEquals("CURRENT_V7_REQUIRED_V6_RETIRED_ZERO_DISPATCH", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, "deepseek-flash-276-format-v6-2026-11-12", phase, "fixture.env").get("reason"));
      }
      assertEquals("UNKNOWN", SkillBehaviorEvaluationIT.requestedEvaluation(root, false, "", "format-v6-summary", "fixture.env").get("attemptsReserved"));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT + "-format-v6")));
   }

   @Test public void retiredImagePairV5DeniesBeforeConfigAndItsSummaryStaysPure() throws Exception {
      var root = temp.newFolder().toPath(); Files.writeString(root.resolve("fixture.env"), "INVALID CONFIG MUST NOT LOAD");
      String auth = "deepseek-flash-276-image-pair-v5-2026-11-12";
      var result = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, auth, "image-pair-v5-run", "fixture.env");
      assertEquals("FORMAT_V6_REQUIRED_V5_RETIRED_ZERO_DISPATCH", result.get("reason"));
      for (String phase : new String[]{"image-pair-v5-full", "image-v4-full", "image-v4-smoke", "full", "smoke", "candidate-count"}) {
         var denied = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, auth, phase, "fixture.env"); assertEquals("FORMAT_V6_REQUIRED_V5_RETIRED_ZERO_DISPATCH", denied.get("reason"));
      }
      assertEquals("UNKNOWN", SkillBehaviorEvaluationIT.requestedEvaluation(root, false, "", "image-pair-v5-summary", "fixture.env").get("attemptsReserved"));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT + "-image-pair-v5")));
   }

   @Test public void retiredImageV4CannotLoadConfigurationAndItsSummaryStaysPure() throws Exception {
      var root = temp.newFolder().toPath(); Files.writeString(root.resolve("fixture.env"), "INVALID CONFIG MUST NOT LOAD");
      var denied = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, SkillBehaviorEvaluationIT.IMAGE_AUTHORIZATION, "image-v4-smoke", "fixture.env");
      assertEquals("INCOMPLETE", denied.get("status")); assertEquals("IMAGE_V4_EXPLICIT_AUTHORIZATION_REQUIRED_ZERO_DISPATCH", denied.get("reason"));
      var summary = SkillBehaviorEvaluationIT.requestedEvaluation(root, false, "", "image-v4-summary", "fixture.env");
      assertEquals("IMAGE_V4_LINEAGE_LOCKED_MISSING_OR_INCONSISTENT", summary.get("reason"));
      assertEquals("UNKNOWN", summary.get("attemptsReserved"));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT + "-image-v4")));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT + "-image-v4.claim")));
   }

   @Test public void retiredV3ScopeAndOldSummariesCannotLoadConfiguration() throws Exception {
      var root = temp.newFolder().toPath(); Files.writeString(root.resolve("fixture.env"), "DO NOT LOAD");
      String authorization = "deepseek-flash-276-retry-v3-2026-11-12";
      var result = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, authorization, "retry-v3-smoke", "fixture.env");
      assertEquals("INCOMPLETE", result.get("status")); assertEquals("IMAGE_V4_EXPLICIT_AUTHORIZATION_REQUIRED_ZERO_DISPATCH", result.get("reason"));
      var summary = SkillBehaviorEvaluationIT.requestedEvaluation(root, false, "", "retry-v3-summary", "fixture.env");
      assertEquals("INCOMPLETE", summary.get("status")); assertEquals("RETRY_V3_LINEAGE_LOCKED_MISSING_OR_INCONSISTENT", summary.get("reason"));
      for (String phase : new String[]{"retry-v2-smoke", "retry-v2-full", "retry-v3-smoke", "retry-v3-full"}) {
         var legacy = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, SkillBehaviorEvaluationIT.RETRY_AUTHORIZATION, phase, "fixture.env");
         assertEquals("INCOMPLETE", legacy.get("status")); assertEquals("RETRY_V3_EXPLICIT_AUTHORIZATION_REQUIRED_ZERO_DISPATCH", legacy.get("reason"));
      }
      assertEquals("EVALUATION_UNAVAILABLE", SkillBehaviorEvaluationIT.requestedEvaluation(root, false, authorization, "retry-v3-smoke", "fixture.env").get("status"));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT)));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT + "-retry-v3")));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT + "-retry-v3.claim")));
   }

   @Test public void retiredAndMismatchedScopesNeverTouchPopulatedStoppedPredecessor() throws Exception {
      for (String authorization : new String[]{SkillBehaviorEvaluationIT.RETRY_AUTHORIZATION, SkillBehaviorEvaluationIT.AUTHORIZATION, SkillBehaviorEvaluationIT.V3_AUTHORIZATION, SkillBehaviorEvaluationIT.IMAGE_AUTHORIZATION, SkillBehaviorEvaluationIT.PAIR_AUTHORIZATION}) {
         for (String phase : new String[]{"retry-v2-smoke", "retry-v2-full", "smoke", "full", "retry-v3-smoke", "retry-v3-full", "image-v4-smoke", "image-v4-full"}) {
            var root = temp.newFolder().toPath();
            var synthetic = ControlledEvaluationSessionTest.predecessor(root, ControlledEvaluationConfig.loopback(12345).identity());
            var original = root.resolve(SkillBehaviorEvaluationIT.COHORT); Files.createDirectories(original.getParent()); Files.move(synthetic.root(), original);
            var before = new java.util.LinkedHashMap<String, byte[]>();
            try (var paths = Files.walk(original)) {
               for (var path : paths.filter(Files::isRegularFile).toList()) before.put(original.relativize(path).toString(), Files.readAllBytes(path));
            }
            assertFalse(Files.exists(original.resolve("cohort.lock")));
            Files.writeString(root.resolve("fixture.env"), "INVALID SYNTHETIC CONFIG; MUST NOT LOAD");
            var result = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, authorization, phase, "fixture.env");
            String scope = authorization + "/" + phase;
            assertEquals(scope, "INCOMPLETE", result.get("status")); assertEquals("INCOMPLETE", result.get("liveAcceptance"));
            assertEquals(authorization.equals(SkillBehaviorEvaluationIT.PAIR_AUTHORIZATION) ? "FORMAT_V6_REQUIRED_V5_RETIRED_ZERO_DISPATCH" : authorization.equals(SkillBehaviorEvaluationIT.AUTHORIZATION) && !phase.startsWith("retry-v3-")
               ? "RETRY_V2_EXPLICIT_AUTHORIZATION_REQUIRED_ZERO_DISPATCH" : authorization.equals(SkillBehaviorEvaluationIT.AUTHORIZATION) || authorization.equals(SkillBehaviorEvaluationIT.RETRY_AUTHORIZATION)
                  ? "RETRY_V3_EXPLICIT_AUTHORIZATION_REQUIRED_ZERO_DISPATCH" : "IMAGE_V4_EXPLICIT_AUTHORIZATION_REQUIRED_ZERO_DISPATCH", result.get("reason"));
            assertFalse(scope + ": denial must not create or acquire an old lock", Files.exists(original.resolve("cohort.lock")));
            try (var paths = Files.walk(original)) {
               assertEquals(before.keySet(), paths.filter(Files::isRegularFile).map(original::relativize).map(Object::toString).collect(java.util.stream.Collectors.toSet()));
            }
            for (var file : before.entrySet()) assertArrayEquals(scope + "/" + file.getKey(), file.getValue(), Files.readAllBytes(original.resolve(file.getKey())));
            for (String suffix : new String[]{"-retry-v2", "-retry-v2.claim", "-retry-v3", "-retry-v3.claim", "-image-v4", "-image-v4.claim"}) assertFalse(scope, Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT + suffix)));
            assertEquals("INVALID SYNTHETIC CONFIG; MUST NOT LOAD", Files.readString(root.resolve("fixture.env")));
            assertEquals("UNVERIFIED", result.get("inheritedAttemptsReserved")); assertEquals("UNKNOWN", result.get("newAttemptsReserved"));
            assertEquals("UNKNOWN", result.get("attemptsReserved")); assertEquals("UNKNOWN", result.get("remainingRequests"));
            assertEquals(false, result.get("smokeMechanicsObserved")); assertTrue(((java.util.List<?>) result.get("records")).isEmpty());
            var pairs = (java.util.List<java.util.Map<String, Object>>) result.get("pairs"); assertEquals(46, pairs.size());
            for (var pair : pairs) for (String mode : new String[]{"baseline", "application"}) assertEquals("NOT_RUN", ((java.util.Map<?, ?>) pair.get(mode)).get("outcome"));
         }
      }
   }

   @Test public void ordinaryModeAndMissingAuthorizationNeverReadConfigOrConstructTransport() throws Exception {
      var root = temp.newFolder().toPath();
      for (String phase : new String[]{"baseline", "application", "smoke", "full"}) {
         assertEquals("EVALUATION_UNAVAILABLE", SkillBehaviorEvaluationIT.requestedEvaluation(root, false, "", phase, "missing.env").get("status"));
         assertEquals("EVALUATION_UNAVAILABLE", SkillBehaviorEvaluationIT.requestedEvaluation(root, true, "wrong", phase, "missing.env").get("status"));
      }
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT)));
   }

   @Test public void summaryIsPureAndCannotLoadEvenAnExplicitInvalidCredentialFile() throws Exception {
      var root = temp.newFolder().toPath(); Files.writeString(root.resolve("fixture.env"), "invalid config; DO NOT LOAD");
      var result = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, SkillBehaviorEvaluationIT.AUTHORIZATION, "summary", "fixture.env");
      assertEquals("INCOMPLETE", result.get("status"));
      assertEquals("COHORT_LOCKED_MISSING_OR_INCONSISTENT", result.get("reason"));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT)));
   }

   @Test public void legacyAuthorizationCannotSelectRetryOrReadConfiguration() throws Exception {
      var root = temp.newFolder().toPath();
      for (String phase : new String[]{"smoke", "full", "retry-v2-smoke", "retry-v2-full"}) {
         var result = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, SkillBehaviorEvaluationIT.AUTHORIZATION, phase, "missing.env");
         assertEquals("INCOMPLETE", result.get("status"));
         assertEquals("RETRY_V2_EXPLICIT_AUTHORIZATION_REQUIRED_ZERO_DISPATCH", result.get("reason"));
      }
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT)));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT + "-retry-v2")));
   }

   @Test public void retiredRetryV2CannotLoadCredentialsAndItsSummaryStaysPure() throws Exception {
      var root = temp.newFolder().toPath(); Files.writeString(root.resolve("fixture.env"), "DO NOT READ THIS CONFIG");
      String authorization = "deepseek-flash-276-retry-v2-2026-11-12";
      var run = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, authorization, "retry-v2-smoke", "fixture.env");
      assertEquals("INCOMPLETE", run.get("status")); assertEquals("RETRY_V3_EXPLICIT_AUTHORIZATION_REQUIRED_ZERO_DISPATCH", run.get("reason"));
      var summary = SkillBehaviorEvaluationIT.requestedEvaluation(root, false, "", "retry-v2-summary", "fixture.env");
      assertEquals("INCOMPLETE", summary.get("status")); assertEquals("RETRY_LINEAGE_LOCKED_MISSING_OR_INCONSISTENT", summary.get("reason"));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT)));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT + "-retry-v2")));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT + "-retry-v2.claim")));
      assertEquals("EVALUATION_UNAVAILABLE", SkillBehaviorEvaluationIT.requestedEvaluation(root, false, authorization, "retry-v2-smoke", "fixture.env").get("status"));
   }

   @Test public void legacyConfigurationCannotReactivateStoppedCohort() throws Exception {
      var root = temp.newFolder().toPath(); Files.writeString(root.resolve("fixture.env"), "ANTHROPIC_API_KEY=FakeKeyForConfig123\nANTHROPIC_BASE_URL=http://127.0.0.1:1/anthropic");
      var result = SkillBehaviorEvaluationIT.requestedEvaluation(root, true, SkillBehaviorEvaluationIT.AUTHORIZATION, "smoke", "fixture.env");
      assertEquals("INCOMPLETE", result.get("status")); assertEquals("RETRY_V2_EXPLICIT_AUTHORIZATION_REQUIRED_ZERO_DISPATCH", result.get("reason"));
      assertFalse(Files.exists(root.resolve(SkillBehaviorEvaluationIT.COHORT)));
   }
}
