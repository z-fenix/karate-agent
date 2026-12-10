package io.karatelabs.ext.testflow.skills;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import io.karatelabs.ext.testflow.skills.RetainedWireProof.Format;
import io.karatelabs.ext.common.Sha256;

/** Operator-only single-run entry; ordinary Maven tests and release verification only read evidence. */
enum IndependentCohort {
   V17("v17", 749, 1000, EvaluationDecisionContract.Edition.V17, Format.ORIGINAL_WIRE_V1, "6d1b847a0e29b5c5fd94fe566d20b20cf4940ea0d5d4071753e8c8e12c8b0278",
      "5b8ddf7b2c3b323c6879be1e60a15b7c0f973fdcedcab641cd81855dddf131d6", "4ae41616a9825b7ec45968f243412fdca4a7339dcf201b09e55b5a83a67289c7"),
   V18("v18", 843, 1000, EvaluationDecisionContract.Edition.V18, Format.ORIGINAL_WIRE_V1, "e5acfb66812265d95e434dc3e316dacf48ecd249cbba4b41cb7c13c8af94ac96",
      "ce15b8423aecfa046c20a4a8eb346f897bd610393307427f568546ad3305ab6f", "2a8046c87e4a9beafd492df95b86b14b462dc36856cfd7ccf1ed6320df474798"),
   V19("v19", 937, 1031, EvaluationDecisionContract.Edition.V19, Format.ORIGINAL_WIRE_V1, "88188c4229978f948fb946f2417d60dc2c0db03dcf934dee5f223ce05dcb6ae5",
      "1776afd154e4df9fe38f882bd34dc6ee1fbd9827f5add87f075c7116cc1a208d", "a646ef751be723f02de976275feae17b4591bc7072a54ff83d5c72885358f3ef"),
   V20("v20", 1031, 1125, EvaluationDecisionContract.Edition.V20, Format.ORIGINAL_WIRE_V1, "9b74f069db703462c21c57a6f7f1bb3b22dfa72bcf08d7898e2243d52f389276",
      "f7204211dac912ad287545976f8242eec6358cb9fa30f846b9b9f721181661fb", "1718fa9dad62da24b4c47d598ca93b0393045bb6721f2a530a4f159992398e53"),
   V21("v21", 1125, 1500, EvaluationDecisionContract.Edition.CURRENT, Format.ORIGINAL_WIRE_V1, "fe1f8bde1f9e1fb4967251c057655947c992d3ffb2569fc7ef2b407a858e4155",
      "0bdd2026a3cd30958451582aea29d64aac11c6679e230353290b8c7da4698d41", "b8dd2e2b141ec40906724ab6cac04352677311db0e02edebdda04e67b54b6a83"),
   V22("v22", 1196, 1500, EvaluationDecisionContract.Edition.CURRENT, Format.ORIGINAL_WIRE_V1, "fe1f8bde1f9e1fb4967251c057655947c992d3ffb2569fc7ef2b407a858e4155",
      "64901fa048112e426dce16d03cf3f05d08bbae5b19cd367bbefc750821c99acc", "aa8b72055ab8f8c3b22407721c848cea8ff79f3395c5e88dd88246187d1f984a"),
   V23("v23", 1240, 1500, EvaluationDecisionContract.Edition.CURRENT, Format.MASKED_COUNTERS_V2, "fe1f8bde1f9e1fb4967251c057655947c992d3ffb2569fc7ef2b407a858e4155",
      "35958960519c72a8c689490c7768b4bfe6e4e1ff32957a8d48777fee073b03b7", "6110663f23aa9cff8f6ea8e3b885060c199570a2c9d22d9cd8d6011a7a055d5a"),
   V24("v24", 1334, 1500, EvaluationDecisionContract.Edition.CURRENT, Format.MASKED_COUNTERS_V2, "fe1f8bde1f9e1fb4967251c057655947c992d3ffb2569fc7ef2b407a858e4155", null, null);

   final String operation, directory, inputsSha256;
   final String sealedJournal, sealedBuild;
   final EvaluationDecisionContract.Edition edition;
   final Format receiptFormat;
   final int priorRequests, ceiling;
   IndependentCohort(String version, int priorRequests, int ceiling, EvaluationDecisionContract.Edition edition,
                     Format receiptFormat, String inputsSha256, String sealedJournal, String sealedBuild) {
      this.operation = "full-independent-" + version;
      this.directory = "release-evidence/" + operation;
      this.priorRequests = priorRequests;
      this.ceiling = ceiling;
      this.inputsSha256 = inputsSha256;
      this.edition = edition;
      this.receiptFormat = java.util.Objects.requireNonNull(receiptFormat);
      this.sealedJournal = sealedJournal;
      this.sealedBuild = sealedBuild;
   }
   static final String AUTHORIZATION = "deepseek-flash-1500-full-independent-v24-once";
   static final String ACCOUNTING_COMMIT = "93a170f24c15a2b15e8dbf1b953d8cdb4e8e2de5";
   static final String V15_TERMINAL = "cacafac222e058b0a7e8453c023153fbe7f16d002b0f2d7d9f0a712693264abd";
   static final String V16_JOURNAL = "fac2c4985d4ea4e1b09fda0a47876d4b0f8924e9e21bee5ed9cc4e6b851d404c";
   void verifyPriorAccounting(Path root) {
      String prefix = "release-evidence/full-independent-v16";
      if (!V16_JOURNAL.equals(Sha256.a(BehaviorScenarioRunner.readBytes(root, prefix + "/journal.jsonl")))
         || !"7ec99bc9a7191d67a83a93e862b95178b9c877fc1b100bf2a468ca4799f19bf5".equals(Sha256.a(BehaviorScenarioRunner.readBytes(root, prefix + ".claim")))
         || !"664792590a7d6cc5720fd13101e265e074c07ae84366f61d259fd538c85c75ad".equals(Sha256.a(BehaviorScenarioRunner.readBytes(root, "release-evidence/v16-reconciliation.json")))) {
         throw new IllegalStateException("v16 closed accounting differs from its pinned evidence");
      }
      if (compareTo(V17) > 0) {
         String predecessor = V17.directory;
         if (!V17.sealedJournal.equals(Sha256.a(BehaviorScenarioRunner.readBytes(root, predecessor + "/journal.jsonl")))
            || !"285f6dde31aeace2969465c90e066b18cbee25c9da5f5da54a2fe5c7300790c6".equals(Sha256.a(BehaviorScenarioRunner.readBytes(root, predecessor + ".claim")))
            || !"20d4686fc3a813a29616773264c3a43f9f50827b8eccdfb0bcd67bc62a9a548d".equals(Sha256.a(BehaviorScenarioRunner.readBytes(root, "release-evidence/v17-reconciliation.json"))))
            throw new IllegalStateException("v17 closed accounting differs from its pinned evidence");
      }
      if (compareTo(V18) > 0) {
         String predecessor = V18.directory;
         if (!V18.sealedJournal.equals(Sha256.a(BehaviorScenarioRunner.readBytes(root, predecessor + "/journal.jsonl")))
            || !"089088cc18730640baa84e78bad6c3206757d1476cf5920d449994ae1bd3aaf8".equals(Sha256.a(BehaviorScenarioRunner.readBytes(root, predecessor + ".claim")))
            || !"8aa1eaff0c6b931afb1b31121f1f89e42c878f2c3b211ea0e486deff79a021db".equals(Sha256.a(BehaviorScenarioRunner.readBytes(root, "release-evidence/v18-reconciliation.json")))) {
            throw new IllegalStateException("v18 closed accounting differs from its pinned evidence");
         }
      }
      if (compareTo(V19) > 0) {
         String predecessor = V19.directory;
         if (!V19.sealedJournal.equals(Sha256.a(BehaviorScenarioRunner.readBytes(root, predecessor + "/journal.jsonl")))
            || !"53096d9f7e075e53cf91c6b5cf2b2a78b79f19a90d672e4199ea9f60682e6895".equals(Sha256.a(BehaviorScenarioRunner.readBytes(root, predecessor + ".claim")))
            || !"45602954d67397e1efde41ca4dda3e926b1275c429c36e442887debf90c8b055".equals(Sha256.a(BehaviorScenarioRunner.readBytes(root, "release-evidence/v19-reconciliation.json")))) {
            throw new IllegalStateException("v19 closed accounting differs from its pinned evidence");
         }
      }
      if (compareTo(V20) > 0) {
         String predecessor = V20.directory;
         if (!V20.sealedJournal.equals(Sha256.a(BehaviorScenarioRunner.readBytes(root, predecessor + "/journal.jsonl")))
            || !"3e85359d89da20bbe731e2b2a5b1abcc78d2c8467539bd6f8d5d22aafde973c5".equals(Sha256.a(BehaviorScenarioRunner.readBytes(root, predecessor + ".claim")))
            || !"01e1e40f4f7d3a0d6fce11b2f2f497f02e81c6286d9fdb4c1473411c9f1b17a7".equals(Sha256.a(BehaviorScenarioRunner.readBytes(root, "release-evidence/v20-reconciliation.json")))) {
            throw new IllegalStateException("v20 closed accounting differs from its pinned evidence");
         }
      }
      if (compareTo(V21) > 0) {
         verifyPinnedFile(root, V21.directory + "/journal.jsonl", V21.sealedJournal);
         verifyPinnedFile(root, V21.directory + ".claim", "34e38a83d79a844668b1adf4b2146743ef0ac8d80e00aea3742d31b4e8c76043");
         verifyPinnedFile(root, "release-evidence/v21-reconciliation.json", "eb747d2271bec4c8703fb81f42d3fb5c069d092f81683c56bd4813d662cb537b");
         // The prefix audit accounts for ordinal 1196 even though it has no SETTLE receipt.
         verifyPinnedFile(root, "release-evidence/v21-prefix-audit.json", "5dc1764e5070dba8d4db480412a4f60c1a37848a885927b617e1b236fa4869e3");
      }
      if (compareTo(V22) > 0) {
         verifyPinnedFile(root, V22.directory + "/journal.jsonl", V22.sealedJournal);
         verifyPinnedFile(root, V22.directory + ".claim", "bbcb36252daa10ee07e9dfcad881bb5bfa0d2271239ce67b518dcdd44ac2ca00");
         verifyPinnedFile(root, "release-evidence/v22-reconciliation.json", "d48cdf460407f65cd76e28fa963524596503f26f8385d93812829e7240635019");
      }
      if (compareTo(V23) > 0) {
         verifyPinnedFile(root, V23.directory + "/journal.jsonl", V23.sealedJournal);
         verifyPinnedFile(root, V23.directory + ".claim", "18338089fc956c168b1b371477d6f1e7c3562610f29157adb7f855392173687d");
         verifyPinnedFile(root, "release-evidence/v23-reconciliation.json", "5afa9e1d8da471e3509e1de6c20ce290f90cf3fdb7ec817bb9ed12bc774f98f6");
      }
   }
   private static void verifyPinnedFile(Path root, String name, String digest) {
      if (!digest.equals(Sha256.a(BehaviorScenarioRunner.readBytes(root, name))))
         throw new IllegalStateException("closed accounting differs from its pinned evidence: " + name);
   }
   static final String IMAGE_SHA256 = "2a0ee9468fe37f37d093ae3129a28a8eb814864eb132a88a6df072df7308072a";

   static Path archiveRoot() {
      return Path.of(System.getProperty("user.home"), ".local", "share", "karate-agent", "acceptance").toAbsolutePath().normalize();
   }

   static void requireActivation(Path root) {
      V24.verifyPriorAccounting(root);
      var receipt = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(
         BehaviorScenarioRunner.read(root, "release-evidence/v24-activation.json")));
      String proof = BehaviorScenarioRunner.read(root, "release-evidence/v24-offline-verification.json");
      String build = ControlledEvaluationSession.currentBuildDigest();
      if (!receipt.equals(Map.of("operation", V24.operation, "authorization", AUTHORIZATION, "build", build,
            "verificationSha256", Sha256.a(proof), "priorRequests", V24.priorRequests,
            "maxNewRequests", ClosedFullSpend.NEW_REQUEST_LIMIT, "ceiling", V24.ceiling))) {
         throw new IllegalStateException("unbound v24 activation");
      }
      var verified = BehaviorScenarioRunner.object(BehaviorScenarioRunner.parse(proof));
      if (!build.equals(verified.get("build")) || !"PASS".equals(verified.get("offline"))
            || !"PASS".equals(verified.get("independentReview")) || !V24.inputsSha256.equals(verified.get("inputsSha256"))) {
         throw new IllegalStateException("v24 offline verification required for this build");
      }
   }

   public static void main(String[] args) throws Exception {
      if (args.length != 1 || !AUTHORIZATION.equals(args[0])) throw new IllegalArgumentException("v24 one-time authorization required");
      requireActivation(archiveRoot());
      Path root = Path.of("").toAbsolutePath().normalize();
      var config = ControlledEvaluationConfig.load(root, ".env");
      Path evidence = BehaviorScenarioRunner.confined(archiveRoot(), V24.directory);
      Files.createDirectories(evidence.getParent());
      var result = ControlledEvaluationCohort.collectIndependent(V24, archiveRoot(), config, args[0]);
      System.out.println("v24 LIVE=" + result.get("liveAcceptance") + " reason=" + result.get("reason")
         + " newRequests=" + result.get("newAttemptsReserved") + " cumulative=" + result.get("attemptsReserved"));
      if (!"PASS".equals(result.get("liveAcceptance"))) throw new IllegalStateException("v24 LIVE did not pass");
   }
}
