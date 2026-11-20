package io.karatelabs.ext.testflow.skills;

import io.karatelabs.common.Json;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.Assume;
import org.junit.Test;
import static org.junit.Assert.fail;

/** Dedicated trusted opt-in. Ordinary baseline/application requests remain unavailable and network-free. */
public class SkillBehaviorEvaluationIT {
   static final String FULL_AUTHORIZATION = "deepseek-flash-360-full-independent-v11-2026-11-13";
   static final String HOST_AUTHORIZATION = "deepseek-flash-276-host-composition-v10-2026-11-13";
   static final String CONTRACT_AUTHORIZATION = "deepseek-flash-276-contract-v9-2026-11-13";
   static final String TOKEN_AUTHORIZATION = "deepseek-flash-276-token-v8-2026-11-13";
   static final String CURRENT_AUTHORIZATION = "deepseek-flash-276-current-v7-2026-11-13";
   static final String FORMAT_AUTHORIZATION = "deepseek-flash-276-format-v6-2026-11-12";
   static final String PAIR_AUTHORIZATION = "deepseek-flash-276-image-pair-v5-2026-11-12";
   static final String AUTHORIZATION = "deepseek-flash-276-2026-11-12";
   static final String RETRY_AUTHORIZATION = "deepseek-flash-276-retry-v2-2026-11-12";
   static final String IMAGE_AUTHORIZATION = "deepseek-flash-276-image-v4-2026-11-12";
   static final String V3_AUTHORIZATION = "deepseek-flash-276-retry-v3-2026-11-12";
   static final String COHORT = ".superpowers/sdd/2026-11-09-test-flow-05-integration-and-release/live-cohort-deepseek-flash-2026-11-12";

   static Map<String, Object> requestedEvaluation(Path root, boolean controlled, String authorization, String phase, String configFile) {
      Path artifacts = root.resolve("karate-ext/target/test-flow-skill-evals");
      Map<String, Object> summary;
      if (phase.startsWith(ClosedFullSpend.V15 + "-") || ClosedFullSpend.V15_AUTHORIZATION.equals(authorization)) {
         return requestedSuccessor(root, controlled, authorization, phase, configFile, FullActivation.V15);
      } else if (phase.startsWith(ClosedFullSpend.V14 + "-") || ClosedFullSpend.V14_AUTHORIZATION.equals(authorization)) {
         return requestedSuccessor(root, controlled, authorization, phase, configFile, FullActivation.V14);
      } else if (phase.startsWith(ClosedFullSpend.V13 + "-") || ClosedFullSpend.V13_AUTHORIZATION.equals(authorization)) {
         return requestedSuccessor(root, controlled, authorization, phase, configFile, FullActivation.V13);
      } else if (phase.startsWith(ClosedFullSpend.V12 + "-") || ClosedFullSpend.AUTHORIZATION.equals(authorization)) {
         return requestedSuccessor(root, controlled, authorization, phase, configFile, FullActivation.V12);
      } else if ("full-independent-v11-summary".equals(phase)) {
         return ControlledEvaluationCohort.inspectFull(ControlledEvaluationSession.approvedV10Source(root));
      } else if (FULL_AUTHORIZATION.equals(authorization) || phase.startsWith("full-independent-v11-")) {
         if (!controlled || !FULL_AUTHORIZATION.equals(authorization) || !"full-independent-v11-run".equals(phase))
            return denied("FULL_INDEPENDENT_V11_EXPLICIT_AUTHORIZATION_AND_RUN_REQUIRED_ZERO_DISPATCH");
         var source = ControlledEvaluationSession.approvedV10Source(root);
         try { FullActivation.require(root, source); }
         catch (RuntimeException invalid) { return denied("FULL_INDEPENDENT_V11_ACTIVATION_REJECTED_ZERO_DISPATCH"); }
         try { ControlledEvaluationSession.requireNewFullDestination(source); }
         catch (RuntimeException invalid) { return ControlledEvaluationCohort.inspectFull(source); }
         return denied("FULL_INDEPENDENT_V11_RETIRED_ZERO_DISPATCH");
      } else if ("host-composition-v10-summary".equals(phase)) {
         return ControlledEvaluationCohort.inspectHost(ControlledEvaluationSession.approvedV9Source(ControlledEvaluationSession.approvedContractPredecessor(root)));
      } else if (HOST_AUTHORIZATION.equals(authorization) || phase.startsWith("host-composition-v10-")) {
         return denied("HOST_COMPOSITION_V10_RETIRED_ZERO_DISPATCH");
      } else if ("summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspect(BehaviorScenarioRunner.confined(root, COHORT));
      } else if ("retry-v2-summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspectRetry(ControlledEvaluationSession.approvedPredecessor(root));
      } else if ("retry-v3-summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspectV3(ControlledEvaluationSession.approvedV2Predecessor(root));
      } else if ("image-v4-summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspectV4(ControlledEvaluationSession.approvedV3Predecessor(root));
      } else if ("image-pair-v5-summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspectPair(ControlledEvaluationSession.approvedPairPredecessor(root));
      } else if ("format-v6-summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspectFormat(ControlledEvaluationSession.approvedFormatPredecessor(root));
      } else if ("current-v7-summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspectCurrent(ControlledEvaluationSession.approvedCurrentPredecessor(root));
      } else if ("token-v8-summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspectToken(ControlledEvaluationSession.approvedTokenPredecessor(root));
      } else if ("contract-v9-summary".equals(phase)) {
         summary = ControlledEvaluationCohort.inspectContract(ControlledEvaluationSession.approvedContractPredecessor(root));
      } else if (CONTRACT_AUTHORIZATION.equals(authorization) || phase.startsWith("contract-v9-")) {
         return retain(artifacts, denied("CONTRACT_V9_RETIRED_ZERO_DISPATCH"));
      } else if (TOKEN_AUTHORIZATION.equals(authorization) || phase.startsWith("token-v8-")) {
         return retain(artifacts, denied("CONTRACT_V9_REQUIRED_V8_RETIRED_ZERO_DISPATCH"));
      } else if (CURRENT_AUTHORIZATION.equals(authorization) || phase.startsWith("current-v7-")) {
         return retain(artifacts, denied("TOKEN_V8_REQUIRED_V7_RETIRED_ZERO_DISPATCH"));
      } else if (FORMAT_AUTHORIZATION.equals(authorization) || phase.startsWith("format-v6-")) {
         return retain(artifacts, denied("CURRENT_V7_REQUIRED_V6_RETIRED_ZERO_DISPATCH"));
      } else if (PAIR_AUTHORIZATION.equals(authorization) || phase.startsWith("image-pair-v5-")) {
         return retain(artifacts, denied("FORMAT_V6_REQUIRED_V5_RETIRED_ZERO_DISPATCH"));
      } else if (!controlled || !(AUTHORIZATION.equals(authorization) || RETRY_AUTHORIZATION.equals(authorization) || V3_AUTHORIZATION.equals(authorization) || IMAGE_AUTHORIZATION.equals(authorization))
         || !List.of("smoke", "full", "retry-v2-smoke", "retry-v2-full", "retry-v3-smoke", "retry-v3-full", "image-v4-smoke", "image-v4-full").contains(phase)) {
         return BehaviorScenarioRunner.unavailable(artifacts, "baseline".equals(phase) ? "baseline" : "application");
      } else {
         // Every old paid scope is retired; no predecessor access/configuration here.
         summary = new LinkedHashMap<>(); summary.put("kind", "LIVE_GATE");
         summary.put("records", List.of()); summary.put("inheritedAttemptsReserved", "UNVERIFIED");
         summary.put("newAttemptsReserved", "UNKNOWN"); summary.put("attemptsReserved", "UNKNOWN"); summary.put("remainingRequests", "UNKNOWN");
         summary.put("pairs", BehaviorScenarioRunner.inventory().stream().map(row -> Map.of("scenarioId", row.get("id"),
            "baseline", BehaviorScenarioRunner.notRun(row, "baseline"), "application", BehaviorScenarioRunner.notRun(row, "application"),
            "comparison", "NOT_RUN", "marginalEffectDemonstrated", false)).toList());
         summary.put("status", "INCOMPLETE"); summary.put("liveAcceptance", "INCOMPLETE"); summary.put("smokeMechanicsObserved", false);
         summary.put("reason", AUTHORIZATION.equals(authorization) && !phase.startsWith("retry-v3-")
            ? "RETRY_V2_EXPLICIT_AUTHORIZATION_REQUIRED_ZERO_DISPATCH" : RETRY_AUTHORIZATION.equals(authorization) || AUTHORIZATION.equals(authorization)
               ? "RETRY_V3_EXPLICIT_AUTHORIZATION_REQUIRED_ZERO_DISPATCH" : "IMAGE_V4_EXPLICIT_AUTHORIZATION_REQUIRED_ZERO_DISPATCH");
      }
      return retain(artifacts, summary);
   }
   private static Map<String, Object> requestedSuccessor(Path root, boolean controlled, String authorization,
         String phase, String configFile, FullActivation.Policy policy) {
      String operation = policy.operation();
      if (phase.equals(operation + "-preflight")) return preflightSuccessor(root, policy);
      if (phase.equals(operation + "-summary")) {
         var source = ControlledEvaluationSession.approvedV10Source(root);
         if (policy == FullActivation.V14) {
            try { return ClosedFullSpend.sealedV14Summary(source); }
            catch (RuntimeException invalid) { return denied(policy.kind("MISSING_OR_INCONSISTENT")); }
         }
         return ControlledEvaluationCohort.inspectFull(source, closedSpend(source, policy));
      }
      if (!controlled || !policy.authorization().equals(authorization) || !phase.equals(operation + "-run"))
         return denied(policy.kind("EXPLICIT_AUTHORIZATION_AND_RUN_REQUIRED_ZERO_DISPATCH"));
      var source = ControlledEvaluationSession.approvedV10Source(root);
      var priorSpend = closedSpend(source, policy);
      FullWriterAuthority authority;
      try { authority = writerAuthority(root, source, policy); }
      catch (RuntimeException invalid) { return denied(policy.kind("ACTIVATION_REJECTED_ZERO_DISPATCH")); }
      try { ControlledEvaluationSession.requireNewFullDestination(source, priorSpend); }
      catch (RuntimeException invalid) { return ControlledEvaluationCohort.inspectFull(source, priorSpend); }
      if (policy != FullActivation.V15) return denied(policy.kind("RETIRED_ZERO_DISPATCH"));
      return ControlledEvaluationCohort.runFull(source, ControlledEvaluationConfig.load(root, configFile), priorSpend, authority);
   }

   private static ClosedFullSpend closedSpend(ControlledEvaluationSession.V10Source source, FullActivation.Policy policy) {
      if (policy == FullActivation.V15) return ClosedFullSpend.approvedV15(source);
      if (policy == FullActivation.V14) return ClosedFullSpend.approvedV14(source);
      return policy == FullActivation.V13 ? ClosedFullSpend.approvedV13(source) : ClosedFullSpend.approved(source);
   }

   static final class FullWriterAuthority {
      private final Path root;
      private final ControlledEvaluationSession.V10Source source;
      private final FullActivation.Policy policy;

      private FullWriterAuthority(Path root, ControlledEvaluationSession.V10Source source, FullActivation.Policy policy) {
         this.root = root;
         this.source = source;
         this.policy = policy;
      }

      void require(ControlledEvaluationSession.V10Source candidate, String operation) {
         if (source != candidate || !policy.operation().equals(operation))
            throw new IllegalStateException(operation.substring(operation.lastIndexOf('-') + 1) + " writer authority required");
         FullActivation.require(root, source, policy);
      }
   }

   static FullWriterAuthority v12WriterAuthority(Path root, ControlledEvaluationSession.V10Source source) {
      return writerAuthority(root, source, FullActivation.V12);
   }

   static FullWriterAuthority v13WriterAuthority(Path root, ControlledEvaluationSession.V10Source source) {
      return writerAuthority(root, source, FullActivation.V13);
   }

   static FullWriterAuthority v14WriterAuthority(Path root, ControlledEvaluationSession.V10Source source) {
      return writerAuthority(root, source, FullActivation.V14);
   }

   static FullWriterAuthority v15WriterAuthority(Path root, ControlledEvaluationSession.V10Source source) {
      return writerAuthority(root, source, FullActivation.V15);
   }

   private static FullWriterAuthority writerAuthority(Path root, ControlledEvaluationSession.V10Source source,
         FullActivation.Policy policy) {
      // Construct the source from the supplied root so unrelated receipts cannot authorize it.
      if (!ControlledEvaluationSession.approvedV10Source(root).root().equals(source.root())
         || !"deepseek".equals(source.identity().get("service"))) {
         throw new IllegalStateException("controller activation binding rejected");
      }
      FullActivation.require(root, source, policy);
      return new FullWriterAuthority(root.toAbsolutePath().normalize(), source, policy);
   }

   private static Map<String, Object> preflightSuccessor(Path root, FullActivation.Policy policy) {
      try {
         policy.verifyBudget(root);
         var source = ControlledEvaluationSession.approvedV10Source(root);
         var spent = closedSpend(source, policy);
         ControlledEvaluationSession.requireNewFullDestination(source, spent);
         Path target = source.root().resolveSibling(spent.destinationDirectory());
         return Map.ofEntries(
            Map.entry("kind", "OFFLINE_PREFLIGHT"), Map.entry("status", "PREFLIGHT_READY"),
            Map.entry("reason", policy.kind("SCOPE_VERIFIED_ZERO_DISPATCH")), Map.entry("liveAcceptance", "INCOMPLETE"),
            Map.entry("operationVersion", spent.operationVersion()), Map.entry("currentBuildDigest", ControlledEvaluationSession.currentBuildDigest()),
            Map.entry("sourceBuildDigest", source.buildDigest()), Map.entry("sourceTailHash", source.finalHash()),
            Map.entry("budgetApprovalSha256", policy.budgetHash()), Map.entry(spent.bindingKey(), spent.binding()),
            Map.entry("inheritedAttemptsReserved", spent.inheritedRequests()),
            Map.entry("newAttemptsReserved", 0), Map.entry("attemptsReserved", spent.inheritedRequests()),
            Map.entry("maxNewRequests", ClosedFullSpend.NEW_REQUEST_LIMIT), Map.entry("globalMaximum", spent.globalLimit()),
            Map.entry("currentInputSlotCount", ClosedFullSpend.FRESH_SLOTS), Map.entry("destination", target.toString()),
            Map.entry("claim", target.resolveSibling(target.getFileName() + ".claim").toString()), Map.entry("dispatchEnabled", false));
      } catch (RuntimeException invalid) {
         return denied(policy.kind("PREFLIGHT_REJECTED_ZERO_DISPATCH"));
      }
   }

   /** Read-only controller gate. Fixed paths and approved V10Source, never a manifest-selected paid source. */
   private static final class FullActivation {
      private static final String P = ".superpowers/sdd/2026-11-09-test-flow-05-integration-and-release/";
      private record Policy(String operation, String receiptPrefix, String authorization, String directory,
                            String budgetFile, String budgetHash, int inherited, int globalLimit) {
         String file(String name) { return P + "task-5-" + operation + "-" + name + ".json"; }
         String kind(String name) { return receiptPrefix + "_" + name; }
         void verifyBudget(Path root) {
            check(budgetHash.equals(io.karatelabs.ext.common.Sha256.a(read(root, P + budgetFile, 65536))));
         }
      }
      private static final Policy V11 = new Policy(ClosedFullSpend.V11, "FULL_INDEPENDENT_V11", FULL_AUTHORIZATION,
         ClosedFullSpend.V11_DIRECTORY, "task-5-next360-human-budget-approval.json",
         "b676d9e6151232245d0bcfea8bbdc74602202aff4fcc6ebd955e89fcf41feec2", 266, 360);
      private static final Policy V12 = new Policy(ClosedFullSpend.V12, "FULL_INDEPENDENT_V12", ClosedFullSpend.AUTHORIZATION,
         ClosedFullSpend.V12_DIRECTORY, "task-5-next600-human-budget-scope.json",
         "36c6733e6e3e079e597c159075d1c53c4d2c040036babc2273c03afeb2250e58", ClosedFullSpend.INHERITED_REQUESTS, ClosedFullSpend.GLOBAL_LIMIT);
      private static final Policy V13 = new Policy(ClosedFullSpend.V13, "FULL_INDEPENDENT_V13", ClosedFullSpend.V13_AUTHORIZATION,
         ClosedFullSpend.V13_DIRECTORY, "task-5-v13-next600-human-budget-scope.json",
         "6d93aa555218daf28b538b39bfa6e5ffc3ab54a16cc40e5c3d622b98fa6d308c", ClosedFullSpend.V13_INHERITED_REQUESTS, ClosedFullSpend.GLOBAL_LIMIT);
      private static final Policy V14 = new Policy(ClosedFullSpend.V14, "FULL_INDEPENDENT_V14", ClosedFullSpend.V14_AUTHORIZATION,
         ClosedFullSpend.V14_DIRECTORY, "task-5-v14-next1000-human-budget-scope.json",
         "f2b815a05cb90b297cd8f01191aaa748c999acb69c8d25cb4735d06f8206bdaf", ClosedFullSpend.V14_INHERITED_REQUESTS, ClosedFullSpend.V14_GLOBAL_LIMIT);
      private static final Policy V15 = new Policy(ClosedFullSpend.V15, "FULL_INDEPENDENT_V15", ClosedFullSpend.V15_AUTHORIZATION,
         ClosedFullSpend.V15_DIRECTORY, "task-5-v15-next1000-human-budget-scope.json",
         "26b547f27dd949791e3f1e48f0bc07e68421d8c33e36ad427ba1a7884f4ce023", ClosedFullSpend.V15_INHERITED_REQUESTS, ClosedFullSpend.V14_GLOBAL_LIMIT);
      private static final String JAVA = "karate-ext/src/test/java/io/karatelabs/ext/testflow/skills/";
      private static final String RESOURCES = "karate-ext/src/test/resources/test-flow-behaviors/";
      static void require(Path root, ControlledEvaluationSession.V10Source source) {
         require(root, source, V11);
      }
      static void require(Path root, ControlledEvaluationSession.V10Source source, Policy policy) {
         var activation = json(root, policy.file("activation"), 16384);
         requireKeys(activation, "kind", "operationVersion", "formatVersion", "stageSystemLayout", "phase", "authorization", "dispatchEnabled",
            "inheritedRequests", "maxNewRequests", "globalMaximum", "currentBuildDigest", "sourceBuildDigest", "sourceTailHash", "destination", "claim",
            "requestProfile", "requestOptions", "budgetApprovalSha256", "sourceManifest", "reviewDisposition", "preflight");
         String build = ControlledEvaluationSession.currentBuildDigest();
         String destination = BehaviorScenarioRunner.confined(root, P + policy.directory()).toString();
         String claim = BehaviorScenarioRunner.confined(root, P + policy.directory() + ".claim").toString();
         check(policy.kind("CONTROLLER_ACTIVATION").equals(activation.get("kind")) && policy.operation().equals(activation.get("operationVersion"))
            && "format-v9".equals(activation.get("formatVersion")) && "guidance-before-host-v1".equals(activation.get("stageSystemLayout"))
            && (policy.operation() + "-run").equals(activation.get("phase")) && policy.authorization().equals(activation.get("authorization"))
            && Boolean.TRUE.equals(activation.get("dispatchEnabled")) && Integer.valueOf(policy.inherited()).equals(activation.get("inheritedRequests"))
            && Integer.valueOf(ClosedFullSpend.NEW_REQUEST_LIMIT).equals(activation.get("maxNewRequests")) && Integer.valueOf(policy.globalLimit()).equals(activation.get("globalMaximum"))
            && build.equals(activation.get("currentBuildDigest")) && source.buildDigest().equals(activation.get("sourceBuildDigest"))
            && source.finalHash().equals(activation.get("sourceTailHash")) && destination.equals(activation.get("destination")) && claim.equals(activation.get("claim"))
            && ControlledEvaluationSession.TOKEN_PROFILE.equals(activation.get("requestProfile"))
            && Map.of("thinking", Map.of("type", "disabled")).equals(activation.get("requestOptions")) && policy.budgetHash().equals(activation.get("budgetApprovalSha256")));
         policy.verifyBudget(root);
         String manifestText = referenced(root, activation.get("sourceManifest"), policy.file("source-manifest"), 262144);
         String manifestSha = io.karatelabs.ext.common.Sha256.a(manifestText);
         var manifest = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(manifestText));
         requireKeys(manifest, "kind", "currentBuildDigest", "files");
         check(policy.kind("SOURCE_MANIFEST").equals(manifest.get("kind")) && build.equals(manifest.get("currentBuildDigest")));
         check(manifest.get("files") instanceof List<?> && ((List<?>) manifest.get("files")).size() <= 256);
         var expected = new java.util.TreeSet<String>();
         for (String type : List.of("BehaviorScenarioRunner", "EvaluationDecisionContract", "ControlledEvaluationSession", "ControlledEvaluationCohort", "ControlledEvaluationConfig", "ControlledEvaluationTransport", "SkillBehaviorEvaluationIT")) expected.add(JAVA + type + ".java");
         if (policy != V11) expected.add(JAVA + "ClosedFullSpend.java");
         try (var files = java.nio.file.Files.list(BehaviorScenarioRunner.confined(root, JAVA))) {
            files.filter(p -> p.getFileName().toString().endsWith(".java")).forEach(p -> expected.add(JAVA + p.getFileName()));
         } catch (java.io.IOException failure) { throw new IllegalStateException("source manifest unavailable"); }
         for (String file : List.of("contract-v9-source-pins.json", "frozen-base-d1a30c90.json", "frozen-format-v6-base-0aea7741.json",
            "frozen-format-v9-base-d0fe7e77.json", "frozen-host-composition-v10.json", "host-composition-v10-source-pins.json", "oracles.json", "scenarios.json", "token-v8-predecessor-pins.json")) expected.add(RESOURCES + file);
         expected.add("docs/test-flow.md"); expected.add("docs/test-flow-skill-evaluation.md");
         var found = new java.util.TreeSet<String>();
         for (Object value : (List<?>) manifest.get("files")) {
            var file = BehaviorScenarioRunner.object(value); requireKeys(file, "path", "bytes", "sha256");
            check(file.get("path") instanceof String && expected.contains(file.get("path")) && found.add((String) file.get("path")));
            String text = read(root, (String) file.get("path"), 2 * 1024 * 1024);
            check(Integer.valueOf(text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).equals(file.get("bytes"))
               && io.karatelabs.ext.common.Sha256.a(text).equals(file.get("sha256")));
         }
         check(found.equals(expected));
         var review = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(referenced(root, activation.get("reviewDisposition"), policy.file("review-disposition"), 16384)));
         requireKeys(review, "kind", "disposition", "independent", "reviewScope", "currentBuildDigest", "sourceManifestSha256", "sourceBuildDigest", "sourceTailHash", "budgetApprovalSha256");
         check(policy.kind("REVIEW_DISPOSITION").equals(review.get("kind")) && Boolean.TRUE.equals(review.get("independent")) && "spec-and-quality".equals(review.get("reviewScope")));
         bindings(review, source, build, manifestSha, policy);
         var preflight = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(referenced(root, activation.get("preflight"), policy.file("preflight"), 16384)));
         requireKeys(preflight, "kind", "disposition", "currentBuildDigest", "sourceManifestSha256", "sourceBuildDigest", "sourceTailHash", "budgetApprovalSha256", "destination", "claim",
            "originalPinnedFileCount", "authenticatedHistoricalRecordCount", "currentInputSlotCount", "inheritedRequests", "maxNewRequests", "globalMaximum", "destinationAbsent", "claimAbsent", "dispatchEnabled");
         check(policy.kind("PREFLIGHT").equals(preflight.get("kind")) && destination.equals(preflight.get("destination")) && claim.equals(preflight.get("claim"))
            && Integer.valueOf(538).equals(preflight.get("originalPinnedFileCount")) && Integer.valueOf(248).equals(preflight.get("authenticatedHistoricalRecordCount"))
            && Integer.valueOf(ClosedFullSpend.FRESH_SLOTS).equals(preflight.get("currentInputSlotCount")) && Integer.valueOf(policy.inherited()).equals(preflight.get("inheritedRequests"))
            && Integer.valueOf(ClosedFullSpend.NEW_REQUEST_LIMIT).equals(preflight.get("maxNewRequests")) && Integer.valueOf(policy.globalLimit()).equals(preflight.get("globalMaximum"))
            && Boolean.TRUE.equals(preflight.get("destinationAbsent")) && Boolean.TRUE.equals(preflight.get("claimAbsent")) && Boolean.FALSE.equals(preflight.get("dispatchEnabled")));
         bindings(preflight, source, build, manifestSha, policy);
      }
      private static void bindings(Map<String, Object> receipt, ControlledEvaluationSession.V10Source source, String build, String manifest, Policy policy) {
         check("PASS".equals(receipt.get("disposition")) && build.equals(receipt.get("currentBuildDigest")) && manifest.equals(receipt.get("sourceManifestSha256"))
            && source.buildDigest().equals(receipt.get("sourceBuildDigest")) && source.finalHash().equals(receipt.get("sourceTailHash")) && policy.budgetHash().equals(receipt.get("budgetApprovalSha256")));
      }
      private static String referenced(Path root, Object value, String path, int limit) {
         var reference = BehaviorScenarioRunner.object(value); requireKeys(reference, "path", "sha256"); check(path.equals(reference.get("path")));
         String text = read(root, path, limit); check(io.karatelabs.ext.common.Sha256.a(text).equals(reference.get("sha256"))); return text;
      }
      private static Map<String, Object> json(Path root, String path, int limit) { return BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(read(root, path, limit))); }
      private static String read(Path root, String path, int limit) {
         String text = BehaviorScenarioRunner.read(root, path); check(text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= limit); return text;
      }
      private static void requireKeys(Map<String, Object> map, String... fields) { check(map.keySet().equals(java.util.Set.of(fields))); }
      private static void check(boolean value) { if (!value) throw new IllegalStateException("controller activation binding rejected"); }
   }
   private static Map<String, Object> denied(String reason) {
      var result = new LinkedHashMap<String, Object>(); result.put("kind", "LIVE_GATE"); result.put("status", "INCOMPLETE"); result.put("liveAcceptance", "INCOMPLETE"); result.put("reason", reason);
      result.put("inheritedAttemptsReserved", "UNVERIFIED"); result.put("newAttemptsReserved", "UNKNOWN"); result.put("attemptsReserved", "UNKNOWN"); result.put("remainingRequests", "UNKNOWN");
      result.put("records", List.of()); result.put("pairMechanicsObserved", false); result.put("smokeMechanicsObserved", false);
      result.put("pairs", BehaviorScenarioRunner.inventory().stream().map(row -> Map.of("scenarioId", row.get("id"), "baseline", BehaviorScenarioRunner.notRun(row, "baseline"),
         "application", BehaviorScenarioRunner.notRun(row, "application"), "comparison", "NOT_RUN", "marginalEffectDemonstrated", false)).toList()); return result;
   }
   private static Map<String, Object> retain(Path root, Map<String, Object> summary) {
      String text = Json.of(summary).toStringPretty();
      ControlledEvaluationSession.writeNew(root, "live/" + Instant.now().toEpochMilli() + "-" + UUID.randomUUID() + "/controlled.json", text);
      BehaviorScenarioRunner.write(root, "summary.json", text);
      return summary;
   }
   private static Path worktree() {
      try {
         Path classes = Path.of(SkillBehaviorEvaluationIT.class.getProtectionDomain().getCodeSource().getLocation().toURI());
         if (!classes.endsWith(Path.of("karate-ext/target/test-classes"))) throw new IllegalStateException();
         return classes.getParent().getParent().getParent();
      } catch (Exception e) { throw new IllegalStateException("controlled entry requires worktree test classes"); }
   }
   @Test public void requiredLiveBaselineApplicationGate() {
      Assume.assumeTrue("Routine offline discovery: live evaluation not requested", Boolean.getBoolean("TEST_FLOW_SKILL_EVAL"));
      String phase = System.getProperty("test.flow.skill.phase", System.getProperty("test.flow.skill.mode", "application"));
      var summary = requestedEvaluation(worktree(), Boolean.getBoolean("test.flow.skill.controlledLive"),
         System.getProperty("test.flow.skill.authorization", ""), phase, System.getProperty("test.flow.skill.config", ".env"));
      System.out.println("TestFlow evaluation phase=" + phase + " status=" + summary.get("status")
         + " reason=" + summary.get("reason") + " liveAcceptance=" + summary.get("liveAcceptance")
         + " inherited=" + summary.get("inheritedAttemptsReserved") + " new=" + summary.get("newAttemptsReserved") + " cumulative=" + summary.get("attemptsReserved")
         + "; inspection and denied selection do not dispatch");
      if (phase.equals(ClosedFullSpend.V15 + "-preflight") || phase.equals(ClosedFullSpend.V14 + "-preflight")
         || phase.equals(ClosedFullSpend.V13 + "-preflight") || phase.equals(ClosedFullSpend.V12 + "-preflight")) {
         if (!"PREFLIGHT_READY".equals(summary.get("status"))) fail(String.valueOf(summary.get("reason")));
         String prefix = phase.substring(phase.indexOf("-v") + 1, phase.lastIndexOf('-')).toUpperCase(java.util.Locale.ROOT);
         System.out.println(prefix + "_OFFLINE_PREFLIGHT=" + Json.of(summary));
         return;
      }
      if (phase.equals(ClosedFullSpend.V15 + "-summary") || phase.equals(ClosedFullSpend.V14 + "-summary") || phase.equals(ClosedFullSpend.V13 + "-summary") || phase.equals(ClosedFullSpend.V12 + "-summary") || phase.equals("full-independent-v11-summary") || phase.equals("host-composition-v10-summary") || phase.equals("contract-v9-summary") || phase.equals("token-v8-summary") || phase.equals("current-v7-summary") || phase.equals("format-v6-summary") || phase.equals("summary") || phase.equals("retry-v2-summary") || phase.equals("retry-v3-summary") || phase.equals("image-v4-summary") || phase.equals("image-pair-v5-summary")) return; // Inspection is not acceptance.
      if (!"PASS".equals(summary.get("status"))) fail(summary.get("status") + ": " + summary.get("reason")
         + "; live ACCEPTANCE " + summary.get("liveAcceptance") + ". See target/test-flow-skill-evals/summary.json");
   }
}
