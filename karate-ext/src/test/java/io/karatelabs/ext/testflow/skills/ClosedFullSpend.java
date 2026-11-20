package io.karatelabs.ext.testflow.skills;

import io.karatelabs.ext.common.Sha256;
import java.nio.file.Path;
import java.util.Map;

/** Authenticates closed budgets for the fixed successors. This evidence grants no write or carry authority. */
final class ClosedFullSpend {
   static final String V15 = "full-independent-v15";
   static final String V14 = "full-independent-v14";
   static final String V13 = "full-independent-v13";
   static final String V12 = "full-independent-v12";
   static final String V11 = "full-independent-v11";
   static final int INHERITED_REQUESTS = 360;
   static final int V13_INHERITED_REQUESTS = 454;
   static final int V14_INHERITED_REQUESTS = 548;
   static final int V15_INHERITED_REQUESTS = 642;
   static final int GLOBAL_LIMIT = 600;
   static final int V14_GLOBAL_LIMIT = 1000;
   static final int NEW_REQUEST_LIMIT = 94;
   static final int FRESH_SLOTS = 92;
   static final String AUTHORIZATION = "deepseek-flash-600-full-independent-v12-2026-11-19";
   static final String V13_AUTHORIZATION = "deepseek-flash-600-full-independent-v13-2026-11-20";
   static final String V14_AUTHORIZATION = "deepseek-flash-1000-full-independent-v14-2026-11-20";
   static final String V15_AUTHORIZATION = "deepseek-flash-1000-full-independent-v15-2026-11-20";
   static final String V11_DIRECTORY = "live-cohort-deepseek-flash-2026-11-13-full-independent-v11";
   static final String V12_DIRECTORY = "live-cohort-deepseek-flash-2026-11-19-full-independent-v12";
   static final String V13_DIRECTORY = "live-cohort-deepseek-flash-2026-11-20-full-independent-v13";
   static final String V14_DIRECTORY = "live-cohort-deepseek-flash-2026-11-20-full-independent-v14";
   static final String V15_DIRECTORY = "live-cohort-deepseek-flash-2026-11-20-full-independent-v15";
   private static final String ACCEPTANCE = "task-5-v11-controller-r5-final-acceptance.json";
   private static final Map<String, String> APPROVED = Map.of(
      ACCEPTANCE, "83f1993976d386519425b1b2e1fef149d0250a620168d393e6b7073a730dda11",
      V11_DIRECTORY + ".claim", "8debcad25db8685ff8b578d1f3cc615d6772eae21029e4025101a6b7548fad30",
      V11_DIRECTORY + "/journal.jsonl", "19f3af91ef9b09229454c12c7a8ee0e23fdc9f6da1a7d08aba0910d1a34e1415",
      V11_DIRECTORY + "/" + ControlledEvaluationSession.FULL_FINAL_SNAPSHOT, "cea0dac1b950270b444214eb64659c8b27e5c276a8356dbb669df5a2e36952d9");
   private static final Map<String, String> APPROVED_V12 = Map.of(
      "evidence-2026-11-19/v12-live-20261120T083137-1u4Kqr/live-run-reconciliation.json",
         "33541eb6eb0e82447373fb66c7ae261d551bd1e0052669ba7850917b391b0c6b",
      V12_DIRECTORY + ".claim", "b70ee869f3c0ba7c3bfe43d7477d8b631f2dc1d53bf8d8b3d4dfbd874238be44",
      V12_DIRECTORY + "/journal.jsonl", "65cfaf3426a0aad2ab0811d6453ceaaef49dea06cba6e82385958766d398c37c",
      V12_DIRECTORY + "/" + ControlledEvaluationSession.FULL_FINAL_SNAPSHOT, "b897d6ca668c2620e5fd672978aa48fa90bad54c996153a15362e8fbc9164dd5");
   private static final Map<String, String> APPROVED_V13 = Map.of(
      "evidence-2026-11-19/v13-delivery-20261120T110610-pwZd46/writer-retirement-fix-Isw7MI/live-v13-20261120T125223-Jl3Ton/live-run-reconciliation.json",
         "4d709e7e7186fd33d831d585d9363e9a618ef4adddae1b81c9674f3d7c91d3a5",
      V13_DIRECTORY + ".claim", "bc72702a6ce18e20abf429bb84d6c25005a6173045865a60888e3d1c6f5a57c8",
      V13_DIRECTORY + "/journal.jsonl", "96061c0c7ca6d77918b75c2b12e487157526d7fb428d8e6cff41744ffe9d4dbf",
      V13_DIRECTORY + "/" + ControlledEvaluationSession.FULL_FINAL_SNAPSHOT, "345168e5a599fab4fc72f795de1e07583889f445128b6bd0ef68bacf139f8033");
   private static final Map<String, String> APPROVED_V14 = Map.of(
      "evidence-2026-11-19/v14-delivery-20261120T133143-Ftllp3/live-v14-20261120T145707-B75k4f/live-run-reconciliation.json",
         "8ae7f4465ad71d2f02eace676747f3e27168dbab8c5c56fba7c57927aad8366c",
      V14_DIRECTORY + ".claim", "dcfc93b8fb9a19308fed34b8f41641e4ba6706447de2be312a31bfb0ccd14555",
      V14_DIRECTORY + "/journal.jsonl", "0cf51a6f69e6b7142daec720787b0ea46af55550bf30555d2bc716558f871f66",
      V14_DIRECTORY + "/" + ControlledEvaluationSession.FULL_FINAL_SNAPSHOT, "0f7a484ea6ecbd9d79d154dfd454d146d0e9d180e33b16e2285fc827822deacf");

   private record Scope(String operation, String authorization, String destination, String previousOperation,
                        String previousDirectory, String accountingKey, int inherited, int globalLimit) {}
   private static final Scope SCOPE_V12 = new Scope(V12, AUTHORIZATION, V12_DIRECTORY,
      V11, V11_DIRECTORY, "closedV11Accounting", INHERITED_REQUESTS, GLOBAL_LIMIT);
   private static final Scope SCOPE_V13 = new Scope(V13, V13_AUTHORIZATION, V13_DIRECTORY,
      V12, V12_DIRECTORY, "closedV12Accounting", V13_INHERITED_REQUESTS, GLOBAL_LIMIT);
   private static final Scope SCOPE_V14 = new Scope(V14, V14_AUTHORIZATION, V14_DIRECTORY,
      V13, V13_DIRECTORY, "closedV13Accounting", V14_INHERITED_REQUESTS, V14_GLOBAL_LIMIT);
   private static final Scope SCOPE_V15 = new Scope(V15, V15_AUTHORIZATION, V15_DIRECTORY,
      V14, V14_DIRECTORY, "closedV14Accounting", V15_INHERITED_REQUESTS, V14_GLOBAL_LIMIT);

   private final ControlledEvaluationSession.V10Source source;
   private final Map<String, String> hashes;
   private final ClosedFullSpend earlier;
   private final Scope scope;

   private ClosedFullSpend(ControlledEvaluationSession.V10Source source, Map<String, String> hashes, ClosedFullSpend earlier, Scope scope) {
      this.source = source;
      this.hashes = Map.copyOf(hashes);
      this.earlier = earlier;
      this.scope = scope;
   }

   static ClosedFullSpend approved(ControlledEvaluationSession.V10Source source) {
      if (!"deepseek".equals(source.identity().get("service"))) throw new IllegalArgumentException("approved paid accounting source required");
      return new ClosedFullSpend(source, APPROVED, null, SCOPE_V12);
   }

   static ClosedFullSpend approvedV13(ControlledEvaluationSession.V10Source source) {
      return new ClosedFullSpend(source, APPROVED_V12, approved(source), SCOPE_V13);
   }

   static ClosedFullSpend approvedV14(ControlledEvaluationSession.V10Source source) {
      return new ClosedFullSpend(source, APPROVED_V13, approvedV13(source), SCOPE_V14);
   }

   static ClosedFullSpend approvedV15(ControlledEvaluationSession.V10Source source) {
      return new ClosedFullSpend(source, APPROVED_V14, approvedV14(source), SCOPE_V15);
   }

   static ClosedFullSpend ownedLoopback(ControlledEvaluationSession.V10Source source) {
      return ownedLoopback(source, null, SCOPE_V12);
   }

   static ClosedFullSpend ownedLoopbackV13(ControlledEvaluationSession.V10Source source, ClosedFullSpend v12Spend) {
      if (v12Spend == null || !V12.equals(v12Spend.operationVersion())) throw new IllegalArgumentException("v12 scope required");
      v12Spend.validate(source);
      return ownedLoopback(source, v12Spend, SCOPE_V13);
   }

   static ClosedFullSpend ownedLoopbackV14(ControlledEvaluationSession.V10Source source, ClosedFullSpend v13Spend) {
      if (v13Spend == null || !V13.equals(v13Spend.operationVersion())) throw new IllegalArgumentException("v13 scope required");
      v13Spend.validate(source);
      return ownedLoopback(source, v13Spend, SCOPE_V14);
   }

   static ClosedFullSpend ownedLoopbackV15(ControlledEvaluationSession.V10Source source, ClosedFullSpend v14Spend) {
      if (v14Spend == null || !V14.equals(v14Spend.operationVersion())) throw new IllegalArgumentException("v14 scope required");
      v14Spend.validate(source);
      return ownedLoopback(source, v14Spend, SCOPE_V15);
   }

   static Map<String, Object> sealedV14Summary(ControlledEvaluationSession.V10Source source) {
      var accounting = approvedV15(source);
      accounting.validate(source);
      String path = V14_DIRECTORY + "/" + ControlledEvaluationSession.FULL_FINAL_SNAPSHOT;
      String snapshot = BehaviorScenarioRunner.read(source.root().getParent(), path);
      if (!APPROVED_V14.get(path).equals(Sha256.a(snapshot))) throw new IllegalStateException("closed v14 snapshot changed");
      return BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(snapshot));
   }

   private static ClosedFullSpend ownedLoopback(ControlledEvaluationSession.V10Source source, ClosedFullSpend earlier, Scope scope) {
      if (!"owned-loopback".equals(source.identity().get("service"))) throw new IllegalArgumentException("owned loopback required");
      try (var previous = ControlledEvaluationSession.inspectFull(source, earlier)) {
         if (!previous.fullComplete() || previous.attempts() != scope.inherited() || previous.newAttempts() != NEW_REQUEST_LIMIT)
            throw new IllegalStateException("expected sealed loopback predecessor history");
         Path parent = source.root().getParent();
         String directory = scope.previousDirectory();
         String claim = directory + ".claim";
         String journal = directory + "/journal.jsonl";
         String snapshot = directory + "/" + ControlledEvaluationSession.FULL_FINAL_SNAPSHOT;
         return new ClosedFullSpend(source, Map.of(
            claim, digest(parent, claim), journal, digest(parent, journal), snapshot, digest(parent, snapshot)), earlier, scope);
      }
   }

   String operationVersion() { return scope.operation(); }
   String authorization() { return scope.authorization(); }
   String destinationDirectory() { return scope.destination(); }
   int inheritedRequests() { return scope.inherited(); }
   int globalLimit() { return scope.globalLimit(); }
   int closedCohorts() { return earlier == null ? 1 : 1 + earlier.closedCohorts(); }
   String bindingKey() { return scope.accountingKey(); }

   void validate(ControlledEvaluationSession.V10Source candidate) {
      if (candidate != source) throw new IllegalStateException("closed accounting must use the original v10 source");
      if (earlier != null) earlier.validate(candidate);
      hashes.forEach((path, hash) -> {
         if (!hash.equals(digest(source.root().getParent(), path))) throw new IllegalStateException("closed accounting evidence changed");
      });
   }

   Map<String, Object> binding() {
      var fields = Map.<String, Object>of("operationVersion", scope.previousOperation(), "attemptsReserved", scope.inherited(),
         "root", source.root().resolveSibling(scope.previousDirectory()).toString(), "sha256", hashes);
      if (earlier == null) return fields;
      var nested = new java.util.LinkedHashMap<>(fields);
      nested.put(earlier.bindingKey(), earlier.binding());
      return Map.copyOf(nested);
   }

   private static String digest(Path root, String path) {
      return Sha256.a(BehaviorScenarioRunner.readBytes(root, path));
   }
}
